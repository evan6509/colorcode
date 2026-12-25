# Live camera reading — 2026-12-24

All results are from a Linux computer with synthetic frames. Nothing was installed or tested on a phone, so camera behavior and phone speed are unknown.

## Checks

| Check | Result |
|---|---|
| Gradle 8.13, JDK 17: core tests, app tests, lint, debug APK | 146 core and 52 app tests passed; lint reported no errors; APK built |
| `scripts/test-core.sh` and `scripts/test-app-host.sh` | 146 and 50 tests passed |
| `scripts/build-android-offline.sh` and `scripts/test-packaged-core.sh` | APK built; 139 tests passed |

The Camera2 code is compiled and linted only. No test runs it.

## Decode time

1280 × 960 frames in padded, interleaved YUV 4:2:0, with codes at full capacity turned 7° and light noise. Milliseconds, median of 9 or 18 readings, on a computer that was also running other builds (load average about 15 on 6 cores). Live frames use detectors A, B, A, C in turn, each with its lighting correction.

| Scene | A | B | C | Longest | Full decode |
|---|---:|---:|---:|---:|---:|
| No code, blank wall | 5.5 | 14.9 | 14.8 | 17.8 | 35.0 |
| No code, colored clutter | 8.5 | 15.7 | 15.7 | 18.9 | 39.7 |
| No code, small dark marks | 10.9 | 16.6 | 17.9 | 19.8 | 46.4 |
| Four colors, 57 grid | 7.7 | 16.6 | 16.6 | 20.3 | 7.6 |
| Four colors, 57 grid, damaged | 12.4 | 21.2 | 25.5 | 27.8 | 59.6 |
| Four colors, 89 grid | 10.8 | 19.1 | 19.6 | 21.2 | 11.0 |
| Four colors, 89 grid, damaged | 25.2 | 44.5 | 41.7 | 72.1 | 118.0 |
| Four colors, 129 grid | 13.2 | 22.5 | 22.6 | 34.4 | 13.1 |
| Four colors, 129 grid, damaged | 36.4 | 37.5 | 61.0 | 65.5 | 133.5 |
| Seven colors, 57 grid | 7.4 | 17.6 | 17.5 | 20.2 | 7.4 |
| Seven colors, 57 grid, damaged | 9.9 | 22.3 | 22.3 | 26.6 | 54.2 |
| Seven colors, 89 grid | 10.0 | 21.0 | 21.5 | 25.0 | 10.0 |
| Seven colors, 89 grid, damaged | 15.7 | 30.8 | 31.0 | 35.0 | 78.0 |
| Seven colors, 129 grid | 14.8 | 28.2 | 28.9 | 50.2 | 15.0 |
| Seven colors, 129 grid, damaged | 23.0 | 44.6 | 44.8 | 54.3 | 112.7 |

Color conversion took 6.5 ms on top of each. Every undamaged code was read by every detector. `FrameTimingCli` in the core tests repeats this.

A separate, earlier run with nine loose finder patterns and no code, the worst scene tried, took up to 101 ms for one detector and up to 318 ms for the full decode.

## Detail needed

Smallest tested size at which detector A with lighting correction read all 3 synthetic frames of each grid, in 0.5 pixel steps, for full 57 and 129 grids. Blur is the Gaussian standard deviation in frame pixels. The generator was not kept.

| Format | Light blur (0.6) | Heavier blur (1.2) | Heavier blur at 60% brightness |
|---|---:|---:|---:|
| Four colors | 3.5 px per module | 4 px per module | 4 px per module |
| Seven colors | 4 px per module | 4.5 px per module | 5 px per module |

- Detector A read nearly all the frames the full search read. The exceptions include all 3 dim, lightly blurred seven-color 129 grids at 5 pixels, which only B and C read, so the turns matter.
- Detector A without lighting correction read none of the frames at 60% brightness, so each turn includes the correction.
- Interpolating chroma between samples raised the four-color requirement under heavier blur from 4 to 4.5 pixels. Frames therefore copy the nearest sample.

A 129 × 129 code with its border is 137 modules wide, so it needs about 480–685 of a frame's 960 rows.

## Unchanged for photos and imports

`ColorCode.decode` before and after this change gave identical results on 150 random images: 65 reads with the same corrected-byte counts and 85 failures with the same messages. The images covered all three formats, the 57 and 89 grids, damage, tint, dimness and screen-like lines.
