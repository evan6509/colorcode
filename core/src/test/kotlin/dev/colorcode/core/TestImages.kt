package dev.colorcode.core

import java.awt.image.BufferedImage
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.CRC32
import javax.imageio.IIOImage
import javax.imageio.ImageIO
import javax.imageio.ImageWriteParam
import javax.imageio.stream.MemoryCacheImageInputStream
import javax.imageio.stream.MemoryCacheImageOutputStream

/** Synthetic fixtures shared by the reader suites. No camera or user images. */
internal object TestImages {
    fun payload(size: Int) = ByteArray(size) { (it * 73 + 19).toByte() }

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

    /** A 57-grid symbol of [version] whose header may lie. All RS parity is valid, so correction cannot hide a missing check. */
    fun frame(version: Int, format: Int = version, appearance: Int = 1, staleCrc: Boolean = false): Symbol {
        val bytes = payload(599)
        val frame = ByteArray(ColorCode.capacity(57, version) + 16)
        byteArrayOf(0x43, 0x43, 0x4f, 0x44, format.toByte(), appearance.toByte(), 0, 0).copyInto(frame)
        for (i in 0..3) frame[8 + i] = (bytes.size ushr (24 - i * 8)).toByte()
        bytes.copyInto(frame, 16)
        val crc = CRC32().apply { update(frame, 0, 12); update(bytes) }.value xor if (staleCrc) 1L else 0L
        for (i in 0..3) frame[12 + i] = (crc ushr (24 - i * 8)).toByte()
        val blocks = frame.toList().chunked(223).map { ReedSolomon.encode(it.toByteArray()) }
        val stream = (0 until blocks.maxOf { it.size }).flatMap { c -> blocks.filter { c < it.size }.map { it[c] } }.toByteArray()
        val (groupBits, groupDigits) = if (version == 1) 8 to 4 else 16 to 7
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
