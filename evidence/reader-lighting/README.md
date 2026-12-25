# Lighting correction, larger-image retry and cleanup — 2026-12-24

All results are from a Linux computer with synthetic images. Nothing was installed or tested on a phone.

| Check | Result |
|---|---|
| Gradle 8.13, JDK 17: core tests, app tests, lint, debug APK | 132 core and 40 app tests passed; lint reported no errors; APK built |
| 120 random codes in poor light, previous reader (`bd60866`) | 30 decoded, none with wrong bytes |
| The same 120 images, this reader | 90 decoded, none with wrong bytes; every image the previous reader decoded still decoded |

The 120 images were full-capacity 57 and 89 grids in all three formats: 3–7 pixels per module, rotated up to 6°, blurred by 0.4–1.2 pixels, dimmed to 45–100% brightness with up to 35% falloff across the image and up to 25% loss per color channel, plus noise. The generator was not kept.

In a separate sweep at 8 pixels per module on the 57 grid, codes dimmed to 40% brightness decoded in formats 1 and 3; at 35% the finders were no longer detected. The previous reader stopped at 65% for format 1 and 80% for format 3.

A failed read now makes twice as many attempts. In single timings on this computer, damaged codes took 43–107 ms before and 63–217 ms after, at 1296 × 972. The second, larger attempt on big photos adds to that. Phone timings were not measured.
