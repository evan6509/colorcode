package dev.colorcode.core

import java.util.zip.CRC32

class CodeException internal constructor(message: String, internal val stage: Stage) : IllegalArgumentException(message) {
    constructor(message: String) : this(message, Stage.SEARCH)
    /** How far a reading attempt got, so the closest one can explain a failed search. */
    internal enum class Stage { SEARCH, COLOR, DATA, VERSION }
}
data class Raster(val width: Int, val height: Int, val pixels: IntArray)
data class Symbol(val grid: Int, val cells: IntArray, val appearanceVersion: Int = 1, val formatVersion: Int = 1)
data class Decoded(
    val bytes: ByteArray, val correctedBytes: Int,
    val formatVersion: Int = 1, val appearanceVersion: Int = 1, val grid: Int = 57
) : java.io.Serializable // Live reads pass this whole object between screens, so new fields are never lost on the way.

/** Independent, nonstandard formats. See docs/FORMAT.md, docs/FORMAT-V2.md and docs/FORMAT-V3.md. */
object ColorCode {
    const val MAX_PAYLOAD = 3484
    const val MAX_FIVE_COLOR_PAYLOAD = 3998
    const val MAX_SEVEN_COLOR_PAYLOAD = 4862
    const val FORMAT_VERSION = 1
    const val FIVE_COLOR_VERSION = 2
    const val SEVEN_COLOR_VERSION = 3
    val grids: List<Int> get() = listOf(57, 89, 129)
    private const val HEADER = 16

    /** Each format has exactly one registered appearance. */
    internal fun appearance(formatVersion: Int): Int = when (formatVersion) {
        FORMAT_VERSION, FIVE_COLOR_VERSION -> 1
        SEVEN_COLOR_VERSION -> 2
        else -> throw CodeException("Unsupported format version: $formatVersion")
    }

    fun capacity(grid: Int, formatVersion: Int = FORMAT_VERSION): Int {
        val positions = Layout.of(grid, formatVersion).positions.size
        val raw = when (formatVersion) {
            FIVE_COLOR_VERSION -> positions / 7 * 2
            SEVEN_COLOR_VERSION -> positions / 5 * 14 / 8
            else -> positions / 4
        }
        var data = raw
        while (data + ((data + 222) / 223) * 32 > raw) data--
        return minOf(when (formatVersion) {
            FIVE_COLOR_VERSION -> MAX_FIVE_COLOR_PAYLOAD
            SEVEN_COLOR_VERSION -> MAX_SEVEN_COLOR_PAYLOAD
            else -> MAX_PAYLOAD
        }, data - HEADER)
    }

    fun encode(bytes: ByteArray, grid: Int = 57, formatVersion: Int = FORMAT_VERSION,
               appearanceVersion: Int = appearance(formatVersion)): Symbol {
        if (appearanceVersion != appearance(formatVersion)) throw CodeException("Unsupported appearance: $appearanceVersion")
        return encode(PreparedPayload.prepare(bytes, formatVersion), grid)
    }

    fun encode(payload: PreparedPayload, grid: Int): Symbol {
        val bytes = payload.storedBytes
        val formatVersion = payload.format
        val appearanceVersion = appearance(formatVersion)
        val layout = Layout.of(grid, formatVersion)
        val cap = capacity(grid, formatVersion)
        if (bytes.size > cap) throw CodeException("${bytes.size} bytes exceeds $grid × $grid capacity of $cap bytes")
        val frame = ByteArray(cap + HEADER)
        byteArrayOf(0x43, 0x43, 0x4f, 0x44).copyInto(frame)
        frame[4] = formatVersion.toByte()
        frame[5] = appearanceVersion.toByte()
        frame[6] = grids.indexOf(grid).toByte()
        if (payload.compressed) frame[7] = 1
        putInt(frame, 8, bytes.size)
        bytes.copyInto(frame, HEADER)
        putInt(frame, 12, checksum(frame, bytes).toInt())
        val blocks = frame.toList().chunked(223).map { ReedSolomon.encode(it.toByteArray()) }
        val stream = interleave(blocks)
        val cells = layout.fixed.copyOf()
        if (formatVersion == FIVE_COLOR_VERSION) {
            val digits = IntArray(layout.positions.size)
            for (i in stream.indices step 2) {
                var value = ((stream[i].toInt() and 255) shl 8) or
                    (if (i + 1 < stream.size) stream[i + 1].toInt() and 255 else 0)
                for (part in 6 downTo 0) {
                    digits[i / 2 * 7 + part] = value % 5
                    value /= 5
                }
            }
            for ((i, pos) in layout.positions.withIndex())
                cells[pos] = layout.dataColors[(digits[i] + layout.mask(pos)) % 5]
            return Symbol(grid, cells, appearanceVersion, formatVersion)
        }
        if (formatVersion == SEVEN_COLOR_VERSION) {
            val digits = Base7.pack(stream)
            for ((i, pos) in layout.positions.withIndex())
                cells[pos] = (digits.getOrElse(i) { 0 } + layout.mask(pos)) % 7
            return Symbol(grid, cells, appearanceVersion, formatVersion)
        }
        for ((i, pos) in layout.positions.withIndex()) {
            val value = if (i / 4 < stream.size) (stream[i / 4].toInt() ushr (6 - (i % 4) * 2)) and 3 else 0
            cells[pos] = value xor layout.mask(pos)
        }
        return Symbol(grid, cells, appearanceVersion, formatVersion)
    }

