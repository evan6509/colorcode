package dev.colorcode.core

import org.junit.Assert.*
import org.junit.Test

/** Codes seen through simulated camera preview frames. No device or real camera is involved. */
class FrameReaderTest {
    private fun code(grid: Int, version: Int) = ColorCode.encode(TestImages.payload(ColorCode.capacity(grid, version)), grid, version)
    private fun blank() = Raster(320, 240, IntArray(320 * 240) { -1 })

    @Test fun readsFullCodesOfEveryFormatAndGridFromPreviewFrames() {
        val frame = PreviewFrame()
        for (version in 1..3) for (grid in ColorCode.grids) {
            val side = (grid + 8) * 5
            val image = TestImages.scene(code(grid, version), side + side / 3, side + side / 6, 4.5, 7.0)
            val decoded = FrameReader().read(TestImages.preview(image, frame).toRaster())
            assertNotNull("version=$version grid=$grid", decoded)
            assertArrayEquals(TestImages.payload(ColorCode.capacity(grid, version)), decoded!!.bytes)
            assertEquals(version to grid, decoded.formatVersion to decoded.grid)
        }
    }

    @Test fun everyTurnReadsAFrameInPoorLight() {
        val image = TestImages.scene(code(57, 1), 440, 380, 5.0, -4.0)
        val dim = image.copy(pixels = IntArray(image.pixels.size) { i ->
            val p = image.pixels[i]
            (255 shl 24) or ((p ushr 16 and 255) * 6 / 10 shl 16) or ((p ushr 8 and 255) * 5 / 10 shl 8) or (p and 255) * 4 / 10
        })
        val raster = TestImages.preview(dim).toRaster()
        val reader = FrameReader()
        repeat(4) { turn -> assertNotNull("turn $turn", reader.read(raster)) }
    }

    @Test fun codesOnlyTheFilteredDetectorsFindAreReadWithinOneRoundOfFrames() {
        // Fine monitor-like lines break the raw detector's finder runs.
        val image = SquareRenderer.render(code(57, 1))
        for (y in 0 until image.height) for (x in 0 until image.width) if (y % 4 == 0 || x % 4 == 0) {
            val at = y * image.width + x
            var lifted = 255
            for (shift in listOf(16, 8, 0)) lifted = (lifted shl 8) or ((image.pixels[at] ushr shift and 255) + 120).coerceAtMost(255)
            image.pixels[at] = lifted
        }
        assertTrue(ImageReader.locate(image).size < 4)
        val reader = FrameReader()
        assertTrue((1..4).any { reader.read(image) != null })
    }

    @Test fun framesWithoutAReadableCodeGiveNothing() {
        val reader = FrameReader()
        val damaged = code(57, 1)
        val layout = Layout(57)
        for (pos in layout.positions) if (pos % 3 == 0) damaged.cells[pos] = pos / 3 % 4
        val image = TestImages.scene(damaged, 440, 380, 5.0, 3.0)
        repeat(4) { assertNull(reader.read(blank())); assertNull(reader.read(image)) }
    }

    @Test fun framesOfDifferentSizesShareOneReader() {
        val reader = FrameReader()
        val small = TestImages.scene(code(57, 1), 440, 380, 5.0, 3.0)
        val large = TestImages.scene(code(57, 1), 520, 460, 5.5, 3.0)
        repeat(4) { assertNotNull(reader.read(small)); assertNotNull(reader.read(large)) }
    }

    @Test fun aStoppedReadGivesNothingAndStopsBeforeSampling() {
        val image = TestImages.scene(code(57, 1), 440, 380, 5.0, 3.0)
        var asked = 0
        val reader = FrameReader()
        repeat(4) { assertNull(reader.read(image) { asked++; true }) }
        assertEquals(4, asked)
        assertNotNull(reader.read(image))
    }
}
