package dev.colorcode.core

import org.junit.Assert.*
import org.junit.Test
import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.Random
import java.util.zip.CRC32
import javax.imageio.ImageIO

/** Public byte/image behavior, an independent wire oracle, and exhaustive base-7 block checks. */
class SevenColorTest {
    private val capacities = mapOf(57 to 801, 89 to 2214, 129 to 4862)
    private fun rejects(block: () -> Unit) {
        try { block(); fail("Expected CodeException") } catch (_: CodeException) { }
    }
    private fun encode(bytes: ByteArray, grid: Int = 57) = ColorCode.encode(bytes, grid, formatVersion = 3)
    private fun round(bytes: ByteArray, grid: Int = 57) {
        val result = ColorCode.decode(SquareRenderer.render(encode(bytes, grid), 8))
        assertArrayEquals(bytes, result.bytes)
        assertEquals(3, result.formatVersion); assertEquals(2, result.appearanceVersion)
        assertEquals(grid, result.grid); assertEquals(0, result.correctedBytes)
    }
    @Test fun emptyUnicodeAndEveryByteRoundTrip() {
        for (bytes in listOf(byteArrayOf(), "Seven colors 🌈\u0000 Ελληνικά 日本語".toByteArray(), ByteArray(256) { it.toByte() })) round(bytes)
    }
    @Test fun randomLengthsAndBlockBoundaries() {
        val random = Random(818)
        for ((grid, cap) in capacities) {
            for (length in (listOf(1, 2, 6, 7, 8, 13, 14, 15, 206, 207, 208, 429, 430, 431, cap - 1, cap) + List(8) { random.nextInt(cap + 1) }).distinct()) {
                val bytes = ByteArray(length).also(random::nextBytes)
                round(bytes, grid)
                assertArrayEquals(encode(bytes, grid).cells, encode(bytes, grid).cells)
            }
            rejects { encode(ByteArray(cap + 1).also(random::nextBytes), grid) }
        }
    }
    @Test fun automaticCompressionAndLegacyRawFrames() {
        val bytes = ByteArray(65536) { it.toByte() }
        val prepared = PreparedPayload.prepare(bytes, 3)
        assertTrue(prepared.compressed)
        assertTrue(prepared.storedBytes.size <= ColorCode.capacity(57, 3))
        for (grid in ColorCode.grids) round(bytes, grid)
        rejects { encode(ByteArray(65537)) }
        for (version in 1..2) rejects { ColorCode.encode(bytes, 129, version) }
        val raw = ByteArray(500)
        val legacy = reframe(raw) {}
        assertArrayEquals(raw, ColorCode.decode(SquareRenderer.render(legacy)).bytes)
        assertArrayEquals(legacy.cells, ColorCode.encode(PreparedPayload.restore(raw, 3, false), 57).cells)
        val flagged = reframe(prepared.storedBytes) { it[7] = 1 }
        assertArrayEquals(flagged.cells, encode(bytes).cells)
        assertArrayEquals(bytes, ColorCode.decode(SquareRenderer.render(flagged)).bytes)
    }

    @Test fun compressedStreamsMustBeCompleteSmallerAndBounded() {
        fun zip(bytes: ByteArray) = java.io.ByteArrayOutputStream().also { out ->
            java.util.zip.DeflaterOutputStream(out).use { it.write(bytes) }
        }.toByteArray()
        val valid = zip(ByteArray(500))
        fun read(symbol: Symbol) = ColorCode.decodeCells(57, symbol.cells, 3)
        for (bad in listOf(byteArrayOf(), byteArrayOf(1, 2), zip(byteArrayOf(1)), zip(ByteArray(65537)),
                valid.copyOf(valid.size - 1), valid + 0, valid + valid)) {
            rejects { read(reframe(bad) { it[7] = 1 }) }
        }
        for (flag in listOf(2, 3, 128)) rejects { read(reframe(valid) { it[7] = flag.toByte() }) }
        rejects { read(reframe(valid, updateCrc = false) { it[7] = 1 }) }
        assertArrayEquals(valid, read(reframe(valid) {}).bytes)
    }

