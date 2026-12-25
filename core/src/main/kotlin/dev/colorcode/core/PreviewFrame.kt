package dev.colorcode.core

import java.nio.ByteBuffer

/**
 * One reusable camera preview image in YUV 4:2:0, the layout Android calls YUV_420_888.
 * [copyFrom] is a plain memory copy, so the camera gets its buffer back quickly; [toRaster] does the color conversion.
 * Not thread safe: hand it from one thread to the other between the two calls.
 */
class PreviewFrame {
    /** One color plane, starting at the buffer's position. The position and limit are left unchanged. */
    class Plane(val buffer: ByteBuffer, val rowStride: Int, val pixelStride: Int)

    private var width = 0
    private var height = 0
    private val bytes = Array(3) { ByteArray(0) }
    private val rowStrides = IntArray(3)
    private val pixelStrides = IntArray(3)
    private var pixels = IntArray(0)

    /** Copies the Y, U and V planes. Returns false, copying nothing, if they cannot hold an image of this size. */
    fun copyFrom(width: Int, height: Int, planes: List<Plane>): Boolean {
        if (width !in 1..4096 || height !in 1..4096 || planes.size != 3) return false
        for ((i, plane) in planes.withIndex()) {
            val columns = if (i == 0) width else (width + 1) / 2
            val rows = if (i == 0) height else (height + 1) / 2
            if (plane.pixelStride < 1) return false
            // Real buffers end at the last sample, without the last row's padding.
            val row = (columns - 1L) * plane.pixelStride + 1
            if (plane.rowStride < row || (rows - 1L) * plane.rowStride + row > plane.buffer.remaining()) return false
        }
        this.width = width; this.height = height
        for ((i, plane) in planes.withIndex()) {
            val source = plane.buffer.duplicate()
            val rows = if (i == 0) height else (height + 1) / 2
            val size = minOf(source.remaining().toLong(), rows.toLong() * plane.rowStride).toInt()
            if (bytes[i].size < size) bytes[i] = ByteArray(size)
            source.get(bytes[i], 0, size)
            rowStrides[i] = plane.rowStride; pixelStrides[i] = plane.pixelStride
        }
        return true
    }

    /**
     * Converts full-range BT.601 (JFIF), Android's default for these images, to opaque ARGB.
     * The pixels are reused by the next call. Each 2 × 2 block shares one chroma sample: interpolating
     * between neighbors was measured to mix adjacent data colors and need larger modules.
     */
    fun toRaster(): Raster {
        if (pixels.size != width * height) pixels = IntArray(width * height)
        val out = pixels
        val (ys, us, vs) = bytes
        val yStep = pixelStrides[0]; val uStep = pixelStrides[1]; val vStep = pixelStrides[2]
        var at = 0
        for (row in 0 until height) {
            var y = row * rowStrides[0]
            var u = row / 2 * rowStrides[1]
            var v = row / 2 * rowStrides[2]
            var x = 0
            while (x < width) {
                val cb = (us[u].toInt() and 255) - 128
                val cr = (vs[v].toInt() and 255) - 128
                // 16-bit fixed point; the half rounds to nearest.
                val red = 91881 * cr + 32768
                val green = -22554 * cb - 46802 * cr + 32768
                val blue = 116130 * cb + 32768
                val end = minOf(x + 2, width)
                while (x < end) {
                    val luma = (ys[y].toInt() and 255) shl 16
                    out[at++] = (255 shl 24) or (clamp(luma + red) shl 16) or (clamp(luma + green) shl 8) or clamp(luma + blue)
                    y += yStep; x++
                }
                u += uStep; v += vStep
            }
        }
        return Raster(width, height, out)
    }

    private fun clamp(fixed: Int): Int {
        val value = fixed shr 16
        return if (value < 0) 0 else if (value > 255) 255 else value
    }
}
