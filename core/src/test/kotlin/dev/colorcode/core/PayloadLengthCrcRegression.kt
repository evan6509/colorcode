package dev.colorcode.core

import org.junit.Assert.*
import java.util.zip.CRC32

/** Exercise each suite's existing RS reframing fixture through the public image decoder. */
internal fun assertInRangeLengthCrcProtection(
    version: Int,
    reframe: (ByteArray, Boolean, (ByteArray) -> Unit) -> Symbol
) {
    val payload = ByteArray(32)
    fun assertDecoded(symbol: Symbol, length: Int, context: String) {
        val decoded = ColorCode.decode(SquareRenderer.render(symbol, 8))
        assertArrayEquals(context, ByteArray(length), decoded.bytes)
        assertEquals(context, version, decoded.formatVersion)
        assertEquals(context, ColorCode.appearance(version), decoded.appearanceVersion)
        assertEquals(context, 57, decoded.grid)
        assertEquals("$context: no RS correction needed", 0, decoded.correctedBytes)
    }
    assertDecoded(ColorCode.encode(payload, formatVersion = version), payload.size, "v$version original")

    val capacity = ColorCode.capacity(57, version)
    for (length in listOf(0, payload.size - 1, payload.size + 1, capacity)) {
        val context = "v$version length ${payload.size} -> $length"
        assertTrue(context, length in 0..capacity && length != payload.size)
        var staleFrame = byteArrayOf()
        val corrupt = reframe(payload, false) { frame ->
            val original = frame.copyOf()
            val originalCrc = CRC32().apply { update(frame, 0, 12); update(frame, 16, payload.size) }.value
            repeat(4) { frame[8 + it] = (length ushr (24 - 8 * it)).toByte() }
            // Every byte outside the length field, including the stored CRC, stays unchanged.
            for (i in frame.indices) if (i !in 8..11) assertEquals("$context byte $i", original[i], frame[i])
            assertTrue("$context: payload AND padding stay zero", (16 until frame.size).all { frame[it] == 0.toByte() })
            val freshCrc = CRC32().apply { update(frame, 0, 12); update(frame, 16, length) }.value
            assertNotEquals("$context: CRC really became stale", originalCrc, freshCrc)
            staleFrame = frame.copyOf()
        }

        assertThrows("$context: real image must reject", CodeException::class.java) {
            ColorCode.decode(SquareRenderer.render(corrupt, 8))
        }
        // ImageReader tries other geometries and may replace the final error. Check the
        // same protected cells to pin rejection on CRC after successful RS/header checks.
        val error = assertThrows(CodeException::class.java) {
            ColorCode.decodeCells(corrupt.grid, corrupt.cells, version)
        }
        assertEquals(context, "Payload checksum failed", error.message)

        val repaired = reframe(payload, true) { frame ->
            repeat(4) { frame[8 + it] = (length ushr (24 - 8 * it)).toByte() }
            assertArrayEquals("$context: identical frame before refreshing CRC", staleFrame, frame)
        }
        // Only the fixture's CRC refresh differs; both paths regenerate valid RS.
        // Success also proves that zero padding remains canonical at the changed length.
        assertDecoded(repaired, length, "$context with fresh CRC")
    }
}
