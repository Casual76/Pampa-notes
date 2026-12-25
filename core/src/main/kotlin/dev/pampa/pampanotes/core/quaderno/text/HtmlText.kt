package dev.pampa.pampanotes.core.quaderno.text

import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.model.ParagraphAlignment
import dev.pampa.pampanotes.core.quaderno.model.ParagraphList
import dev.pampa.pampanotes.core.quaderno.model.ParagraphSpan
import dev.pampa.pampanotes.core.quaderno.model.ParagraphStyle
import dev.pampa.pampanotes.core.quaderno.model.TextScript
import dev.pampa.pampanotes.core.quaderno.model.TextSpan
import dev.pampa.pampanotes.core.quaderno.model.TextStyle
import dev.pampa.pampanotes.core.quaderno.model.TextTable

/**
 * What a browser or Word puts in the clipboard next to the plain words: titles, lists, tables, bold. Only text is read. Nothing is
 * loaded, nothing is run, and what is not known is skipped with its words kept. The colours stay where they were: on another paper,
 * or in the dark, they would not be seen.
 */
object HtmlText {
  const val MAX_INPUT = 4_000_000
  const val MAX_TEXT = 200_000

  /** Null when there are no words in it, or too many: then the plain ones of the clipboard are as good. */
  fun read(html: String): PageText? {
    if (html.length > MAX_INPUT) return null
    val from = html.indexOf("<!--StartFragment").let { if (it < 0) 0 else html.indexOf("-->", it).let { end -> if (end < 0) 0 else end + 3 } }
    val to = html.lastIndexOf("<!--EndFragment").let { if (it < from) html.length else it }
    return try {
      Reader(html, from, to, MAX_TEXT).read()
    } catch (_: IllegalArgumentException) {
      null
    }
  }

  class TooLong : IllegalArgumentException("More text than a note takes")

  /** All of a document which is read on purpose, and not only pasted. @throws TooLong rather than stopping in the middle. */
  fun readAll(html: String, limit: Int): PageText {
    if (html.length > limit * 16L) throw TooLong()
    return Reader(html, 0, html.length, limit).read() ?: PageText()
  }

  private class Element(val name: String, val style: TextStyle, val hidden: Boolean, val pre: Boolean) {
    var list: ParagraphList? = null
    var item: Item? = null
  }

  /** A line of a list. What comes after its first line, inside of it, has no sign of its own. */
  private class Item(var list: ParagraphList, val depth: Int) {
    var checked = false
    var written = false
  }

  private class Grid {
    val rows = ArrayList<MutableList<String>>()
    var cell: StringBuilder? = null
    var span = 1
    var head = true
    fun close() {
      val text = cell ?: return
      cell = null
      val row = rows.lastOrNull() ?: ArrayList<String>().also { rows += it }
      row += text.toString().trim { it == ' ' || it == '\n' }
      repeat(span - 1) { row += "" }
    }
  }

  private class Reader(private val html: String, private var at: Int, private val end: Int, private val limit: Int) {
    private val out = StringBuilder()
    private val spans = ArrayList<TextSpan>()
    private val lines = ArrayList<ParagraphSpan>()
    private val tables = ArrayList<TextTable>()
    private val stack = ArrayList<Element>()
    private var grids = 0
    private var inCells = 0
    private var grid: Grid? = null
    /** The table of the caption which is being read. */
    private var captioned: Grid? = null
    /** A space is waiting for the next word: at the end of a line there is none. */
    private var space = false
    private var spaceIn: Element? = null
    /** Word writes the sign of a list as words, between two marks. */
    private var sign: StringBuilder? = null
    private var wordItem: Item? = null
    /** The table which is being read had no beginning: some rows were copied without it, and nothing will say where they end. */
    private var headless = false

    fun read(): PageText? {
      while (at < end) {
        val next = html.indexOf('<', at).let { if (it < 0 || it > end) end else it }
        if (next > at) words(at, next)
        at = next
        if (at < end) markup()
      }
      // What was left open ends here: a table copied by halves is still a table.
      if (stack.isNotEmpty()) closeUntil(stack.first().name, emptySet())
      while (stack.isNotEmpty()) closeUntil(stack.last().name, emptySet())
      endLine()
      while (out.isNotEmpty() && out.last() == '\n' && tables.none { it.offset == out.length - 1 }) out.setLength(out.length - 1)
      val value = whole(out.toString())
      if (value.isBlank() && tables.isEmpty()) return null
      return PageText(value, merged(value), paragraphs = lines.filter { it.start < value.length }, tables = tables)
    }

