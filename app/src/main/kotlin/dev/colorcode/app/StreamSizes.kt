package dev.colorcode.app

/**
 * Preview or live-reading size as width to height, landscape. Every camera level supports a preview, a YUV and a
 * full JPEG stream together when the first two are no larger than the display or 1080p, whichever is smaller.
 * Prefers the photo's shape, so all three show the same scene, then widths near 1280. Null if none fits.
 */
internal fun streamSize(sizes: List<Pair<Int, Int>>, aspect: Double, displayWidth: Int, displayHeight: Int): Pair<Int, Int>? {
    val width = minOf(1920, maxOf(displayWidth, displayHeight))
    val height = minOf(1080, minOf(displayWidth, displayHeight))
    return sizes.filter { it.first <= width && it.second <= height }
        .minByOrNull { kotlin.math.abs(it.first.toDouble() / it.second - aspect) + kotlin.math.abs(it.first - 1280) / 5000.0 }
}
