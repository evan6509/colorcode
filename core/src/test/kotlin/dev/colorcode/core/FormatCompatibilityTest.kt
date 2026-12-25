package dev.colorcode.core

import org.junit.Assert.*
import org.junit.Test
import java.security.MessageDigest

/** Every format stays readable, and no format is ever read as another. */
class FormatCompatibilityTest {
    private val versions = 1..3

    /** Pixel hashes produced by running the encoder and renderer of release v0.1.0. */
    @Test fun releasedCodesRenderIdenticallyAndDecode() {
        val released = listOf(
            listOf(1, 57, 0) to "0215f929af0907b2be06cf10d77831f52b6066cea257abdba0f34d10e4b764c3",
            listOf(1, 57, 599) to "6ea9d3a50376a9331c62c17aba2a6f4215d2030243d0669d51988d0cf86c3b58",
            listOf(1, 89, 0) to "9bd11ba4f58bbb3781e834fe3fd5acf9bc68b3014b7b04cb2a6a9a62bc6e29e3",
            listOf(1, 89, 1591) to "28e2900e97681892ef69fd392a9bf545585505516b4fb6067fabf99ea35c0f05",
            listOf(1, 129, 0) to "13f1f95a2b547de1e35a0f4b2354f72d6f89da1d69a8fdc12dd36c295d6f2c5d",
            listOf(1, 129, 3484) to "0c95d4c7601920736640abc590987fbd64c2df2bd75b2db268991cbe53920e1e",
            listOf(2, 57, 0) to "4821893aec176cc8459774cefe42aa4c31b6133d4f8952fd7e7c9a9507c11c7e",
            listOf(2, 57, 664) to "89dd3efbfd9f6a09d52a12b85738703775d76cc23e8658419b6688aba2790de4",
            listOf(2, 89, 0) to "10a4efe863e52ae365178e5f0be711aa05cd158a88f2957c073464a8647299eb",
            listOf(2, 89, 1820) to "30b46ba95ad9835565c3e584770ce046c7cc5c1238e53859f44d038e3854636a",
            listOf(2, 129, 0) to "f7a6ca75491f030bc3a545a9444cc258ff4c9ef7cfc8fd4eee72ed84036272b4",
            listOf(2, 129, 3998) to "28a384f6522ce3d82013ca65474f69c82cd1d4ed32b30c2a21077d885718fffa"
        )
        for ((key, expected) in released) {
            val (version, grid, length) = key
            val bytes = TestImages.payload(length)
            val image = SquareRenderer.render(ColorCode.encode(bytes, grid, formatVersion = version), 8)
            val digest = MessageDigest.getInstance("SHA-256")
            for (p in image.pixels) for (k in 0..3) digest.update((p ushr (24 - 8 * k)).toByte())
            assertEquals("$key", expected, digest.digest().joinToString("") { "%02x".format(it) })
            assertDecodes(version, bytes, image)
        }
    }

    @Test fun newCodesDefaultToFourColors() {
        val symbol = ColorCode.encode(byteArrayOf(1))
        assertEquals(1, symbol.formatVersion)
        assertEquals(1, symbol.appearanceVersion)
        assertEquals(599, ColorCode.capacity(57))
    }

    @Test fun noFormatIsReadAsAnother() {
        for (version in versions) for (grid in ColorCode.grids) for (length in listOf(0, 40, ColorCode.capacity(grid, version))) {
            val bytes = TestImages.payload(length)
            val image = SquareRenderer.render(ColorCode.encode(bytes, grid, formatVersion = version), 8)
            assertDecodes(version, bytes, image)
            // Force every reader onto the correct geometry, not only the first that succeeds.
            for (reader in versions) {
                val read = { ImageReader.sample(image, grid, reader, { x, y -> ImageReader.Point((x + 4) * 8, (y + 4) * 8) }, false) }
                if (reader == version) assertArrayEquals(bytes, read().bytes)
                else assertThrows("format $version as $reader", CodeException::class.java) { read() }
            }
        }
    }

    @Test fun protectedHeaderMustMatchTheSampledFormat() {
        for (version in versions) {
            assertDecodes(version, TestImages.payload(599), SquareRenderer.render(TestImages.frame(version), 8))
            for (format in 0..4) for (appearance in 0..3) {
                if (format == version && appearance == ColorCode.appearance(version)) continue
                rejects(SquareRenderer.render(TestImages.frame(version, format, appearance), 8))
            }
            rejects(SquareRenderer.render(TestImages.frame(version, staleCrc = true), 8))
        }
    }

    /** Seven-color development builds briefly used 2/2, which collides with released format 2. */
    @Test fun withdrawnSevenColorNumberIsRejected() {
        rejects(TestImages.marker(SquareRenderer.render(TestImages.frame(3, 2, 2), 8), 0x43430202))
        rejects(TestImages.marker(SquareRenderer.render(TestImages.frame(3), 8), 0x43430202))
    }

    /** Damage resembling a version marker must not cost released codes their error correction. */
    @Test fun markerLikeDamageDoesNotBlockReleasedCodes() {
        val black = listOf(0xff000000.toInt(), 0xff3c3c3c.toInt())
        for (version in 1..2) for (word in listOf(0, 0x43430101, 0x43430202, Layout.BOOTSTRAP, 0x4343ffff))
            for (rows in listOf(1..1, 1..3)) for (color in black) {
                val bytes = TestImages.payload(ColorCode.capacity(57, version))
                val image = TestImages.marker(SquareRenderer.render(ColorCode.encode(bytes, formatVersion = version), 8), word, rows, color)
                assertTrue(assertDecodes(version, bytes, image).correctedBytes > 0)
            }
    }

    @Test fun damagedSevenColorMarkerIsRejected() {
        val original = SquareRenderer.render(ColorCode.encode(TestImages.payload(801), formatVersion = 3), 8)
        for (color in listOf(-1, 0xff808080.toInt(), 0xff203c80.toInt())) {
            val image = original.copy(pixels = original.pixels.copyOf())
            TestImages.paint(image, 10, 1, color)
            rejects(image)
        }
    }

    @Test fun colorCastsPreserveEveryFormat() {
        val casts = listOf(Triple(35, 0, 0), Triple(60, 0, 0), Triple(-40, 0, 0), Triple(0, 40, 0),
            Triple(0, 0, 40), Triple(40, 10, -20), Triple(-30, -10, 40))
        for (version in versions) for (grid in ColorCode.grids) {
            val bytes = TestImages.payload(ColorCode.capacity(grid, version))
            val image = SquareRenderer.render(ColorCode.encode(bytes, grid, formatVersion = version), 8)
            for ((r, g, b) in casts) assertEquals(0, assertDecodes(version, bytes, TestImages.cast(image, r, g, b)).correctedBytes)
            rejects(TestImages.cast(image, 140, 0, 0))
        }
    }

    private fun assertDecodes(version: Int, bytes: ByteArray, image: Raster): Decoded {
        val result = ColorCode.decode(image)
        assertArrayEquals(bytes, result.bytes)
        assertEquals(version, result.formatVersion)
        assertEquals(ColorCode.appearance(version), result.appearanceVersion)
        return result
    }
    private fun rejects(image: Raster) { assertThrows(CodeException::class.java) { ColorCode.decode(image) } }
}
