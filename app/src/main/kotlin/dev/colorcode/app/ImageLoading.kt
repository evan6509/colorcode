package dev.colorcode.app

import dev.colorcode.core.CodeException

/** Decode includes encoded-input reading and bounds inspection.
 * Keep allocation recovery local to image loading; unrelated VM errors must escape. */
internal fun <B, T> loadImage(decode: () -> B, recycle: (B) -> Unit, read: (B) -> T): T = try {
    val bitmap = decode()
    try { read(bitmap) } finally { recycle(bitmap) }
} catch (_: OutOfMemoryError) {
    throw IllegalStateException("Insufficient memory to load image")
}

/** Decoder subsampling to try in order: at most about 2048 pixels a side, then the next size up
 * when the reader accepts it and [availableBytes] covers its pixels and finder scratch. */
internal fun imageSamples(width: Int, height: Int, availableBytes: Long): List<Int> {
    val longest = maxOf(width, height)
    var sample = 1
    while (longest / sample > 2048) sample *= 2
    if (sample == 1) return listOf(1)
    val finer = sample / 2
    val pixels = (width.toLong() / finer + 1) * (height / finer + 1)
    val fits = (longest + finer - 1) / finer <= 4096 && pixels * 6 <= availableBytes
    return if (fits) listOf(sample, finer) else listOf(sample)
}

/** Move to the next size only when no code was readable, and report the first failure if none is. */
internal fun <T> readAtSamples(samples: List<Int>, read: (Int) -> T): T {
    var first: CodeException? = null
    for (sample in samples) try { return read(sample) } catch (e: RuntimeException) {
        if (first == null) first = e as? CodeException ?: throw e
    }
    throw first ?: IllegalArgumentException("No image sizes")
}
