package dev.colorcode.core

/**
 * Reads a stream of camera preview frames with one quick attempt each. Another frame always follows,
 * so the detectors [ColorCode.decode] would all try on one image take turns instead. A result has passed
 * the same error correction and checksum. Not thread safe.
 */
class FrameReader {
    // The unfiltered detector is about three times cheaper and usually enough. The others handle screen banding.
    private val turns = intArrayOf(0, 1, 0, 2)
    private var turn = 0
    private var scratch = ByteArray(0)

    /** Returns null if this frame gave no verified code, or once [stopped] returns true. */
    fun read(image: Raster, stopped: () -> Boolean = { false }): Decoded? {
        val pass = turns[turn]
        turn = (turn + 1) % turns.size
        if (pass != 0 && scratch.size < image.pixels.size) scratch = ByteArray(image.pixels.size)
        return try { ImageReader.decodeFrame(image, pass, scratch, stopped) } catch (_: CodeException) { null }
    }
}
