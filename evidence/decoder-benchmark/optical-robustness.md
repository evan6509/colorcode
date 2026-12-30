# Held-out optical benchmark · 2026-12-29

The reader recovered **490 of 576 held-out positives (85.1%)**, up from **369 (64.1%)**. It retained all previous exact reads, recovered 121 more and missed 86. Both readers returned **zero wrong payloads or metadata mismatches** and rejected **216 of 216 negatives**. These results cover synthetic images on a desktop JVM. No physical captures were collected.

## What was held out

The [generator](../../core/src/test/kotlin/dev/colorcode/core/OpticalBenchmark.kt) uses separate payloads, poses, noise and reflection centers for tuning and evaluation. One scene combines a payload type, grid and pitch band. Each has a clean control, three independent levels for each of five effects and six negative images. Every positive starts from the same source within its scene. Distortions do not accumulate across levels.

| Split | Seed base | Nominal pixels per module | Scenes | Positive | Negative |
|---|---:|---|---:|---:|---:|
| tune | 100000 | 4.5, 6.5 | 24 | 384 | 144 |
| held-out | 200000 | 4, 5.5, 7 | 36 | 576 | 216 |

The case ID is the seed, computed as `base + 10000 × kind + 10 × grid + pitchIndex` with zero-based pitch index. Kinds 1–3 are full-capacity random bytes in formats 1–3. Kind 4 is a 65,536-byte input that repeats a random block one third of format 3's stored capacity. The generator checks the compression choice. Scoring compares the original expanded bytes, format, appearance and grid. Only pixels reach the public decoder.

All three grids (57, 89, 129) start at eight pixels per module. Pitch varies by ±0.25 around each band and rotation by 2–12° in either direction. The projection averages nine samples per pixel. The controls include this resampling.

| Effect | Mild | Moderate | Severe |
|---|---:|---:|---:|
| Perspective, right/left edge ratio | 0.80 | 0.58 | 0.43 |
| Gaussian blur σ, pixels | 0.80 | 1.45 | 2.05 |
| Side lighting, dim-edge gain | 0.55 | 0.26 | 0.15 |
| Glare, peak fraction of white | 0.40 | 0.68 | 0.95 |
| Print, ink spread | 0.12 | 0.32 | 0.55 |
| Print, perspective ratio | 0.96 | 0.85 | 0.73 |
| Print, blur σ, pixels | 0.45 | 0.85 | 1.25 |
| Print, light gain | 0.98 | 0.83 | 0.70 |
| Print, uniform channel noise | ±2 | ±3 | ±4 |
| Print, JPEG quality | 0.96 | 0.82 | 0.62 |

Side lighting ramps to full brightness from the left or right, with vertical falloff and a color cast. The reflection is an elliptical Gaussian centered within the middle 30% of each axis, with standard deviations of 9.5% of width and 5.5% of height. The [print model](../../core/src/test/kotlin/dev/colorcode/core/DecoderBenchmark.kt) mixes ink toward darker neighbors and reduces contrast and saturation before projection, blur, tinted lighting, noise and JPEG.

Each negative family contributes 36 held-out cases. They cover opaque random noise, grayscale, scrambled data with intact finders, a damaged finder in shadow, and two invalid frames with valid Reed–Solomon parity. One has a stale CRC and one an unsupported version. The last two use fixed 57-grid frame templates with seeded poses. Every accepted negative counts as a false positive. A wrong positive counts separately. The runner fails on either, on an inconsistent repeated read or on a missed clean control.

## Tuning history

| Decoder change | Exact / 384 | New exact reads | Lost |
|---|---:|---:|---:|
| Original reader at `8d9c100` | 246 | — | — |
| Locally scaled marker search | 288 | 42 | 0 |
| Sliding five-run finder scan | 288 | 0 | 0 |
| Calibrated hue under glare in formats 1 and 2 | 300 | 12 | 0 |
| Estimate seven-color tile colors after blur | 317 | 17 | 0 |
| Check marker pitch against adjacent sides | 330 | 13 | 0 |

All iterations rejected 144/144 negatives and returned zero wrong positives. The scan change removed per-row lists and per-candidate run arrays and preserved the entire score CSV. The filtered retry estimates white levels in up to 8 × 8 regions of the active scratch buffer. It can retry despite weak spurious candidates. Four- and five-color data get one alternative using the direction of red and blue relative to green. Seven-color reads can estimate one set of tile centroids after the existing chroma retry, since gray borders can brighten small black marks. Every alternative still passes through the original frame validation. Finder, timing, calibration, version, error correction, checksum, padding and decompression checks are unchanged. No encoder or wire-format changes were made.

## Held-out results

The generator and scoring code were fixed before decoder tuning. The baseline and final readers first saw the held-out split after the decoder changes were complete. All 1,320 inputs across both splits had distinct fingerprints.

Each severity column shows exact reads out of 36, from baseline to final. A single value means the same cases passed in both runs. No effect lost a successful read.

| Effect | Mild | Moderate | Severe | Total |
|---|---:|---:|---:|---:|
| Perspective | 36 | 36 | 16 → 32 | 88 → 104 |
| Blur | 36 | 27 → 30 | 15 → 18 | 78 → 84 |
| Side lighting | 36 | 0 → 36 | 0 → 30 | 36 → 102 |
| Glare | 36 | 32 → 36 | 18 → 36 | 86 → 108 |
| Print | 30 → 36 | 12 → 17 | 3 | 45 → 56 |

Both readers recovered 36/36 clean controls. Of 144 positives per payload type, format 1 improved from 99 to 131, format 2 from 89 to 120, raw format 3 from 90 to 117, and compressed format 3 from 91 to 122. **Simulated printing still accounts for 52 of the 86 misses**, including 31 seven-color cases. Severe print remained at 3/36.

