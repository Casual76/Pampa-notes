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
import org.xml.sax.SAXException
import org.xml.sax.ext.DefaultHandler2

/**
 * A Word file as the simplest page which says the same: titles, lists, tables, bold, formulas in a line, and its notes at the end. It is read
 * by [HtmlText], as what is copied from Word. How the page looked, its pictures and its drawings are not in it.
 */
object WordHtml {
  private const val DOCUMENT = "word/document.xml"
  private const val MAX_XML = 128L shl 20
  /** The other files only say how it is written. */
  private const val MAX_OTHER = 16L shl 20
  /** Much more than a note takes, with all its marks. */
  private const val MAX_HTML = 8_000_000
  private const val MAX_INSIDE = 64

  fun isWord(file: File): Boolean = ZipFile(file).use { it.getEntry(DOCUMENT) != null }

  /** @throws IOException when it is not a Word file, or it is broken. @throws HtmlText.TooLong when it is more than anybody would read. */
  fun read(file: File, checkCancelled: () -> Unit = {}): String = ZipFile(file).use { zip ->
    fun <T : Handler> parse(name: String, handler: T): T? {
      val entry = zip.getEntry(name) ?: return null
      val most = if (name == DOCUMENT) MAX_XML else MAX_OTHER
      try {
        val reader = SAXParserFactory.newInstance().apply { isNamespaceAware = true }.newSAXParser().xmlReader
        reader.contentHandler = handler
        reader.entityResolver = handler
        reader.errorHandler = handler
        reader.setProperty("http://xml.org/sax/properties/lexical-handler", handler)
        zip.getInputStream(entry).use { reader.parse(InputSource(Limited(it, most, checkCancelled))) }
      } catch (broken: SAXException) {
        throw IOException("Word file not readable", broken)
      }
      return handler
    }
    val styles = parse("word/styles.xml", Styles())
    val lists = parse("word/numbering.xml", Lists())
    val under = parse("word/footnotes.xml", Body(styles, lists, "footnote", checkCancelled))
    val after = parse("word/endnotes.xml", Body(styles, lists, "endnote", checkCancelled))
    val body = parse(DOCUMENT, Body(styles, lists, null, checkCancelled)) ?: throw IOException("Not a Word file")
    val notes = body.notes.mapNotNull { (note, number) ->
      (if (note.first == "footnote") under else after)?.pieces?.get(note.second)?.let { "<p><sup>$number</sup> $it</p>" }
    }
    if (notes.isEmpty()) body.html() else notes.joinToString("", body.html() + BLANK)
  }

  private abstract class Handler : DefaultHandler2() {
    protected fun Attributes.word(name: String): String? = getValue(W, name) ?: getValue(STRICT, name)
    protected fun ours(uri: String) = uri == W || uri == STRICT
    /** Nothing outside of the file is ever read, and nobody writes a Word file with a text which stands for another one. */
    override fun resolveEntity(publicId: String?, systemId: String?) = InputSource(StringReader(""))
    override fun startDTD(name: String?, publicId: String?, systemId: String?): Unit = throw SAXException("Not of Word")
  }

  private enum class Kind { PLAIN, H1, H2, H3, CONTENTS }

  /** The name of a style is always in English, in whatever language Word is. What it does not say is said by the one it comes from. */
  private class Styles : Handler() {
    private class Style { var kind: Kind? = null; var level: Kind? = null; var from: String? = null; var list: String? = null; var depth = 0 }
    private val all = HashMap<String, Style>()
    private var now = Style()
    override fun startElement(uri: String, localName: String, qName: String, attributes: Attributes) {
      if (!ours(uri)) return
      val value = attributes.word("val")
      when (localName) {
        "style" -> now = Style().also { all[attributes.word("styleId").orEmpty()] = it }
        "name" -> now.kind = kindOf(value.orEmpty())
        "basedOn" -> now.from = value
        "outlineLvl" -> now.level = levelOf(value)
        "numId" -> now.list = value
        "ilvl" -> now.depth = depthOf(value)
      }
    }
    private fun <T> find(id: String?, read: (Style) -> T?): T? = generateSequence(all[id]) { all[it.from] }.take(16).firstNotNullOfOrNull(read)
    fun kind(id: String?): Kind? = find(id) { it.kind ?: it.level }
    fun list(id: String?): Pair<String, Int>? = find(id) { style -> style.list?.let { it to style.depth } }
  }

