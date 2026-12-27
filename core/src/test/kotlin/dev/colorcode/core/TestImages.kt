package dev.colorcode.core

import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.zip.CRC32
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import javax.imageio.stream.MemoryCacheImageInputStream
import javax.imageio.stream.MemoryCacheImageOutputStream
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/** Synthetic fixtures shared by the reader suites. No camera or user images. */
internal object TestImages {
    fun payload(size: Int) = ByteArray(size) { (it * 73 + 19).toByte() }

    fun cast(image: Raster, red: Int, green: Int, blue: Int) = Raster(image.width, image.height,
        IntArray(image.pixels.size) { i ->
            val p = image.pixels[i]
            (255 shl 24) or (((p ushr 16 and 255) + red).coerceIn(0, 255) shl 16) or
                (((p ushr 8 and 255) + green).coerceIn(0, 255) shl 8) or ((p and 255) + blue).coerceIn(0, 255)
        })
    fun paint(image: Raster, x: Int, y: Int, color: Int, scale: Int = 8) {
        for (py in (y + 4) * scale until (y + 5) * scale)
            for (px in (x + 4) * scale until (x + 5) * scale) image.pixels[py * image.width + px] = color
    }
    /** Print a 32-bit word where seven-color symbols carry their version marker. */
    fun marker(image: Raster, word: Int, rows: IntRange = 1..3, black: Int = 0xff000000.toInt()) = image.apply {
        for (y in rows) for (bit in 0..31) paint(this, 9 + bit, y, if (word ushr (31 - bit) and 1 == 1) black else -1)
    }

    fun buffered(image: Raster) = BufferedImage(image.width, image.height, BufferedImage.TYPE_INT_RGB).apply {
        setRGB(0, 0, width, height, image.pixels, 0, width)
    }
    fun raster(image: BufferedImage) = Raster(image.width, image.height,
        image.getRGB(0, 0, image.width, image.height, null, 0, image.width))

    fun jpeg(image: Raster, quality: Float, factor: Int): Raster {
        val bytes = ByteArrayOutputStream()
        val writer = ImageIO.getImageWritersByFormatName("jpeg").next()
        try {
            MemoryCacheImageOutputStream(bytes).use { output ->
                writer.output = output
                val parameters = writer.defaultWriteParam.apply { compressionMode = ImageWriteParam.MODE_EXPLICIT; compressionQuality = quality }
                writer.write(null, IIOImage(buffered(image), null, null), parameters)
            }
        } finally { writer.dispose() }
        val reader = ImageIO.getImageReadersByFormatName("jpeg").next()
        try {
            MemoryCacheImageInputStream(ByteArrayInputStream(bytes.toByteArray())).use { input ->
                reader.input = input
                val parameters = reader.defaultReadParam.apply { setSourceSubsampling(factor, factor, 0, 0) }
                return raster(reader.read(0, parameters))
            }
        } finally { reader.dispose() }
    }

    /** Full-range BT.601 (JFIF) luma and chroma, the layout Android cameras use for YUV_420_888. */
    fun yuv(pixel: Int): Triple<Int, Int, Int> {
        val r = pixel ushr 16 and 255; val g = pixel ushr 8 and 255; val b = pixel and 255
        fun c(value: Double) = value.roundToInt().coerceIn(0, 255)
        return Triple(c(0.299 * r + 0.587 * g + 0.114 * b), c(128 - 0.168736 * r - 0.331264 * g + 0.5 * b),
            c(128 + 0.5 * r - 0.418688 * g - 0.081312 * b))
    }

    /** [image] as a camera would deliver it: padded rows, interleaved chroma averaged over each 2 × 2 block. */
    fun preview(image: Raster, into: PreviewFrame = PreviewFrame()): PreviewFrame {
        val cw = (image.width + 1) / 2; val ch = (image.height + 1) / 2
        val yRow = image.width + 16; val cRow = cw * 2 + 16
        val y = ByteBuffer.allocateDirect(yRow * image.height)
        val u = ByteBuffer.allocateDirect(cRow * ch); val v = ByteBuffer.allocateDirect(cRow * ch)
        for (i in image.pixels.indices) y.put(i / image.width * yRow + i % image.width, yuv(image.pixels[i]).first.toByte())
        for (cy in 0 until ch) for (cx in 0 until cw) {
            val block = listOf(0 to 0, 1 to 0, 0 to 1, 1 to 1).map { (dx, dy) ->
                yuv(image.pixels[minOf(cy * 2 + dy, image.height - 1) * image.width + minOf(cx * 2 + dx, image.width - 1)])
            }
            u.put(cy * cRow + cx * 2, block.map { it.second }.average().roundToInt().toByte())
            v.put(cy * cRow + cx * 2, block.map { it.third }.average().roundToInt().toByte())
        }
        check(into.copyFrom(image.width, image.height, listOf(PreviewFrame.Plane(y, yRow, 1), PreviewFrame.Plane(u, cRow, 2), PreviewFrame.Plane(v, cRow, 2))))
        return into
    }