    /** Half of a letter is not a letter: the sign of what cannot be read takes its place. */
    private fun whole(text: String): String {
      if (text.isValidUtf16()) return text
      val read = StringBuilder(text)
      for (i in read.indices) {
        val c = read[i]
        if (c.isHighSurrogate() && read.getOrNull(i + 1)?.isLowSurrogate() != true || c.isLowSurrogate() && (i == 0 || !read[i - 1].isHighSurrogate())) read.setCharAt(i, '\uFFFD')
      }
      return read.toString()
    }

    private fun merged(value: String): List<TextSpan> {
      val all = ArrayList<TextSpan>(spans.size)
      // One letter can be half in bold and half not: it is as it begins.
      fun edge(at: Int) = minOf(at, value.length).let { if (value.getOrNull(it)?.isLowSurrogate() == true) it + 1 else it }
      for (span in spans) {
        val start = edge(span.start)
        val stop = edge(span.end)
        if (start >= stop) continue
        val last = all.lastOrNull()
        if (last != null && last.end == start && last.style == span.style) all[all.lastIndex] = last.copy(end = stop) else all += TextSpan(start, stop, span.style)
      }
      return all
    }

    // ── Words ──────────────────────────────────────────────────────────────────────────────────────────────

    private fun words(from: Int, to: Int) {
      val top = stack.lastOrNull()
      if (top?.hidden == true) return
      sign?.let { it.append(html, from, to); return }
      var i = from
      while (i < to) {
        val c = html[i]
        if (c == '&') {
          val last = minOf(i + 10, to - 1)
          var stop = i + 1
          while (stop <= last && html[stop] != ';') stop++
          val read = if (stop in i + 2..last) entity(html.substring(i + 1, stop)) else null
          if (read != null) {
            for (letter in read) letter(letter, top, raw = false)
            i = stop + 1
            continue
          }
        }
        letter(c, top, raw = top?.pre == true)
        i++
      }
    }

    private fun letter(c: Char, element: Element?, raw: Boolean) {
      grid?.run {
        // Words between two cells are not of the table, and are not lost either.
        if (cell == null) {
          if (c <= ' ' || c == '\u00A0') return
          if (headless && stack.none { it.name == "tr" }) closeUntil("table", emptySet()) else {
            cell = StringBuilder()
            span = 1
          }
        }
      }
      val cell = grid?.cell
      if (raw && (c == '\n' || c == '\t')) {
        if (c == '\n') lineBreak() else put(c, element, cell)
        return
      }
      if (c == ' ' || c == '\n' || c == '\r' || c == '\t' || c == '\u00A0' || c == '\u000C') {
        if (raw) put(' ', element, cell) else if (!space) {
          space = true
          spaceIn = element
        }
        return
      }
      if (c < ' ' || c == '\uFEFF' || c == '\u200B') return
      val fresh = if (cell != null) cell.isEmpty() || cell.last() == '\n' else out.isEmpty() || out.last() == '\n'
      if (space && !fresh) put(' ', spaceIn, cell)
      space = false
      put(c, element, cell)
    }

    private fun put(c: Char, element: Element?, cell: StringBuilder?) {
      if (cell != null) {
        // What does not fit in a cell is found out when the table ends: its words go outside of it, and none of them is left out.
        if (++inCells > limit) throw TooLong()
        cell.append(c)
        return
      }
      if (out.isEmpty() || out.last() == '\n') beginLine()
      if (out.length >= limit) throw TooLong()
      val start = out.length
      out.append(c)
      val style = element?.style ?: TextStyle()
      if (style == TextStyle()) return
      val last = spans.lastOrNull()
      if (last != null && last.end == start && last.style == style) spans[spans.lastIndex] = last.copy(end = start + 1)
      else spans += TextSpan(start, start + 1, style)
    }

    // ── Lines ──────────────────────────────────────────────────────────────────────────────────────────────

