# Device verification still required

These are pending checks, not recorded passes. No APK was installed during the sandbox run.

1. On an Android 8+ phone, open Make. Test empty text, emoji, Greek/Japanese, embedded controls and the capacity limit. Save a PNG using a document provider. Restart the app and import that PNG. Save decoded bytes and compare them to the original file outside the app.
2. Repeat with arbitrary binary files of 599, 1591 and 3484 bytes in the corresponding grids. Try one byte too many and a file larger than the global maximum. Confirm clear errors and no replacement of a previous successful preview by invalid data.
3. Share payload A, retain its actual granted URI in a recipient, then create/share payload B. Reopen both: A must still contain only A, B only B. Hold A's file descriptor open through later shares and expiry cleanup; it must continue to read A. Confirm expired URIs fail and live shares survive cleanup. Try literal/encoded traversal, alternative authorities, query/fragment variants, legacy static URIs and write modes against the actual provider; none may expose unrelated files or modify PNGs. Also try a provider denying access, a canceled picker, missing picker/share apps and a full storage device. The JVM regressions do not verify Android grant enforcement.
4. Repeatedly rotate/recreate/background the Activity before, during and immediately after generation, binary import and image decode. Let work finish while no activity is resumed, then return; each result/error must be delivered once, controls must recover and a restored older preview must not replace a new code or hide a decode error. Rotate in a document picker and finish a pending export after recreation. For camera decode, rotate on both success and failure: the capture must remain until successful delivery, and **Retry last photo** must use the same bytes after failure. Force process death separately: retained work is not durable; retry manually from restored input (or reopen an imported document).
5. Deny camera permission; import a PNG successfully. Grant permission and exercise camera cancel, capture, retry, timeout, camera-in-use/disconnection and pause/resume. With a Camera2 callback harness, time out request A, start B, then deliver A's JPEG and metadata before/after B's metadata. Only B's matching timestamp may finish B. Exercise both JPEG-before-metadata and metadata-before-JPEG orders, duplicates, missing timestamps and stale failures/timeouts. Verify portrait/landscape preview orientation and saved JPEG orientation on devices with different sensor orientations. Verify there is no camera leak or capture from a stale session. JVM matcher tests cover the ordering logic, not the Camera2/HAL timestamp contract.
6. Photograph displayed color codes at recorded module pitch, distance, angle, illumination, focus/exposure and device model. Test each payload/grid and record failures as well as successes. The current marker checks are strict. No result should appear unless framing, RS and CRC pass.
7. If printing, record paper/printer/ink/profile, physical module pitch, lighting and capture device. Test actual printed samples rather than extrapolating from PNG or synthetic perspective tests.
8. For a real optical density comparison, generate standard QR-L v10/v18/v28 using an independent validated QR encoder, with the same physical area and quiet-zone allocation. Compare payload and failure rates across devices and conditions. Also compare ECC strengths explicitly; the current digital comparison does not equalize optical robustness.
9. On Make, switch between 4 and 7 colors and check that the byte limits and note change. Create a seven-color code, switch back to 4 colors without creating again, then save and share: both PNGs must still have seven colors. Rotate, and separately force-stop and relaunch: the seven-color preview must return. Import that PNG, and codes made by release v0.1.0, and check the bytes and color count shown.
10. Photograph seven-color codes from a monitor and from paper, at each grid, beside four-color codes with the same payload and physical size. Record distance, lighting and failures. Include dim light and warm light. Seven colors should not leave experimental status without this.
11. Photograph four-color codes on a monitor where thin bright lines are visible, and note how long a failed read takes.
12. Photograph a code with a shadow across it, under a warm lamp and in a dim room. Then import a 12-megapixel photo in which a 129 × 129 code fills about a third of the frame. Record failures and how long failed reads take.
13. After a failed camera read, confirm **Retry last photo** works, survives rotation, and is unavailable after closing the app and starting it again.
14. Paste text longer than 4,863 characters. Confirm the app says the end was cut off, the counter shows it over the limit, and Create code refuses it.
15. Check that the camera waits for focus. JVM tests cover only the decision logic, not what a phone reports. Record the phone model for each part:
    - Point at something far away, move quickly to a code about 15 cm away and tap **Capture & read** at once. The photo should be sharp. Repeat at each grid with a seven-color code, and compare failures with a build from before this change.
    - Hold still on a code until the preview is sharp, then capture. The photo should be taken almost at once.
    - Aim at a blank wall, or hold the phone too close to focus. A photo must still be taken within about 3 seconds, not end in "Capture timed out".
    - Tap capture as soon as the button is enabled, and again just after moving from a bright scene to a dim one. The photo should not be much too bright or dark.
    - Force a failed or timed-out capture (this needs a Camera2 harness or a debug change), then move to a different distance. The preview should refocus, and the retry should be sharp.
    - Leave the app while it says "Focusing and capturing…", then return. No photo should arrive from the earlier tap, and a new capture should work.
    - If available, repeat on a phone whose camera has only `AUTO` focus, and on a fixed-focus camera, which should capture without waiting.

Do not interpret the existing synthetic JPEG, blur, projective or color-cast tests as these device/print results.

## Fresh-launch preview

The sample launch, custom text on an 89 × 89 grid, three force-stop relaunches, and Home/return passed on a Pixel 7 on 2026-11-08. Restored screen previews decoded to the exact payload and matched pixel-for-pixel; see [the verification record](../evidence/fresh-launch/README.md). The remaining combinations below still need testing.

- With no saved code, launch the app and confirm the sample preview appears without tapping Create code.
- Create a code with different text and a binary payload at each grid size. Close the app, remove it from recents, and reopen it; confirm Last created code matches and Save PNG/Share PNG become available.
- Force-stop and relaunch, then export/decode the restored preview and compare its exact bytes with the original payload.
- Rotate while the launch preview is being restored and while a new code is being generated; confirm the newest completed code remains visible.
- The fresh-launch editor resets to its default input; confirm editing it leaves Last created code intact until Create code is tapped.
