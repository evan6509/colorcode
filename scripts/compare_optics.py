"""Compare two benchmarkOptics score CSVs and their adjacent -time.csv files."""

import argparse
import csv
import math
import statistics
from collections import Counter
from pathlib import Path


def rows(path):
    result = {}
    with path.open(newline="") as handle:
        for row in csv.DictReader(handle):
            key = (row["case"], row["effect"], row["severity"])
            if key in result:
                raise ValueError(f"Duplicate {key} in {path}")
            result[key] = row
    if not result:
        raise ValueError(f"No cases in {path}")
    return result


def load(path):
    scores = rows(path)
    times = rows(path.with_name(path.stem + "-time.csv"))
    if scores.keys() != times.keys():
        raise ValueError(f"Timing cases differ from scores in {path}")
    for key, row in scores.items():
        time = times[key]
        if not row["sha256"] or time["sha256"] != row["sha256"]:
            raise ValueError(f"Timing input differs for {key} in {path}")
        samples = [int(time[name]) for name in ("ns1", "ns2", "ns3")]
        if min(samples) <= 0:
            raise ValueError(f"Invalid time for {key} in {path}")
        row["ms"] = statistics.median(samples) / 1_000_000
        valid = ("expected-rejection", "false-accept") if key[1] == "negative" else ("exact", "miss", "wrong")
        if row["result"] not in valid:
            raise ValueError(f"Unexpected outcome for {key} in {path}")
    return scores


def latency(data, keys):
    times = sorted(data[key]["ms"] for key in keys)
    if not times:
        return "-"
    return f"{statistics.median(times):.2f}/{times[math.ceil(.95 * len(times)) - 1]:.2f}"


def compare(before, after):
    if before.keys() != after.keys():
        raise ValueError("Cases differ between runs")
    for key in before:
        if any(before[key][col] != after[key][col] for col in ("format", "grid", "bytes", "sha256")):
            raise ValueError(f"Input differs for {key}")

    positives = [k for k in before if k[1] != "negative"]
    negatives = [k for k in before if k[1] == "negative"]
    retained = [k for k in positives if before[k]["result"] == after[k]["result"] == "exact"]
    for name, data in (("baseline", before), ("candidate", after)):
        counts = Counter(row["result"] for row in data.values())
        print(f"{name}: {counts['exact']}/{len(positives)} exact, {counts['miss']} missed, "
              f"{counts['wrong']} wrong, {counts['false-accept']}/{len(negatives)} false accepts")
    print("effect          cases  before  after  gained  lost")
    for effect in [*sorted({k[1] for k in positives}), "total"]:
        keys = [k for k in positives if effect == "total" or k[1] == effect]
        old, new = ({k for k in keys if data[k]["result"] == "exact"} for data in (before, after))
        print(f"{effect:14} {len(keys):6} {len(old):7} {len(new):6} {len(new-old):7} {len(old-new):5}")
    print("median/p95 ms across per-case medians")
    for label, keys in (("all", before), ("positive", positives), ("retained", retained), ("negative", negatives)):
        print(f"{label:14} {latency(before, keys)} -> {latency(after, keys)}")
    if any(row["result"] in ("wrong", "false-accept") or (key[1] == "control" and row["result"] != "exact")
           for data in (before, after) for key, row in data.items()):
        raise ValueError("Wrong result, false acceptance or failed clean control")


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("baseline", type=Path)
    parser.add_argument("candidate", type=Path)
    args = parser.parse_args()
    compare(load(args.baseline), load(args.candidate))
