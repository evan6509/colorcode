package dev.colorcode.core

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import kotlin.math.abs
import kotlin.math.roundToInt

/** Camera plane layouts, strides and color for live reading. All frames are synthetic. */
class PreviewFrameTest {
    private val garbage = 0x5a.toByte()

    /** A plane laid out with padding bytes and, like real cameras, a last row that ends at its last sample. */
    private fun plane(width: Int, height: Int, rowStride: Int, pixelStride: Int, value: (Int, Int) -> Int): PreviewFrame.Plane {
        val bytes = ByteArray((height - 1) * rowStride + (width - 1) * pixelStride + 1) { garbage }
        for (y in 0 until height) for (x in 0 until width) bytes[y * rowStride + x * pixelStride] = value(x, y).toByte()
        // Direct buffers, as delivered by the camera, have no backing array.
        return PreviewFrame.Plane(ByteBuffer.allocateDirect(bytes.size).put(bytes).also { it.flip() }, rowStride, pixelStride)
    }

    private fun flat(width: Int, height: Int, y: Int, u: Int, v: Int) = PreviewFrame().also {
        assertTrue(it.copyFrom(width, height, listOf(plane(width, height, width, 1) { _, _ -> y },
            plane((width + 1) / 2, (height + 1) / 2, width + 1, 2) { _, _ -> u },
            plane((width + 1) / 2, (height + 1) / 2, width + 1, 2) { _, _ -> v })))
    }.toRaster().pixels.toSet().single()

    private fun assertColor(expected: Int, actual: Int, tolerance: Int = 1) {
        assertEquals(255, actual ushr 24)
        for (shift in listOf(16, 8, 0)) assertTrue("%08x read as %08x".format(expected, actual),
            abs((expected ushr shift and 255) - (actual ushr shift and 255)) <= tolerance)
    }

    @Test fun convertsKnownFullRangeColors() {
        assertColor(0xff000000.toInt(), flat(4, 4, 0, 128, 128), 0)
        assertColor(0xffffffff.toInt(), flat(4, 4, 255, 128, 128), 0)
        assertColor(0xff808080.toInt(), flat(4, 4, 128, 128, 128), 0)
        assertColor(0xffff0000.toInt(), flat(4, 4, 76, 85, 255))
        assertColor(0xff00ff00.toInt(), flat(4, 4, 150, 44, 21), 2)
        assertColor(0xff0000ff.toInt(), flat(4, 4, 29, 255, 107), 2)
    }

    @Test fun everyPaletteColorSurvivesConversion() {
        for (color in SquareRenderer.palette(3) + SquareRenderer.palette(2)) {
            val (y, u, v) = TestImages.yuv(color)
            assertColor(color, flat(6, 4, y, u, v), 2)
        }
    }

    @Test fun extremeChromaClampsInsteadOfWrapping() {
        for (y in listOf(0, 255)) for (u in listOf(0, 255)) for (v in listOf(0, 255)) {
            fun c(value: Double) = value.roundToInt().coerceIn(0, 255)
            val expected = (255 shl 24) or (c(y + 1.402 * (v - 128)) shl 16) or
                (c(y - 0.344136 * (u - 128) - 0.714136 * (v - 128)) shl 8) or c(y + 1.772 * (u - 128))
            assertColor(expected, flat(2, 2, y, u, v))
        }
    }

    @Test fun paddingInterleavingAndOddSizesDoNotChangePixels() {
        for ((width, height) in listOf(16 to 12, 17 to 11, 1 to 1, 2 to 5)) {
            val cw = (width + 1) / 2; val ch = (height + 1) / 2
            fun frame(yRow: Int, yPixel: Int, cRow: Int, cPixel: Int) = PreviewFrame().also {
                assertTrue(it.copyFrom(width, height, listOf(
                    plane(width, height, yRow, yPixel) { x, y -> x * 13 + y * 7 },
                    plane(cw, ch, cRow, cPixel) { x, y -> 40 + x * 19 + y * 3 },
                    plane(cw, ch, cRow, cPixel) { x, y -> 200 - x * 5 - y * 11 })))
            }.toRaster()
            val packed = frame(width, 1, cw, 1)
            assertEquals(width, packed.width); assertEquals(height, packed.height)
            for ((yRow, yPixel, cRow, cPixel) in listOf(listOf(width + 5, 1, cw * 2, 2), listOf(width + 64, 1, cw + 3, 1),
                listOf(width * 2 + 1, 2, cw * 3 + 7, 3)))
                assertArrayEquals("$width × $height, strides $yRow/$yPixel $cRow/$cPixel", packed.pixels, frame(yRow, yPixel, cRow, cPixel).pixels)
        }
    }

