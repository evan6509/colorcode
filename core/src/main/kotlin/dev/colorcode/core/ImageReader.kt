package dev.colorcode.core

import kotlin.math.*

/** Bounded, dependency-free finder detector and projective sampler, shared by Android and JVM. */
internal object ImageReader {
    internal data class Point(val x: Double, val y: Double)
    internal data class Finder(var x: Double, var y: Double, var unit: Double, var hits: Int)

    private const val FALLBACK_BUDGET = 17L * 1024 * 1024

    // Includes all primitive array payloads, plus conservative array-header allowance.
    internal fun finderScratchBytes(width: Int, height: Int, radius: Int): Long {
        require(width in 1..4096 && height in 1..4096 && radius in 1..2)
        return width.toLong() * height + width.toLong() * (2 * radius + 2) * 4 + 1024
    }

    fun decode(image: Raster): Decoded = decode(image, FALLBACK_BUDGET)

    internal fun decode(image: Raster, fallbackBudget: Long): Decoded = memoryGuard {
        decodeBounded(image, fallbackBudget)
    }

    /** One detector pass, plain and then relit. [scratch] holds at least one byte per pixel unless [pass] is 0. */
    internal fun decodeFrame(image: Raster, pass: Int, scratch: ByteArray, stopped: () -> Boolean): Decoded = memoryGuard {
        decodeBounded(image, FALLBACK_BUDGET, listOf(pass, pass + 3), exact = false, scratch, stopped)
    }

    internal fun <T> memoryGuard(block: () -> T): T = try {
        block()
    } catch (_: OutOfMemoryError) {
        // An allocation can still fail under process pressure despite the fixed budget.
        throw CodeException("Insufficient memory to decode image")
    }

    private fun decodeBounded(image: Raster, fallbackBudget: Long, attempts: Iterable<Int> = 0..5, exact: Boolean = true,
                              scratch: ByteArray? = null, stopped: () -> Boolean = { false }): Decoded {
        if (image.width !in 1..4096 || image.height !in 1..4096 ||
            image.width.toLong() * image.height != image.pixels.size.toLong())
            throw CodeException("Invalid raster bounds (maximum 4096 × 4096)")
        var closest: CodeException? = null
        var interpolate = false
        var relight = false
        fun attempt(grid: Int, map: (Double, Double) -> Point): Decoded? {
            for (version in 1..3) {
                try { return sample(image, grid, version, map, interpolate, relight) } catch (e: CodeException) {
                    if (e.stage > (closest?.stage ?: CodeException.Stage.SEARCH)) closest = e
                }
            }
            return null
        }
        // Exact exports take this inexpensive path, including quarter turns and reflections.
        if (exact && image.width == image.height) for (grid in ColorCode.grids) {
            val unit = image.width.toDouble() / (grid + 8)
            for (mirror in listOf(false, true)) for (turn in 0..3) {
                val result = attempt(grid) { gx, gy ->
                    var x = (gx + 4) * unit
                    var y = (gy + 4) * unit
                    if (mirror) x = image.width - x
                    repeat(turn) { val old = x; x = image.width - y; y = old }
                    Point(x, y)
                }
                if (result != null) return result
            }
        }
        // Keep the original detector first. Screen raster/moire can fragment dark
        // finder runs; two fixed filter sizes also use phase-aware sampling.
        // Passes 3-5 repeat the same geometry, correcting for dim, tinted or uneven light.
        var fallbackLuminance = scratch
        val located = arrayOfNulls<List<Finder>>(3)
        for (attempt in attempts) {
            val pass = attempt % 3
            interpolate = pass != 0
            relight = attempt >= 3
            val radius = if (pass == 1) 2 else 1
            if (interpolate && finderScratchBytes(image.width, image.height, radius) > fallbackBudget)
                throw CodeException("Finder fallback resource limit exceeded")
            val finders = located[pass] ?: (if (interpolate) {
                val buffer = fallbackLuminance ?: ByteArray(image.pixels.size).also { fallbackLuminance = it }
                finderImage(image, radius, buffer)
                locateFiltered(image, buffer, radius)
            } else locate(image))
                .sortedByDescending { it.hits }.take(10).also { located[pass] = it }
            // Four corner finders allow a true projective transform, not just an affine estimate.
            for (a in 0 until finders.size - 3) for (b in a + 1 until finders.size - 2)
                for (c in b + 1 until finders.size - 1) for (d in c + 1 until finders.size) {
                    if (stopped()) throw CodeException("Stopped")
                    val group = listOf(finders[a], finders[b], finders[c], finders[d])
                    val cx = group.sumOf { it.x } / 4; val cy = group.sumOf { it.y } / 4
                    val corners = group.sortedBy { atan2(it.y - cy, it.x - cx) }
                    val ordered = corners.map { Point(it.x, it.y) }
                    if (!convex(ordered)) continue
                    val edges = DoubleArray(4) { i -> distance(ordered[i], ordered[(i + 1) % 4]) }
                    val span = edges.average()
                    for (grid in ColorCode.grids) {
                        // With strong perspective the far two finders can both be too
                        // small for the mean pitch. Check against their adjacent sides.
                        val expectedUnit = span / (grid - 7)
                        if (corners.any { it.unit / expectedUnit !in 0.55..1.8 } && corners.indices.any { i ->
                            val local = (edges[i] + edges[(i + 3) % 4]) / (2 * (grid - 7))
                            corners[i].unit / local !in 0.55..1.8
                        }) continue
                        for (mirror in listOf(false, true)) for (turn in 0..3) {
                            val points = List(4) { ordered[((if (mirror) -it else it) + turn + 8) % 4] }
                            val h = homography(grid, points) ?: continue
                            val result = attempt(grid) { x, y -> project(h, x, y) }
                            if (result != null) return result
                        }
                    }
                }
        }
        val reason = closest
        throw CodeException(when (reason?.stage) {
            CodeException.Stage.VERSION -> "This ColorCode needs a newer version of the app. (${reason.message})"
            CodeException.Stage.DATA -> "Found a ColorCode, but too much of it is damaged or blurred to read. Hold steady and move closer. (${reason.message})"
            CodeException.Stage.COLOR -> "Found a ColorCode, but its colors are unclear. Use brighter, even light. (${reason.message})"
            else -> "No valid ColorCode found. Keep all four markers visible, sharp and in color."
        })
    }

