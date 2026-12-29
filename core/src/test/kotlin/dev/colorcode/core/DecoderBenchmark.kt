package dev.colorcode.core

import java.awt.image.ConvolveOp
import java.awt.image.Kernel
import java.io.File
import java.util.Random
import javax.imageio.ImageIO
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.roundToInt

/** Host-only, paired trials. No hint about the expected symbol is passed to the reader. */
internal data class Target(val format: Int, val grid: Int, val bytes: ByteArray) {
    fun matches(read: Decoded) = read.formatVersion == format && read.grid == grid &&
        read.appearanceVersion == ColorCode.appearance(format) && read.bytes.contentEquals(bytes)
}

internal class Results(private val timed: Boolean = false) {
    private val timings = mutableListOf<String>()
    private val rows = mutableListOf<String>()
    private val counts = linkedMapOf<String, MutableList<String>>()

    private fun decode(image: Raster) = try {
        ColorCode.decode(image)
    } catch (e: CodeException) {
        if (e.message == "Insufficient memory to decode image") throw e
        null
    }

    fun score(id: String, effect: String, severity: String, image: Raster, expected: Target?) {
        val key = "$id,$effect,$severity"
        val fingerprint = if (timed) "," + inputHash(image, expected) else ""
        val start = System.nanoTime()
        val read = decode(image)
        val first = System.nanoTime() - start
        if (timed) {
            fun repeatRead(): Long {
                val before = System.nanoTime()
                val again = decode(image)
                val elapsed = System.nanoTime() - before
                check(if (read == null) again == null else again != null &&
                    read.formatVersion == again.formatVersion && read.appearanceVersion == again.appearanceVersion &&
                    read.grid == again.grid && read.correctedBytes == again.correctedBytes && read.bytes.contentEquals(again.bytes)) {
                    "Inconsistent reads for $key"
                }
                return elapsed
            }
            timings.add("$key$fingerprint,$first,${repeatRead()},${repeatRead()}")
        }
        val result = when {
            read == null && expected == null -> "expected-rejection"
            read == null -> "miss"
            expected == null -> "false-accept"
            expected.matches(read) -> "exact"
            else -> "wrong"
        }
        counts.getOrPut("$effect/$severity") { mutableListOf() }.add(result)
        rows.add(listOf(id, effect, severity, expected?.format, expected?.grid, expected?.bytes?.size,
            result, read?.correctedBytes).joinToString(",") { it?.toString() ?: "" } + fingerprint)
    }

    fun report(source: String) {
        require(rows.isNotEmpty()) { "No cases" }
        val file = File("build/reports/decoder/$source.csv")
        file.parentFile.mkdirs()
        file.printWriter().use { out ->
            out.println("case,effect,severity,format,grid,bytes,result,correctedBytes" + if (timed) ",sha256" else "")
            rows.forEach(out::println)
        }
        if (timed) File(file.parentFile, "$source-time.csv").printWriter().use { out ->
            out.println("case,effect,severity,sha256,ns1,ns2,ns3")
            timings.forEach(out::println)
        }
        println("$source (${rows.size} cases) in $file")
        println("effect/severity  exact/positive  miss  wrong  rejected/negative")
        for ((group, results) in counts) {
            fun count(label: String) = results.count { it == label }
            val rejected = count("expected-rejection")
            val negatives = rejected + count("false-accept")
            println("$group  ${count("exact")}/${results.size - negatives}  ${count("miss")}  ${count("wrong")}  $rejected/$negatives")
        }
        check(counts.values.none { "wrong" in it || "false-accept" in it }) { "Wrong decode or unexpected acceptance" }
        check("miss" !in counts["control/clean"].orEmpty()) { "Clean control failed" }
    }
}

internal fun blur(image: Raster, sigma: Double): Raster {
    val radius = ceil(3 * sigma).toInt()
    val weights = DoubleArray(2 * radius + 1) { exp(-0.5 * (it - radius) * (it - radius) / (sigma * sigma)) }
    val sum = weights.sum()
    val kernel = FloatArray(weights.size) { (weights[it] / sum).toFloat() }
    fun filter(w: Int, h: Int) = ConvolveOp(Kernel(w, h, kernel), ConvolveOp.EDGE_NO_OP, null)
    val horizontal = filter(kernel.size, 1).filter(TestImages.buffered(image), null)
    return TestImages.raster(filter(1, kernel.size).filter(horizontal, null))
}

