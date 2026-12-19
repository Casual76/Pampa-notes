package dev.pampa.pampanotes.quaderno.text

import android.text.Annotation
import android.text.SpannableString
import android.text.Spanned
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.model.ParagraphAlignment
import dev.pampa.pampanotes.core.quaderno.model.ParagraphList
import dev.pampa.pampanotes.core.quaderno.model.ParagraphSpan
import dev.pampa.pampanotes.core.quaderno.model.ParagraphStyle
import dev.pampa.pampanotes.core.quaderno.model.TextTable
import dev.pampa.pampanotes.core.quaderno.text.PageTextEditor
import dev.pampa.pampanotes.core.quaderno.text.clipboardSlice

/**
 * The characters on the system clipboard include every selected cell. An app
 * that ignores Android annotations still gets readable tab-separated rows.
 * The annotations describe layout only, with no asset, audio or source IDs.
 */
internal object BodyClipboard {
  private const val TABLE = "quaderno.table.1"
  private const val LINE = "quaderno.paragraph.1"
  private const val EMPTY_LINE = "quaderno.lastParagraph.1"
  private const val MAX_LINES = 1024

  fun selection(source: PageText, start: Int, end: Int): PageText = source.clipboardSlice(start, end)

  fun encode(page: PageText): CharSequence {
    if (page.tables.isEmpty() && page.paragraphs.isEmpty()) return TextClipboard.encode(page)
    val length = page.tables.fold(page.value.length.toLong()) { n, table ->
      n + table.rows.sumOf { cells -> cells.sumOf { it.length + 1 } }
    }
    if (length > TextClipboard.MAX_STYLED_LENGTH || page.paragraphs.size > MAX_LINES) {
      // Text alone can fall back to a plain copy. Never omit cell contents.
      require(page.tables.isEmpty())
      return TextClipboard.encode(page)
    }

    val offsets = IntArray(page.value.length + 1)
    val value = buildString(length.toInt()) {
      var index = 0
      for (i in page.value.indices) {
        offsets[i] = this.length
        append(page.value[i])
        val table = page.tables.getOrNull(index) ?: continue
        if (table.offset == i) {
          index++
          for (row in table.rows) {
            row.joinTo(this, separator = "\t")
            append('\n')
          }
        }
      }
      offsets[page.value.length] = this.length
    }
    val flat = PageText(value, page.spans.map { it.copy(start = offsets[it.start], end = offsets[it.end]) })
    val out = SpannableString(TextClipboard.encode(flat))
    fun mark(start: Int, end: Int, key: String, data: String) {
      out.setSpan(Annotation(key, data), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
    for (table in page.tables) {
      val data = buildString {
        append(table.rows.first().size).append(',').append(table.headerRow)
        for (row in table.rows) for (cell in row) append(',').append(cell.length)
      }
      mark(offsets[table.offset], offsets[table.offset + 1], TABLE, data)
    }
    for (line in page.paragraphs) {
      val start = offsets[line.start]
      val data = with(line.style) {
        listOf(alignment, indent, list, checked, lineSpacing, quote, line.continuation, line.numberStart,
          line.rtl).joinToString(",")
      }
      if (start < value.length) {
        val end = start + Character.charCount(value.codePointAt(start))
        mark(start, end, LINE, data)
      } else if (value.endsWith('\n')) {
        mark(start - 1, start, EMPTY_LINE, data)
      }
    }
    return out
  }

  fun canCut(original: PageText, encoded: CharSequence): Boolean {
    if (original.figures.isNotEmpty()) return false
    val clip = decode(encoded)
    return clip.value == original.value && clip.spans == PageTextEditor(original).runs &&
      clip.paragraphs == original.paragraphs && clip.tables.size == original.tables.size &&
      clip.tables.indices.all { i -> clip.tables[i].copy(id = original.tables[i].id) == original.tables[i] }
  }

  fun decode(text: CharSequence): PageText {
    val flat = TextClipboard.decode(text)
    if (text !is Spanned || flat.value.length !in 1..TextClipboard.MAX_STYLED_LENGTH) return flat
    return try {
      val marks = text.getSpans(0, flat.value.length, Annotation::class.java)
      if (marks.isEmpty() || marks.size > MAX_LINES + TextTable.MAX_TABLES_PER_PAGE) return flat
      val known = marks.filter {
        (it.key == TABLE || it.key == LINE || it.key == EMPTY_LINE) && text.getSpanFlags(it) and Spanned.SPAN_COMPOSING == 0
      }
      if (known.isEmpty()) return flat
      val offsets = IntArray(flat.value.length + 1)
      val tables = mutableListOf<TextTable>()
      val value = buildString {
        var old = 0
        fun copyUntil(end: Int) {
          while (old < end) {
            offsets[old] = length
            append(flat.value[old++])
          }
        }
        for (mark in known.filter { it.key == TABLE }.sortedBy(text::getSpanStart)) {
          val start = text.getSpanStart(mark)
          val end = text.getSpanEnd(mark)
          require(start in old until end && end <= flat.value.length && flat.value[start] == '\n')
          require(tables.size < TextTable.MAX_TABLES_PER_PAGE)
          copyUntil(start + 1)
          tables.add(readTable(flat.value, start + 1, end, length - 1, mark.value))
          while (old < end) offsets[old++] = length
        }
        copyUntil(flat.value.length)
        offsets[old] = length
      }
      val lines = known.filter { it.key != TABLE }.map { mark ->
        val start = text.getSpanStart(mark)
        val end = text.getSpanEnd(mark)
        require(start in 0 until end && end <= flat.value.length)
        val offset = if (mark.key == EMPTY_LINE) {
          require(end == flat.value.length && flat.value.last() == '\n')
          value.length
        } else offsets[start]
        readParagraph(offset, mark.value)
      }.sortedBy { it.start }
      val spans = flat.spans.mapNotNull {
        val start = offsets[it.start]
        val end = offsets[it.end]
        if (start < end) it.copy(start = start, end = end) else null
      }
      PageText(value, spans, paragraphs = lines, tables = tables)
    } catch (_: RuntimeException) {
      // An edited or partial clip is still usable in its visible form.
      flat
    }
  }

  private fun readTable(text: String, start: Int, end: Int, offset: Int, data: String): TextTable {
    val maxCells = TextTable.MAX_ROWS * TextTable.MAX_COLS
    require(data.length <= 16 + 5 * maxCells)
    val parts = data.split(',')
    val cols = parts[0].toInt()
    val header = parts[1].toBooleanStrict()
    val count = parts.size - 2
    require(cols in 1..TextTable.MAX_COLS && count in 1..maxCells && count % cols == 0)
    require(count / cols <= TextTable.MAX_ROWS)
    var at = start
    val rows = List(count / cols) { row ->
      List(cols) { col ->
        val size = parts[2 + row * cols + col].toInt()
        require(size in 0..TextTable.MAX_CELL_CHARS && at + size < end)
        val cell = text.substring(at, at + size)
        at += size
        require(text[at++] == if (col + 1 == cols) '\n' else '\t')
        cell
      }
    }
    require(at == end)
    return TextTable(offset = offset, rows = rows, headerRow = header)
  }

  private fun readParagraph(offset: Int, data: String): ParagraphSpan {
    require(data.length <= 128)
    val parts = data.split(',')
    require(parts.size == 9)
    val style = ParagraphStyle(
      alignment = ParagraphAlignment.valueOf(parts[0]), indent = parts[1].toInt(),
      list = ParagraphList.valueOf(parts[2]), checked = parts[3].toBooleanStrict(),
      lineSpacing = parts[4].toInt(), quote = parts[5].toBooleanStrict(),
    )
    return ParagraphSpan(offset, style, parts[6].toBooleanStrict(), parts[7].toInt(),
      parts[8].takeUnless { it == "null" }?.toBooleanStrict())
  }
}