    private fun beginLine() {
      val item = wordItem ?: stack.lastOrNull { it.item != null }?.item
      val quote = stack.any { it.name == "blockquote" }
      val align = alignment
      val style = ParagraphStyle(alignment = align, indent = item?.depth ?: 0, list = item?.list ?: ParagraphList.NONE,
        checked = item?.checked == true && item.list == ParagraphList.CHECKLIST, quote = quote && item == null)
      if (style != ParagraphStyle()) lines += ParagraphSpan(out.length, style, continuation = item?.written == true)
      item?.written = true
    }

    private val alignments = ArrayList<Pair<Int, ParagraphAlignment>>()
    private val alignment get() = alignments.lastOrNull()?.second ?: ParagraphAlignment.START

    /** The next words are on another line, if there are already some on this one. */
    private fun endLine() {
      space = false
      val cell = grid?.cell
      if (grid != null) {
        if (cell != null && cell.isNotEmpty() && cell.last() != '\n') cell.append('\n')
        return
      }
      if (out.isNotEmpty() && out.last() != '\n') out.append('\n')
    }

    private fun lineBreak() {
      space = false
      val cell = grid?.cell
      if (grid != null) { if (cell != null && ++inCells <= limit) cell.append('\n'); return }
      if (out.isNotEmpty() && out.length < limit) out.append('\n')
    }

    // ── Marks ──────────────────────────────────────────────────────────────────────────────────────────────

    private fun markup() {
      if (html.startsWith("<!--", at)) {
        at = html.indexOf("-->", at + 4).let { if (it < 0) end else it + 3 }
        return
      }
      if (html.startsWith("<!", at) || html.startsWith("<?", at)) {
        val stop = html.indexOf('>', at).let { if (it < 0) end else it + 1 }
        val mark = html.substring(at, minOf(stop, at + 40))
        if ("[if !supportLists]" in mark) sign = StringBuilder() else if ("[endif]" in mark) endSign()
        at = stop
        return
      }
      val closing = html.startsWith("</", at)
      var i = at + if (closing) 2 else 1
      if (i >= end || !html[i].isLetter()) {
        words(at, at + 1)
        at++
        return
      }
      val begins = i
      while (i < end && (html[i].isLetterOrDigit() || html[i] == '-' || html[i] == ':')) i++
      val name = html.substring(begins, i).lowercase()
      val attributes = i
      var quoted = '\u0000'
      var before = ' '
      while (i < end && (quoted != '\u0000' || html[i] != '>')) {
        // An apostrophe in the middle of a value does not begin one.
        if (quoted != '\u0000') { if (html[i] == quoted) quoted = '\u0000' } else if ((html[i] == '"' || html[i] == '\'') && before == '=') quoted = html[i]
        if (!html[i].isWhitespace()) before = html[i]
        i++
      }
      at = minOf(end, i + 1)
      // «<style/>» has nothing in it.
      if (!closing && name in RAW && html[i - 1] == '/') return
      if (closing) close(name) else open(name, html.substring(attributes, minOf(i, end)))
      if (!closing && name in RAW) {
        // Never closed, or not in what was copied: what follows is still not to be read.
        val stop = html.indexOf("</$name", at, ignoreCase = true)
        at = if (stop < 0 || stop > end) end else stop
      }
    }