    internal fun sample(image: Raster, grid: Int, formatVersion: Int, map: (Double, Double) -> Point, interpolate: Boolean,
                        relight: Boolean = false): Decoded {
        val layout = Layout.of(grid, formatVersion)
        var light: Light? = null
        fun color(x: Double, y: Double, dataTile: Boolean = false): Int {
            var r = 0; var g = 0; var b = 0
            for ((dx, dy) in if (dataTile) tileOffsets else offsets) {
                val p = map(x + dx, y + dy)
                if (!p.x.isFinite() || !p.y.isFinite() || p.x < 0 || p.y < 0 || p.x >= image.width || p.y >= image.height)
                    throw CodeException("Symbol extends outside image")
                val pixel = if (interpolate) bilinear(image, p) else image.pixels[p.y.toInt() * image.width + p.x.toInt()]
                if (pixel ushr 24 < 240) throw CodeException("Transparent symbol pixels are unsupported")
                r += pixel shr 16 and 255; g += pixel shr 8 and 255; b += pixel and 255
            }
            val average = (0xff shl 24) or ((r / 5) shl 16) or ((g / 5) shl 8) or (b / 5)
            return light?.correct(average, x, y) ?: average
        }
        if (relight) light = Light(grid) { x, y -> color(x, y) }
        // Black and white tolerate a color cast here, relative to this symbol's own finder.
        val sevenColor = formatVersion == ColorCode.SEVEN_COLOR_VERSION
        if (sevenColor) {
            val black = color(3.5, 3.5); val white = color(1.5, 1.5)
            for (row in 0..2) for (bit in 0..31) {
                val p = color(9.5 + bit, 1.5 + row)
                val luma = ((p shr 16 and 255) * 3 + (p shr 8 and 255) * 6 + (p and 255)) / 10
                val valid = if (Layout.BOOTSTRAP ushr (31 - bit) and 1 == 1) luma <= 100 && chromaDistance(p, black) <= 2500
                    else luma >= 155 && chromaDistance(p, white) <= 2500
                if (!valid) throw CodeException("No seven-color version marker")
            }
        }
        // Every black/white structural module is checked. RS protects data, not the finders.
        for (pos in layout.fixed.indices) if (layout.fixed[pos] in 4..5) {
            val p = color(pos % grid + 0.5, pos / grid + 0.5)
            val luma = ((p shr 16 and 255) * 3 + (p shr 8 and 255) * 6 + (p and 255)) / 10
            if ((layout.fixed[pos] == 4 && luma > 100) || (layout.fixed[pos] == 5 && luma < 155))
                throw CodeException("Finder, separator or timing pattern damaged")
        }
        fun unclear(message: String): Nothing = throw CodeException(message, CodeException.Stage.COLOR)
        val calibration = IntArray(layout.dataColors.size) { c -> color(11.0 + 4 * c, grid - 2.0) }
        for ((i, p) in calibration.withIndex()) if (layout.dataColors[i] !in 4..5) {
            val components = intArrayOf(p shr 16 and 255, p shr 8 and 255, p and 255)
            if (components.max() - components.min() < 35) unclear("Color information missing")
        }
        for (a in calibration.indices) for (b in a + 1 until calibration.size) if (colorDistance(calibration[a], calibration[b]) < 2500)
            unclear("Calibration colors are indistinguishable")
        val palette = SquareRenderer.palette(formatVersion)
        for (i in calibration.indices) if (colorDistance(calibration[i], palette[layout.dataColors[i]]) > 15000)
            unclear("Unsupported color appearance or excessive color cast")
        val cells = IntArray(grid * grid)
        val samples = IntArray(grid * grid)
        for (pos in layout.positions) {
            val p = color(pos % grid + 0.5, pos / grid + 0.5, dataTile = sevenColor)
            samples[pos] = p
            cells[pos] = layout.dataColors[calibration.indices.minBy { colorDistance(p, calibration[it]) }]
        }
        fun read() = try { ColorCode.decodeCells(grid, cells, formatVersion) } catch (e: CodeException) {
            throw if (e.stage == CodeException.Stage.VERSION) e else CodeException(e.message!!, CodeException.Stage.DATA)
        }
        val failure = try { return read() } catch (e: CodeException) { e }
        if (sevenColor) {
            // Fine tiles can lose brightness and chroma relative to the solid swatches.
            val classifier = TileClassifier(calibration)
            for (pos in layout.positions) cells[pos] = classifier.nearest(samples[pos])
            try { return read() } catch (e: CodeException) {
                if (e.stage == CodeException.Stage.VERSION || !refineTiles(layout, cells, samples)) throw e
            }
        } else {
            if (failure.stage == CodeException.Stage.VERSION) throw failure
            // White reflections shift RGB toward white but preserve the direction
            // of (red - green, blue - green). Neither legacy palette has neutral data.
            fun red(p: Int) = (p ushr 16 and 255) - (p ushr 8 and 255)
            fun blue(p: Int) = (p and 255) - (p ushr 8 and 255)
            val directions = calibration.map { p ->
                val length = hypot(red(p).toDouble(), blue(p).toDouble())
                Point(red(p) / length, blue(p) / length)
            }
            var changed = false
            for (pos in layout.positions) {
                val r = red(samples[pos])
                val b = blue(samples[pos])
                if (r == 0 && b == 0) continue
                val best = directions.indices.maxBy { r * directions[it].x + b * directions[it].y }
                val value = layout.dataColors[best]
                if (cells[pos] != value) changed = true
                cells[pos] = value
            }
            if (!changed) throw failure
        }
        // Each alternative classification must pass exactly the same frame checks.
        return read()
    }

