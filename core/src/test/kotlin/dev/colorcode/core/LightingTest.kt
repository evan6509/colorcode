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

    @Test fun findsDimMarkersBeforeCorrectingTheLight() {
        // Even the brightest white is below the original detector's cutoff of 100.
        for (version in versions) {
            val bytes = TestImages.payload(ColorCode.capacity(57, version))
            val scene = TestImages.scene(ColorCode.encode(bytes, 57, version), 400, 382, 5.0, -4.0)
            val dim = lit(scene) { x, y -> List(3) { 0.35 - 0.07 * x - 0.04 * y } }
            val decoded = ColorCode.decode(dim)
            assertArrayEquals(bytes, decoded.bytes)
            assertEquals(version, decoded.formatVersion)
            val reader = FrameReader()
            val live = (1..4).firstNotNullOfOrNull { reader.read(dim) }
            assertArrayEquals(bytes, live?.bytes)
        }
    }

    @Test fun brightSideDoesNotHideFindersInShadow() {
        for (version in versions) {
            val bytes = ByteArray(ColorCode.capacity(89, version)).also { java.util.Random(694L + version).nextBytes(it) }
            val symbol = ColorCode.encode(bytes, 89, version)
            fun shadow() = lit(TestImages.scene(symbol, 584, 562, 5.0, 4.0)) { x, y ->
                val gain = (0.18 + 0.82 * x) * (1 - 0.08 * y)
                listOf(gain, gain, gain * 0.94)
            }
            val image = shadow()
            assertArrayEquals(bytes, ColorCode.decode(image).bytes)
            val scratch = ByteArray(image.pixels.size + 127) { 42 }
            assertArrayEquals(bytes, ImageReader.decodeFrame(image, 2, scratch) { false }.bytes)
            assertTrue((image.pixels.size until scratch.size).all { scratch[it].toInt() == 42 })
            symbol.cells[0] = 5
            assertThrows(CodeException::class.java) { ColorCode.decode(shadow()) }
        }
    }

    @Test fun denseDimTilesDoNotCrowdOutFinders() {
        val bytes = ByteArray(ColorCode.capacity(129, 3)).also { java.util.Random(31291).nextBytes(it) }
        val scene = TestImages.scene(ColorCode.encode(bytes, 129, 3), 893, 874, 5.5, 6.0)
        val dim = lit(scene) { x, y ->
            val gain = 0.34 * (1 - 0.20 * x - 0.10 * y)
            listOf(gain, gain * 0.95, gain * 0.85)
        }
        // Preview buffers can retain a much brighter image outside the current frame.
        val scratch = ByteArray(dim.pixels.size * 2) { -1 }
        val decoded = ImageReader.decodeFrame(dim, 2, scratch) { false }
        assertArrayEquals(bytes, decoded.bytes)
        assertEquals(129, decoded.grid)
    }

    @Test fun dimDetectionStillRequiresIntactStructureAndContrast() {
        for (version in versions) {
            val symbol = ColorCode.encode(byteArrayOf(1), formatVersion = version)
            fun dim(gain: Double) = lit(SquareRenderer.render(symbol)) { _, _ -> List(3) { gain } }
            assertThrows(CodeException::class.java) { ColorCode.decode(dim(0.18)) }
            symbol.cells[0] = 5
            assertThrows(CodeException::class.java) { ColorCode.decode(dim(0.35)) }
        }
    }

    @Test fun localWhiteReflectionStillNeedsValidFrameAndColorReferences() {
        for (version in 1..2) {
            fun reflected(symbol: Symbol): Raster {
                val image = SquareRenderer.render(symbol)
                for (y in 14..35) for (x in 18..42) {
                    val p = SquareRenderer.palette(version)[symbol.cells[y * 57 + x]]
                    // Mix four parts white with one part data color.
                    fun channel(shift: Int) = (4 * 255 + (p ushr shift and 255)) / 5
                    TestImages.paint(image, x, y, (255 shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0))
                }
                return image
            }
            val image = reflected(TestImages.frame(version))
            assertArrayEquals(TestImages.payload(599), ColorCode.decode(image).bytes)
            for (y in 53..56) for (x in 9..12) TestImages.paint(image, x, y, -1)
            assertThrows(CodeException::class.java) { ColorCode.decode(image) }
            assertThrows(CodeException::class.java) { ColorCode.decode(reflected(TestImages.frame(version, staleCrc = true))) }
            assertThrows(CodeException::class.java) { ColorCode.decode(reflected(TestImages.frame(version, format = 99))) }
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
