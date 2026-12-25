package dev.colorcode.app

import dev.colorcode.core.ColorCode
import dev.colorcode.core.SquareRenderer
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class LastCodeStoreTest {
    @get:Rule val temporary = TemporaryFolder()
    private fun file() = File(temporary.root, "last-code")

    @Test fun freshStoreRestoresExactPayloadAndGridForPreview() {
        for (format in 1..3) for (grid in ColorCode.grids) {
            val bytes = ByteArray(ColorCode.capacity(grid, format)) { it.toByte() }
            LastCodeStore(file()).save(bytes, grid, format)
            val code = LastCodeStore(file()).load()!!
            assertEquals(grid, code.grid)
            assertEquals(format, code.format)
            assertArrayEquals(bytes, code.bytes)
            val preview = SquareRenderer.render(ColorCode.encode(code.bytes, code.grid, code.format), 8)
            assertArrayEquals(bytes, ColorCode.decode(preview).bytes)
        }
    }

    @Test fun replacementAndEmptyPayloadSurviveNewStoreInstances() {
        LastCodeStore(file()).save("previous".toByteArray(), 57)
        LastCodeStore(file()).save(byteArrayOf(), 89)
        val code = LastCodeStore(file()).load()!!
        assertEquals(89, code.grid)
        assertArrayEquals(byteArrayOf(), code.bytes)
        assertEquals(listOf("last-code"), temporary.root.listFiles()!!.map { it.name })
    }

    @Test fun missingTruncatedOrCorruptStateAllowsSampleFallback() {
        assertNull(LastCodeStore(file()).load())
        val bytes = "last created code".toByteArray()
        LastCodeStore(file()).save(bytes, 57)
        val valid = file().readBytes()
        for (length in 0 until valid.size) {
            file().writeBytes(valid.copyOf(length))
            assertNull(LastCodeStore(file()).load())
        }
        val corrupt = valid.copyOf().apply { this[16] = (this[16].toInt() xor 1).toByte() }
        file().writeBytes(corrupt)
        assertNull(LastCodeStore(file()).load())
        file().writeBytes(valid + 0)
        assertNull(LastCodeStore(file()).load())
        for (offset in listOf(0, 4, 8, 12)) {
            file().writeBytes(valid.copyOf().apply { this[offset] = -1 })
            assertNull(LastCodeStore(file()).load())
        }
    }

    @Test fun fileWrittenBeforeFormatsWereStoredLoadsAsFourColors() {
        // Exact bytes of the earlier layout: "CCL1", grid, length, payload, CRC-32.
        val bytes = "old".toByteArray()
        val crc = java.util.zip.CRC32().apply { update(bytes) }.value
        file().writeBytes(java.nio.ByteBuffer.allocate(23).putInt(0x43434C31).putInt(89).putInt(3).put(bytes).putLong(crc).array())
        val code = LastCodeStore(file()).load()!!
        assertArrayEquals(bytes, code.bytes)
        assertEquals(89, code.grid)
        assertEquals(ColorCode.FORMAT_VERSION, code.format)
    }

    @Test fun failedEncodeCannotReplacePreviousCode() {
        val previous = "keep this code".toByteArray()
        LastCodeStore(file()).save(previous, 57)
        try {
            LastCodeStore(file()).save(ByteArray(ColorCode.capacity(57) + 1), 57)
            fail("Expected oversized payload rejection")
        } catch (_: IllegalArgumentException) { }
        assertArrayEquals(previous, LastCodeStore(file()).load()!!.bytes)
    }
}
