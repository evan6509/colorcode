package dev.colorcode.core

import org.junit.Assert.*
import org.junit.Test

/** Uneven, dim and tinted light, and what the reader reports when it cannot recover. */
class LightingTest {
    private val versions = 1..3

    /** Scale each channel by a gain that may vary across the image; x and y run from 0 to 1. */
    private fun lit(image: Raster, gain: (Double, Double) -> List<Double>) = Raster(image.width, image.height,
        IntArray(image.pixels.size) { i ->
            val gains = gain((i % image.width).toDouble() / image.width, (i / image.width).toDouble() / image.height)
            var pixel = 0xff
            for (c in 0..2) pixel = (pixel shl 8) or
                ((image.pixels[i] ushr (16 - 8 * c) and 255) * gains[c]).toInt().coerceIn(0, 255)
            pixel
        })

    private fun readsUnder(gain: (Double, Double) -> List<Double>) {
        for (version in versions) for (grid in ColorCode.grids) {
            val bytes = TestImages.payload(ColorCode.capacity(grid, version))
            val image = lit(SquareRenderer.render(ColorCode.encode(bytes, grid, version)), gain)
            val decoded = try { ColorCode.decode(image) } catch (e: CodeException) {
                throw AssertionError("version=$version grid=$grid", e)
            }
            assertArrayEquals(bytes, decoded.bytes)
            assertEquals(version, decoded.formatVersion)
        }
    }

    @Test fun readsDimPhotos() = readsUnder { _, _ -> List(3) { 0.5 } }
    @Test fun readsAcrossAShadow() = readsUnder { x, y -> List(3) { 1 - 0.3 * x - 0.25 * y } }
    @Test fun readsUnderWarmLight() = readsUnder { _, _ -> listOf(1.0, 0.8, 0.5) }

    @Test fun relightingDoesNotExcuseDamagedMarkersOrMissingColor() {
        for (version in versions) {
            val symbol = ColorCode.encode(byteArrayOf(1), formatVersion = version)
            symbol.cells[0] = 5
            assertThrows(CodeException::class.java) { ColorCode.decode(lit(SquareRenderer.render(symbol)) { _, _ -> List(3) { 0.5 } }) }
            val image = SquareRenderer.render(ColorCode.encode(byteArrayOf(1), formatVersion = version))
            val gray = image.copy(pixels = IntArray(image.pixels.size) { i ->
                val p = image.pixels[i]
                (0xff shl 24) or ((((p ushr 16 and 255) + (p ushr 8 and 255) + (p and 255)) / 6) * 0x010101)
            })
            assertThrows(CodeException::class.java) { ColorCode.decode(gray) }
        }
    }

    private fun failure(image: Raster) = assertThrows(CodeException::class.java) { ColorCode.decode(image) }.message!!

    @Test fun damagedDataIsReportedAsAFoundButUnreadableCode() {
        for (version in versions) {
            val symbol = ColorCode.encode(TestImages.payload(500), formatVersion = version)
            val layout = Layout(57, version)
            for (pos in layout.positions) if (pos % 3 == 0) symbol.cells[pos] = layout.dataColors[(pos / 3) % layout.dataColors.size]
            val message = failure(SquareRenderer.render(symbol))
            assertTrue("version=$version: $message", message.startsWith("Found a ColorCode, but too much of it is damaged or blurred"))
            assertFalse(message, "seven-color version marker" in message)
        }
    }

    @Test fun imagesWithoutACodeStillAskForAllFourMarkers() {
        val message = failure(Raster(300, 200, IntArray(60_000) { -1 }))
        assertEquals("No valid ColorCode found. Keep all four markers visible, sharp and in color.", message)
    }

    @Test fun intactCodesFromNewerVersionsAreNotCalledDamaged() {
        for (version in versions) for ((format, appearance) in listOf(99 to 1, version to 99)) {
            val message = failure(SquareRenderer.render(TestImages.frame(version, format, appearance)))
            assertTrue("version=$version: $message", message.startsWith("This ColorCode needs a newer version of the app"))
        }
    }
}
