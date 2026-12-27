package dev.colorcode.app

import dev.colorcode.core.ColorCode
import dev.colorcode.core.SquareRenderer
import dev.colorcode.core.PreparedPayload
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
            val preview = SquareRenderer.render(ColorCode.encode(code.payload, code.grid), 8)
            assertArrayEquals(bytes, ColorCode.decode(preview).bytes)
        }
    }

    @Test fun compressedPreviewPreservesEvenANonDefaultStream() {
        val original = ByteArray(65536) { it.toByte() }
        val compressor = java.util.zip.Deflater(1)
        val stored = try {
            java.io.ByteArrayOutputStream().also { out ->
                java.util.zip.DeflaterOutputStream(out, compressor).use { it.write(original) }
            }.toByteArray()
        } finally { compressor.end() }
        val payload = PreparedPayload.restore(stored, 3, true)
        val store = LastCodeStore(file())
        store.save(LastCodeStore.Code(payload, 89))
        val restored = store.load()!!
        assertArrayEquals(original, restored.bytes)
        assertArrayEquals(stored, restored.payload.storedBytes)
        assertArrayEquals(ColorCode.encode(payload, 89).cells, ColorCode.encode(restored.payload, restored.grid).cells)
        val snapshot = file().readBytes()
        for ((offset, replacement) in listOf(3 to 0x32, 7 to 1, 11 to 57, 16 to 0)) {
            file().writeBytes(snapshot.copyOf().apply { this[offset] = replacement.toByte() })
            assertNull(store.load())
        }
    }

    @Test fun legacySevenColorPreviewStaysUncompressed() {
        val raw = ByteArray(500)
        val crc = java.util.zip.CRC32().apply { update(raw) }.value
        file().writeBytes(java.nio.ByteBuffer.allocate(24 + raw.size)
            .putInt(0x43434C32).putInt(3).putInt(57).putInt(raw.size).put(raw).putLong(crc).array())
        val code = LastCodeStore(file()).load()!!
        assertFalse(code.payload.compressed)
        assertArrayEquals(raw, code.bytes)
        assertFalse(ColorCode.encode(raw, 57, 3).cells.contentEquals(ColorCode.encode(code.payload, 57).cells))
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
