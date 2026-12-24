package dev.pampa.pampanotes.core.quaderno.output

import java.io.OutputStream
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream

/** The pages do not fit in one file. [pages] of them did: whoever asked can put the others in another one. */
class RasterPdfFull(val pages: Int) : IllegalArgumentException("Too many bytes for one PDF")

class RasterPdf(private val output: OutputStream, private val count: Int, private val maxBytes: Long = MAX_BYTES) {
  private val offsets: LongArray
  private var position = 0L
  private var written = 0
  private var closed = false
  private var incomplete = false
  private val sink = object : OutputStream() {
    override fun write(value: Int) {
      if (position >= maxBytes) throw RasterPdfFull(written)
      output.write(value)
      position++
    }

    override fun write(bytes: ByteArray, offset: Int, length: Int) {
      if (position + length > maxBytes) throw RasterPdfFull(written)
      output.write(bytes, offset, length)
      position += length
    }
  }

  init {
    require(count in 1..MAX_PAGES)
    offsets = LongArray(3 + 4 * count)
    ascii("%PDF-1.4\n")
    sink.write(byteArrayOf(37, -30, -29, -49, -45, 10))
    start(1)
    ascii("<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")
    start(2)
    ascii("<< /Type /Pages /Count $count /Kids [")
    repeat(count) { ascii(" ${3 + 4 * it} 0 R") }
    ascii(" ] >>\nendobj\n")
  }

  fun page(width: Int, height: Int, columns: Int, rows: Int, pixels: (Int, IntArray) -> Unit) {
    check(!closed && !incomplete && written < count)
    require(width in 1..14_400 && height in 1..14_400 && columns in 1..2048 && rows in 1..2048)
    incomplete = true
    val page = 3 + 4 * written
    start(page)
    ascii("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 $width $height] " +
      "/Resources << /XObject << /Im ${page + 2} 0 R >> >> /Contents ${page + 1} 0 R >>\nendobj\n")
    val commands = "q $width 0 0 $height 0 0 cm /Im Do Q\n"
    start(page + 1)
    ascii("<< /Length ${commands.length} >>\nstream\n${commands}endstream\nendobj\n")
    start(page + 2)
    ascii("<< /Type /XObject /Subtype /Image /Width $columns /Height $rows " +
      "/BitsPerComponent 8 /ColorSpace /DeviceRGB /Filter /FlateDecode /Length ${page + 3} 0 R >>\nstream\n")
    val before = position
    val compressor = Deflater(Deflater.BEST_SPEED)
    try {
      val compressed = DeflaterOutputStream(sink, compressor, 32 * 1024)
      val source = IntArray(columns)
      val rgb = ByteArray(columns * 3)
      repeat(rows) { row ->
        source.fill(0)
        pixels(row, source)
        var index = 0
        for (color in source) {
          val alpha = color ushr 24
          rgb[index++] = flatten(color ushr 16, alpha)
          rgb[index++] = flatten(color ushr 8, alpha)
          rgb[index++] = flatten(color, alpha)
        }
        compressed.write(rgb)
      }
      compressed.finish()
    } finally {
      compressor.end()
    }
    val length = position - before
    ascii("\nendstream\nendobj\n")
    start(page + 3)
    ascii("$length\nendobj\n")
    written++
    incomplete = false
  }

  fun finish() {
    check(!closed && !incomplete && written == count)
    closed = true
    val start = position
    ascii("xref\n0 ${offsets.size}\n0000000000 65535 f \n")
    for (index in 1 until offsets.size) {
      ascii(offsets[index].toString().padStart(10, '0') + " 00000 n \n")
    }
    ascii("trailer\n<< /Size ${offsets.size} /Root 1 0 R >>\nstartxref\n$start\n%%EOF\n")
  }

  private fun flatten(channel: Int, alpha: Int) =
    (255 - ((255 - (channel and 255)) * alpha + 127) / 255).toByte()

  private fun start(id: Int) {
    offsets[id] = position
    ascii("$id 0 obj\n")
  }

  private fun ascii(text: String) = sink.write(text.encodeToByteArray())

  companion object {
    const val MAX_PAGES = 512
    const val MAX_BYTES = 512L shl 20
  }
}
