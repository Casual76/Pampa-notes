package dev.pampa.pampanotes.core.quaderno.word

import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import java.io.FilterOutputStream
import java.io.OutputStream
import java.io.Writer
import java.util.zip.Deflater
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

private const val PACKAGE = "http://schemas.openxmlformats.org/package/2006"
internal const val REL = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
internal const val W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"

object NotebookWord {
  data class Region(val pageIndex: Int, val top: Float, val height: Float, val hasGraphics: Boolean)

  fun regions(note: NotebookDocument): List<Region> = pageRegions(note)

  fun write(
    note: NotebookDocument,
    output: OutputStream,
    render: (pageIndex: Int, top: Float, height: Float, png: OutputStream) -> Unit,
  ) {
    val regions = regions(note)
    ZipOutputStream(BorrowedStream(output).buffered(32 * 1024)).use { zip ->
      zip.setLevel(Deflater.BEST_SPEED)
      zip.xml("[Content_Types].xml") {
        write("""<Types xmlns="$PACKAGE/content-types">""")
        write("""<Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>""")
        write("""<Default Extension="xml" ContentType="application/xml"/>""")
        if (regions.any { it.hasGraphics }) write("""<Default Extension="png" ContentType="image/png"/>""")
        write("""<Override PartName="/docProps/core.xml" ContentType="application/vnd.openxmlformats-package.core-properties+xml"/>""")
        val type = "application/vnd.openxmlformats-officedocument.wordprocessingml"
        write("""<Override PartName="/word/document.xml" ContentType="$type.document.main+xml"/>""")
        write("""<Override PartName="/word/styles.xml" ContentType="$type.styles+xml"/></Types>""")
      }
      zip.xml("_rels/.rels") {
        write("""<Relationships xmlns="$PACKAGE/relationships">""")
        write("""<Relationship Id="rId1" Type="$REL/officeDocument" Target="word/document.xml"/>""")
        write("""<Relationship Id="rId2" Type="$PACKAGE/relationships/metadata/core-properties" Target="docProps/core.xml"/>""")
        write("</Relationships>")
      }
      zip.xml("docProps/core.xml") {
        write("""<cp:coreProperties xmlns:cp="$PACKAGE/metadata/core-properties" xmlns:dc="http://purl.org/dc/elements/1.1/">""")
        write("<dc:title>")
        escaped(note.info.title)
        write("</dc:title></cp:coreProperties>")
      }
      zip.xml("word/_rels/document.xml.rels") {
        write("""<Relationships xmlns="$PACKAGE/relationships">""")
        write("""<Relationship Id="styles" Type="$REL/styles" Target="styles.xml"/>""")
        regions.forEachIndexed { index, region ->
          if (region.hasGraphics) {
            val id = index + 1
            write("""<Relationship Id="image$id" Type="$REL/image" Target="media/image$id.png"/>""")
          }
        }
        write("</Relationships>")
      }
      zip.xml("word/styles.xml") { styles() }
      zip.xml("word/document.xml") { document(note, regions) }
      zip.setLevel(Deflater.NO_COMPRESSION)
      regions.forEachIndexed { index, region ->
        if (region.hasGraphics) {
          checkpoint()
          zip.putNextEntry(ZipEntry("word/media/image${index + 1}.png"))
          val png = PngStream(zip)
          render(region.pageIndex, region.top, region.height, png)
          checkpoint()
          png.checkComplete()
          zip.closeEntry()
        }
      }
      checkpoint()
    }
  }

  private inline fun ZipOutputStream.xml(path: String, body: Writer.() -> Unit) {
    checkpoint()
    putNextEntry(ZipEntry(path))
    val xml = bufferedWriter(Charsets.UTF_8)
    xml.write("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
    xml.body()
    xml.flush()
    closeEntry()
  }
}

private class BorrowedStream(output: OutputStream) : FilterOutputStream(output) {
  override fun write(bytes: ByteArray, off: Int, len: Int) {
    checkpoint()
    out.write(bytes, off, len)
  }

  override fun close() = flush()
}

private class PngStream(private val output: OutputStream) : OutputStream() {
  private val signature = byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)
  private val tail = ByteArray(12)
  private val single = ByteArray(1)
  private var size = 0L

  override fun write(b: Int) {
    single[0] = b.toByte()
    write(single, 0, 1)
  }

  override fun write(bytes: ByteArray, off: Int, len: Int) {
    checkpoint()
    if (size < signature.size) {
      for (i in 0 until minOf(len, signature.size - size.toInt())) {
        require(bytes[off + i] == signature[size.toInt() + i]) { "Expected PNG" }
      }
    }
    val count = minOf(tail.size, len)
    tail.copyInto(tail, 0, count)
    bytes.copyInto(tail, tail.size - count, off + len - count, off + len)
    output.write(bytes, off, len)
    size += len
  }

  fun checkComplete() {
    require(size >= 57 && tail.contentEquals(byteArrayOf(0, 0, 0, 0, 73, 69, 78, 68, -82, 66, 96, -126))) {
      "Incomplete PNG"
    }
  }
}

internal fun Writer.escaped(value: String, start: Int = 0, end: Int = value.length) {
  var from = start
  var i = start
  while (i < end) {
    if (i - from >= 4096) {
      checkpoint()
      write(value, from, i - from)
      from = i
    }
    val char = value[i]
    val replacement = when {
      char == '&' -> "&amp;"
      char == '<' -> "&lt;"
      char == '>' -> "&gt;"
      char.isHighSurrogate() && i + 1 < end && value[i + 1].isLowSurrogate() -> {
        i++
        null
      }
      char.isSurrogate() || char == '\uFFFE' || char == '\uFFFF' ||
        (char < ' ' && char != '\n' && char != '\r' && char != '\t') -> "\uFFFD"
      else -> null
    }
    if (replacement != null) {
      if (from < i) write(value, from, i - from)
      write(replacement)
      from = i + 1
    }
    i++
  }
  if (from < end) write(value, from, end - from)
}