    // Blur mixes each small tile with its gray border. Measure the resulting
    // colors from the chroma labels, then make one nearest-centroid assignment.
    private fun refineTiles(layout: Layout, cells: IntArray, samples: IntArray): Boolean {
        fun sum(p: Int) = (p ushr 16 and 255) + (p ushr 8 and 255) + (p and 255)
        val midpoint = layout.positions.sumOf { sum(samples[it]) } / layout.positions.size
        val count = IntArray(7)
        val red = IntArray(7); val green = IntArray(7); val blue = IntArray(7)
        for (pos in layout.positions) {
            val p = samples[pos]
            // A blurred black tile can be closer to the white swatch than to black.
            val id = if (cells[pos] !in 4..5) cells[pos] else if (sum(p) < midpoint) 4 else 5
            count[id]++
            red[id] += p ushr 16 and 255
            green[id] += p ushr 8 and 255
            blue[id] += p and 255
        }
        if (count.any { it < layout.positions.size / 100 }) return false
        val palette = IntArray(7) { i ->
            (red[i] / count[i] shl 16) or (green[i] / count[i] shl 8) or (blue[i] / count[i])
        }
        var changed = false
        for (pos in layout.positions) {
            val id = palette.indices.minBy { colorDistance(samples[pos], palette[it]) }
            if (cells[pos] != id) changed = true
            cells[pos] = id
        }
        return changed
    }

