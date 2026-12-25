package dev.colorcode.core

import org.junit.Assert.*
import org.junit.Test

/** Procedural monitor banding; no camera pixels, coordinates, or private fixtures. */
class MonitorFinderTest {
    private val versions = 1..3

    @Test fun fragmentedFinderRunsRecoverEveryFormat() {
        for (version in versions) for (grid in ColorCode.grids) for (scale in listOf(8, 12)) {
            val bytes = ByteArray(137) { (it * 43 + grid).toByte() }
            val image = monitor(ColorCode.encode(bytes, grid, formatVersion = version), scale)
            val decoded = try { ColorCode.decode(image) } catch (e: CodeException) {
                throw AssertionError("version=$version grid=$grid scale=$scale", e)
            }
            assertArrayEquals(bytes, decoded.bytes)
            assertEquals(version, decoded.formatVersion)
            assertEquals(grid, decoded.grid)
        }
    }

    @Test fun bandedFindersSurviveJpegAndSubsampling() {
        for (version in versions) for (length in listOf(0, ColorCode.capacity(57, version))) {
            val bytes = ByteArray(length) { (it * 67 + 9).toByte() }
            val image = monitor(ColorCode.encode(bytes, formatVersion = version))
            for (factor in 1..2) {
                val decoded = ColorCode.decode(TestImages.jpeg(image, 0.95f, factor))
                assertArrayEquals(bytes, decoded.bytes)
                assertEquals(version, decoded.formatVersion)
            }
        }
    }

    @Test fun bandingDoesNotAuthorizeDamagedStructureOrFrames() {
        for (version in versions) {
            val symbol = ColorCode.encode(byteArrayOf(), formatVersion = version)
            symbol.cells[0] = 5
            rejects(monitor(symbol))
            val noise = ColorCode.encode(byteArrayOf(), formatVersion = version)
            val layout = Layout(57, version)
            for (pos in layout.positions) noise.cells[pos] = layout.dataColors[(pos * 17 + pos / 57) % layout.dataColors.size]
            rejects(monitor(noise))
        }
    }

    @Test fun missingMarkersGrayscaleAndTransparencyStayRejected() {
        val image = monitor(ColorCode.encode(byteArrayOf(), formatVersion = 2))
        rejects(Raster(image.width, image.height / 2, image.pixels.copyOf(image.width * (image.height / 2))))
        rejects(image.copy(pixels = IntArray(image.pixels.size) { i ->
            val p = image.pixels[i]; val l = ((p ushr 16 and 255) + (p ushr 8 and 255) + (p and 255)) / 3
            (255 shl 24) or (l shl 16) or (l shl 8) or l
        }))
        rejects(image.copy(pixels = IntArray(image.pixels.size) { image.pixels[it] and 0x00ffffff }))
    }

    @Test fun mixedAlphaContributorsCannotBeHiddenByBilinearWeights() {
        for (version in versions) for (alpha in listOf(0, 239, 240, 255)) {
            val image = SquareRenderer.render(ColorCode.encode(byteArrayOf(42), formatVersion = version), 12)
            // First neutral sample: the right neighbor has only a 1% contribution.
            val x = ((3.5 + 4) * 12).toInt(); val y = x
            image.pixels[y * image.width + x + 1] =
                (image.pixels[y * image.width + x + 1] and 0xffffff) or (alpha shl 24)
            if (alpha < 240) {
                val error = assertThrows(CodeException::class.java) { filteredSample(image, version) }
                assertEquals("Transparent symbol pixels are unsupported", error.message)
            } else assertArrayEquals(byteArrayOf(42), filteredSample(image, version).bytes)
        }
        // A transparent neighbor with exactly zero weight does not contribute.
        val image = SquareRenderer.render(ColorCode.encode(byteArrayOf(42), formatVersion = 2), 12)
        val x = 90
        image.pixels[(x + 1) * image.width + x + 1] = 0
        assertArrayEquals(byteArrayOf(42), filteredSample(image, 2, 0.5).bytes)
    }

    @Test fun publicFilteredPathRejectsMixedTransparencyAtTheThreshold() {
        for (version in versions) for (alpha in listOf(239, 240, 255)) {
            val image = monitor(TestImages.frame(version))
            assertTrue("Opaque control requires filtered detection",
                ImageReader.locate(image).size < 4)
            // Preserve RGB/finder geometry. Alternating 239/255 alpha would pass
            // an averaged-alpha threshold, but each contributing source must pass.
            val mixed = image.copy(pixels = IntArray(image.pixels.size) { i ->
                (image.pixels[i] and 0xffffff) or
                    ((if ((i % image.width + i / image.width) % 2 == 0) alpha else 255) shl 24)
            })
            if (alpha < 240) assertThrows(CodeException::class.java) { ColorCode.decode(mixed) }
            else {
                val result = ColorCode.decode(mixed)
                assertArrayEquals(TestImages.payload(599), result.bytes)
                assertEquals(version, result.formatVersion)
            }
        }
    }