    fun decode(image: Raster): Decoded = ImageReader.decode(image)

    internal fun decodeCells(grid: Int, cells: IntArray, formatVersion: Int = FORMAT_VERSION): Decoded {
        val layout = Layout.of(grid, formatVersion)
        val frameSize = capacity(grid, formatVersion) + HEADER
        val sizes = generateSequence(frameSize) { (it - 223).takeIf { n -> n > 0 } }
            .map { minOf(223, it) + 32 }.toList()
        val stream = if (formatVersion == SEVEN_COLOR_VERSION) Base7.unpack(IntArray(layout.positions.size) { i ->
            val pos = layout.positions[i]
            if (cells[pos] !in 0..6) throw CodeException("Invalid data color")
            (cells[pos] - layout.mask(pos) + 7) % 7
        }, sizes.sum()) else ByteArray(sizes.sum())
        if (formatVersion == FIVE_COLOR_VERSION) {
            for (i in stream.indices step 2) {
                var value = 0
                repeat(7) { part ->
                    val pos = layout.positions[i / 2 * 7 + part]
                    val digit = layout.dataColors.indexOf(cells[pos])
                    if (digit < 0) throw CodeException("Invalid data color")
                    value = value * 5 + (digit - layout.mask(pos) + 5) % 5
                }
                // Invalid base-5 groups still yield two suspect bytes for RS to repair.
                stream[i] = (value ushr 8).toByte()
                if (i + 1 < stream.size) stream[i + 1] = value.toByte()
            }
        } else if (formatVersion == FORMAT_VERSION) for (i in stream.indices) {
            var v = 0
            repeat(4) { part ->
                val pos = layout.positions[i * 4 + part]
                v = (v shl 2) or (cells[pos] xor layout.mask(pos))
            }
            stream[i] = v.toByte()
        }
        val blocks = sizes.map { ByteArray(it) }
        var cursor = 0
        for (column in 0 until sizes.max()) for (block in blocks) {
            if (column < block.size) block[column] = stream[cursor++]
        }
        val frame = ByteArray(frameSize)
        var offset = 0
        var corrected = 0
        for (block in blocks) {
            val (data, count) = ReedSolomon.correct(block)
            data.copyInto(frame, offset)
            offset += data.size
            corrected += count
        }
        if (!frame.copyOfRange(0, 4).contentEquals(byteArrayOf(0x43, 0x43, 0x4f, 0x44)))
            throw CodeException("Invalid ColorCode signature")
        if (frame[4].toInt() != formatVersion) throw CodeException("Unsupported format version", CodeException.Stage.VERSION)
        if (frame[5].toInt() != appearance(formatVersion)) throw CodeException("Unsupported appearance version", CodeException.Stage.VERSION)
        val compressed = formatVersion == SEVEN_COLOR_VERSION && frame[7].toInt() == 1
        if (frame[6].toInt() != grids.indexOf(grid) || (!compressed && frame[7].toInt() != 0))
            throw CodeException("Invalid grid or reserved flags", CodeException.Stage.VERSION)
        val length = getInt(frame, 8)
        if (length !in 0..capacity(grid, formatVersion)) throw CodeException("Invalid payload length")
        val bytes = frame.copyOfRange(HEADER, HEADER + length)
        if ((getInt(frame, 12).toLong() and 0xffffffffL) != checksum(frame, bytes))
            throw CodeException("Payload checksum failed")
        if ((HEADER + length until frame.size).any { frame[it].toInt() != 0 })
            throw CodeException("Invalid frame padding")
        return Decoded(PreparedPayload.restore(bytes, formatVersion, compressed).bytes, corrected, formatVersion, appearance(formatVersion), grid)
    }

    private fun checksum(frame: ByteArray, payload: ByteArray) = CRC32().apply {
        update(frame, 0, 12); update(payload)
    }.value

    private fun interleave(blocks: List<ByteArray>): ByteArray {
        val result = ByteArray(blocks.sumOf { it.size })
        var i = 0
        for (column in 0 until blocks.maxOf { it.size }) for (block in blocks)
            if (column < block.size) result[i++] = block[column]
        return result
    }

    private fun putInt(a: ByteArray, at: Int, value: Int) {
        repeat(4) { a[at + it] = (value ushr (24 - 8 * it)).toByte() }
    }
    private fun getInt(a: ByteArray, at: Int): Int {
        var value = 0
        repeat(4) { value = (value shl 8) or (a[at + it].toInt() and 255) }
        return value
    }
}

