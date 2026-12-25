package dev.pampa.pampanotes.core.quaderno.legacy

import dev.pampa.pampanotes.core.quaderno.text.HtmlText
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.StringReader
import java.util.zip.ZipFile
import javax.xml.parsers.SAXParserFactory
import org.xml.sax.Attributes
import org.xml.sax.InputSource
import org.xml.sax.helpers.DefaultHandler

/**
 * A Word file as the simplest page which says the same: titles, lists, tables, bold, links, and its notes at the end. It is read by
 * [HtmlText], as what is copied from Word. How the page looked, its pictures and its drawings are not in it: they are counted.
 */
object WordHtml {
  class Words(val html: String, val pictures: Int)

  private const val DOCUMENT = "word/document.xml"
  private const val MAX_XML = 128L * 1024 * 1024

  fun isWord(file: File): Boolean = ZipFile(file).use { it.getEntry(DOCUMENT) != null }

  /** @throws IOException when it is not a Word file, or it is broken. */
  fun read(file: File, checkCancelled: () -> Unit = {}): Words = ZipFile(file).use { zip ->
    fun <T : Handler> parse(name: String, handler: T): T? {
      val entry = zip.getEntry(name) ?: return null
      if (entry.size > MAX_XML) throw IOException("Word file too large")
      try {
        val factory = SAXParserFactory.newInstance().apply { isNamespaceAware = true }
        zip.getInputStream(entry).use { factory.newSAXParser().parse(Limited(it, MAX_XML, checkCancelled), handler) }
      } catch (broken: org.xml.sax.SAXException) {
        throw IOException("Word file not readable", broken)
      }
      return handler
    }
    val styles = parse("word/styles.xml", Styles())?.found.orEmpty()
    val lists = parse("word/numbering.xml", Lists())
    val links = parse("word/_rels/document.xml.rels", Links())?.found.orEmpty()
    val notes = parse("word/footnotes.xml", Body(styles, lists, emptyMap(), "footnote", checkCancelled))
    val body = parse(DOCUMENT, Body(styles, lists, links, null, checkCancelled)) ?: throw IOException("Not a Word file")
    val used = body.notes.mapNotNull { id -> notes?.pieces?.get(id)?.let { "<p><sup>${body.notes.indexOf(id) + 1}</sup> $it</p>" } }
    Words(body.html() + if (used.isEmpty()) "" else "<p></p>" + used.joinToString(""), body.pictures)
  }

  private abstract class Handler : DefaultHandler() {
    protected fun Attributes.word(name: String): String? = getValue(W, name) ?: getValue(STRICT, name)
    protected fun ours(uri: String) = uri == W || uri == STRICT
    /** Nothing outside of the file is ever read. */
    override fun resolveEntity(publicId: String?, systemId: String?) = InputSource(StringReader(""))
  }

  private enum class Kind { PLAIN, H1, H2, H3, CONTENTS }

  /** The name of a style is always in English, in whatever language Word is. */
  private class Styles : Handler() {
    val found = HashMap<String, Kind>()
    private var id = ""
    override fun startElement(uri: String, localName: String, qName: String, attributes: Attributes) {
      if (!ours(uri)) return
      when (localName) {
        "style" -> id = attributes.word("styleId").orEmpty()
        "name" -> kindOf(attributes.word("val").orEmpty())?.let { found[id] = it }
      }
    }
  }

  private fun kindOf(name: String): Kind? = when {
    name.equals("title", true) || name.equals("heading 1", true) -> Kind.H1
    name.equals("heading 2", true) || name.equals("subtitle", true) -> Kind.H2
    name.startsWith("heading ", true) -> Kind.H3
    name.startsWith("toc ", true) -> Kind.CONTENTS
    else -> null
  }

  /** Which lists have numbers, and which a sign. */
  private class Lists : Handler() {
    private val kinds = HashMap<String, HashMap<Int, Boolean>>()
    private val numbers = HashMap<String, String>()
    private var abstract: String? = null
    private var number: String? = null
    private var level = 0
    override fun startElement(uri: String, localName: String, qName: String, attributes: Attributes) {
      if (!ours(uri)) return
      when (localName) {
        "abstractNum" -> { abstract = attributes.word("abstractNumId"); number = null }
        "num" -> { number = attributes.word("numId"); abstract = null }
        "abstractNumId" -> number?.let { numbers[it] = attributes.word("val").orEmpty() }
        "lvl" -> level = attributes.word("ilvl")?.toIntOrNull() ?: 0
        "numFmt" -> abstract?.let { kinds.getOrPut(it) { HashMap() }[level] = attributes.word("val") !in listOf("bullet", "none") }
      }
    }
    fun numbered(id: String, level: Int): Boolean = kinds[numbers[id]]?.get(level) == true
  }