    /** Black and white measured at each corner finder, interpolated across the symbol to undo its lighting. */
    private class Light(private val grid: Int, color: (Double, Double) -> Int) {
        // Per channel, corners in row-major order: top left, top right, bottom left, bottom right.
        private val black = Array(3) { DoubleArray(4) }
        private val white = Array(3) { DoubleArray(4) }

        init {
            for (corner in 0..3) {
                val x = if (corner % 2 == 0) 3.5 else grid - 3.5
                val y = if (corner < 2) 3.5 else grid - 3.5
                val dark = color(x, y)
                val ring = listOf(color(x - 2, y - 2), color(x + 2, y - 2), color(x - 2, y + 2), color(x + 2, y + 2))
                for (c in 0..2) {
                    black[c][corner] = channel(dark, c).toDouble()
                    white[c][corner] = ring.sumOf { channel(it, c) } / 4.0
                    // Lighting dims white. A raised black or no contrast is something else.
                    if (black[c][corner] > 100 || white[c][corner] - black[c][corner] < 50)
                        throw CodeException("Finder contrast is too low")
                }
            }
        }

        private fun channel(pixel: Int, c: Int) = pixel ushr (16 - 8 * c) and 255

        fun correct(pixel: Int, x: Double, y: Double): Int {
            val u = ((x - 3.5) / (grid - 7)).coerceIn(0.0, 1.0)
            val v = ((y - 3.5) / (grid - 7)).coerceIn(0.0, 1.0)
            fun at(corners: DoubleArray) = (1 - v) * ((1 - u) * corners[0] + u * corners[1]) +
                v * ((1 - u) * corners[2] + u * corners[3])
            var result = 0xff
            for (c in 0..2) {
                val low = at(black[c])
                val value = ((channel(pixel, c) - low) * 255 / (at(white[c]) - low)).roundToInt().coerceIn(0, 255)
                result = (result shl 8) or value
            }
            return result
        }
    }

    private val offsets = arrayOf(0.0 to 0.0, -0.16 to 0.0, 0.16 to 0.0, 0.0 to -0.16, 0.0 to 0.16)
    // Stay inside the seven-color tile's neutral border, including its blurred edge.
    private val tileOffsets = arrayOf(0.0 to 0.0, -0.10 to 0.0, 0.10 to 0.0, 0.0 to -0.10, 0.0 to 0.10)
    private fun colorDistance(a: Int, b: Int): Int {
        val r = (a shr 16 and 255) - (b shr 16 and 255)
        val g = (a shr 8 and 255) - (b shr 8 and 255)
        val bl = (a and 255) - (b and 255)
        return r * r + g * g + bl * bl
    }
    /** Color difference ignoring a common brightness offset. */
    private fun chromaDistance(a: Int, b: Int): Double {
        val delta = DoubleArray(3) { i -> ((a ushr (16 - i * 8) and 255) - (b ushr (16 - i * 8) and 255)).toDouble() }
        val mean = delta.average()
        return delta.sumOf { (it - mean) * (it - mean) }
    }