    private fun open(name: String, attributes: String) {
      when (name) {
        "br" -> { lineBreak(); return }
        "hr" -> { endLine(); return }
        "input" -> { checkbox(attributes); return }
        in VOID -> return
      }
      // Some of them are left open, and end where the next one begins.
      if (name == "li") closeUntil("li", within = setOf("ul", "ol"))
      if (name == "p") closeUntil("p", within = BLOCKS - "p")
      if (name == "tr") closeUntil("tr", within = setOf("table"))
      if (name == "td" || name == "th") closeUntil(setOf("td", "th"), within = setOf("tr", "table"))
      // Some rows of a table, copied without it.
      if ((name == "tr" || name == "td" || name == "th") && grids == 0 && stack.none { it.hidden }) {
        open("table", "")
        headless = true
      }
      // What comes after the rows is not of them.
      if (headless && grids == 1 && name in BLOCKS && name !in IN_TABLE && name != "caption" && stack.none { it.name == "td" || it.name == "th" }) closeUntil("table", emptySet())
      if ((name == "td" || name == "th") && grids > 1) space = true
      if (name in IN_TABLE) closeUntil("caption", within = setOf("table"))
      val css = attribute(attributes, "style").orEmpty().lowercase()
      val parent = stack.lastOrNull()
      if (name in BLOCKS) {
        endLine()
        if (name != "p" && name != "div") wordItem = null
      }
      if (stack.size >= MAX_DEPTH) return
      val hidden = parent?.hidden == true || name in SKIPPED || property(css, "display") == "none"
      val element = Element(name, styled(name, css, attributes, parent?.style ?: TextStyle()), hidden, parent?.pre == true || name == "pre")
      stack += element
      if (hidden) return
      val place = property(css, "text-align") ?: attribute(attributes, "align")?.lowercase()
      if (name in BLOCKS && place != null) alignments += stack.size to when (place) {
        "center" -> ParagraphAlignment.CENTER
        "right", "end" -> ParagraphAlignment.END
        else -> ParagraphAlignment.START
      }
      when (name) {
        "ul", "menu" -> element.list = ParagraphList.BULLET
        "ol" -> element.list = ParagraphList.NUMBERED
        "li" -> element.item = Item(stack.lastOrNull { it.list != null }?.list ?: ParagraphList.BULLET,
          (stack.count { it.list != null } - 1).coerceIn(0, ParagraphStyle.MAX_INDENT))
        "p", "div" -> wordList(css, attribute(attributes, "class").orEmpty())
        "table" -> if (++grids == 1) { endLine(); grid = Grid() }
        // Above its table, which goes under that line.
        "caption" -> if (grids == 1 && captioned == null) { captioned = grid; grid = null }
        "tr" -> grid?.takeIf { grids == 1 }?.run { close(); rows += ArrayList<String>() }
        "td", "th" -> grid?.takeIf { grids == 1 }?.run {
          close()
          space = false
          cell = StringBuilder()
          span = attribute(attributes, "colspan")?.trim()?.toIntOrNull()?.coerceIn(1, TextTable.MAX_COLS) ?: 1
          if (rows.size <= 1 && name == "td") head = false
        }
      }
    }

    private fun close(name: String) {
      if (stack.none { it.name == name }) return
      if (name == "p" || name == "div") wordItem = null
      closeUntil(name, within = if (name == "table" || grids == 0) emptySet() else setOf("table"))
    }

    private fun closeUntil(name: String, within: Set<String>) = closeUntil(setOf(name), within)

    private fun closeUntil(names: Set<String>, within: Set<String>) {
      val found = stack.indexOfLast { it.name in names }
      if (found < 0 || stack.subList(found + 1, stack.size).any { it.name in within }) return
      while (stack.size > found) {
        val element = stack.removeAt(stack.lastIndex)
        if (element.name in BLOCKS && !element.hidden) endLine()
        if (element.name == "caption") captioned?.let { grid = it; captioned = null }
        while (alignments.isNotEmpty() && alignments.last().first > stack.size) alignments.removeAt(alignments.lastIndex)
        if (element.hidden) continue
        if (element.name == "td" || element.name == "th") { if (grids == 1) grid?.close() }
        else if (element.name == "table" && grids > 0 && --grids == 0) endTable()
      }
    }

    private fun endTable() {
      headless = false
      val read = grid ?: return
      grid = null
      read.close()
      space = false
      val rows = read.rows.filter { row -> row.isNotEmpty() }.map { row -> row.map(::whole) }
      val columns = rows.maxOfOrNull { it.size } ?: return
      if (rows.all { row -> row.all { it.isEmpty() } }) return
      val fits = rows.size <= TextTable.MAX_ROWS && columns <= TextTable.MAX_COLS && tables.size < TextTable.MAX_TABLES_PER_PAGE &&
        rows.all { row -> row.all { it.length <= TextTable.MAX_CELL_CHARS } } && rows.sumOf { row -> row.sumOf { it.length.toLong() } } <= TextTable.MAX_TABLE_CHARS
      // A page can be laid out with a table around all of it: with one cell only the words count.
      if (!fits || rows.size == 1 && columns == 1) {
        for (row in rows) {
          endLine()
          for (c in row.joinToString("\t")) if (c == '\n') lineBreak() else put(c, null, null)
        }
        endLine()
        return
      }
      val even = rows.map { row -> row + List(columns - row.size) { "" } }
      endLine()
      // It is under the line which ends here. Right after another one, or at the beginning, that line has nothing in it.
      if (out.isEmpty() || tables.lastOrNull()?.offset == out.length - 1) out.append('\n')
      tables += TextTable(offset = out.length - 1, rows = even, headerRow = read.head && even.size > 1)
    }

