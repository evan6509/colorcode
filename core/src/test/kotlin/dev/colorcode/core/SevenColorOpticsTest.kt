package dev.colorcode.core

import org.junit.Assert.*
import org.junit.Test
import java.util.Random
import java.util.zip.CRC32

/** Procedural, non-sensitive regressions. No pixels or geometry copied from a camera capture. */
class SevenColorOpticsTest {
    @Test fun blurredTileCentersCanBeBrighterThanTheSwatchMidpoint() {
        fun softened(symbol: Symbol): Raster {
            val image = SquareRenderer.render(symbol)
            val palette = SquareRenderer.palette(3)
            // Simulate the gray border contributing 72% of a fine tile sample.
            // A black data cell now reads 132 while the wide black swatch stays 0.
            for (pos in Layout.of(57, 3).positions) {
                val p = palette[symbol.cells[pos]]
                fun channel(shift: Int) = (72 * 184 + 28 * (p ushr shift and 255)) / 100
                TestImages.paint(image, pos % 57, pos / 57,
                    (255 shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0))
            }
            return image
        }
        val raw = ByteArray(801).also { Random(8701).nextBytes(it) }
        for (bytes in listOf(raw, TestImages.payload(65536))) {
            verify(bytes, softened(ColorCode.encode(bytes, 57, 3)))
        }
        rejects { ColorCode.decode(softened(TestImages.frame(3, staleCrc = true))) }
        rejects { ColorCode.decode(softened(TestImages.frame(3, format = 99))) }
    }

    @Test fun smallTilesHaveLessChromaThanSolidCalibrationSwatches() {
        for (grid in ColorCode.grids) for (length in listOf(0, ColorCode.capacity(grid, 3))) {
            val bytes = ByteArray(length) { (it * 83 + 11).toByte() }
            verify(bytes, SyntheticOptics.camera(bytes, grid, reducedChroma = true, glare = false))
        }
    }

    @Test fun bootstrapNeutralitySurvivesLocalBrightnessVariation() {
        val bytes = ByteArray(801) { (it * 29 + 3).toByte() }
        verify(bytes, SyntheticOptics.camera(bytes, 57, reducedChroma = false, glare = true))
    }

    @Test fun combinedCameraEffectsAtEmptyAndMaximum() {
        for (length in listOf(0, 801)) {
            val bytes = ByteArray(length) { (it * 47 + 13).toByte() }
            verify(bytes, SyntheticOptics.camera(bytes, 57, reducedChroma = true, glare = true))
        }
    }

    @Test fun jpegAndSubsamplingAtScreenLikePitch() {
        for (length in listOf(0, 801)) for (quality in listOf(0.95f, 0.88f)) {
            val bytes = ByteArray(length) { (it * 37 + 5).toByte() }
            val image = SyntheticOptics.camera(bytes, 57, true, true, 16)
            for (factor in 1..2) verify(bytes, TestImages.jpeg(image, quality, factor))
        }
    }

    @Test fun perspectiveLightingAndNoiseUseFinderGeometry() {
        for (length in listOf(0, 801)) {
            val bytes = ByteArray(length) { (it * 67 + 7).toByte() }
            val image = SyntheticOptics.camera(bytes, 57, true, true)
            val random = Random(1703)
            val noisy = image.copy(pixels = IntArray(image.pixels.size) { i ->
                val p = image.pixels[i]
                fun channel(shift: Int, bias: Int) = ((p ushr shift and 255) + bias + random.nextInt(5) - 2).coerceIn(0, 255)
                (255 shl 24) or (channel(16, 8) shl 16) or (channel(8, 0) shl 8) or channel(0, -5)
            })
            verify(bytes, SyntheticOptics.warp(noisy))
        }
    }

    @Test fun smallCursorLikeOcclusionUsesExistingEccBudget() {
        val bytes = ByteArray(801) { (it * 17 + 2).toByte() }
        val image = SyntheticOptics.camera(bytes, 57, true, true)
        for (y in 25..27) for (x in 24..26) TestImages.paint(image, x, y, if (x == 24 || y == 25) -1 else 0xff000000.toInt())
        verify(bytes, image)
        assertTrue(ColorCode.decode(image).correctedBytes > 0)
    }

    @Test fun invalidProtectedFramesStayRejectedWithReducedTileChroma() {
        val mutations: List<(ByteArray) -> Unit> = listOf(
            { it[0] = 0 }, { it[4] = 4 }, { it[5] = 3 }, { it[6] = 1 }, { it[7] = 1 },
            { it[11] = 1 }, // Retain the original CRC while shortening a zero-filled payload.
            { it[12] = (it[12].toInt() xor 1).toByte() }, { it[it.lastIndex] = 1 }
        )
        for (mutate in mutations) {
            val frame = ByteArray(817)
            byteArrayOf(0x43, 0x43, 0x4f, 0x44, 3, 2, 0, 0).copyInto(frame)
            frame[11] = 2
            val crc = CRC32().apply { update(frame, 0, 12); update(frame, 16, 2) }.value
            for (i in 0..3) frame[12 + i] = (crc ushr (24 - 8 * i)).toByte()
            mutate(frame)
            val blocks = frame.toList().chunked(223).map { ReedSolomon.encode(it.toByteArray()) }
            val stream = (0 until blocks.maxOf { it.size }).flatMap { c -> blocks.filter { c < it.size }.map { it[c] } }.toByteArray()
            val digits = Base7.pack(stream)
            val layout = Layout(57, 3)
            val symbol = ColorCode.encode(byteArrayOf(), 57, formatVersion = 3)
            for ((i, pos) in layout.positions.withIndex()) symbol.cells[pos] = (digits.getOrElse(i) { 0 } + layout.mask(pos)) % 7
            rejects { ColorCode.decode(SyntheticOptics.camera(symbol, true, true)) }
        }
    }

