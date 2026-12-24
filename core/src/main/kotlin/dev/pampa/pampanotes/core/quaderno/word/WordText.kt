package dev.pampa.pampanotes.core.quaderno.word

import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.ParagraphAlignment
import dev.pampa.pampanotes.core.quaderno.model.TextFont
import dev.pampa.pampanotes.core.quaderno.model.TextScript
import dev.pampa.pampanotes.core.quaderno.model.TextSpan
import dev.pampa.pampanotes.core.quaderno.model.TextStyle
import dev.pampa.pampanotes.core.quaderno.model.TextTable
import dev.pampa.pampanotes.core.quaderno.text.PageTextEditor
import dev.pampa.pampanotes.core.quaderno.text.RenderedParagraph
import dev.pampa.pampanotes.core.quaderno.text.TextLinks
import dev.pampa.pampanotes.core.quaderno.text.paragraphsForLayout
import dev.pampa.pampanotes.core.quaderno.text.isRtlParagraph
import java.io.Writer
import java.text.BreakIterator
import java.util.Locale
import kotlin.math.roundToInt

private fun Char.endsParagraph() = this == '\n' || this == '\r' || this == '\u2029'

private fun String.afterBreak(index: Int) =
  index + if (this[index] == '\r' && getOrNull(index + 1) == '\n') 2 else 1

private data class SliceStart(val offset: Int, val before: Float = 0f)