/** -1 marks data; 4 is black, 5 white, and 6 is magenta. Only format 3 uses black and white as data. */
internal class Layout(val grid: Int, val formatVersion: Int = ColorCode.FORMAT_VERSION) {
    val dataColors = when (formatVersion) {
        ColorCode.FORMAT_VERSION -> intArrayOf(0, 1, 2, 3)
        ColorCode.FIVE_COLOR_VERSION -> intArrayOf(0, 1, 2, 3, 6)
        ColorCode.SEVEN_COLOR_VERSION -> intArrayOf(0, 1, 2, 3, 4, 5, 6)
        else -> throw CodeException("Unsupported format version: $formatVersion")
    }
    val fixed: IntArray
    val positions: IntArray
    init {
        if (grid !in ColorCode.grids) throw CodeException("Unsupported grid: $grid")
        fixed = IntArray(grid * grid) { -1 }
        for (oy in listOf(0, grid - 8)) for (ox in listOf(0, grid - 8)) {
            val startX = if (ox == 0) 0 else grid - 7
            val startY = if (oy == 0) 0 else grid - 7
            for (y in oy until oy + 8) for (x in ox until ox + 8) fixed[y * grid + x] = 5
            for (dy in 0..6) for (dx in 0..6) {
                fixed[(startY + dy) * grid + startX + dx] =
                    if (dx == 0 || dx == 6 || dy == 0 || dy == 6 || (dx in 2..4 && dy in 2..4)) 4 else 5
            }
        }
        for (i in 8 until grid - 8) {
            fixed[6 * grid + i] = if (i % 2 == 0) 4 else 5
            fixed[i * grid + 6] = if (i % 2 == 0) 4 else 5
        }
        for (c in dataColors.indices) for (y in grid - 4 until grid) for (x in 9 + 4 * c until 13 + 4 * c)
            fixed[y * grid + x] = dataColors[c]
        if (formatVersion == ColorCode.SEVEN_COLOR_VERSION) for (y in 1..3) for (bit in 0..31)
            fixed[y * grid + 9 + bit] = if (BOOTSTRAP ushr (31 - bit) and 1 == 1) 4 else 5
        positions = fixed.indices.filter { fixed[it] < 0 }.toIntArray()
    }
    fun mask(pos: Int): Int {
        val x = pos % grid; val y = pos / grid
        val value = x + 2 * y + (x * y) % 3
        return if (formatVersion == ColorCode.FORMAT_VERSION) value and 3 else value % dataColors.size
    }
    companion object {
        /** Optical identifier printed in seven-color symbols: "CC", format 3, appearance 2. */
        const val BOOTSTRAP = 0x43430302
        private val cache = java.util.concurrent.ConcurrentHashMap<Pair<Int, Int>, Layout>()
        /** Shared layout, which callers must not modify. Capacity checks run on every keystroke, and failed reads need thousands. */
        fun of(grid: Int, formatVersion: Int) = cache.getOrPut(grid to formatVersion) { Layout(grid, formatVersion) }
    }
}

/** Renderer is separate from framing so later appearances can be registered explicitly. */
object SquareRenderer {
    private val colors = intArrayOf(0xff203c80.toInt(), 0xff008577.toInt(), 0xffd54d45.toInt(), 0xffe3b638.toInt(), 0xff000000.toInt(), 0xffffffff.toInt())
    val palette: IntArray get() = colors.copyOf()
    fun palette(formatVersion: Int): IntArray = when (formatVersion) {
        ColorCode.FORMAT_VERSION -> palette
        ColorCode.FIVE_COLOR_VERSION -> colors + 0xffcc33cc.toInt()
        ColorCode.SEVEN_COLOR_VERSION -> colors + 0xffff00ff.toInt()
        else -> throw CodeException("Unsupported format version: $formatVersion")
    }
    fun render(symbol: Symbol, scale: Int = 8): Raster {
        if (symbol.appearanceVersion != ColorCode.appearance(symbol.formatVersion)) throw CodeException("Unsupported appearance version")
        val colors = palette(symbol.formatVersion)
        if (symbol.grid !in ColorCode.grids || symbol.cells.size != symbol.grid * symbol.grid || symbol.cells.any { it !in colors.indices })
            throw CodeException("Malformed symbol")
        // Seven-color data needs room for its neutral border.
        val bordered = symbol.formatVersion == ColorCode.SEVEN_COLOR_VERSION
        val minScale = if (bordered) 5 else 1
        if (scale !in minScale..16) throw CodeException("Module scale must be $minScale–16 pixels")
        val fixed = Layout.of(symbol.grid, symbol.formatVersion).fixed
        val side = (symbol.grid + 8) * scale
        val pixels = IntArray(side * side) { colors[5] }
        for (y in 0 until symbol.grid) for (x in 0 until symbol.grid) {
            val color = colors[symbol.cells[y * symbol.grid + x]]
            // A gray border stops black and white data from joining into finder-like runs.
            val inset = if (bordered && fixed[y * symbol.grid + x] < 0) (scale + 4) / 5 else 0
            for (dy in 0 until scale) {
                val start = ((y + 4) * scale + dy) * side + (x + 4) * scale
                if (inset > 0) java.util.Arrays.fill(pixels, start, start + scale, 0xffb8b8b8.toInt())
                if (dy in inset until scale - inset)
                    java.util.Arrays.fill(pixels, start + inset, start + scale - inset, color)
            }
        }
        return Raster(side, side, pixels)
    }
}