    @Test fun sevenColorsActuallyCarryEfficientData() {
        for ((grid, cap) in capacities) {
            val bytes = ByteArray(cap).also { Random(grid.toLong()).nextBytes(it) }
            val symbol = encode(bytes, grid)
            val positions = geometryCache(grid).indices.filter { geometryCache(grid)[it] == -1 }
            assertTrue("denser than the released formats", cap > ColorCode.capacity(grid, 2))
            for (color in 0..6) assertTrue("color $color carries data", positions.count { symbol.cells[it] == color } > 40)
            val expected = wireFrame(bytes, grid)
            assertArrayEquals("5 base-7 digits / 14 bits", digits(expected), unmask(symbol).take(digits(expected).size).toIntArray())
            assertTrue((positions.size / 5 * 14 / 8) >= expected.size)
            val image = SquareRenderer.render(symbol, 8)
            assertTrue(image.pixels.contains(0xffff00ff.toInt()))
            assertArrayEquals(bytes, ColorCode.decode(image).bytes)
        }
    }
    @Test fun pngReloadAtEveryMaximum() {
        for ((grid, cap) in capacities) {
            val bytes = ByteArray(cap) { (it * 131 + 17).toByte() }
            val raster = SquareRenderer.render(encode(bytes, grid), 8)
            val output = ByteArrayOutputStream()
            assertTrue(ImageIO.write(BufferedImage(raster.width, raster.height, BufferedImage.TYPE_INT_RGB).apply {
                setRGB(0, 0, width, height, raster.pixels, 0, width)
            }, "png", output))
            val fresh = ImageIO.read(ByteArrayInputStream(output.toByteArray()))
            assertArrayEquals(bytes, ColorCode.decode(Raster(fresh.width, fresh.height, fresh.getRGB(0, 0, fresh.width, fresh.height, null, 0, fresh.width))).bytes)
        }
    }
    @Test fun unsupportedVersionsAndMixedHeadersFailWithValidEccAndCrc() {
        for ((offset, value) in listOf(0 to 0, 4 to 1, 4 to 2, 4 to 4, 5 to 1, 5 to 3, 6 to 2, 7 to 1)) {
            val symbol = reframe(byteArrayOf(4, 5)) { it[offset] = value.toByte() }
            rejects { ColorCode.decode(SquareRenderer.render(symbol, 8)) }
        }
        for (version in listOf(1, 2, 4, 255)) {
            val symbol = reframe(byteArrayOf(4, 5)) { it[4] = version.toByte(); it[5] = version.toByte() }
            rejects { ColorCode.decode(SquareRenderer.render(symbol, 8)) }
        }
        rejects { ColorCode.encode(byteArrayOf(), formatVersion = 3, appearanceVersion = 1) }
        rejects { SquareRenderer.render(Symbol(57, IntArray(57 * 57), appearanceVersion = 1, formatVersion = 3)) }
    }
    @Test fun lengthsCrcAndFramePaddingFailWithValidEcc() {
        for (length in listOf(-1, 802, Int.MAX_VALUE)) {
            val symbol = reframe(byteArrayOf(7)) { frame -> putInt(frame, 8, length) }
            rejects { ColorCode.decode(SquareRenderer.render(symbol, 8)) }
        }
        rejects { ColorCode.decode(SquareRenderer.render(reframe(byteArrayOf(7), false) { it[16] = 8 }, 8)) }
        rejects { ColorCode.decode(SquareRenderer.render(reframe(byteArrayOf(7)) { it[it.lastIndex] = 1 }, 8)) }
    }
    @Test fun inRangeLengthCorruptionWithZeroPayloadRequiresFreshCrc() {
        assertInRangeLengthCrcProtection(3, ::reframe)
    }
    @Test fun bootstrapIsRequiredAndRejectsUnknownIdsAndDisagreement() {
        for (byte in 0..3) {
            val symbol = encode(byteArrayOf(1))
            // Force one bootstrap byte to 0x04, in all three copies. No ECC can repair bootstrap.
            for (y in 1..3) for (bit in 0..7) symbol.cells[y * 57 + 9 + byte * 8 + bit] = if (4 ushr (7 - bit) and 1 == 1) 4 else 5
            rejects { ColorCode.decode(SquareRenderer.render(symbol, 8)) }
        }
        val symbol = encode(byteArrayOf(1)); symbol.cells[57 + 9] = 4
        rejects { ColorCode.decode(SquareRenderer.render(symbol, 8)) }
    }
    @Test fun invalidBase7WordsAreErrorsWithinRsBudget() {
        val bytes = ByteArray(750) { (it * 37).toByte() }
        val symbol = encode(bytes)
        val d = unmask(symbol)
        // 7^5-1=16806 is outside the 14-bit range. Localize it to the same 14-bit block,
        // letting RS repair its 2 or 3 bytes rather than aborting before ECC.
        repeat(5) { d[it] = 6 }
        install(symbol, d)
        val result = ColorCode.decode(SquareRenderer.render(symbol, 8))
        assertArrayEquals(bytes, result.bytes); assertTrue(result.correctedBytes in 1..3)
    }
    @Test fun interleavedBurstIsCorrectedAndExcessiveDamageFails() {
        val bytes = ByteArray(750) { (it * 97).toByte() }
        val symbol = encode(bytes)
        val d = unmask(symbol)
        repeat(20 * 5) { d[it] = (d[it] + 1) % 7 }
        install(symbol, d)
        val result = ColorCode.decode(SquareRenderer.render(symbol, 8))
        assertArrayEquals(bytes, result.bytes); assertTrue(result.correctedBytes > 0)
        val broken = encode(bytes); val bad = unmask(broken)
        for (i in bad.indices) if (i % 3 == 0) bad[i] = (bad[i] + 3) % 7
        install(broken, bad)
        rejects { ColorCode.decode(SquareRenderer.render(broken, 8)) }
    }
    @Test fun canonicalTailAndUnusedCellsAreChecked() {
        for ((grid, _) in capacities) {
            val symbol = encode(byteArrayOf(42), grid)
            val d = unmask(symbol)
            d[d.lastIndex] = 1
            install(symbol, d)
            rejects { ColorCode.decode(SquareRenderer.render(symbol, 8)) }
        }
        for (grid in listOf(89, 129)) {
            val symbol = encode(byteArrayOf(42), grid)
            val d = unmask(symbol)
            val used = digits(wireFrame(byteArrayOf(42), grid)).size
            // Add 1 to the last 14-bit word: changes only canonical zero tail bits,
            // leaving every protected byte and its ECC untouched.
            var value = (used - 5 until used).fold(0) { n, i -> n * 7 + d[i] } + 1
            for (i in used - 1 downTo used - 5) { d[i] = value % 7; value /= 7 }
            install(symbol, d)
            rejects { ColorCode.decode(SquareRenderer.render(symbol, 8)) }
        }
    }
    @Test fun capacitiesAndUnsupportedProfileQueries() {
        for ((grid, cap) in capacities) assertEquals(cap, ColorCode.capacity(grid, 3))
        rejects { ColorCode.capacity(57, 4) }
        rejects { ColorCode.capacity(58, 3) }
        assertEquals(capacities.getValue(129), ColorCode.MAX_SEVEN_COLOR_PAYLOAD)
    }
    @Test fun every14BitValueIsDistinctAndRoundTrips() {
        val seen = mutableSetOf<List<Int>>()
        for (value in 0 until 16384) {
            val bytes = byteArrayOf((value ushr 6).toByte(), (value shl 2).toByte())
            val d = Base7.pack(bytes)
            assertTrue(seen.add(d.take(5)))
            assertEquals(value, d.take(5).fold(0) { a, digit -> a * 7 + digit })
            assertArrayEquals(bytes, Base7.unpack(d, bytes.size))
        }
        assertArrayEquals(IntArray(5), Base7.pack(byteArrayOf(0)))
        assertArrayEquals(intArrayOf(6, 5, 5, 2, 3), Base7.pack(byteArrayOf(-1, -4)).take(5).toIntArray())
    }
    @Test fun symbolAndScaleBoundsAreExplicit() {
        val symbol = encode(byteArrayOf(42))
        for (scale in listOf(5, 8, 16)) assertArrayEquals(byteArrayOf(42), ColorCode.decode(SquareRenderer.render(symbol, scale)).bytes)
        for (scale in listOf(0, 1, 2, 3, 4, 17)) rejects { SquareRenderer.render(symbol, scale) }
        rejects { SquareRenderer.render(symbol.copy(cells = IntArray(57))) }
        rejects { SquareRenderer.render(symbol.copy(cells = IntArray(57 * 57) { 7 })) }
    }
    @Test fun quarterTurnsAndMirrorAndTranslatedCanvas() {
        val bytes = ByteArray(780).also { Random(9).nextBytes(it) }
        var image = SquareRenderer.render(encode(bytes), 8)
        repeat(4) {
            assertArrayEquals(bytes, ColorCode.decode(image).bytes)
            val mirror = Raster(image.width, image.height, IntArray(image.pixels.size) { i -> image.pixels[i / image.width * image.width + image.width - 1 - i % image.width] })
            assertArrayEquals(bytes, ColorCode.decode(mirror).bytes)
            image = Raster(image.height, image.width, IntArray(image.pixels.size) { i -> image.pixels[(image.height - 1 - i % image.height) * image.width + i / image.height] })
        }
        assertArrayEquals(bytes, ColorCode.decode(canvas(image)).bytes)
    }
    @Test fun blackWhiteDataDoesNotBecomeLocatorGeometry() {
        val symbol = encode(ByteArray(700) { it.toByte() })
        // Plant complete 7x7 finder patterns entirely in data, with solid-looking cell centers.
        for ((ox, oy) in listOf(15 to 14, 32 to 14, 15 to 32, 32 to 32)) {
            for (y in 0..6) for (x in 0..6) symbol.cells[(oy + y) * 57 + ox + x] =
                if (x == 0 || x == 6 || y == 0 || y == 6 || (x in 2..4 && y in 2..4)) 4 else 5
        }
        val image = SquareRenderer.render(symbol, 8)
        val blackCenter = (14 + 4) * 8 + 4
        assertEquals(0xff000000.toInt(), image.pixels[blackCenter * image.width + (15 + 4) * 8 + 4])
        assertEquals(0xffb8b8b8.toInt(), image.pixels[((14 + 4) * 8) * image.width + (15 + 4) * 8])
        // These four impostors cannot rescue missing real corner geometry.
        val damaged = symbol.copy(cells = symbol.cells.copyOf())
        for (y in 0..6) for (x in 0..6) damaged.cells[y * 57 + x] = 5
        rejects { ColorCode.decode(canvas(SquareRenderer.render(damaged, 8))) }
    }
    @Test fun syntheticLightingCastAndNoiseRoundTrip() {
        val bytes = ByteArray(780).also { Random(61).nextBytes(it) }
        val image = SquareRenderer.render(encode(bytes), 8)
        val random = Random(932)
        for (i in image.pixels.indices) {
            val p = image.pixels[i]
            val gain = 0.86 + 0.08 * (i % image.width).toDouble() / image.width
            fun channel(shift: Int, bias: Int) = (((p ushr shift and 255) * gain).toInt() + bias + random.nextInt(9) - 4).coerceIn(0, 255)
            image.pixels[i] = (255 shl 24) or (channel(16, 12) shl 16) or (channel(8, 5) shl 8) or channel(0, 9)
        }
        assertArrayEquals(bytes, ColorCode.decode(canvas(image)).bytes)
    }
    @Test fun syntheticPerspectiveAtEveryGridAndMildBlur() {
        for ((grid, cap) in capacities) {
            val bytes = ByteArray(cap).also { Random(grid.toLong()).nextBytes(it) }
            val image = SquareRenderer.render(encode(bytes, grid), 8)
            val width = image.width + 150; val height = image.height + 120
            val pixels = IntArray(width * height) { -1 }
            val h = doubleArrayOf(0.93, 0.045, 45.0, 0.025, 0.94, 38.0, 0.000025, 0.000015)
            for (y in 0 until height) for (x in 0 until width) {
                val u = x + 0.5; val v = y + 0.5
                val a = h[0] - u * h[6]; val b = h[1] - u * h[7]; val c = u - h[2]
                val d = h[3] - v * h[6]; val e = h[4] - v * h[7]; val f = v - h[5]
                val det = a * e - b * d
                val sx = (c * e - b * f) / det; val sy = (a * f - c * d) / det
                if (sx >= 0 && sx < image.width && sy >= 0 && sy < image.height) pixels[y * width + x] = image.pixels[sy.toInt() * image.width + sx.toInt()]
            }
            assertArrayEquals("synthetic perspective grid=$grid", bytes, ColorCode.decode(Raster(width, height, pixels)).bytes)
        }
        val bytes = ByteArray(780) { it.toByte() }
        val image = SquareRenderer.render(encode(bytes), 8)
        val pixels = image.pixels.copyOf()
        for (y in 1 until image.height - 1) for (x in 1 until image.width - 1) {
            var r = 0; var g = 0; var b = 0
            for (dy in -1..1) for (dx in -1..1) {
                val p = image.pixels[(y + dy) * image.width + x + dx]
                r += p shr 16 and 255; g += p shr 8 and 255; b += p and 255
            }
            pixels[y * image.width + x] = (255 shl 24) or ((r / 9) shl 16) or ((g / 9) shl 8) or (b / 9)
        }
        assertArrayEquals(bytes, ColorCode.decode(Raster(image.width, image.height, pixels)).bytes)
    }
    @Test fun locatorLookalikesOutsideTheSymbolCannotReplaceVerifiedGeometry() {
        val bytes = ByteArray(780) { (it * 47).toByte() }
        val image = SquareRenderer.render(encode(bytes), 8)
        val width = image.width + 200; val height = image.height + 180
        val pixels = IntArray(width * height) { -1 }
        fun finders() {
            for ((ox, oy) in listOf(4 to 4, width - 60 to 4, 4 to height - 60, width - 60 to height - 60)) {
                for (y in 0..55) for (x in 0..55) {
                    val dx = x / 8; val dy = y / 8
                    pixels[(oy + y) * width + ox + x] = if (dx == 0 || dx == 6 || dy == 0 || dy == 6 || (dx in 2..4 && dy in 2..4)) 0xff000000.toInt() else -1
                }
            }
        }
        finders()
        rejects { ColorCode.decode(Raster(width, height, pixels)) }
        for (y in 0 until image.height) image.pixels.copyInto(pixels, (y + 83) * width + 91, y * image.width, (y + 1) * image.width)
        assertArrayEquals(bytes, ColorCode.decode(Raster(width, height, pixels)).bytes)
    }
    @Test fun grayscaleAndCollapsedCalibrationAndStructuralDamageFailClosed() {
        val image = SquareRenderer.render(encode(byteArrayOf(7)), 8)
        for (i in image.pixels.indices) {
            val p = image.pixels[i]; val l = ((p ushr 16 and 255) + (p ushr 8 and 255) + (p and 255)) / 3
            image.pixels[i] = (255 shl 24) or (l shl 16) or (l shl 8) or l
        }
        rejects { ColorCode.decode(image) }
        val symbol = encode(byteArrayOf(7))
        for (y in 53..56) for (x in 33..36) symbol.cells[y * 57 + x] = 2 // magenta collapsed into red
        rejects { ColorCode.decode(SquareRenderer.render(symbol, 8)) }
        val damaged = encode(byteArrayOf(7)); damaged.cells[0] = 5
        rejects { ColorCode.decode(SquareRenderer.render(damaged, 8)) }
    }