    private class TileClassifier(private val calibration: IntArray) {
        private val black = channels(calibration[4])
        private val white = channels(calibration[5])
        private val blackMean = black.average()
        private val whiteMean = white.average()
        private val vectors = Array(calibration.size) { chroma(calibration[it]) }

        private fun channels(p: Int) = DoubleArray(3) { (p ushr (16 - it * 8) and 255).toDouble() }
        private fun chroma(p: Int): DoubleArray {
            val values = channels(p)
            val t = ((values.average() - blackMean) / (whiteMean - blackMean)).coerceIn(0.0, 1.0)
            val centered = DoubleArray(3) { values[it] - (black[it] + t * (white[it] - black[it])) }
            val mean = centered.average()
            return DoubleArray(3) { centered[it] - mean }
        }

        fun nearest(p: Int): Int {
            val observed = chroma(p)
            var best = if (colorDistance(p, calibration[4]) < colorDistance(p, calibration[5])) 4 else 5
            var score = observed.sumOf { it * it }
            for (id in calibration.indices) if (id !in 4..5) {
                val reference = vectors[id]
                val norm = reference.sumOf { it * it }
                if (norm < 1.0) continue
                val gain = (observed.indices.sumOf { observed[it] * reference[it] } / norm).coerceIn(0.35, 1.5)
                val error = observed.indices.sumOf { val d = observed[it] - gain * reference[it]; d * d }
                if (error < score) { score = error; best = id }
            }
            return best
        }
    }

    private fun locateFiltered(image: Raster, luminance: ByteArray, radius: Int): List<Finder> {
        val normal = locate(image, luminance)
        if (radius != 1) return normal

        // A finder has a three-module dark center. A few accidental scanline hits
        // elsewhere shouldn't prevent a retry when one side is in shadow.
        val step = scanStep(image)
        if (normal.count { it.hits * step >= 1.5 * it.unit } >= 4) return normal

        // A single global peak can leave the two dim white rings below the cutoff.
        // Measure local white on a coarse grid, then threshold the active part of
        // the existing 3x3 buffer in place. All samples still come from original RGB.
        val blockWidth = (image.width + 7) / 8
        val blockHeight = (image.height + 7) / 8
        var changed = false
        for (top in 0 until image.height step blockHeight) for (left in 0 until image.width step blockWidth) {
            val bottom = minOf(top + blockHeight, image.height)
            val right = minOf(left + blockWidth, image.width)
            var peak = 0
            for (y in top until bottom step maxOf(1, blockHeight / 16)) {
                for (x in left until right step maxOf(1, blockWidth / 16))
                    peak = maxOf(peak, luminance[y * image.width + x].toInt() and 255)
            }
            val threshold = peak * 2 / 5
            if (peak < 50 || threshold >= 100) continue
            changed = true
            for (y in top until bottom) for (i in y * image.width + left until y * image.width + right)
                luminance[i] = if ((luminance[i].toInt() and 255) < threshold) 0 else -1
        }
        if (!changed) return normal
        val adaptive = locate(image, luminance)
        return if (adaptive.size < 4) normal else adaptive
    }

    private fun dark(image: Raster, index: Int, luminance: ByteArray?): Boolean {
        if (luminance != null) return (luminance[index].toInt() and 255) < 100
        val pixel = image.pixels[index]
        return ((pixel shr 16 and 255) * 3 + (pixel shr 8 and 255) * 6 + (pixel and 255)) < 1000
    }