    @Test fun unknownAndDamagedBootstrapRemainRejectedUnderGlare() {
        for (word in listOf(0x43430101, 0x43430202, 0x43430303, 0x43430402, 0x4343ffff)) {
            val symbol = ColorCode.encode(byteArrayOf(), 57, formatVersion = 3)
            for (y in 1..3) for (bit in 0..31) symbol.cells[y * 57 + 9 + bit] = if (word ushr (31 - bit) and 1 == 1) 4 else 5
            rejects { ColorCode.decode(SyntheticOptics.camera(symbol, true, true)) }
        }
        val damaged = ColorCode.encode(byteArrayOf(), 57, formatVersion = 3)
        damaged.cells[57 + 10] = 5
        rejects { ColorCode.decode(SyntheticOptics.camera(damaged, true, true)) }
    }

    @Test fun structuralCalibrationAndExcessiveDataDamageStayRejected() {
        val damaged = ColorCode.encode(byteArrayOf(), 57, formatVersion = 3)
        damaged.cells[0] = 5
        rejects { ColorCode.decode(SyntheticOptics.camera(damaged, true, true)) }
        val collapsed = ColorCode.encode(byteArrayOf(), 57, formatVersion = 3)
        for (y in 53..56) for (x in 33..36) collapsed.cells[y * 57 + x] = 2
        rejects { ColorCode.decode(SyntheticOptics.camera(collapsed, true, true)) }
        val noise = ColorCode.encode(byteArrayOf(), 57, formatVersion = 3)
        for (pos in Layout(57, 3).positions) noise.cells[pos] = (pos * 31 + pos / 57) % 7
        rejects { ColorCode.decode(SyntheticOptics.camera(noise, true, true)) }
    }

    private fun rejects(block: () -> Unit) {
        try { block(); fail("Expected CodeException") } catch (_: CodeException) { }
    }

    private fun verify(bytes: ByteArray, image: Raster) {
        val decoded = ColorCode.decode(image)
        assertArrayEquals(bytes, decoded.bytes)
        assertEquals(3, decoded.formatVersion)
        assertEquals(2, decoded.appearanceVersion)
    }
}

internal object SyntheticOptics {
    fun camera(bytes: ByteArray, grid: Int, reducedChroma: Boolean, glare: Boolean, scale: Int = 8): Raster {
        return camera(ColorCode.encode(bytes, grid, formatVersion = 3), reducedChroma, glare, scale)
    }

    fun camera(symbol: Symbol, reducedChroma: Boolean, glare: Boolean, scale: Int = 8): Raster {
        val grid = symbol.grid
        val layout = Layout(grid, 3)
        val image = SquareRenderer.render(symbol, scale)
        val pixels = IntArray(image.pixels.size) { i ->
            val x = i % image.width / scale - 4
            val y = i / image.width / scale - 4
            val p = image.pixels[i]
            val values = doubleArrayOf((p ushr 16 and 255).toDouble(), (p ushr 8 and 255).toDouble(), (p and 255).toDouble())
            val mean = values.average()
            val data = x in 0 until grid && y in 0 until grid && layout.fixed[y * grid + x] < 0
            // A resolution-dependent loss of chroma in fine detail; solid references stay unchanged.
            val saturation = if (reducedChroma && data) 0.48 else 1.0
            val brightness = if (reducedChroma && data && symbol.cells[y * grid + x] == 0) 0.52 else 1.0
            val localGlare = if (glare && x in 9..40 && y in 1..3) 38 else 0
            fun channel(c: Int) = (((mean + (values[c] - mean) * saturation) * brightness * 0.73) + 27 + localGlare).toInt().coerceIn(0, 255)
            (255 shl 24) or (channel(0) shl 16) or (channel(1) shl 8) or channel(2)
        }
        return Raster(image.width, image.height, pixels)
    }

    fun warp(image: Raster): Raster {
        val width = image.width + 150; val height = image.height + 120
        val h = doubleArrayOf(0.93, 0.045, 45.0, 0.025, 0.94, 38.0, 0.000025, 0.000015)
        val pixels = IntArray(width * height) { -1 }
        for (y in 0 until height) for (x in 0 until width) {
            val u = x + 0.5; val v = y + 0.5
            val a = h[0] - u * h[6]; val b = h[1] - u * h[7]; val c = u - h[2]
            val d = h[3] - v * h[6]; val e = h[4] - v * h[7]; val f = v - h[5]
            val det = a * e - b * d
            val sx = (c * e - b * f) / det; val sy = (a * f - c * d) / det
            if (sx >= 0 && sx < image.width && sy >= 0 && sy < image.height) pixels[y * width + x] = image.pixels[sy.toInt() * image.width + sx.toInt()]
        }
        return Raster(width, height, pixels)
    }
}
