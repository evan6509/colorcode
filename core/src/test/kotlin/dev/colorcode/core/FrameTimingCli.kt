package dev.colorcode.core

import java.util.Random

/** Times live reading of simulated 1280 × 960 preview frames on this computer. Says nothing about a phone's speed. */
fun main() {
    val width = 1280; val height = 960
    fun noisy(image: Raster, seed: Long) = Random(seed).let { random ->
        Raster(image.width, image.height, IntArray(image.pixels.size) { i ->
            var pixel = 255
            for (shift in listOf(16, 8, 0)) pixel = (pixel shl 8) or
                ((image.pixels[i] ushr shift and 255) + (random.nextGaussian() * 2).toInt()).coerceIn(0, 255)
            pixel
        })
    }
    fun boxes(count: Int, size: Int, dark: Boolean) = Random(5).let { random ->
        Raster(width, height, IntArray(width * height) { -1 }).also { image ->
            repeat(count) {
                val x = random.nextInt(width - size); val y = random.nextInt(height - size)
                val color = if (dark) 0xff101010.toInt() else random.nextInt() or (255 shl 24)
                val w = 1 + random.nextInt(size); val h = 1 + random.nextInt(size)
                for (py in y until y + h) image.pixels.fill(color, py * width + x, py * width + x + w)
            }
        }
    }
    fun code(version: Int, grid: Int, damaged: Boolean): Raster {
        val symbol = ColorCode.encode(TestImages.payload(ColorCode.capacity(grid, version)), grid, version)
        val layout = Layout.of(grid, version)
        if (damaged) for (pos in layout.positions) if (pos % 3 == 0) symbol.cells[pos] = layout.dataColors[pos / 3 % layout.dataColors.size]
        return TestImages.scene(symbol, width, height, if (grid == 129) 5.0 else 7.0, 7.0)
    }
    val scenes = buildList {
        add("no code, blank wall" to Raster(width, height, IntArray(width * height) { 0xffd8d8d0.toInt() }))
        add("no code, colored clutter" to boxes(1500, 70, false))
        add("no code, small dark marks" to boxes(12000, 8, true))
        for (version in listOf(1, 3)) for (grid in ColorCode.grids) {
            add("format $version, $grid grid" to code(version, grid, false))
            add("format $version, $grid grid, damaged" to code(version, grid, true))
        }
    }.map { (name, image) -> name to TestImages.preview(noisy(image, 3)) }

    fun ms(block: () -> Unit): Double { val start = System.nanoTime(); block(); return (System.nanoTime() - start) / 1e6 }
    // One warm-up round and nine measured ones over every scene; each round covers all four detector turns.
    val convert = mutableListOf<Double>()
    val turns = List(scenes.size) { List(4) { mutableListOf<Double>() } }
    val whole = List(scenes.size) { mutableListOf<Double>() }
    val read = IntArray(scenes.size)
    repeat(10) { round ->
        for ((i, scene) in scenes.withIndex()) {
            val reader = FrameReader()
            for (turn in 0..3) {
                lateinit var raster: Raster
                val converted = ms { raster = scene.second.toRaster() }
                var decoded: Decoded? = null
                val taken = ms { decoded = reader.read(raster) }
                if (round > 0) { convert += converted; turns[i][turn] += taken; if (decoded != null) read[i]++ }
            }
            val image = scene.second.toRaster()
            val full = ms { try { ColorCode.decode(image) } catch (_: CodeException) {} }
            if (round > 0) whole[i] += full
        }
    }
    fun List<Double>.median() = sorted()[size / 2]
    println("Color conversion: %.1f ms median, %.1f ms longest".format(convert.median(), convert.max()))
    println("Milliseconds per frame. A, B and C are the detectors; live frames use A, B, A, C in turn.")
    println("%-32s %6s %7s %7s %7s %8s %12s".format("scene", "read", "A", "B", "C", "longest", "full decode"))
    for ((i, scene) in scenes.withIndex()) println("%-32s %3d/36 %7.1f %7.1f %7.1f %8.1f %12.1f".format(scene.first, read[i],
        (turns[i][0] + turns[i][2]).median(), turns[i][1].median(), turns[i][3].median(), turns[i].flatten().max(), whole[i].median()))
}