    // Pixel centers are at n + 0.5. Interpolate original RGB, never the
    // filtered luminance: filtering would mix neighboring data colors.
    private fun bilinear(image: Raster, p: Point): Int {
        val sx = (p.x - 0.5).coerceIn(0.0, image.width - 1.0)
        val sy = (p.y - 0.5).coerceIn(0.0, image.height - 1.0)
        val x = sx.toInt(); val y = sy.toInt()
        val nx = minOf(x + 1, image.width - 1); val ny = minOf(y + 1, image.height - 1)
        val fx = sx - x; val fy = sy - y
        // Preserve the nearest-path alpha contract for every nonzero contributor;
        // averaging alpha can hide a fully transparent source pixel at a small weight.
        fun opaque(xx: Int, yy: Int, weight: Double) {
            if (weight > 0.0 && image.pixels[yy * image.width + xx] ushr 24 < 240)
                throw CodeException("Transparent symbol pixels are unsupported")
        }
        opaque(x, y, (1 - fx) * (1 - fy)); opaque(nx, y, fx * (1 - fy))
        opaque(x, ny, (1 - fx) * fy); opaque(nx, ny, fx * fy)
        var result = 0xff000000.toInt()
        for (shift in intArrayOf(16, 8, 0)) {
            fun c(xx: Int, yy: Int) = (image.pixels[yy * image.width + xx] ushr shift and 255).toDouble()
            val value = ((1 - fy) * ((1 - fx) * c(x, y) + fx * c(nx, y)) +
                fy * ((1 - fx) * c(x, ny) + fx * c(nx, ny))).roundToInt()
            result = result or (value shl shift)
        }
        return result
    }

    /** Exact separable box filter: one byte/pixel plus a bounded rolling row window. */
    internal fun finderImage(image: Raster, radius: Int, pixels: ByteArray = ByteArray(image.pixels.size)): ByteArray {
        val width = image.width; val height = image.height
        val window = 2 * radius + 1
        val horizontal = IntArray(width * window)
        val sums = IntArray(width)
        fun addRow(y: Int) {
            val base = y % window * width
            fun luma(x: Int): Int {
                val p = image.pixels[y * width + x]
                return ((p ushr 16 and 255) * 3 + (p ushr 8 and 255) * 6 + (p and 255)) / 10
            }
            var sum = (0..minOf(radius, width - 1)).sumOf { luma(it) }
            for (x in 0 until width) {
                horizontal[base + x] = sum
                sums[x] += sum
                if (x >= radius) sum -= luma(x - radius)
                if (x + radius + 1 < width) sum += luma(x + radius + 1)
            }
        }
        for (y in 0..minOf(radius, height - 1)) addRow(y)
        for (y in 0 until height) {
            val rows = minOf(height - 1, y + radius) - maxOf(0, y - radius) + 1
            for (x in 0 until width) {
                val columns = minOf(width - 1, x + radius) - maxOf(0, x - radius) + 1
                pixels[y * width + x] = (sums[x] / (columns * rows)).toByte()
            }
            if (y >= radius) {
                val base = (y - radius) % window * width
                for (x in 0 until width) sums[x] -= horizontal[base + x]
            }
            if (y + radius + 1 < height) addRow(y + radius + 1)
        }
        return pixels
    }

    private fun scanStep(image: Raster) = maxOf(1, minOf(image.width, image.height) / 900)

    internal fun locate(image: Raster, luminance: ByteArray? = null): List<Finder> {
        val found = mutableListOf<Finder>()
        val step = scanStep(image)
        // Only the last five runs ending in black can match a finder. Stream
        // them instead of boxing every run in a row (especially costly on noise).
        val run = IntArray(5)
        for (y in 0 until image.height step step) {
            var count = 0
            var start = 0
            var state = dark(image, y * image.width, luminance)
            for (x in 1..image.width) {
                val next = x < image.width && dark(image, y * image.width + x, luminance)
                if (x < image.width && next == state) continue
                run[0] = run[1]; run[1] = run[2]; run[2] = run[3]; run[3] = run[4]
                run[4] = x - start
                count++
                start = x
                val endedBlack = state
                state = next
                if (!endedBlack || count < 5 || !ratio(run)) continue
                val unit = run.sum() / 7.0
                val centerX = x - run[4] - run[3] - run[2] / 2.0
                val vertical = vertical(image, centerX.toInt(), y, unit, luminance) ?: continue
                val centerY = vertical.first
                val estimate = (unit + vertical.second) / 2
                val existing = found.firstOrNull { hypot(it.x - centerX, it.y - centerY) < maxOf(it.unit, estimate) * 2 }
                if (existing == null) found.add(Finder(centerX, centerY, estimate, 1)) else {
                    existing.x = (existing.x * existing.hits + centerX) / (existing.hits + 1)
                    existing.y = (existing.y * existing.hits + centerY) / (existing.hits + 1)
                    existing.unit = (existing.unit * existing.hits + estimate) / (existing.hits + 1)
                    existing.hits++
                }
                // Bound work on adversarial images full of finder-like stripes.
                if (found.size > 128) return emptyList()
            }
        }
        return found.filter { it.hits >= 2 }
    }

