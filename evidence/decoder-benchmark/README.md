# Decoder benchmark · 2026-12-27

The reader recovered **330 of 432 simulated images (76.4%)**, up from **273 (63.2%)**. It retained all 273 prior successes, recovered 57 more, and missed 102. Neither run returned a wrong payload or mismatched metadata. These are counts for a fixed test set. **There were no real print captures or supported-format camera captures in this run.**

## Reproduce the simulations

Run from the repository root with JDK 17. These measurements used Linux, Temurin 17.0.21+9 and Gradle 8.13. Use the same JDK and image codecs for comparisons. Omit `--offline` if dependencies need downloading.

```bash
./gradlew --offline :core:test
./gradlew --offline :core:benchmarkDecoder
```

The second command prints counts by effect and severity and replaces `core/build/reports/decoder/simulation.csv`. Save a copy before testing another reader. Pair rows by `case,effect,severity` and check that format, grid and byte count match. Each case ID is the random seed. The CSV also includes the number of corrected bytes for returned results.

The [benchmark](../../core/src/test/kotlin/dev/colorcode/core/DecoderBenchmark.kt) passes only pixels to `ColorCode.decode`. An exact result must match the payload byte for byte, grid, format and appearance. A rejection of a positive case is a miss. The task fails on a wrong result, an accepted negative or a missed `control/clean` case. Degraded images may legitimately be unreadable.

## Paired results

Each cell gives **exact recoveries out of 27**. Arrows show changes from the original decoder with the benchmark added (`51705c5`) to the fixed decoder (`d523aa3`). A single number means both readers recovered the same cases. All 27 clean controls passed in both runs.

| Simulation | Mild | Moderate | Severe |
|---|---:|---:|---:|
| Gaussian blur | 27 | 21 | 12 |
| JPEG compression | 24 | 14 | 4 |
| Perspective | 27 | 27 | 27 |
| Poor lighting | 27 | 0 → 27 | 0 → 27 |
| Print to camera | 24 | 12 | 0 → 3 |

Including controls, format 1 improved from 105 to 126 of 144, format 2 from 93 to 111, and format 3 from 75 to 93. The three new severe print recoveries were all format 1 at seven pixels per module. Seven-color codes were particularly sensitive to JPEG and simulated printing, with only 6 of 27 recovered in each family.

The original detector could classify a dim white finder ring as black, leaving no geometry for the lighting correction. If the 3×3 filtered search finds fewer than four candidates, the [reader](../../core/src/main/kotlin/dev/colorcode/core/ImageReader.kt) can now retry once using 40% of sampled peak luminance. It reuses the filtered buffer. Original RGB samples still have to pass the structural, color, error correction and checksum checks. Bright backgrounds and spurious finder candidates can still prevent the retry. Extra search time on phones remains unmeasured.

[Lighting regressions](../../core/src/test/kotlin/dev/colorcode/core/LightingTest.kt) exercise still and preview reads, dense seven-color tiles, reused preview memory, damaged markers and inadequate contrast. All 149 core tests passed. A second run of the fixed reader produced a byte-for-byte identical simulation CSV, including correction counts.

## Mac verification

On macOS 27.3.1 (arm64), OpenJDK 25.0.5.1 and Kotlin 2.4.0 targeting JVM 17, direct Kotlin compilation and JUnitCore passed all 149 core tests. Running the benchmark main class with the original and fixed readers reproduced every severity count above. Pairing all 432 rows confirmed 273 retained successes, 57 new successes and 102 remaining misses. Two fixed-reader runs on the Mac produced byte-identical CSVs. This check covered the JVM simulations only. The monitor photos stayed on the Linux machine.

## Simulation settings

Each level covers formats 1, 2 and 3 on grids 57, 89 and 129, with three full-capacity random payloads per combination. Trials 0, 1 and 2 pair nominal pitches of 4, 5.5 and 7 pixels per module with rotations of −4°, +6° and −2°. The seed is `10000 × format + 10 × grid + trial`. Each trial starts from an eight-pixel-per-module render. The [projection](../../core/src/test/kotlin/dev/colorcode/core/TestImages.kt) averages nine samples per output pixel in a rectangular frame. The control includes this rotation and resampling. Each degradation starts afresh, so severity levels do not accumulate.

| Parameter | Mild | Moderate | Severe |
|---|---:|---:|---:|
| Blur σ in output pixels | 0.7 | 1.4 | 2.1 |
| ImageIO JPEG quality | 0.85 | 0.45 | 0.12 |
| Perspective right/left edge length | 0.90 | 0.73 | 0.55 |
| Light gain, with ±3 noise | 0.68 | 0.46 | 0.34 |
| Print ink spread | 0.15 | 0.35 | 0.60 |
| Print perspective ratio | 0.95 | 0.86 | 0.75 |
| Print blur σ in pixels | 0.5 | 0.9 | 1.3 |
| Print light gain | 1.0 | 0.85 | 0.70 |
| Print noise range | ±2 | ±3 | ±4 |
| Print JPEG quality | 0.95 | 0.80 | 0.60 |

The print simulation blends each channel toward its darkest immediate neighbor, reduces saturation and compresses the black-to-white range before projection, blur, lighting and JPEG. Both lighting models apply linear falloff of 20% across and 10% down the image, RGB multipliers of 1.0, 0.95 and 0.85, and seeded uniform integer noise per channel.

The settings are synthetic stress levels. They have no calibration to lux, printer DPI, paper stock or camera settings. The same 27 trials recur across levels, and pitch, rotation and payload vary together. A perfect perspective score covers one family of fully visible trapezoids. It says little about other viewing angles, glare, cropping, motion blur or unfamiliar backgrounds.

## Score local captures separately

Keep images, original payloads and the manifest in an ignored directory such as `core/captures/`. Run from the repository root. Gradle resolves the manifest from `core/`, and image and payload paths resolve from the manifest's directory.

```bash
./gradlew --offline :core:benchmarkDecoder --args='captures/manifest.tsv'
```

Use six tab-separated fields without a header. The following rows illustrate a known payload and an expected rejection.

```text
print-camera	moderate	1	57	original.bin	photo.jpg
monitor	withdrawn	reject	-	-	old-symbol.jpg
```

The columns are effect, severity, expected format, grid, raw payload file and image file. Use letters, digits, underscores or hyphens for the first two labels. For a negative control use `reject` and two dashes as shown. Blank lines and lines starting with `#` are ignored. Use images readable by Java ImageIO up to 4096 pixels on either axis. Record the capture conditions and assign severity before scoring. Use the original encoded bytes as ground truth.

The task writes `core/build/reports/decoder/capture.csv` with manifest line numbers as case IDs. Negative controls count separately from recovery. In this run, the reader rejected both existing full-size phone photographs of a monitor as expected. They contain the [withdrawn format 2 / appearance 2](../seven-color-format-3/README.md#real-monitor-photographs). The photos and payloads remain private. No new phone, printer, Android image-loading or live-camera measurements were made.