    /** «☐» of a list to be ticked, as other apps write it. */
    private fun checkbox(attributes: String) {
      if (attribute(attributes, "type")?.lowercase() != "checkbox") return
      val item = stack.lastOrNull { it.item != null }?.item ?: return
      if (item.written) return
      item.list = ParagraphList.CHECKLIST
      item.checked = Regex("(?i)(^|\\s)checked(\\s|=|/|$)").containsMatchIn(attributes)
    }

    /** Word has no lists here: a line says of which one it is, and at which depth. */
    private fun wordList(css: String, kind: String) {
      val list = property(css, "mso-list")
      wordItem = if (list == null || list == "ignore" || "MsoListParagraph" !in kind && "level" !in list) null
        else Item(ParagraphList.BULLET, ((Regex("level(\\d)").find(list)?.groupValues?.get(1)?.toInt() ?: 1) - 1).coerceIn(0, ParagraphStyle.MAX_INDENT))
    }

    private fun endSign() {
      val read = sign ?: return
      sign = null
      wordItem?.takeIf { !it.written }?.list = if (read.replace(Regex("&#?\\w+;"), "").any { it.isDigit() }) ParagraphList.NUMBERED else ParagraphList.BULLET
    }

    // ── Look ───────────────────────────────────────────────────────────────────────────────────────────────

    private fun styled(name: String, css: String, attributes: String, from: TextStyle): TextStyle {
      var style = when (name) {
        "b", "strong", "th" -> from.copy(bold = true)
        "i", "em", "cite", "dfn" -> from.copy(italic = true)
        "u", "ins" -> from.copy(underline = true)
        "s", "strike", "del" -> from.copy(strike = true)
        "sup" -> from.copy(script = TextScript.SUPERSCRIPT)
        "sub" -> from.copy(script = TextScript.SUBSCRIPT)
        "h1" -> from.preset(TextPreset.TITLE)
        "h2" -> from.preset(TextPreset.SUBTITLE)
        "h3", "h4", "h5", "h6" -> from.preset(TextPreset.HEADING_3)
        else -> from
      }
      if (css.isEmpty()) return style
      property(css, "font-weight")?.let { weight ->
        style = style.copy(bold = weight.startsWith("bold") || (weight.toIntOrNull() ?: 0) >= 600)
      }
      property(css, "font-style")?.let { style = style.copy(italic = it == "italic" || it == "oblique") }
      (property(css, "text-decoration") ?: property(css, "text-decoration-line"))?.let {
        style = style.copy(underline = "underline" in it && name != "a", strike = "line-through" in it)
      }
      property(css, "vertical-align")?.let {
        if (it == "super") style = style.copy(script = TextScript.SUPERSCRIPT) else if (it == "sub") style = style.copy(script = TextScript.SUBSCRIPT)
      }
      return style
    }

    private fun TextStyle.preset(preset: TextPreset) = copy(bold = preset.bold, fontSize = preset.size)

    private fun property(css: String, name: String): String? {
      var from = 0
      while (from < css.length) {
        val stop = css.indexOf(';', from).let { if (it < 0) css.length else it }
        val colon = css.indexOf(':', from)
        if (colon in from until stop && css.substring(from, colon).trim() == name) return css.substring(colon + 1, stop).removeSuffix("!important").trim()
        from = stop + 1
      }
      return null
    }