    private fun ratio(run: IntArray): Boolean {
        val unit = run.sum() / 7.0
        if (unit < 1) return false
        return run.indices.all { abs(run[it] - unit * if (it == 2) 3 else 1) <= unit * if (it == 2) 1.1 else 0.65 }
    }
    private fun vertical(im: Raster, x: Int, y: Int, unit: Double, luminance: ByteArray?): Pair<Double, Double>? {
        if (x !in 0 until im.width) return null
        fun at(row: Int) = dark(im, row * im.width + x, luminance)
        if (!at(y)) return null
        val run = IntArray(5)
        var top = y
        while (top >= 0 && at(top) && run[2] < unit * 5) { run[2]++; top-- }
        var bottom = y + 1
        while (bottom < im.height && at(bottom) && run[2] < unit * 5) { run[2]++; bottom++ }
        val center = (top + 1 + bottom) / 2.0
        while (top >= 0 && !at(top) && run[1] < unit * 3) { run[1]++; top-- }
        while (top >= 0 && at(top) && run[0] < unit * 3) { run[0]++; top-- }
        while (bottom < im.height && !at(bottom) && run[3] < unit * 3) { run[3]++; bottom++ }
        while (bottom < im.height && at(bottom) && run[4] < unit * 3) { run[4]++; bottom++ }
        return if (ratio(run) && abs(run.sum() / 7.0 - unit) <= unit * 0.65) center to (run.sum() / 7.0) else null
    }

    private fun distance(a: Point, b: Point) = hypot(a.x - b.x, a.y - b.y)
    private fun convex(p: List<Point>): Boolean {
        val cross = p.indices.map { i ->
            val a = p[i]; val b = p[(i + 1) % 4]; val c = p[(i + 2) % 4]
            (b.x - a.x) * (c.y - b.y) - (b.y - a.y) * (c.x - b.x)
        }
        return cross.all { it > 100 } || cross.all { it < -100 }
    }
    private fun homography(grid: Int, points: List<Point>): DoubleArray? {
        val lo = 3.5; val hi = grid - 3.5
        val source = listOf(Point(lo, lo), Point(hi, lo), Point(hi, hi), Point(lo, hi))
        val m = Array(8) { DoubleArray(9) }
        for (i in 0..3) {
            val x = source[i].x; val y = source[i].y
            val u = points[i].x; val v = points[i].y
            m[2 * i] = doubleArrayOf(x, y, 1.0, 0.0, 0.0, 0.0, -u * x, -u * y, u)
            m[2 * i + 1] = doubleArrayOf(0.0, 0.0, 0.0, x, y, 1.0, -v * x, -v * y, v)
        }
        for (col in 0..7) {
            val pivot = (col..7).maxBy { abs(m[it][col]) }
            if (abs(m[pivot][col]) < 1e-9) return null
            val tmp = m[col]; m[col] = m[pivot]; m[pivot] = tmp
            val factor = m[col][col]
            for (j in col..8) m[col][j] /= factor
            for (row in 0..7) if (row != col) {
                val f = m[row][col]
                for (j in col..8) m[row][j] -= f * m[col][j]
            }
        }
        return DoubleArray(8) { m[it][8] }
    }
    private fun project(h: DoubleArray, x: Double, y: Double): Point {
        val d = h[6] * x + h[7] * y + 1
        return Point((h[0] * x + h[1] * y + h[2]) / d, (h[3] * x + h[4] * y + h[5]) / d)
    }
}