internal fun Writer.pageText(
  page: NotePage,
  paper: WordPaper,
  slices: List<WordSheet>,
  lastSection: Boolean,
  hyperlinks: Map<String, String> = emptyMap(),
  /** Where each sheet begins, when the pages have already said it. */
  pageStarts: List<Int>? = null,
) {
  val text = page.text.value
  for (span in page.text.spans) {
    checkpoint()
    require(span.start >= 0 && span.start < span.end && span.end <= text.length)
    require(!text[span.start].isLowSurrogate() && text.getOrNull(span.end)?.isLowSurrogate() != true)
    span.style.fontSize?.let { require(it in 1f..512f) }
  }
  val spans = PageTextEditor(page.text).runs
  val links = if (hyperlinks.isEmpty()) emptyList() else TextLinks.find(text, TextLinks.MAX_LINKS_PER_PAGE * (pageStarts?.size ?: 1))
  val paragraphs = page.text.paragraphsForLayout().associateBy { it.start }
  val tablesByBreak = page.text.tables.associateBy { it.offset + 1 }
  // Both LF and CRLF end just after the figure's LF. Pinning only removes the image link.
  val gaps = buildMap {
    for (figure in page.text.figures) put(figure.offset + 1, figure.height)
    for (table in page.text.tables) put(table.offset + 1, table.rows.size * 52 + 24)
  }
  val width = (page.width - 2 * MARGIN).coerceAtLeast(page.width / 2)
  val lastPicture = slices.indexOfLast { it.hasGraphics }
  val starts = if (pageStarts != null) pageStarts.map { SliceStart(it) } else if (slices.size > 1 && (lastPicture > 0 || gaps.isNotEmpty())) {
    estimateStarts(page, spans, paragraphs, gaps, width, slices, lastPicture)
  } else listOf(SliceStart(0))
  var slice = 0
  var span = 0
  var linkIndex = 0
  var cursor = 0
  var paragraphStart = 0

  fun draw() {
    checkpoint()
    val sheet = slices[slice++]
    sheet.forEachImage { id, tape -> picture(paper, sheet, id, tape) }
  }

  fun beginParagraph(
    newPage: Boolean,
    sectionEnd: Boolean,
    line: RenderedParagraph? = null,
    rtl: Boolean = false,
    before: Float = 0f,
    after: Int = 0,
  ) {
    val edge = if (rtl) "right" else "left"
    val lineSpacing = line?.style?.lineSpacing ?: 100
    write("<w:p><w:pPr>")
    if (newPage) write("<w:pageBreakBefore/>")
    if (line?.style?.quote == true) {
      write("""<w:pBdr><w:$edge w:val="single" w:sz="12" w:space="6" w:color="auto"/></w:pBdr>""")
    }
    if (rtl) write("<w:bidi/>")
    if (before > 0f || after > 0 || lineSpacing != 100) {
      write("<w:spacing")
      if (before > 0f) write(""" w:before="${(before * paper.scale).roundToInt()}"""")
      if (after > 0) write(""" w:after="${(after * paper.scale).roundToInt()}"""")
      // Auto spacing is measured in 240ths of a line. Single spacing comes from Normal.
      if (lineSpacing != 100) write(""" w:line="${240 * lineSpacing / 100}" w:lineRule="auto"""")
      write("/>")
    }
    if (line != null) {
      val margin = line.leadingMargin(width.roundToInt())
      if (margin > 0) {
        val indent = (margin * paper.scale).roundToInt()
        write("""<w:ind w:$edge="$indent"""")
        if (line.marker.isNotEmpty()) {
          val hanging = (minOf(margin, line.markerWidth()) * paper.scale).roundToInt()
          write(""" w:hanging="$hanging"""")
        }
        write("/>")
      }
      val alignment = when (line.style.alignment) {
        ParagraphAlignment.START -> edge
        ParagraphAlignment.CENTER -> "center"
        ParagraphAlignment.END -> if (rtl) "left" else "right"
      }
      write("""<w:jc w:val="$alignment"/>""")
    }
    write("<w:rPr>")
    size(paper.size())
    write("</w:rPr>")
    if (sectionEnd) paper.section(this)
    write("</w:pPr>")
  }

  fun graphicsOnly() {
    beginParagraph(newPage = true, sectionEnd = false)
    draw()
    write("</w:p>")
  }

  while (true) {
    checkpoint()
    var end = cursor
    while (end < text.length && !text[end].endsParagraph()) {
      if (end % 4096 == 0) checkpoint()
      end++
    }
    // A tall figure can fill entire intermediate sheets without any editable text.
    while (starts.getOrNull(slice + 1)?.let { it.offset <= cursor } == true) graphicsOnly()
    val start = starts.getOrNull(slice)?.takeIf { it.offset <= cursor }
    val nextParagraph = if (end < text.length) text.afterBreak(end) else null
    // Only LF starts a new notebook paragraph. Word also starts a paragraph
    // at a bare CR or U+2029. Inherit styling there without numbering it twice.
    if (cursor > 0 && text[cursor - 1] == '\n') paragraphStart = cursor
    val line = paragraphs[paragraphStart]?.let {
      if (paragraphStart == cursor || it.marker.isEmpty()) it
      else it.copy(span = it.span.copy(continuation = true))
    }
    beginParagraph(
      newPage = start != null && slice != 0,
      sectionEnd = !lastSection && nextParagraph == null,
      line = line,
      rtl = line?.span?.rtl ?: text.isRtlParagraph(cursor, end),
      before = start?.before ?: 0f,
      after = nextParagraph?.takeUnless { it in tablesByBreak }?.let { gaps[it] } ?: 0,
    )
    if (start != null) draw()
    val marker = line?.marker.orEmpty()
    if (marker.isNotEmpty()) {
      val prefix = "$marker\t"
      run(prefix, 0, prefix.length, null, paper)
    }
    while (cursor < end) {
      if (cursor == starts.getOrNull(slice)?.offset) {
        if (text[cursor - 1] != '\u000C') write("""<w:r><w:br w:type="page"/></w:r>""")
        draw()
      }
      while (span < spans.size && spans[span].end <= cursor) span++
      while (linkIndex < links.size && links[linkIndex].end <= cursor) linkIndex++
      val next = spans.getOrNull(span)
      val style = next?.takeIf { it.start <= cursor }?.style
      val boundary = if (style != null) next.end else next?.start ?: end
      val nextLink = links.getOrNull(linkIndex)
      val activeLink = nextLink?.takeIf { it.start <= cursor }
      val linkBoundary = if (activeLink != null) activeLink.end else nextLink?.start ?: end
      val limit = minOf(end, boundary, linkBoundary, starts.getOrNull(slice)?.offset ?: end)
      val relId = activeLink?.let { hyperlinks[it.url] }
      if (relId != null) {
        val linkStyle = (style ?: TextStyle()).copy(underline = true, color = style?.color ?: 0xFF1D4ED8.toInt())
        write("""<w:hyperlink r:id="$relId">""")
        run(text, cursor, limit, linkStyle, paper)
        write("</w:hyperlink>")
      } else {
        run(text, cursor, limit, style, paper)
      }
      cursor = limit
    }
    // The next page begins with the end of this line: under it there is only what follows.
    if (cursor == starts.getOrNull(slice)?.offset) {
      if (text.getOrNull(cursor - 1) != '\u000C') write("""<w:r><w:br w:type="page"/></w:r>""")
      draw()
    }
    write("</w:p>")
    if (nextParagraph != null) {
      tablesByBreak[nextParagraph]?.let { table -> writeWordTable(table, paper) }
    }
    cursor = nextParagraph ?: break
  }
  while (slice <= lastPicture) graphicsOnly()
}

/** N6 · Emette una vera tabella OOXML (`<w:tbl>`) con bordi, colonne uniformi e intestazione opzionale. */
private fun Writer.writeWordTable(table: TextTable, paper: WordPaper) {
  val cols = table.columnCount
  val contentTwips = (paper.width - 2 * (MARGIN * paper.scale).roundToInt()).coerceAtLeast(1440)
  val colTwips = (contentTwips / cols).coerceAtLeast(360)
  write("""<w:tbl><w:tblPr><w:tblW w:w="5000" w:type="pct"/>""")
  write("""<w:tblBorders>""")
  for (edge in listOf("top", "left", "bottom", "right", "insideH", "insideV")) {
    write("""<w:$edge w:val="single" w:sz="4" w:space="0" w:color="CBD5E1"/>""")
  }
  write("""</w:tblBorders><w:tblCellMar>""")
  write("""<w:top w:w="80" w:type="dxa"/><w:left w:w="120" w:type="dxa"/>""")
  write("""<w:bottom w:w="80" w:type="dxa"/><w:right w:w="120" w:type="dxa"/>""")
  write("""</w:tblCellMar></w:tblPr><w:tblGrid>""")
  repeat(cols) { write("""<w:gridCol w:w="$colTwips"/>""") }
  write("</w:tblGrid>")
  val bodySize = paper.size(FONT_SIZE * 0.9f)
  table.rows.forEachIndexed { rIndex, row ->
    checkpoint()
    val header = table.headerRow && rIndex == 0
    write("<w:tr>")
    if (header) write("<w:trPr><w:tblHeader/></w:trPr>")
    for (cell in row) {
      write("<w:tc><w:tcPr>")
      write("""<w:tcW w:w="$colTwips" w:type="dxa"/>""")
      if (header) write("""<w:shd w:val="clear" w:color="auto" w:fill="F1F5F9"/>""")
      write("</w:tcPr>")
      val lines = cell.split('\n')
      for (line in lines) {
        write("<w:p><w:pPr><w:spacing w:before=\"0\" w:after=\"0\" w:line=\"240\" w:lineRule=\"auto\"/></w:pPr>")
        if (line.isNotEmpty()) {
          write("<w:r><w:rPr>")
          if (header) write("<w:b/><w:bCs/>")
          size(bodySize)
          write("""</w:rPr><w:t xml:space="preserve">""")
          escaped(line)
          write("</w:t></w:r>")
        }
        write("</w:p>")
      }
      write("</w:tc>")
    }
    write("</w:tr>")
  }
  write("</w:tbl>")
}

private fun Writer.run(text: String, start: Int, end: Int, style: TextStyle?, paper: WordPaper) {
  checkpoint()
  write("<w:r><w:rPr>")
  when (TextFont.fromId(style?.font)) {
    TextFont.SERIF -> write("""<w:rFonts w:ascii="Georgia" w:hAnsi="Georgia" w:cs="Georgia"/>""")
    TextFont.MONOSPACE -> write("""<w:rFonts w:ascii="Courier New" w:hAnsi="Courier New" w:cs="Courier New"/>""")
    TextFont.DEFAULT -> Unit
  }
  if (style?.bold == true) write("<w:b/><w:bCs/>")
  if (style?.italic == true) write("<w:i/><w:iCs/>")
  if (style?.strike == true) write("<w:strike/>")
  val background = style?.highlight?.let { composite(it, 0xffffff) } ?: 0xffffff
  style?.color?.let { write("""<w:color w:val="${rgb(composite(it, background))}"/>""") }
  size(paper.size(style?.fontSize ?: FONT_SIZE))
  if (style?.underline == true) write("""<w:u w:val="single"/>""")
  if (style?.highlight != null) write("""<w:shd w:val="clear" w:color="auto" w:fill="${rgb(background)}"/>""")
  when (style?.script) {
    TextScript.SUPERSCRIPT -> write("""<w:vertAlign w:val="superscript"/>""")
    TextScript.SUBSCRIPT -> write("""<w:vertAlign w:val="subscript"/>""")
    else -> Unit
  }
  write("</w:rPr>")
  var from = start
  fun literal(to: Int) {
    if (to == from) return
    write("""<w:t xml:space="preserve">""")
    escaped(text, from, to)
    write("</w:t>")
  }
  for (i in start until end) {
    if (i % 4096 == 0) checkpoint()
    val control = when (text[i]) {
      '\t' -> "<w:tab/>"
      '\u000B', '\u2028' -> "<w:br/>"
      '\u000C' -> """<w:br w:type="page"/>"""
      else -> continue
    }
    literal(i)
    write(control)
    from = i + 1
  }
  literal(end)
  write("</w:r>")
}

private fun Writer.size(halfPoints: Int) {
  write("""<w:sz w:val="$halfPoints"/><w:szCs w:val="$halfPoints"/>""")
}

private fun composite(color: Int, background: Int): Int {
  val alpha = color ushr 24
  fun channel(shift: Int): Int {
    val ink = (color ushr shift) and 255
    val paper = (background ushr shift) and 255
    return (ink * alpha + paper * (255 - alpha) + 127) / 255
  }
  return (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
}

private fun rgb(color: Int) = (color and 0xffffff).toString(16).padStart(6, '0').uppercase()

private fun estimateStarts(
  page: NotePage,
  spans: List<TextSpan>,
  paragraphs: Map<Int, RenderedParagraph>,
  gaps: Map<Int, Int>,
  width: Float,
  slices: List<WordSheet>,
  lastPicture: Int,
): List<SliceStart> {
  val text = page.text.value
  val boundaries by lazy { BreakIterator.getCharacterInstance(Locale.ROOT).apply { setText(text) } }
  val starts = mutableListOf(SliceStart(0))
  val lastGap = gaps.keys.maxOrNull() ?: -1
  var paragraph = paragraphs[0]
  fun availableWidth() = width - (paragraph?.leadingMargin(width.roundToInt()) ?: 0)
  var available = availableWidth()
  fun sliceHeight() = slices[starts.lastIndex.coerceAtMost(slices.lastIndex)].height
  fun sliceDepth() = sliceHeight().let { h -> (h - 2 * MARGIN).coerceAtLeast(h / 2) }
  var span = 0
  var used = 0f
  var advance = 0f
  var lineStart = 0
  var lineSize = 0f
  var wordStart = 0
  var wordWidth = 0f
  var wordSize = 0f

  // Leave the remaining text free to flow once the last graphic and gap are placed.
  fun needsMoreStarts() = starts.size < slices.size && (starts.lastIndex < lastPicture || lineStart <= lastGap)

  fun resetWord(next: Int) {
    wordStart = next
    wordWidth = 0f
    wordSize = 0f
  }

  fun finishLine(next: Int, moveWord: Boolean = false) {
    // A word carried to the next line takes its tallest run with it.
    val size = if (moveWord) lineSize else maxOf(lineSize, wordSize)
    val spacing = (paragraph?.style?.lineSpacing ?: 100) / 100f
    val lineHeight = (if (size == 0f) FONT_SIZE else size) * 1.25f * spacing
    if (used > 0f && used + lineHeight > sliceDepth()) {
      val safe = if (boundaries.isBoundary(lineStart)) lineStart else boundaries.preceding(lineStart)
      val previous = starts.last().offset
      val point = if (safe > previous) safe else boundaries.following(lineStart)
      if (point in (previous + 1)..text.length) {
        // The PNG spans the full sheet, including both margins. Only the part
        // beyond the next sheet's top margin still precedes the caption.
        do {
          val h = sliceHeight()
          used = if (point in gaps) (used - h).coerceAtLeast(0f) else 0f
          starts.add(SliceStart(point, used))
        } while (used > 0f && used + lineHeight > sliceDepth() && starts.size < slices.size)
      } else used = 0f
    }
    used += lineHeight
    advance = if (moveWord) wordWidth else 0f
    if (!moveWord) resetWord(next)
    lineSize = 0f
    lineStart = next
  }

  var i = 0
  while (i < text.length && needsMoreStarts()) {
    if (i % 4096 == 0) checkpoint()
    val char = text[i]
    if (char == '\u000C') {
      i++
      starts.add(SliceStart(i))
      used = 0f
      advance = 0f
      lineSize = 0f
      lineStart = i
      resetWord(i)
      continue
    }
    if (char.endsParagraph() || char == '\u000B' || char == '\u2028') {
      i = text.afterBreak(i)
      finishLine(i)
      if (char.endsParagraph()) {
        used += gaps[i] ?: 0
        if (text[i - 1] == '\n') paragraph = paragraphs[i]
        available = availableWidth()
      }
      continue
    }
    while (span < spans.size && spans[span].end <= i) span++
    val style = spans.getOrNull(span)?.takeIf { it.start <= i }?.style
    val font = style?.fontSize ?: FONT_SIZE
    val glyphSize = if (style == null || style.script == TextScript.NORMAL) font else font * .65f
    val width = glyphSize * when {
      char == '\t' -> 2f
      char.isWhitespace() -> .3f
      char.isHighSurrogate() || char in '\u2E80'..'\uD7FF' -> 1f
      TextFont.fromId(style?.font) == TextFont.MONOSPACE -> .60f
      else -> .55f
    }
    if (advance > 0f && advance + width > available && !char.isWhitespace()) {
      if (wordStart > lineStart && wordWidth + width <= available) {
        finishLine(wordStart, moveWord = true)
      } else {
        finishLine(i)
      }
    }
    advance += width
    i += if (char.isHighSurrogate() && text.getOrNull(i + 1)?.isLowSurrogate() == true) 2 else 1
    if (char.isWhitespace()) {
      lineSize = maxOf(lineSize, wordSize, font)
      resetWord(i)
    } else {
      wordWidth += width
      wordSize = maxOf(wordSize, font)
    }
  }
  if (needsMoreStarts()) finishLine(i)
  return starts
}