    private fun attribute(text: String, name: String): String? {
      var i = 0
      while (i < text.length) {
        while (i < text.length && (text[i].isWhitespace() || text[i] == '/')) i++
        val begins = i
        while (i < text.length && text[i] != '=' && !text[i].isWhitespace() && text[i] != '/') i++
        val key = text.substring(begins, i)
        while (i < text.length && text[i].isWhitespace()) i++
        var value = ""
        if (i < text.length && text[i] == '=') {
          i++
          while (i < text.length && text[i].isWhitespace()) i++
          if (i < text.length && (text[i] == '"' || text[i] == '\'')) {
            val stop = text.indexOf(text[i], i + 1).let { if (it < 0) text.length else it }
            value = text.substring(i + 1, stop)
            i = stop + 1
          } else {
            val from = i
            while (i < text.length && !text[i].isWhitespace()) i++
            value = text.substring(from, i)
          }
        }
        if (key.equals(name, ignoreCase = true)) return value
        if (i == begins) i++
      }
      return null
    }
  }

  private fun entity(name: String): String? {
    if (name.startsWith("#")) {
      val code = (if (name.length > 1 && (name[1] == 'x' || name[1] == 'X')) name.drop(2).toIntOrNull(16) else name.drop(1).toIntOrNull()) ?: return null
      return if (code in 1..0x10FFFF && code !in 0xD800..0xDFFF) String(Character.toChars(code)) else null
    }
    NAMED[name]?.let { return it }
    val at = LATIN.indexOf(name)
    return if (at < 0) null else (160 + at).toChar().toString()
  }

  private const val MAX_DEPTH = 200
  private val RAW = setOf("script", "style", "title", "textarea", "noscript")
  private val SKIPPED = RAW + setOf("head", "template", "svg", "math", "object", "iframe", "button", "select")
  private val IN_TABLE = setOf("tr", "td", "th", "thead", "tbody", "tfoot")
  private val VOID = setOf("img", "meta", "link", "col", "area", "base", "source", "track", "wbr", "embed", "param")
  private val BLOCKS = setOf("p", "div", "h1", "h2", "h3", "h4", "h5", "h6", "ul", "ol", "menu", "li", "blockquote", "pre", "table", "tr", "caption",
    "section", "article", "header", "footer", "main", "aside", "nav", "figure", "figcaption", "address", "dl", "dt", "dd", "body", "form", "details", "summary")
  private val NAMED = mapOf("amp" to "&", "lt" to "<", "gt" to ">", "quot" to "\"", "apos" to "'", "ldquo" to "“", "rdquo" to "”", "lsquo" to "‘", "rsquo" to "’",
    "sbquo" to "‚", "bdquo" to "„", "ndash" to "–", "mdash" to "—", "hellip" to "…", "euro" to "€", "bull" to "•", "trade" to "™", "ensp" to " ", "emsp" to " ",
    "thinsp" to " ", "minus" to "−", "infin" to "∞", "ne" to "≠", "le" to "≤", "ge" to "≥", "asymp" to "≈", "rarr" to "→", "larr" to "←", "uarr" to "↑", "darr" to "↓",
    "harr" to "↔", "alpha" to "α", "beta" to "β", "gamma" to "γ", "delta" to "δ", "Delta" to "Δ", "lambda" to "λ", "mu" to "μ", "pi" to "π", "sigma" to "σ", "Sigma" to "Σ",
    "theta" to "θ", "phi" to "φ", "omega" to "ω", "Omega" to "Ω", "sum" to "∑", "radic" to "√", "int" to "∫", "part" to "∂")
  /** From 160 on, as they are in Latin-1. */
  private val LATIN = ("nbsp iexcl cent pound curren yen brvbar sect uml copy ordf laquo not shy reg macr deg plusmn sup2 sup3 acute micro para middot cedil sup1 ordm raquo " +
    "frac14 frac12 frac34 iquest Agrave Aacute Acirc Atilde Auml Aring AElig Ccedil Egrave Eacute Ecirc Euml Igrave Iacute Icirc Iuml ETH Ntilde Ograve Oacute Ocirc Otilde " +
    "Ouml times Oslash Ugrave Uacute Ucirc Uuml Yacute THORN szlig agrave aacute acirc atilde auml aring aelig ccedil egrave eacute ecirc euml igrave iacute icirc iuml eth " +
    "ntilde ograve oacute ocirc otilde ouml divide oslash ugrave uacute ucirc uuml yacute thorn yuml").split(' ')
}