    private fun canvas(image: Raster): Raster {
        val width = image.width + 103; val height = image.height + 71
        val pixels = IntArray(width * height) { -1 }
        for (y in 0 until image.height) image.pixels.copyInto(pixels, (y + 29) * width + 51, y * image.width, (y + 1) * image.width)
        return Raster(width, height, pixels)
    }
    private val cache = mutableMapOf<Int, IntArray>()
    private fun geometryCache(n: Int) = cache.getOrPut(n) { geometry(n) }
    private fun geometry(n: Int): IntArray {
        val cells = IntArray(n * n) { -1 }
        for (oy in listOf(0, n - 8)) for (ox in listOf(0, n - 8)) for (y in oy until oy + 8) for (x in ox until ox + 8) cells[y * n + x] = 5
        for (oy in listOf(0, n - 7)) for (ox in listOf(0, n - 7)) for (y in 0..6) for (x in 0..6)
            cells[(oy + y) * n + ox + x] = if (x == 0 || x == 6 || y == 0 || y == 6 || (x in 2..4 && y in 2..4)) 4 else 5
        for (i in 8 until n - 8) { cells[6 * n + i] = if (i % 2 == 0) 4 else 5; cells[i * n + 6] = if (i % 2 == 0) 4 else 5 }
        for (c in 0..6) for (y in n - 4 until n) for (x in 9 + c * 4 until 13 + c * 4) cells[y * n + x] = c
        for (y in 1..3) for (bit in 0..31) cells[y * n + 9 + bit] = if (0x43430302 ushr (31 - bit) and 1 == 1) 4 else 5
        return cells
    }
    private fun mask(pos: Int, n: Int) = (pos % n + 2 * (pos / n) + ((pos % n) * (pos / n)) % 3) % 7
    private fun unmask(symbol: Symbol): IntArray = geometryCache(symbol.grid).indices.filter { geometryCache(symbol.grid)[it] == -1 }
        .map { (symbol.cells[it] - mask(it, symbol.grid) + 7) % 7 }.toIntArray()
    private fun install(symbol: Symbol, digits: IntArray) {
        val positions = geometryCache(symbol.grid).indices.filter { geometryCache(symbol.grid)[it] == -1 }
        for ((i, pos) in positions.withIndex()) symbol.cells[pos] = (digits[i] + mask(pos, symbol.grid)) % 7
    }
    private fun putInt(frame: ByteArray, at: Int, value: Int) { for (i in 0..3) frame[at + i] = (value ushr (24 - 8 * i)).toByte() }
    private fun wireFrame(bytes: ByteArray, grid: Int, updateCrc: Boolean = true, change: (ByteArray) -> Unit = {}): ByteArray {
        val frame = ByteArray(capacities.getValue(grid) + 16)
        byteArrayOf(0x43, 0x43, 0x4f, 0x44, 3, 2, ColorCode.grids.indexOf(grid).toByte(), 0).copyInto(frame)
        putInt(frame, 8, bytes.size); bytes.copyInto(frame, 16)
        fun crc() = CRC32().apply { update(frame, 0, 12); update(bytes) }.value.toInt()
        putInt(frame, 12, crc()); change(frame)
        val length = (0..3).fold(0) { a, i -> a shl 8 or (frame[8 + i].toInt() and 255) }
        if (updateCrc && length in 0..capacities.getValue(grid)) putInt(frame, 12, CRC32().apply { update(frame, 0, 12); update(frame, 16, length) }.value.toInt())
        val blocks = frame.toList().chunked(223).map { ReedSolomon.encode(it.toByteArray()) }
        return (0 until blocks.maxOf { it.size }).flatMap { c -> blocks.filter { it.size > c }.map { it[c] } }.toByteArray()
    }
    private fun digits(stream: ByteArray): IntArray {
        val result = mutableListOf<Int>()
        for (start in 0 until stream.size * 8 step 14) {
            var value = 0
            for (bit in start until start + 14) value = (value shl 1) or if (bit < stream.size * 8) (stream[bit / 8].toInt() ushr (7 - bit % 8)) and 1 else 0
            val chunk = IntArray(5)
            for (i in 4 downTo 0) { chunk[i] = value % 7; value /= 7 }
            result.addAll(chunk.toList())
        }
        return result.toIntArray()
    }
    private fun reframe(bytes: ByteArray, updateCrc: Boolean = true, change: (ByteArray) -> Unit): Symbol {
        val symbol = encode(bytes)
        val d = unmask(symbol); digits(wireFrame(bytes, 57, updateCrc, change)).copyInto(d); install(symbol, d)
        return symbol
    }
}