  private class Links : Handler() {
    val found = HashMap<String, String>()
    override fun startElement(uri: String, localName: String, qName: String, attributes: Attributes) {
      if (localName != "Relationship" || attributes.getValue("TargetMode") != "External") return
      val target = attributes.getValue("Target").orEmpty()
      if (target.startsWith("http://") || target.startsWith("https://") || target.startsWith("mailto:")) found[attributes.getValue("Id").orEmpty()] = target
    }
  }

  private class Paragraph {
    var kind = Kind.PLAIN
    var list: String? = null
    var level = 0
    var place: String? = null
    val html = StringBuilder()
  }

  /** What is written, in order. With [apart] the text is kept in pieces, one for each of those elements, by their number. */
  private class Body(
    private val styles: Map<String, Kind>, private val lists: Lists?, private val links: Map<String, String>, private val apart: String?,
    private val checkCancelled: () -> Unit,
  ) : Handler() {
    val pieces = HashMap<String, String>()
    val notes = ArrayList<String>()
    var pictures = 0
      private set
    private val out = StringBuilder()
    private val open = ArrayList<Boolean>()
    /** A text box has its paragraphs inside of another one. */
    private val paragraphs = ArrayList<Paragraph>()
    private var piece = ""
    private var tables = 0
    private var heading = false
    private var firstRow = false
    private var cellBegun = false
    private var continued = false
    private var inRun = false
    private var inText = false
    private var skipped = 0
    private var bold = false
    private var italic = false
    private var under = false
    private var struck = false
    private var raised: String? = null
    private var link: String? = null
    private var seen = 0

    fun html(): String { closeLists(); return out.toString() }

    override fun startElement(uri: String, localName: String, qName: String, attributes: Attributes) {
      if (++seen % 512 == 0) checkCancelled()
      if (uri == MATH) { if (localName == "t") inText = skipped == 0; return }
      // The same drawing again, for an older Word.
      if (localName == "Fallback") skipped++
      if (localName == "blip" && skipped == 0) pictures++
      if (localName == "imagedata" && skipped == 0) pictures++
      if (!ours(uri)) return
      val on = attributes.word("val").let { it == null || it !in OFF }
      val now = paragraphs.lastOrNull()
      when (localName) {
        "p" -> paragraphs += Paragraph()
        "pStyle" -> now?.kind = styles[attributes.word("val")] ?: kindOf(attributes.word("val").orEmpty()) ?: Kind.PLAIN
        "outlineLvl" -> if (now?.kind == Kind.PLAIN) attributes.word("val")?.toIntOrNull()?.let { now.kind = when (it) { 0 -> Kind.H1; 1 -> Kind.H2; in 2..8 -> Kind.H3; else -> Kind.PLAIN } }
        "numId" -> now?.list = attributes.word("val")?.takeIf { it != "0" }
        "ilvl" -> now?.level = attributes.word("val")?.toIntOrNull()?.coerceIn(0, 8) ?: 0
        "jc" -> if (!inRun) now?.place = when (attributes.word("val")) { "center" -> "center"; "right", "end" -> "right"; else -> null }
        "r" -> { inRun = true; bold = false; italic = false; under = false; struck = false; raised = null }
        "b" -> if (inRun) bold = on
        "i" -> if (inRun) italic = on
        "u" -> if (inRun) under = attributes.word("val").let { it != null && it != "none" }
        "strike", "dstrike" -> if (inRun) struck = on
        "vertAlign" -> if (inRun) raised = when (attributes.word("val")) { "superscript" -> "sup"; "subscript" -> "sub"; else -> null }
        "t" -> inText = skipped == 0
        "tab" -> if (inRun) say(" ")
        "br", "cr" -> if (inRun && skipped == 0) now?.html?.append("<br>")
        "noBreakHyphen" -> say("-")
        "del", "moveFrom", "instrText", "delText", "delInstrText" -> skipped++
        "hyperlink" -> link = links[attributes.getValue(RELATIONS, "id")]
        "footnoteReference" -> if (skipped == 0) attributes.word("id")?.let { id ->
          if (id !in notes) notes += id
          now?.html?.append("<sup>")?.append(notes.indexOf(id) + 1)?.append("</sup>")
        }
        "tbl" -> if (++tables == 1) { closeLists(); out.append("<table>"); heading = false; firstRow = true }
        "tblLook" -> if (tables == 1) heading = attributes.word("firstRow") == "1" || attributes.word("val")?.toIntOrNull(16)?.let { it and 0x20 != 0 } == true
        "tblHeader" -> if (tables == 1 && firstRow) heading = true
        "tr" -> if (tables == 1) out.append("<tr>")
        "tc" -> if (tables == 1) { cellBegun = false; continued = false; cell = StringBuilder(); span = 1 }
        "gridSpan" -> if (tables == 1) span = attributes.word("val")?.toIntOrNull()?.coerceIn(1, 64) ?: 1
        "vMerge" -> if (tables == 1) continued = attributes.word("val") != "restart"
      }
      if (localName == apart) { piece = attributes.word("id").orEmpty(); out.setLength(0) }
    }

    private var cell: StringBuilder? = null
    private var span = 1

    override fun characters(ch: CharArray, start: Int, length: Int) { if (inText) say(String(ch, start, length)) }

    private fun say(text: String) {
      if (skipped > 0) return
      val into = paragraphs.lastOrNull()?.html ?: return
      val tags = buildList {
        link?.let { add("a") }
        if (bold) add("b"); if (italic) add("i"); if (under) add("u"); if (struck) add("s")
        raised?.let(::add)
      }
      for (tag in tags) into.append(if (tag == "a") "<a href=\"${escape(link!!)}\">" else "<$tag>")
      into.append(escape(text))
      for (tag in tags.asReversed()) into.append("</$tag>")
    }

    override fun endElement(uri: String, localName: String, qName: String) {
      if (uri == MATH) { if (localName == "t") inText = false; return }
      if (localName == "Fallback") skipped--
      if (!ours(uri)) return
      when (localName) {
        "p" -> paragraphs.removeLastOrNull()?.let(::end)
        "r" -> { inRun = false; bold = false; italic = false; under = false; struck = false; raised = null }
        "t" -> inText = false
        "del", "moveFrom", "instrText", "delText", "delInstrText" -> skipped--
        "hyperlink" -> link = null
        "tc" -> if (tables == 1) {
          val tag = if (heading && firstRow) "th" else "td"
          out.append("<$tag").append(if (span > 1) " colspan=\"$span\">" else ">").append(if (continued) "" else cell).append("</$tag>")
          cell = null
        }
        "tr" -> if (tables == 1) { out.append("</tr>"); firstRow = false }
        "tbl" -> if (--tables == 0) out.append("</table>")
      }
      if (localName == apart) pieces[piece] = out.toString()
    }

    private fun end(paragraph: Paragraph) {
      // The table of contents says pages which are not there any more.
      if (skipped > 0 || paragraph.kind == Kind.CONTENTS) return
      val inside = cell
      if (inside != null) {
        if (cellBegun) inside.append("<br>")
        cellBegun = true
        inside.append(paragraph.html)
        return
      }
      if (apart != null) {
        if (out.isNotEmpty()) out.append("<br>")
        out.append(paragraph.html)
        return
      }
      val list = paragraph.list
      if (list != null && paragraph.kind == Kind.PLAIN) {
        val numbered = lists?.numbered(list, paragraph.level) == true
        while (open.size > paragraph.level + 1 || open.size == paragraph.level + 1 && open.last() != numbered) closeList()
        while (open.size <= paragraph.level) { open += numbered; out.append(if (numbered) "<ol>" else "<ul>") }
        out.append("<li>").append(paragraph.html).append("</li>")
        return
      }
      closeLists()
      val tag = when (paragraph.kind) { Kind.H1 -> "h1"; Kind.H2 -> "h2"; Kind.H3 -> "h3"; else -> "p" }
      out.append("<$tag").append(paragraph.place?.let { " style=\"text-align:$it\">" } ?: ">").append(paragraph.html).append("</$tag>")
    }

    private fun closeList() { out.append(if (open.removeAt(open.lastIndex)) "</ol>" else "</ul>") }
    private fun closeLists() { while (open.isNotEmpty()) closeList() }
  }

  private fun escape(text: String) = buildString(text.length) {
    for (c in text) when (c) {
      '<' -> append("&lt;")
      '>' -> append("&gt;")
      '&' -> append("&amp;")
      '"' -> append("&quot;")
      else -> append(c)
    }
  }

  /** A small file can say that it is an endless one. */
  private class Limited(private val input: InputStream, private var left: Long, private val checkCancelled: () -> Unit) : InputStream() {
    override fun read(): Int = input.read().also { if (it >= 0) spend(1) }
    override fun read(bytes: ByteArray, off: Int, len: Int): Int {
      checkCancelled()
      return input.read(bytes, off, len).also { if (it > 0) spend(it) }
    }
    private fun spend(count: Int) { left -= count; if (left < 0) throw IOException("Word file too large") }
  }

  private const val W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
  private const val STRICT = "http://purl.oclc.org/ooxml/wordprocessingml/main"
  private const val MATH = "http://schemas.openxmlformats.org/officeDocument/2006/math"
  private const val RELATIONS = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
  private val OFF = listOf("0", "false", "off", "none")
}
