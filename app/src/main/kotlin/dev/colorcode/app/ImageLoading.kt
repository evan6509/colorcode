package dev.colorcode.app

/** Decode includes encoded-input reading and bounds inspection.
 * Keep allocation recovery local to image loading; unrelated VM errors must escape. */
internal fun <B, T> loadImage(decode: () -> B, recycle: (B) -> Unit, read: (B) -> T): T = try {
    val bitmap = decode()
    try { read(bitmap) } finally { recycle(bitmap) }
} catch (_: OutOfMemoryError) {
    throw IllegalStateException("Insufficient memory to load image")
}
