import io
import unittest
from contextlib import redirect_stdout
from pathlib import Path
from tempfile import TemporaryDirectory

from compare_optics import compare, load


class CompareOpticsTest(unittest.TestCase):
    def setUp(self):
        directory = TemporaryDirectory()
        self.addCleanup(directory.cleanup)
        self.scores = Path(directory.name) / "tune.csv"
        self.times = Path(directory.name) / "tune-time.csv"
        self.scores.write_text(
            "case,effect,severity,format,grid,bytes,result,correctedBytes,sha256\n"
            "10,blur,mild,1,57,599,exact,0,a\n"
            "11,blur,mild,3,57,65536,miss,,b\n"
            "12,negative,crc,,,,expected-rejection,,c\n"
        )
        self.times.write_text(
            "case,effect,severity,sha256,ns1,ns2,ns3\n"
            "12,negative,crc,c,1000000,2500000,9000000\n"
            "11,blur,mild,b,8000000,7000000,6000000\n"
            "10,blur,mild,a,4000000,5000000,3000000\n"
        )

    def test_pairs_by_key_and_reports_losses_even_with_unchanged_totals(self):
        before = load(self.scores)
        after = load(self.scores)
        after["10", "blur", "mild"]["result"] = "miss"
        after["11", "blur", "mild"]["result"] = "exact"
        with redirect_stdout(io.StringIO()) as out:
            compare(before, after)
        lines = [" ".join(line.split()) for line in out.getvalue().splitlines()]
        self.assertIn("blur 2 1 1 1 1", lines)
        self.assertIn("negative 2.50/2.50 -> 2.50/2.50", lines)
        self.assertIn("positive 5.50/7.00 -> 5.50/7.00", lines)

    def test_rejects_unpaired_scores_and_times(self):
        original = self.times.read_text()
        for bad in (original.replace("crc,c", "crc,d"), original + original.splitlines()[1], original.split("10,blur")[0]):
            self.times.write_text(bad)
            with self.assertRaises(ValueError):
                load(self.scores)

    def test_rejects_changed_inputs_or_unsafe_reads(self):
        before = load(self.scores)
        for key, column, value in [
            (("11", "blur", "mild"), "bytes", "801"),
            (("11", "blur", "mild"), "sha256", "d"),
            (("11", "blur", "mild"), "result", "wrong"),
            (("12", "negative", "crc"), "result", "false-accept"),
        ]:
            after = load(self.scores)
            after[key][column] = value
            with redirect_stdout(io.StringIO()), self.assertRaises(ValueError):
                compare(before, after)
