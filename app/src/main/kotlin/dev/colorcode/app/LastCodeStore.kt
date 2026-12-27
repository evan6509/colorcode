package dev.colorcode.app

import dev.colorcode.core.ColorCode
import dev.colorcode.core.PreparedPayload
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.zip.CRC32

/** The last successfully created code, kept in private storage across fresh launches. */
internal class LastCodeStore(private val file: File) {
    data class Code(val payload: PreparedPayload, val grid: Int) {
        val format get() = payload.format
        val bytes get() = payload.bytes
    }

    fun load(): Code? = try {
        DataInputStream(file.inputStream()).use { input ->
            // Files written before seven-color support have no format field and are always format 1.
            val magic = input.readInt()
            require(magic == MAGIC || magic == MAGIC_WITHOUT_FORMAT || magic == MAGIC_COMPRESSED)
            val format = if (magic != MAGIC_WITHOUT_FORMAT) input.readInt() else ColorCode.FORMAT_VERSION
            val grid = input.readInt()
            val length = input.readInt()
            require(length in 0..ColorCode.capacity(grid, format))
            val bytes = ByteArray(length).also { input.readFully(it) }
            require(input.readLong() == checksum(magic, grid, format, bytes))
            require(input.read() == -1)
            Code(PreparedPayload.restore(bytes, format, magic == MAGIC_COMPRESSED), grid)
        }
    } catch (_: IOException) { null }
      catch (_: IllegalArgumentException) { null }

    fun save(bytes: ByteArray, grid: Int, format: Int = ColorCode.FORMAT_VERSION) =
        save(Code(PreparedPayload.prepare(bytes, format), grid))

    fun save(code: Code) {
        val (payload, grid) = code
        val format = payload.format
        val bytes = payload.storedBytes
        val magic = if (payload.compressed) MAGIC_COMPRESSED else MAGIC
        require(bytes.size <= ColorCode.capacity(grid, format))
        val temporary = File.createTempFile("last-code-", ".tmp", file.parentFile)
        try {
            FileOutputStream(temporary).use { stream ->
                val output = DataOutputStream(stream)
                output.writeInt(magic)
                output.writeInt(format)
                output.writeInt(grid)
                output.writeInt(bytes.size)
                output.write(bytes)
                output.writeLong(checksum(magic, grid, format, bytes))
                output.flush()
                stream.fd.sync()
            }
            // Same-directory atomic replacement keeps the previous code if writing fails.
            Files.move(temporary.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        } finally { temporary.delete() }
    }

    private fun checksum(magic: Int, grid: Int, format: Int, stored: ByteArray) = CRC32().apply {
        if (magic == MAGIC_COMPRESSED) {
            update(magic)
            update(format)
            update(grid)
        }
        update(stored)
    }.value

    private companion object {
        const val MAGIC_COMPRESSED = 0x43434C33
        const val MAGIC_WITHOUT_FORMAT = 0x43434C31
        const val MAGIC = 0x43434C32
    }
}