  private fun kindOf(name: String): Kind? = when {
    name.equals("title", true) || name.equals("heading 1", true) -> Kind.H1
    name.equals("heading 2", true) || name.equals("subtitle", true) -> Kind.H2
    name.startsWith("heading ", true) -> Kind.H3
    name.startsWith("toc ", true) -> Kind.CONTENTS
    else -> null
  }
  private fun levelOf(value: String?): Kind? = when (value?.toIntOrNull()) { null -> null; 0 -> Kind.H1; 1 -> Kind.H2; in 2..8 -> Kind.H3; else -> Kind.PLAIN }
  private fun depthOf(value: String?): Int = value?.toIntOrNull()?.coerceIn(0, 8) ?: 0

  /** Which lists have numbers, which a sign, and which nothing at all. */
  private class Lists : Handler() {
    private val kinds = HashMap<String, HashMap<Int, String?>>()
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
        "lvl" -> level = depthOf(attributes.word("ilvl"))
        "numFmt" -> abstract?.let { kinds.getOrPut(it) { HashMap() }[level] = when (attributes.word("val")) { "bullet" -> "ul"; "none" -> null; else -> "ol" } }
      }
    }
    fun tag(id: String, level: Int): String? = kinds[numbers[id]].let { if (it == null || level !in it) "ul" else it[level] }
  }

  private class Room { private var left = MAX_HTML; fun take(count: Int) { left -= count; if (left < 0) throw HtmlText.TooLong() } }

  private class Paragraph(private val room: Room) {
    var kind = Kind.PLAIN
    var list: String? = null
    var level = 0
    var place: String? = null
    /** The ones of the text boxes which are anchored in it: they come after it. */
    val boxes = ArrayList<Paragraph>()
    private val html = StringBuilder()
    private var open = emptyList<String>()

    fun say(text: String, tags: List<String>) {
      if (text.isEmpty()) return
      if (tags != open) { close(); for (tag in tags) add("<$tag>"); open = tags }
      add(escape(text))
    }
    fun mark(text: String) { close(); add(text) }
    fun html(): String { close(); return html.toString() }
    private fun close() { for (tag in open.asReversed()) add("</$tag>"); open = emptyList() }
    private fun add(text: String) { room.take(text.length); html.append(text) }
  }

  private data class Look(val bold: Boolean = false, val italic: Boolean = false, val under: Boolean = false, val struck: Boolean = false, val raised: String? = null) {
    val tags = listOfNotNull("b".takeIf { bold }, "i".takeIf { italic }, "u".takeIf { under }, "s".takeIf { struck }, raised)
  }

  /** A piece of a formula, until the one around it knows what to do with it. */
  private class Piece(val name: String) {
    val text = StringBuilder()
    var sign: String? = null
    var begin = "("
    var end = ")"
  }

  /** What is written, in order. With [apart] the text is kept in pieces, one for each of those elements, by their number. */
  private class Body(private val styles: Styles?, private val lists: Lists?, private val apart: String?, private val checkCancelled: () -> Unit) : Handler() {
    val pieces = HashMap<String, String>()
    /** «footnote» or «endnote» with its name, and the number it is called by. */
    val notes = LinkedHashMap<Pair<String, String>, Int>()
    private val room = Room()
    private val out = StringBuilder()
    private val open = ArrayList<String>()
    /** A text box has its paragraphs inside of another one. */
    private val paragraphs = ArrayList<Paragraph>()
    /** Null outside of a run, where a sign says how the paragraph is and not its words. Under it, the ones around a text box. */
    private val looks = arrayListOf<Look?>(null)
    private val formula = ArrayList<Piece>()
    private val words = StringBuilder()
    private var piece = ""
    private var tables = 0
    private var heading = false
    private var firstRow = false
    private var cell: StringBuilder? = null
    private var cellBegun = false
    private var continued = false
    private var span = 1
    private var inText = false
    private var skipped = 0
    private var blank = true
    private var seen = 0

    fun html(): String { closeLists(); return out.toString() }

    private fun add(text: String) { room.take(text.length); out.append(text) }
    private inline fun look(change: Look.() -> Look) { looks.last()?.let { looks[looks.lastIndex] = it.change() } }

    override fun startElement(uri: String, localName: String, qName: String, attributes: Attributes) {
      if (++seen % 512 == 0) checkCancelled()
      if (skipped > 0 || localName in SKIPPED) { if (localName in SKIPPED) skipped++; return }
      if (uri == MATH) { formula(localName, attributes); return }
      if (!ours(uri)) return
      val value = attributes.word("val")
      val on = value == null || value !in OFF
      val now = paragraphs.lastOrNull()
      when (localName) {
        "p" -> { if (paragraphs.size == MAX_INSIDE) throw IOException("Word file not readable"); paragraphs += Paragraph(room) }
        "pStyle" -> now?.run { kind = styles?.kind(value) ?: kindOf(value.orEmpty()) ?: Kind.PLAIN; styles?.list(value)?.let { list = it.first.takeIf { id -> id != "0" }; level = it.second } }
        "outlineLvl" -> if (now?.kind == Kind.PLAIN) now.kind = levelOf(value) ?: Kind.PLAIN
        "numId" -> now?.list = value?.takeIf { it != "0" }
        "ilvl" -> now?.level = depthOf(value)
        "jc" -> if (looks.last() == null) now?.place = when (value) { "center" -> "center"; "right", "end" -> "right"; else -> null }
        "r" -> looks[looks.lastIndex] = Look()
        "txbxContent" -> looks += null
        "b" -> look { copy(bold = on) }
        "i" -> look { copy(italic = on) }
        "u" -> look { copy(under = value != null && value != "none") }
        "strike", "dstrike" -> look { copy(struck = on) }
        "vertAlign" -> look { copy(raised = when (value) { "superscript" -> "sup"; "subscript" -> "sub"; else -> null }) }
        "t" -> inText = true
        "tab" -> if (looks.last() != null) say(" ")
        "br", "cr" -> if (looks.last() != null) now?.mark("<br>")
        "noBreakHyphen" -> say("-")
        "sym" -> say(symbol(attributes.word("font"), attributes.word("char")?.toIntOrNull(16)))
        "footnoteReference", "endnoteReference" -> attributes.word("id")?.let { id ->
          now?.mark("<sup>${notes.getOrPut(localName.removeSuffix("Reference") to id) { notes.size + 1 }}</sup>")
        }
        "tbl" -> if (++tables == 1) { closeLists(); add("<table>"); heading = false; firstRow = true }
        "tblLook" -> if (tables == 1) heading = attributes.word("firstRow")?.let { it !in OFF } ?: (value?.toIntOrNull(16)?.let { it and 0x20 != 0 } == true)
        "tblHeader" -> if (tables == 1 && firstRow && on) heading = true
        "tr" -> if (tables == 1) add("<tr>")
        "tc" -> if (tables == 1) { cellBegun = false; continued = false; cell = StringBuilder(); span = 1 }
        "gridSpan" -> if (tables == 1) span = value?.toIntOrNull()?.coerceIn(1, 64) ?: 1
        "vMerge" -> if (tables == 1) continued = value != "restart"
      }
      if (localName == apart) { piece = attributes.word("id").orEmpty(); out.setLength(0) }
    }

    override fun characters(ch: CharArray, start: Int, length: Int) {
      if (!inText || skipped > 0) return
      room.take(length)
      words.append(ch, start, length)
    }

    private fun say(text: String) { paragraphs.lastOrNull()?.say(text, looks.last()?.tags.orEmpty()) }

    override fun endElement(uri: String, localName: String, qName: String) {
      if (skipped > 0) { if (localName in SKIPPED) skipped--; return }
      if (localName == "t") {
        inText = false
        if (formula.isEmpty()) say(words.toString()) else formula.last().text.append(words)
        words.setLength(0)
      }
      if (uri == MATH) { endFormula(localName); return }
      if (!ours(uri)) return
      when (localName) {
        "p" -> paragraphs.removeLastOrNull()?.let { ended ->
          val around = paragraphs.lastOrNull()
          // The words of a cell are of that cell, also in a table which is in a box.
          if (around == null || cell != null) place(ended) else {
            around.boxes += ended
            around.boxes += ended.boxes
            ended.boxes.clear()
          }
        }
        "r" -> looks[looks.lastIndex] = null
        "txbxContent" -> if (looks.size > 1) looks.removeAt(looks.lastIndex)
        "tc" -> if (tables == 1) {
          val tag = if (heading && firstRow) "th" else "td"
          add("<$tag" + (if (span > 1) " colspan=\"$span\">" else ">") + (if (continued) "" else cell) + "</$tag>")
          cell = null
        }
        "tr" -> if (tables == 1) { add("</tr>"); firstRow = false }
        "tbl" -> if (--tables == 0) { add("</table>"); blank = false }
      }
      if (localName == apart) pieces[piece] = out.toString()
    }

    private fun place(paragraph: Paragraph) {
      // The table of contents says pages which are not there any more.
      if (paragraph.kind == Kind.CONTENTS) { paragraph.boxes.forEach(::place); return }
      val inside = cell
      if (inside != null || apart != null) {
        for (one in listOf(paragraph) + paragraph.boxes) {
          val html = one.html()
          room.take(html.length + 4)
          if (inside != null) { if (cellBegun) inside.append("<br>"); cellBegun = true; inside.append(html) }
          else { if (out.isNotEmpty()) out.append("<br>"); out.append(html) }
        }
        return
      }
      val html = paragraph.html()
      val tag = paragraph.list?.takeIf { paragraph.kind == Kind.PLAIN }?.let { if (lists == null) "ul" else lists.tag(it, paragraph.level) }
      if (tag != null) {
        while (open.size > paragraph.level + 1 || open.size == paragraph.level + 1 && open.last() != tag) closeList()
        while (open.size <= paragraph.level) { open += tag; add("<$tag>") }
        add("<li>" + (listOf(html) + paragraph.boxes.map { it.html() }.filter { it.isNotEmpty() }).joinToString("<br>") + "</li>")
        blank = false
        return
      }
      closeLists()
      // A line which was left empty, but not a page of them.
      if (html.isNotEmpty()) {
        val name = when (paragraph.kind) { Kind.H1 -> "h1"; Kind.H2 -> "h2"; Kind.H3 -> "h3"; else -> "p" }
        add("<$name" + (paragraph.place?.let { " style=\"text-align:$it\">" } ?: ">") + html + "</$name>")
      } else if (!blank && paragraph.boxes.isEmpty()) add(BLANK)
      blank = html.isEmpty()
      paragraph.boxes.forEach(::place)
    }

    private fun closeList() = add("</${open.removeAt(open.lastIndex)}>")
    private fun closeLists() { while (open.isNotEmpty()) closeList() }

    // ── Formulas ───────────────────────────────────────────────────────────────────────────────────────────

    private fun formula(name: String, attributes: Attributes) {
      val value = attributes.getValue(MATH, "val")
      when (name) {
        "t" -> inText = true
        "chr" -> formula.lastOrNull()?.sign = value
        "begChr" -> formula.lastOrNull()?.begin = value.orEmpty()
        "endChr" -> formula.lastOrNull()?.end = value.orEmpty()
        in FORMULA -> { if (formula.size == MAX_INSIDE) throw IOException("Word file not readable"); formula += Piece(name) }
      }
    }

    /** In one line: «(a+b)/2», «x^2», «√(x+1)». Only its letters, one after the other, would say something else. */
    private fun endFormula(name: String) {
      if (name !in FORMULA || formula.lastOrNull()?.name != name) return
      val ended = formula.removeAt(formula.lastIndex)
      val text = ended.text.toString()
      val around = formula.lastOrNull()
      val written = when (name) {
        "num" -> held(text)
        "den" -> "/" + held(text)
        "sup" -> if (text.isBlank()) "" else "^" + held(text)
        "sub" -> if (text.isBlank()) "" else "_" + held(text)
        "deg" -> { around?.sign = text.trim(); "" }
        "e" -> when (around?.name) {
          "rad" -> around.sign.orEmpty() + "√" + held(text)
          "d" -> if (around.text.isEmpty()) text else ", $text"
          "mr" -> if (around.text.isEmpty()) text else "  $text"
          "eqArr" -> if (around.text.isEmpty()) text else "; $text"
          else -> text
        }
        "d" -> ended.begin + text + ended.end
        "nary" -> (ended.sign ?: "∫") + text
        "mr" -> if (around?.text.isNullOrEmpty()) text else "; $text"
        "m" -> "[$text]"
        "fName" -> "$text "
        else -> text
      }
      room.take(written.length)
      if (around != null) around.text.append(written) else say(written)
    }

    private fun held(text: String): String = text.trim().let { if (it.length <= 1 || it.all(Char::isDigit)) it else "($it)" }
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

  /** The signs Word takes from a font of its own, where a number stands for a drawing: the ones which are found in a lesson. */
  private fun symbol(font: String?, code: Int?): String {
    val at = code?.and(0xFF) ?: return ""
    if (font.equals("Symbol", true)) return SYMBOLS.getOrNull(at)?.takeIf { it != ' ' }?.toString() ?: SIGNS[at].orEmpty()
    if (font?.startsWith("Wingdings", true) == true) return when (at) { 0xFC -> "✓"; 0xFB -> "✗"; 0xFE -> "☑"; 0xA8, 0x6F -> "☐"; 0xE0, 0xE8, 0xF0 -> "→"; else -> "•" }
    return if (code in 0x20 until 0xD800) String(Character.toChars(code)) else "•"
  }
  private val SYMBOLS = " ".repeat(0x41) + "ΑΒΧΔΕΦΓΗΙϑΚΛΜΝΟΠΘΡΣΤΥςΩΞΨΖ[∴]⊥_ αβχδεφγηιϕκλμνοπθρστυϖωξψζ{|}~"
  private val SIGNS = mapOf(0x22 to "∀", 0x24 to "∃", 0xA3 to "≤", 0xA5 to "∞", 0xAB to "↔", 0xAC to "←", 0xAE to "→", 0xB0 to "°", 0xB1 to "±", 0xB3 to "≥", 0xB4 to "×",
    0xB6 to "∂", 0xB7 to "•", 0xB8 to "÷", 0xB9 to "≠", 0xBA to "≡", 0xBB to "≈", 0xC7 to "∩", 0xC8 to "∪", 0xCC to "⊂", 0xCE to "∈", 0xCF to "∉", 0xD1 to "∇", 0xD6 to "√",
    0xD7 to "⋅", 0xDB to "⇔", 0xDE to "⇒", 0xE5 to "∑", 0xF2 to "∫")

  /** A small file can say that it is an endless one. */
  private class Limited(private val input: InputStream, private var left: Long, private val checkCancelled: () -> Unit) : InputStream() {
    override fun read(): Int = input.read().also { if (it >= 0) spend(1) }
    override fun read(bytes: ByteArray, off: Int, len: Int): Int {
      checkCancelled()
      return input.read(bytes, off, len).also { if (it > 0) spend(it) }
    }
    private fun spend(count: Int) { left -= count; if (left < 0) throw IOException("Word file too large") }
  }

  private const val BLANK = "<p><br></p>"
  private const val W = "http://schemas.openxmlformats.org/wordprocessingml/2006/main"
  private const val STRICT = "http://purl.oclc.org/ooxml/wordprocessingml/main"
  private const val MATH = "http://schemas.openxmlformats.org/officeDocument/2006/math"
  private val OFF = listOf("0", "false", "off", "none")
  /** What was cancelled, how it was before, and the same drawing again for an older Word. */
  private val SKIPPED = setOf("Fallback", "del", "moveFrom", "instrText", "delText", "delInstrText", "pPrChange", "rPrChange", "sectPrChange", "tblPrChange",
    "tblPrExChange", "trPrChange", "tcPrChange", "tblGridChange", "numberingChange")
  private val FORMULA = setOf("oMath", "f", "num", "den", "sup", "sub", "deg", "e", "rad", "nary", "d", "sSup", "sSub", "sSubSup", "sPre", "func", "fName", "lim", "limLow",
    "limUpp", "acc", "bar", "box", "borderBox", "groupChr", "eqArr", "m", "mr")
}
