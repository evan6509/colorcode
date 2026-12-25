# Reader fallback and seven-color format 3 — 2026-12-24

Ported from uncommitted October 2026 work onto `codex/development` at `d2ce3d7`. All results are from a Linux computer. Nothing was installed or tested on a phone.

## What changed from the October work

- Seven-color codes used format 2 / appearance 2. Release v0.1.0 uses format 2 for five colors, so seven-color is now [format 3 / appearance 2](../../docs/FORMAT-V3.md). Images from the October builds are not readable.
- The October reader rejected a damaged four-color code if the damage resembled an unknown version marker, even when error correction could recover it. The reader now tries formats 1 and 2 first, unchanged, so that loss does not occur.

## Checks

| Check | Result |
|---|---|
| Gradle 8.13, JDK 17: core tests, app tests, lint, debug APK | 125 core and 34 app tests passed; lint reported no errors; APK built |
| `scripts/test-core.sh`, including separate-process PNG round trips in all formats | 125 tests passed |
| `scripts/test-app-host.sh` | 32 tests passed |
| `scripts/build-android-offline.sh` | APK built and signature verified |
| `scripts/test-packaged-core.sh` | 125 tests passed |

With the two fallback detector passes disabled, 5 of the 10 monitor-banding tests failed.

Format 1 and 2 pixel hashes in `FormatCompatibilityTest` came from running the v0.1.0 source.

### Released reader compared with this reader

Both read the same 336 synthetic format 1 and 2 images: full-capacity 57 and 89 grids, rotated up to 4°, resampled to 2.5–10 pixels per module, blurred, tinted and noisy. The v0.1.0 reader decoded 285. This reader decoded the same 285 and one more. Neither returned wrong bytes.

### Real monitor photographs

Two private photographs of a seven-color code on a monitor are kept outside Git. They carry the withdrawn 2/2 number, so a temporary build that accepted that number was used; this checks the optics, not the shipped version check. Both photographs decoded at full size and at all four half-size sampling phases, with 7–40 bytes corrected. The code held an empty payload on the 57 grid.

### Resolution needed

Smallest tested size at which all 12 synthetic images decoded, 57 grid at full capacity, in 0.25 pixel steps. Blur is the Gaussian standard deviation in image pixels.

| Format | Payload | Light blur (0.6) | Heavier blur (1.2) |
|---|---:|---:|---:|
| 1, four colors | 599 bytes | 2.5 px per module | 3.5 px per module |
| 2, five colors | 664 bytes | 2.5 px per module | 4.0 px per module |
| 3, seven colors | 801 bytes | 2.75 px per module | 4.5 px per module |

At those limits, payload per image pixel favors seven colors by about 10% over four with light blur, and four colors by about 24% over seven with heavier blur. Seven colors helps when the image is sharp or the grid size is fixed, not when camera detail is the limit. Real cameras and printers may differ.

## Before release

Seven-color still needs the phone, camera and print checks in [DEVICE-TESTS.md](../../docs/DEVICE-TESTS.md), plus a check of the new color selector on a device.