    /** [symbol] at [pitch] pixels per module, turned by [degrees] in the middle of a plain frame, area-sampled as a sensor would. */
    fun scene(symbol: Symbol, width: Int, height: Int, pitch: Double, degrees: Double): Raster =
        project(SquareRenderer.render(symbol), width, height, pitch, degrees, 1.0)

    /** Project an 8 px/module source onto a trapezoid with right/left edge length ratio [farScale]. */
    fun project(source: Raster, width: Int, height: Int, pitch: Double, degrees: Double, farScale: Double): Raster {
        require(farScale > 0 && farScale <= 1)
        val scale = pitch / 8; val c = cos(Math.toRadians(degrees)); val s = sin(Math.toRadians(degrees))
        return Raster(width, height, IntArray(width * height) { i ->
            val sum = IntArray(3)
            for (sub in 0..8) {
                val dx = i % width + (sub % 3 + 0.5) / 3 - width / 2.0; val dy = i / width + (sub / 3 + 0.5) / 3 - height / 2.0
                // Inverse homography after undoing rotation. Both axes share a projective denominator.
                val u = (c * dx + s * dy) / scale + source.width / 2.0
                val denominator = 1 - (1 - farScale) * u / source.width
                val x = (farScale * u / denominator).toInt()
                val y = ((c * dy - s * dx) / (scale * denominator) + source.height / 2.0).toInt()
                val p = if (x in 0 until source.width && y in 0 until source.height) source.pixels[y * source.width + x] else 0xffd8d8d0.toInt()
                for (k in 0..2) sum[k] += p ushr (16 - 8 * k) and 255
            }
            (255 shl 24) or (sum[0] / 9 shl 16) or (sum[1] / 9 shl 8) or sum[2] / 9
        })
    }

    /** A 57-grid symbol of [version] whose header may lie. All RS parity is valid, so correction cannot hide a missing check. */
    fun frame(version: Int, format: Int = version, appearance: Int = ColorCode.appearance(version), staleCrc: Boolean = false): Symbol {
        val bytes = payload(599)
        val frame = ByteArray(ColorCode.capacity(57, version) + 16)
        byteArrayOf(0x43, 0x43, 0x4f, 0x44, format.toByte(), appearance.toByte(), 0, 0).copyInto(frame)
        for (i in 0..3) frame[8 + i] = (bytes.size ushr (24 - i * 8)).toByte()
        bytes.copyInto(frame, 16)
        val crc = CRC32().apply { update(frame, 0, 12); update(bytes) }.value xor if (staleCrc) 1L else 0L
        for (i in 0..3) frame[12 + i] = (crc ushr (24 - i * 8)).toByte()
        val blocks = frame.toList().chunked(223).map { ReedSolomon.encode(it.toByteArray()) }
        val stream = (0 until blocks.maxOf { it.size }).flatMap { c -> blocks.filter { c < it.size }.map { it[c] } }.toByteArray()
        val (groupBits, groupDigits) = when (version) {
            ColorCode.FORMAT_VERSION -> 8 to 4
            ColorCode.FIVE_COLOR_VERSION -> 16 to 7
            else -> 14 to 5
        }
        val layout = Layout(57, version)
        val base = layout.dataColors.size
        val digits = (0 until stream.size * 8 step groupBits).flatMap { start ->
            var value = (start until start + groupBits).fold(0) { v, bit ->
                v * 2 + if (bit < stream.size * 8) (stream[bit / 8].toInt() ushr (7 - bit % 8)) and 1 else 0
            }
            List(groupDigits) { (value % base).also { value /= base } }.reversed()
        }
        val symbol = ColorCode.encode(bytes, formatVersion = version)
        for ((i, pos) in layout.positions.withIndex()) {
            val digit = digits.getOrElse(i) { 0 }
            symbol.cells[pos] = layout.dataColors[if (version == 1) digit xor layout.mask(pos) else (digit + layout.mask(pos)) % base]
        }
        return symbol
    }
}
