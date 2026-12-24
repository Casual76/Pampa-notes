package dev.pampa.pampanotes.core.quaderno.output

import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.OutputStream
import java.io.RandomAccessFile

/**
 * Many small PDFs, one after the other, in one: a long handout is written a few pages at a time, and what has been written does not stay in
 * memory. It is for the files which this app has just made, with their plain table of objects, and not for any PDF.
 *
 * [picture] can make the pixels of a photo smaller. It gets the width, the height and three bytes for each pixel, and answers with a JPEG.
 */
class JoinedPdf(
  private val output: OutputStream, private val maxBytes: Long = MAX_BYTES,
  private val picture: (Int, Int, ByteArray) -> ByteArray? = { _, _, _ -> null },
) {
  /** Of each object, by its new number, where it begins. The first two are the ones which hold all the others together. */
  private var offsets = LongArray(1024)
  private var count = 2
  private var position = 0L
  private val parts = mutableListOf<Pair<Int, Int>>()
  private var finished = false

  val pages get() = parts.sumOf { it.second }

  /** The [pages] pages of [file] go after the ones which are here. */
  fun add(file: File, pages: Int) {
    check(!finished)
    require(pages > 0)
    RandomAccessFile(file, "r").use { source ->
      val table = Table.read(source)
      // Nothing goes out before there is a page to put in it.
      if (position == 0L) {
        ascii("%PDF-1.4\n")
        write(byteArrayOf(37, -30, -29, -49, -45, 10))
      }
      val base = count
      val root = table.pages
      count += table.offsets.size - 1
      if (count >= offsets.size) offsets = offsets.copyOf(maxOf(count + 1, offsets.size * 2))
      for (number in 1 until table.offsets.size) {
        val from = table.offsets[number]
        if (from <= 0) continue
        val body = source.part(from, table.end(from))
        copy(number + base, body, base, parent = number == root)
      }
      parts += root + base to pages
    }
  }

  private fun copy(number: Int, body: ByteArray, base: Int, parent: Boolean) {
    // «12 0 obj» is ours to write: the number is another one here.
    val start = body.find("obj", 0).also { if (it !in 0..40) damaged() } + 3
    val stream = body.streamStart(start)
    val headEnd = if (stream < 0) body.lastFind("endobj") else stream
    if (headEnd < start) damaged()
    var head = references(body, start, headEnd, base)
    if (parent) {
      val open = head.find("<<", 0)
      if (open < 0) damaged()
      head = head.copyOfRange(0, open + 2) + " /Parent 2 0 R ".encodeToByteArray() + head.copyOfRange(open + 2, head.size)
    }
    begin(number)
    if (stream < 0) {
      write(head)
      ascii("endobj\n")
      return
    }
    val data = body.data(stream)
    val end = body.lastFind("endstream")
    if (end < data) damaged()
    val words = String(head, Charsets.ISO_8859_1)
    // The length can be another object, and then it is counted: before the word which closes it there is one end of line at most.
    val length = LENGTH.find(words)?.groupValues?.get(1)?.toInt() ?: (end - body.endOfLineBefore(end) - data)
    if (length < 0 || data + length > end) damaged()
    val smaller = if (words.isPlainPhoto()) shrink(words, body, data, length) else null
    if (smaller != null) {
      ascii("\n<< /Type /XObject /Subtype /Image /Width ${words.number("Width")} /Height ${words.number("Height")} /BitsPerComponent 8 " +
        "/ColorSpace /DeviceRGB /Filter /DCTDecode /Length ${smaller.size} >>\nstream\n")
      write(smaller)
    } else {
      write(head)
      ascii("stream\n")
      write(body, data, length)
    }
    ascii("\nendstream\nendobj\n")
  }

  private fun shrink(words: String, body: ByteArray, data: Int, length: Int): ByteArray? {
    val width = words.number("Width") ?: return null
    val height = words.number("Height") ?: return null
    if (width !in 64..8192 || height !in 64..8192) return null
    val pixels = ByteArray(width * height * 3)
    val inflater = java.util.zip.Inflater()
    try {
      inflater.setInput(body, data, length)
      var at = 0
      while (at < pixels.size) {
        val read = inflater.inflate(pixels, at, pixels.size - at)
        if (read <= 0) return null
        at += read
      }
    } catch (_: java.util.zip.DataFormatException) {
      return null
    } finally {
      inflater.end()
    }
    return picture(width, height, pixels)?.takeIf { it.size < length }
  }

  fun finish() {
    check(!finished && parts.isNotEmpty())
    finished = true
    begin(1)
    ascii("\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n")
    begin(2)
    ascii("\n<< /Type /Pages /Count $pages /Kids [${parts.joinToString("") { " ${it.first} 0 R" }} ] >>\nendobj\n")
    val start = position
    ascii("xref\n0 ${count + 1}\n0000000000 65535 f \n")
    for (number in 1..count) {
      val at = offsets[number]
      ascii(at.toString().padStart(10, '0') + if (at > 0) " 00000 n \n" else " 65535 f \n")
    }
    ascii("trailer\n<< /Size ${count + 1} /Root 1 0 R >>\nstartxref\n$start\n%%EOF\n")
  }

  private fun begin(number: Int) {
    offsets[number] = position
    ascii("$number 0 obj")
  }

  private fun ascii(text: String) = write(text.encodeToByteArray())
  private fun write(bytes: ByteArray, from: Int = 0, length: Int = bytes.size) {
    if (position + length > maxBytes) throw RasterPdfFull(pages)
    output.write(bytes, from, length)
    position += length
  }

  /** Where the objects are, from the table at the end of the file. */
  private class Table(val offsets: LongArray, private val ends: LongArray, val pages: Int) {
    /** An object ends where the one after it begins, in the order of the file. */
    fun end(from: Long): Long {
      val at = ends.binarySearch(from)
      return ends[at + 1]
    }

    companion object {
      fun read(file: RandomAccessFile): Table {
        val tail = file.part(maxOf(0, file.length() - 2048), file.length())
        val mark = tail.lastFind("startxref")
        if (mark < 0) damaged()
        val xref = String(tail, mark + 9, tail.size - mark - 9, Charsets.ISO_8859_1).trim().substringBefore('\n').trim().toLongOrNull() ?: damaged()
        if (xref !in 1 until file.length() || file.length() - xref > 32L shl 20) damaged()
        val words = String(file.part(xref, file.length()), Charsets.ISO_8859_1)
        if (!words.startsWith("xref")) damaged()
        val trailer = words.indexOf("trailer")
        if (trailer < 0) damaged()
        val lines = words.substring(4, trailer).trim().split(Regex("\\s+"))
        if (lines.size < 2 || lines[0] != "0") damaged()
        val size = lines[1].toIntOrNull()?.takeIf { it in 2..2_000_000 && lines.size >= 2 + it * 3 } ?: damaged()
        val offsets = LongArray(size) { if (lines[4 + it * 3] == "n") lines[2 + it * 3].toLong() else 0L }
        val ends = (offsets.filter { it > 0 } + xref).sorted().toLongArray()
        val root = REFERENCE.find(words, words.indexOf("/Root", trailer).also { if (it < 0) damaged() })?.groupValues?.get(1)?.toInt() ?: damaged()
        val table = Table(offsets, ends, 0)
        val catalog = String(file.part(offsets.getOrElse(root) { damaged() }, table.end(offsets[root])), Charsets.ISO_8859_1)
        val pages = REFERENCE.find(catalog, catalog.indexOf("/Pages").also { if (it < 0) damaged() })?.groupValues?.get(1)?.toInt() ?: damaged()
        if (offsets.getOrElse(pages) { 0 } <= 0) damaged()
        return Table(offsets, ends, pages)
      }
    }
  }

  companion object {
    const val MAX_BYTES = 512L shl 20
    private val LENGTH = Regex("/Length\\s+(\\d+)(?!\\s+\\d+\\s+R)(?!\\d)")
    private val REFERENCE = Regex("(\\d+)\\s+0\\s+R")

    private fun damaged(): Nothing = throw IOException("Not a PDF which this app has made")

    private fun RandomAccessFile.part(from: Long, to: Long): ByteArray {
      if (to - from !in 1..(256L shl 20)) damaged()
      seek(from)
      return ByteArray((to - from).toInt()).also(::readFully)
    }

    private fun ByteArray.matches(word: String, at: Int): Boolean = at + word.length <= size && word.indices.all { this[at + it] == word[it].code.toByte() }
    private fun ByteArray.find(word: String, from: Int): Int = (from..size - word.length).firstOrNull { matches(word, it) } ?: -1
    private fun ByteArray.lastFind(word: String): Int = (size - word.length downTo 0).firstOrNull { matches(word, it) } ?: -1

    /** After the dictionary, and not a word inside of it. */
    private fun ByteArray.streamStart(from: Int): Int {
      var depth = 0
      var at = from
      while (at < size) {
        when {
          this[at] == '('.code.toByte() -> { at = string(at); continue }
          matches("<<", at) -> { depth++; at += 2; continue }
          this[at] == '<'.code.toByte() -> { while (at < size && this[at] != '>'.code.toByte()) at++; at++; continue }
          matches(">>", at) -> { depth--; at += 2; continue }
          depth == 0 && matches("stream", at) -> return at
          depth == 0 && matches("endobj", at) -> return -1
        }
        at++
      }
      return -1
    }

    private fun ByteArray.data(stream: Int): Int {
      val at = stream + 6
      return if (matches("\r\n", at)) at + 2 else at + 1
    }

    private fun ByteArray.endOfLineBefore(at: Int): Int = if (at >= 2 && matches("\r\n", at - 2)) 2 else if (at >= 1 && (this[at - 1] == 10.toByte() || this[at - 1] == 13.toByte())) 1 else 0

    /** The place after a string between round brackets, which can have others inside. */
    private fun ByteArray.string(from: Int): Int {
      var depth = 0
      var at = from
      while (at < size) {
        when (this[at].toInt()) {
          '\\'.code -> at++
          '('.code -> depth++
          ')'.code -> if (--depth == 0) return at + 1
        }
        at++
      }
      damaged()
    }

    /** The same words with every «7 0 R» moved on by [base]: the objects of each file have the numbers after the ones of the file before. */
    private fun references(body: ByteArray, from: Int, to: Int, base: Int): ByteArray {
      val out = ByteArrayOutputStream(to - from + 64)
      var at = from
      while (at < to) {
        val byte = body[at].toInt()
        if (byte == '('.code) {
          val end = body.string(at)
          out.write(body, at, end - at)
          at = end
          continue
        }
        if (byte !in '0'.code..'9'.code || at > from && body[at - 1].isPartOfWord()) {
          out.write(byte)
          at++
          continue
        }
        var end = at
        while (end < to && body[end] in '0'.code.toByte()..'9'.code.toByte()) end++
        var next = end
        while (next < to && body[next].isSpace()) next++
        val reference = next > end && body.matches("0", next) && next + 1 < to && body[next + 1].isSpace() && run {
          var r = next + 1
          while (r < to && body[r].isSpace()) r++
          next = r
          body.matches("R", r) && (r + 1 >= to || !body[r + 1].isPartOfWord())
        }
        if (reference) {
          out.write("${String(body, at, end - at, Charsets.ISO_8859_1).toInt() + base} 0 R".encodeToByteArray())
          at = next + 1
        } else {
          out.write(body, at, end - at)
          at = end
        }
      }
      return out.toByteArray()
    }

    private fun Byte.isSpace() = toInt() in intArrayOf(0, 9, 10, 12, 13, 32)
    private fun Byte.isPartOfWord() = toInt().toChar().let { it.isLetterOrDigit() || it in "._-+/#" }

    private fun String.number(name: String): Int? = Regex("/$name\\s+(\\d+)(?!\\s+\\d+\\s+R)").find(this)?.groupValues?.get(1)?.toIntOrNull()

    /** Three plain bytes for each pixel and nothing transparent: a page of a handout or a photo as the app paints it. */
    private fun String.isPlainPhoto() = contains(Regex("/Subtype\\s*/Image")) && contains(Regex("/ColorSpace\\s*/DeviceRGB")) &&
      contains(Regex("/Filter\\s*\\[?\\s*/FlateDecode\\s*\\]?")) && number("BitsPerComponent") == 8 && !contains("/SMask") && !contains("/Mask") && !contains("/DecodeParms")
  }
}