### Decode latency

Each JVM warmed up with three unscored 57-grid scenes (66 reads). The timer covers one synchronous call to `ColorCode.decode`, including a thrown rejection. For each input the runner records three consecutive reads and uses their median. Below, each cell is the **median / nearest-rank p95 in milliseconds** across those case medians. The two comparisons ran sequentially in baseline, final, final, baseline order, each in a new JVM.

| Cases | Baseline 1 | Final 1 | Baseline 2 | Final 2 |
|---|---:|---:|---:|---:|
| All 792 | 6.24 / 35.03 | 4.85 / 26.94 | 5.76 / 31.72 | 4.81 / 27.08 |
| 576 positives | 4.51 / 31.46 | 3.62 / 20.76 | 4.39 / 28.58 | 3.53 / 20.80 |
| 369 exact in both | 3.20 / 20.41 | 2.58 / 16.55 | 2.93 / 18.52 | 2.55 / 16.79 |
| 216 negatives | 9.44 / 49.16 | 8.86 / 44.03 | 9.32 / 43.70 | 8.85 / 44.77 |

Overall median and p95 declined in both comparisons. The negative p95 moved in opposite directions, including a 1.07 ms increase in the second comparison. Faster recovery can avoid later search passes. The retained subset compares the same successful cases. JVM warmup, scheduling and garbage collection can change these numbers.

Both score CSVs repeated byte for byte, including per-case input hashes and correction counts. These SHA-256 digests identify the held-out score CSVs on this host.

| Reader | SHA-256 |
|---|---|
| Baseline | `d7d894a54255736dc9e27d3d22d8af2a5588d30a2595c9df8752b1b9870e0e6e` |
| Final | `b80c24543f856b43d79c066e73b4f0cb46330413d2ead0473f12ff81da6032e2` |

## Reproduce

From the repository root, use the same JDK, image codecs and runtime settings on both sides. The following Gradle commands use the project's JDK 17 setup and put the original production sources in a temporary directory. Only the benchmark harness and task registration are copied over. Set `ANDROID_HOME` as for a normal build.

```bash
baseline=$(mktemp -d)
git archive 8d9c100 | tar -x -C "$baseline"
cp core/build.gradle.kts "$baseline/core/"
tests=core/src/test/kotlin/dev/colorcode/core
cp "$tests/DecoderBenchmark.kt" "$tests/OpticalBenchmark.kt" "$baseline/$tests/"
./gradlew :core:test :core:benchmarkOptics --args=tune
(cd "$baseline" && ./gradlew :core:benchmarkOptics --args=held-out)
./gradlew :core:benchmarkOptics --args=held-out
scores=core/build/reports/decoder/held-out.csv
python3 scripts/compare_optics.py "$baseline/$scores" "$scores"
python3 -m unittest discover -s scripts
```

The task replaces `<split>.csv` and `<split>-time.csv` in `core/build/reports/decoder/`. Keep both files together when saving a run. The [comparison script](../../scripts/compare_optics.py) pairs by case, effect and severity. It requires matching metadata and SHA-256 of the dimensions, ARGB pixels and original payload. The digest prevents comparing different rendered inputs under the same labels. To check repeatability, compare the score CSVs byte for byte, excluding timing files.

### Measurement environment

This run used an Apple M4 Pro with macOS 27.3.1 arm64, OpenJDK 25.0.5.1 and Kotlin 2.4.0 targeting JVM 17. The pinned Gradle 8.13 distribution and JDK 17 were absent locally. The measured runs used direct Kotlin compilation with JUnit 4.13.2 and Hamcrest 1.3. Use the same JDK and codecs for byte-level comparisons across runs. With `KOTLIN_LIB_DIR` set to the compiler library directory and `TEST_CP` to the absolute classpath of Kotlin stdlib, JUnit and Hamcrest, run the following inside either prepared repository.

```bash
cd core
mkdir -p build
java -cp "$KOTLIN_LIB_DIR/*" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
  -no-stdlib -no-reflect -jvm-target 17 -classpath "$TEST_CP" \
  -d build/optics.jar $(find src/main/kotlin src/test/kotlin -name '*.kt' | sort)
java -Djava.awt.headless=true -Xmx512m -cp "build/optics.jar:$TEST_CP" \
  dev.colorcode.core.OpticalBenchmarkKt held-out
```

### Regression checks

- All 157 core JUnit tests passed. The six new cases for steep perspective, side lighting, glare and tile blur all failed when run against the original reader and passed with the final one.
- The [original 432-case suite](README.md) kept all 330 baseline successes, gained 17 (five blur, six JPEG, six print) and missed 85. Neither reader returned a wrong result.
- Separate JVMs encoded and decoded PNGs for all formats and a compressed 65,536-byte payload. Maximum-capacity format 1 PNGs passed on all three grids. The existing capture-manifest path also scored the generated compressed PNG against its original bytes.
- All 63 app JVM tests passed with Android 37.0 SDK stubs. Six Python tests passed, including three for input pairing, timing and failure detection. No Android package was built or installed.

## Scope

These are synthetic JVM stress tests. Cases within a scene share a payload and pose. Both splits share effect models and severity settings. The counts cannot estimate a field success rate or a general false-positive probability. Glare mainly covers the data area. Print degradation is uncalibrated to paper, ink, DPI, focus or exposure. The timing excludes scene generation, image loading, hashing, result validation and Android camera work.

No phone, camera, monitor or printer was tested for this comparison. [Scoring real captures](README.md#score-local-captures-separately) uses a separate manifest and CSV. See the [device test plan](../../docs/DEVICE-TESTS.md) for physical checks.
