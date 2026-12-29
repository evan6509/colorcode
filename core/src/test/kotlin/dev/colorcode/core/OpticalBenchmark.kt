package dev.colorcode.core

import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Random
import kotlin.math.exp
import kotlin.math.roundToInt

/** Hash the actual inputs, including the expanded ground truth. Only used for synthetic data. */
internal fun inputHash(image: Raster, expected: Target?): String {
    val digest = MessageDigest.getInstance("SHA-256")
    digest.update(ByteBuffer.allocate(8).putInt(image.width).putInt(image.height).array())
    val row = ByteBuffer.allocate(4 * image.width)
    for (y in 0 until image.height) {
        row.asIntBuffer().put(image.pixels, y * image.width, image.width)
        digest.update(row.array())
    }
    expected?.let { digest.update(it.bytes) }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

// Two independent families: side lighting with different color temperatures, and
// a white reflection with a soft elliptical footprint that can obscure data.
private fun shadow(image: Raster, floor: Double, reverse: Boolean): Raster =
    image.copy(pixels = IntArray(image.pixels.size) { i ->
        val x = (i % image.width + 0.5) / image.width
        val y = (i / image.width + 0.5) / image.height
        val fraction = if (reverse) 1 - x else x
        val gain = (floor + (1 - floor) * fraction) * (1 - 0.10 * y)
        fun channel(shift: Int, tint: Double) = ((image.pixels[i] ushr shift and 255) * gain * tint).roundToInt()
        (255 shl 24) or (channel(16, 1.0) shl 16) or (channel(8, 0.98) shl 8) or channel(0, 0.87 + 0.13 * fraction)
    })

private fun glare(image: Raster, peak: Double, cx: Double, cy: Double): Raster =
    image.copy(pixels = IntArray(image.pixels.size) { i ->
        val u = ((i % image.width + 0.5) / image.width - cx) / 0.095
        val v = ((i / image.width + 0.5) / image.height - cy) / 0.055
        val mix = peak * exp(-0.5 * (u * u + v * v))
        fun channel(shift: Int) = (255 * mix + (1 - mix) * (image.pixels[i] ushr shift and 255)).roundToInt()
        (255 shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    })

private fun trial(seed: Long, format: Int, grid: Int, compressed: Boolean, pitchBand: Double, results: Results) {
    val random = Random(seed)
    val capacity = ColorCode.capacity(grid, format)
    val chunk = ByteArray(if (compressed) capacity / 3 else capacity).also(random::nextBytes)
    val bytes = if (compressed) ByteArray(PreparedPayload.MAX_INPUT_BYTES) { chunk[it % chunk.size] } else chunk
    val payload = PreparedPayload.prepare(bytes, format)
    check(payload.compressed == compressed)
    val target = Target(format, grid, bytes)
    val symbol = ColorCode.encode(payload, grid)
    val source = SquareRenderer.render(symbol)
    val pitch = pitchBand + random.nextDouble() * 0.5 - 0.25
    val angle = (if (random.nextBoolean()) 1 else -1) * (2 + random.nextDouble() * 10)
    val side = ((grid + 8) * pitch * 1.2).roundToInt()
    fun project(input: Raster, ratio: Double) = TestImages.project(input, side + 23, side, pitch, angle, ratio)
    val clean = project(source, 1.0)
    val reverse = random.nextBoolean()
    val cx = 0.35 + random.nextDouble() * 0.30
    val cy = 0.35 + random.nextDouble() * 0.30
    results.score("$seed", "control", "clean", clean, target)
    for ((i, level) in listOf("mild", "moderate", "severe").withIndex()) {
        fun score(effect: String, image: Raster) = results.score("$seed", effect, level, image, target)
        score("perspective", project(source, listOf(0.80, 0.58, 0.43)[i]))
        score("blur", blur(clean, listOf(0.8, 1.45, 2.05)[i]))
        score("shadow", shadow(clean, listOf(0.55, 0.26, 0.15)[i], reverse))
        score("glare", glare(clean, listOf(0.40, 0.68, 0.95)[i], cx, cy))
        val paper = printOnPaper(source, listOf(0.12, 0.32, 0.55)[i])
        val photo = blur(project(paper, listOf(0.96, 0.85, 0.73)[i]), listOf(0.45, 0.85, 1.25)[i])
        val lit = light(photo, listOf(0.98, 0.83, 0.70)[i], 2 + i, seed)
        score("print", TestImages.jpeg(lit, listOf(0.96f, 0.82f, 0.62f)[i], 1))
    }

    fun reject(kind: String, image: Raster) = results.score("$seed", "negative", kind, image, null)
    reject("noise", clean.copy(pixels = IntArray(clean.pixels.size) { random.nextInt() or (255 shl 24) }))
    reject("grayscale", clean.copy(pixels = IntArray(clean.pixels.size) {
        val p = clean.pixels[it]
        val luma = ((p ushr 16 and 255) * 3 + (p ushr 8 and 255) * 6 + (p and 255)) / 10
        (255 shl 24) or (luma * 0x010101)
    }))
    val layout = Layout.of(grid, format)
    val scrambled = symbol.copy(cells = symbol.cells.copyOf())
    for (pos in layout.positions) scrambled.cells[pos] = layout.dataColors[random.nextInt(layout.dataColors.size)]
    reject("scrambled", project(SquareRenderer.render(scrambled), 0.9))
    symbol.cells[0] = 5
    reject("finder", shadow(project(SquareRenderer.render(symbol), 1.0), 0.26, reverse))
    // Independent framing helper creates valid parity around a bad CRC or unsupported version.
    fun framed(input: Symbol) = TestImages.project(SquareRenderer.render(input), 431, 416, 5.0, angle, 0.92)
    reject("crc", framed(TestImages.frame(format, staleCrc = true)))
    reject("version", framed(TestImages.frame(format, format = 99)))
}

fun main(args: Array<String>) {
    val split = args.singleOrNull() ?: "tune"
    require(args.size <= 1 && split in listOf("tune", "held-out")) { "Expected tune or held-out" }
    val base = if (split == "tune") 100000L else 200000L
    val pitches = if (split == "tune") listOf(4.5, 6.5) else listOf(4.0, 5.5, 7.0)
    val results = Results(timed = true)
    // Exercise successful reads, all detectors and failures before recording wall time.
    for (format in 1..3) trial(90000L + format, format, 57, false, 5.0, Results())
    for (kind in 1..4) for (grid in ColorCode.grids) for ((i, pitch) in pitches.withIndex()) {
        trial(base + 10000 * kind + 10 * grid + i, minOf(kind, 3), grid, kind == 4, pitch, results)
    }
    results.report(split)
}