    @Test fun filteredFinderPathRetainsValidRsCrcAndVersionChecks() {
        for (version in versions) {
            val valid = TestImages.frame(version)
            val filteredFixture = monitor(valid)
            assertTrue("Fixture must require filtered finder detection",
                ImageReader.locate(filteredFixture).size < 4)
            assertArrayEquals(TestImages.payload(599), ColorCode.decode(filteredFixture).bytes)
            for ((format, appearance, stale) in listOf(Triple(version, ColorCode.appearance(version), true), Triple(99, 1, false),
                Triple(versions.first { it != version }, 1, false), Triple(version, 99, false))) {
                val symbol = TestImages.frame(version, format, appearance, stale)
                val expected = when {
                    stale -> "Payload checksum failed"
                    format != version -> "Unsupported format version"
                    else -> "Unsupported appearance version"
                }
                val error = assertThrows(CodeException::class.java) { ColorCode.decodeCells(57, symbol.cells, version) }
                assertEquals(expected, error.message)
                rejects(monitor(symbol))
                val sampleError = assertThrows(CodeException::class.java) {
                    filteredSample(SquareRenderer.render(symbol, 12), version)
                }
                assertEquals(expected, sampleError.message)
            }
        }
    }

    @Test fun fallbackBudgetIsDeterministicAndExactExportsNeedNoScratch() {
        assertEquals(16777216L + 98304 + 1024, ImageReader.finderScratchBytes(4096, 4096, 2))
        assertEquals(4194304L + 49152 + 1024, ImageReader.finderScratchBytes(2048, 2048, 2))
        for (version in versions) {
            val symbol = ColorCode.encode(byteArrayOf(42), formatVersion = version)
            assertArrayEquals(byteArrayOf(42), ImageReader.decode(SquareRenderer.render(symbol, 8), 0).bytes)
            val image = monitor(symbol)
            val needed = ImageReader.finderScratchBytes(image.width, image.height, 2)
            val error = assertThrows(CodeException::class.java) { ImageReader.decode(image, needed - 1) }
            assertEquals("Finder fallback resource limit exceeded", error.message)
            assertArrayEquals(byteArrayOf(42), ImageReader.decode(image, needed).bytes)
        }
    }

    @Test fun allocationFailureBecomesPredictableCodeException() {
        // Inject the failure directly; never exhaust the host or a phone's heap.
        val error = assertThrows(CodeException::class.java) {
            ImageReader.memoryGuard<Unit> { throw OutOfMemoryError("synthetic allocation failure") }
        }
        assertEquals("Insufficient memory to decode image", error.message)
        assertEquals(42, ImageReader.memoryGuard { 42 })
        assertThrows(IllegalStateException::class.java) { ImageReader.memoryGuard<Unit> { error("unrelated") } }
    }

    @Test fun rollingFilterExactlyMatchesBoxReferenceIncludingEdges() {
        for (width in listOf(1, 2, 7, 19)) for (height in listOf(1, 2, 8)) for (radius in 1..2) {
            val image = Raster(width, height, IntArray(width * height) { i -> 0xff000000.toInt() or (i * 73313 and 0xffffff) })
            val actual = ImageReader.finderImage(image, radius)
            for (y in 0 until height) for (x in 0 until width) {
                var sum = 0; var count = 0
                for (yy in maxOf(0, y - radius)..minOf(height - 1, y + radius))
                    for (xx in maxOf(0, x - radius)..minOf(width - 1, x + radius)) {
                        val p = image.pixels[yy * width + xx]
                        sum += ((p ushr 16 and 255) * 3 + (p ushr 8 and 255) * 6 + (p and 255)) / 10
                        count++
                    }
                assertEquals(sum / count, actual[y * width + x].toInt() and 255)
            }
        }
    }

    private fun filteredSample(image: Raster, version: Int, phase: Double = 0.51): Decoded =
        ImageReader.sample(image, 57, version, { x, y -> ImageReader.Point((x + 4) * 12 + phase, (y + 4) * 12 + phase) }, true)

    private fun rejects(image: Raster) {
        try { ColorCode.decode(image); fail("Expected CodeException") } catch (_: CodeException) { }
    }

    private fun monitor(symbol: Symbol, scale: Int = 12): Raster {
        val period = maxOf(3, scale / 3)
        val rendered = SquareRenderer.render(symbol, scale)
        val width = rendered.width + 71; val height = rendered.height + 39
        val pixels = IntArray(width * height) { -1 }
        for (y in 0 until rendered.height) for (x in 0 until rendered.width) {
            val p = rendered.pixels[y * rendered.width + x]
            val gx = x / scale - 4; val gy = y / scale - 4
            val finder = (gx in 0..6 || gx in symbol.grid - 7 until symbol.grid) &&
                (gy in 0..6 || gy in symbol.grid - 7 until symbol.grid)
            // Thin bright raster lines split black runs in both cross-check axes.
            val value = if (finder && p == 0xff000000.toInt() && (x % period == 0 || y % period == 0))
                0xff888888.toInt() else p
            pixels[(y + 17) * width + x + 31] = value
        }
        return Raster(width, height, pixels)
    }
}