    @Test fun eachPixelUsesItsOwnChromaBlock() {
        val frame = PreviewFrame()
        // Left half blue-difference, right half red-difference: a swapped or shifted plane cannot pass.
        assertTrue(frame.copyFrom(4, 2, listOf(plane(4, 2, 4, 1) { _, _ -> 100 },
            plane(2, 1, 2, 1) { x, _ -> if (x == 0) 200 else 128 }, plane(2, 1, 2, 1) { x, _ -> if (x == 0) 128 else 200 })))
        val pixels = frame.toRaster().pixels
        for (y in 0..1) for (x in 0..3) assertColor(if (x < 2) 0xff644be4.toInt() else 0xffc93164.toInt(), pixels[y * 4 + x])
    }

    @Test fun buffersAreReusedAndOldPixelsDoNotLeak() {
        val frame = PreviewFrame()
        fun fill(width: Int, height: Int, y: Int) = frame.copyFrom(width, height, listOf(plane(width, height, width, 1) { _, _ -> y },
            plane(width / 2, height / 2, width / 2, 1) { _, _ -> 128 }, plane(width / 2, height / 2, width / 2, 1) { _, _ -> 128 }))
        assertTrue(fill(8, 8, 10)); val first = frame.toRaster().pixels
        assertTrue(fill(8, 8, 20)); val second = frame.toRaster().pixels
        assertSame(first, second)
        assertEquals(setOf(0xff141414.toInt()), second.toSet())
        assertTrue(fill(4, 4, 30))
        assertEquals(16, frame.toRaster().pixels.size)
        assertEquals(setOf(0xff1e1e1e.toInt()), frame.toRaster().pixels.toSet())
    }

    @Test fun readingAPlaneLeavesItsBufferUntouched() {
        val planes = listOf(plane(4, 4, 4, 1) { _, _ -> 9 }, plane(2, 2, 2, 1) { _, _ -> 128 }, plane(2, 2, 2, 1) { _, _ -> 128 })
        val before = planes.map { it.buffer.remaining() }
        assertTrue(PreviewFrame().copyFrom(4, 4, planes))
        assertEquals(before, planes.map { it.buffer.remaining() })
    }

    @Test fun malformedFramesAreRefused() {
        fun chroma() = plane(4, 4, 4, 1) { _, _ -> 128 }
        val luma = plane(8, 8, 8, 1) { _, _ -> 128 }
        val frame = PreviewFrame()
        assertTrue(frame.copyFrom(8, 8, listOf(luma, chroma(), chroma())))
        assertFalse("missing plane", frame.copyFrom(8, 8, listOf(luma, chroma())))
        assertFalse("short luma", frame.copyFrom(8, 9, listOf(luma, plane(4, 5, 4, 1) { _, _ -> 128 }, plane(4, 5, 4, 1) { _, _ -> 128 })))
        assertFalse("short chroma", frame.copyFrom(8, 8, listOf(luma, chroma(), plane(4, 3, 4, 1) { _, _ -> 128 })))
        assertFalse("row stride below width", frame.copyFrom(8, 8, listOf(PreviewFrame.Plane(luma.buffer, 7, 1), chroma(), chroma())))
        assertFalse("zero pixel stride", frame.copyFrom(8, 8, listOf(PreviewFrame.Plane(luma.buffer, 8, 0), chroma(), chroma())))
        assertFalse("empty", frame.copyFrom(0, 8, listOf(luma, chroma(), chroma())))
        assertFalse("too large", frame.copyFrom(4097, 1, listOf(luma, chroma(), chroma())))
    }
}