internal fun light(image: Raster, gain: Double, noise: Int, seed: Long): Raster {
    val random = Random(seed)
    return image.copy(pixels = IntArray(image.pixels.size) { i ->
        val exposure = gain * (1 - 0.20 * (i % image.width) / image.width - 0.10 * (i / image.width) / image.height)
        fun channel(shift: Int, tint: Double): Int {
            val value = (image.pixels[i] ushr shift and 255) * exposure * tint
            return (value.roundToInt() + random.nextInt(2 * noise + 1) - noise).coerceIn(0, 255)
        }
        (255 shl 24) or (channel(16, 1.0) shl 16) or (channel(8, 0.95) shl 8) or channel(0, 0.85)
    })
}

/** Approximate ink spread into neighboring pixels and the smaller color range on paper. */
internal fun printOnPaper(source: Raster, spread: Double): Raster {
    val w = source.width
    return source.copy(pixels = IntArray(source.pixels.size) { i ->
        val p = source.pixels[i]
        if (i < w || i >= source.pixels.size - w || i % w == 0 || i % w == w - 1) return@IntArray p
        val gray = ((p ushr 16 and 255) + (p ushr 8 and 255) + (p and 255)) / 3.0
        fun channel(shift: Int): Int {
            fun at(j: Int) = source.pixels[j] ushr shift and 255
            val darkest = minOf(minOf(at(i - w), at(i + w)), minOf(at(i - 1), at(i + 1)), at(i))
            val ink = at(i) + spread * (darkest - at(i))
            return (22 + 0.86 * (0.8 * ink + 0.2 * gray)).roundToInt()
        }
        (255 shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    })
}

private fun simulate(results: Results) {
    for (format in 1..3) for (grid in ColorCode.grids) for ((trial, pitch) in listOf(4.0, 5.5, 7.0).withIndex()) {
        val seed = 10000L * format + 10 * grid + trial
        val bytes = ByteArray(ColorCode.capacity(grid, format)).also { Random(seed).nextBytes(it) }
        val target = Target(format, grid, bytes)
        val source = SquareRenderer.render(ColorCode.encode(bytes, grid, format))
        val side = ((grid + 8) * pitch * 1.16).roundToInt()
        val angle = listOf(-4.0, 6.0, -2.0)[trial]
        fun project(input: Raster, far: Double) = TestImages.project(input, side + 19, side, pitch, angle, far)
        val clean = project(source, 1.0)
        fun score(effect: String, level: String, image: Raster) = results.score("$seed", effect, level, image, target)
        score("control", "clean", clean)
        for ((i, level) in listOf("mild", "moderate", "severe").withIndex()) {
            score("blur", level, blur(clean, listOf(0.7, 1.4, 2.1)[i]))
            score("jpeg", level, TestImages.jpeg(clean, listOf(0.85f, 0.45f, 0.12f)[i], 1))
            score("perspective", level, project(source, listOf(0.9, 0.73, 0.55)[i]))
            score("light", level, light(clean, listOf(0.68, 0.46, 0.34)[i], 3, seed))
            val paper = printOnPaper(source, listOf(0.15, 0.35, 0.60)[i])
            val photo = blur(project(paper, listOf(0.95, 0.86, 0.75)[i]), listOf(0.5, 0.9, 1.3)[i])
            val lit = light(photo, listOf(1.0, 0.85, 0.7)[i], 2 + i, seed)
            score("print-camera", level, TestImages.jpeg(lit, listOf(0.95f, 0.8f, 0.6f)[i], 1))
        }
    }
}

private fun captures(manifest: File, results: Results) {
    val directory = manifest.absoluteFile.parentFile
    manifest.readLines().forEachIndexed { index, line ->
        if (line.isBlank() || line.startsWith("#")) return@forEachIndexed
        val fields = line.split('\t')
        require(fields.size == 6 && fields.take(2).all { it.matches(Regex("[a-zA-Z0-9_-]+")) }) {
            "Invalid capture manifest line ${index + 1}"
        }
        val (effect, level, format, grid, payload) = fields
        val expected = if (format == "reject" && grid == "-" && payload == "-") null else {
            val target = Target(format.toInt(), grid.toInt(), directory.resolve(payload).readBytes())
            // Ground truth is the original payload. A different encoder may use a different zlib level.
            val capacity = ColorCode.capacity(target.grid, target.format)
            val limit = if (target.format == ColorCode.SEVEN_COLOR_VERSION) PreparedPayload.MAX_INPUT_BYTES else capacity
            require(target.bytes.size <= limit)
            target
        }
        val image = requireNotNull(ImageIO.read(directory.resolve(fields.last())))
        require(image.width in 1..4096 && image.height in 1..4096)
        results.score("${index + 1}", effect, level, TestImages.raster(image), expected)
    }
}

fun main(args: Array<String>) {
    require(args.size <= 1) { "Expected zero arguments for simulations or one local capture manifest" }
    val results = Results()
    if (args.isEmpty()) {
        simulate(results)
        results.report("simulation")
    } else {
        captures(File(args.single()), results)
        results.report("capture")
    }
}
