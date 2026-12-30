package dev.colorcode.core

import java.util.zip.DataFormatException
import java.util.zip.Deflater
import java.util.zip.Inflater

/** Keep the exact stored representation so restored codes never depend on recompression. */
class PreparedPayload private constructor(val bytes: ByteArray, val storedBytes: ByteArray, val format: Int) {
    val compressed get() = storedBytes.size < bytes.size

    companion object {
        const val MAX_INPUT_BYTES = 64 * 1024

        fun prepare(bytes: ByteArray, format: Int): PreparedPayload {
            if (bytes.size > MAX_INPUT_BYTES) throw CodeException("Input exceeds $MAX_INPUT_BYTES bytes")
            if (format != ColorCode.SEVEN_COLOR_VERSION || bytes.isEmpty()) return PreparedPayload(bytes, bytes, format)
            val deflater = Deflater()
            try {
                deflater.setInput(bytes)
                deflater.finish()
                // Stop as soon as the stream cannot beat the original.
                val buffer = ByteArray(bytes.size)
                var size = 0
                while (!deflater.finished() && size < buffer.size) {
                    val count = deflater.deflate(buffer, size, buffer.size - size)
                    if (count == 0) break
                    size += count
                }
                val stored = if (deflater.finished() && size < bytes.size) buffer.copyOf(size) else bytes
                return PreparedPayload(bytes, stored, format)
            } finally {
                deflater.end()
            }
        }

        /** Restore one checked frame or snapshot. Never guess compression from the data. */
        fun restore(stored: ByteArray, format: Int, compressed: Boolean): PreparedPayload {
            if (stored.size > ColorCode.capacity(129, format)) throw CodeException("Invalid stored size")
            if (!compressed) return PreparedPayload(stored, stored, format)
            if (format != ColorCode.SEVEN_COLOR_VERSION) throw CodeException("Invalid compression flag")
            val inflater = Inflater()
            try {
                inflater.setInput(stored)
                val buffer = ByteArray(MAX_INPUT_BYTES + 1)
                var size = 0
                while (!inflater.finished()) {
                    val count = inflater.inflate(buffer, size, buffer.size - size)
                    if (count == 0 && !inflater.finished()) throw CodeException("Incomplete compressed payload")
                    size += count
                    if (size > MAX_INPUT_BYTES) throw CodeException("Expanded payload exceeds $MAX_INPUT_BYTES bytes")
                }
                if (inflater.remaining != 0 || size <= stored.size) throw CodeException("Invalid compressed length")
                return PreparedPayload(buffer.copyOf(size), stored, format)
            } catch (_: DataFormatException) {
                throw CodeException("Invalid compressed payload")
            } finally {
                inflater.end()
            }
        }
    }
}
