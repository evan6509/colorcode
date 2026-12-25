package dev.colorcode.core

/** Five big-endian base-7 digits per 14 MSB-first bits: 2.8 bits per data cell. */
internal object Base7 {
    fun pack(bytes: ByteArray): IntArray {
        val groups = (bytes.size * 8 + 13) / 14
        val digits = IntArray(groups * 5)
        for (group in 0 until groups) {
            var value = 0
            repeat(14) { bit ->
                val index = group * 14 + bit
                value = (value shl 1) or if (index < bytes.size * 8)
                    (bytes[index / 8].toInt() ushr (7 - index % 8)) and 1 else 0
            }
            for (i in 4 downTo 0) { digits[group * 5 + i] = value % 7; value /= 7 }
        }
        return digits
    }

    fun unpack(digits: IntArray, byteCount: Int): ByteArray {
        val groups = (byteCount * 8 + 13) / 14
        if (digits.size < groups * 5 || digits.any { it !in 0..6 }) throw CodeException("Malformed base-7 stream")
        if ((groups * 5 until digits.size).any { digits[it] != 0 }) throw CodeException("Invalid symbol filler")
        val bytes = ByteArray(byteCount)
        for (group in 0 until groups) {
            var value = 0
            repeat(5) { value = value * 7 + digits[group * 5 + it] }
            // 423 of the 16807 possible words are unused. Replace a noisy invalid word
            // locally, so RS may correct its 2–3 affected bytes; never shift the stream.
            if (value >= 16384) value = 0
            repeat(14) { bit ->
                val index = group * 14 + bit
                val v = (value ushr (13 - bit)) and 1
                if (index < byteCount * 8) bytes[index / 8] = (bytes[index / 8].toInt() or (v shl (7 - index % 8))).toByte()
                else if (v != 0) throw CodeException("Invalid base-7 tail padding")
            }
        }
        return bytes
    }
}
