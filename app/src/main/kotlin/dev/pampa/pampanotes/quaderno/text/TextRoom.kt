package dev.pampa.pampanotes.quaderno.text

import android.content.Context
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.model.ParagraphList
import dev.pampa.pampanotes.core.quaderno.text.slice
import dev.pampa.pampanotes.core.quaderno.text.withFlowingText
import dev.pampa.pampanotes.quaderno.text.NotebookTextView.Companion.MARGIN
import kotlin.math.roundToInt

/** More than a sheet of ordinary words, or of short lines: of a long text only the first part has to be laid out to know where its page ends. */
private const val MEASURED = 3_000
private const val MEASURED_LINES = 100

/** From [offset] on there is something to see: a word, a photo, a table, the sign of a list, a line which is coloured. */
internal fun PageText.showsFrom(offset: Int): Boolean =
  (offset until value.length).any { i -> value[i].let { !it.isWhitespace() && (it.code < 0xad || it.category != CharCategory.FORMAT) } } ||
    figures.any { it.offset >= offset } || tables.any { it.offset >= offset } ||
    paragraphs.any { it.start >= offset && (it.style.quote || it.style.list != ParagraphList.NONE && !it.continuation) } ||
    spans.any { it.end > offset && (it.style.highlight != null || it.style.underline || it.style.strike) }

/**
 * D78 · The beginning of the first line which has no room on this page, or null when all of them do. The lines are the
 * ones which are printed. Where nothing can be seen any more the page is finished: empty lines count only for the
 * [caret] of who is writing on them.
 */
internal fun NotePage.textEnd(context: Context, caret: Int? = null): Int? {
  val length = text.value.length
  if (length == 0 || width.roundToInt() <= 2 * MARGIN) return null
  val room = height.toInt() - 2 * MARGIN
  var measured = MEASURED
  var lineCount = MEASURED_LINES
  while (true) {
    var take = minOf(length, measured)
    var returns = 0
    for (i in 0 until take) if (text.value[i] == '\n' && ++returns == lineCount) {
      take = i + 1
      break
    }
    if (take < length && text.value[take].isLowSurrogate()) take++
    val whole = take == length
    val lines = (if (whole) text else text.slice(0, take)).paperLayout(context, width)
    val last = lines.lineCount - 1
    if (lines.getLineBottom(last) > room) {
      var line = lines.getLineForVertical(room.coerceAtLeast(0))
      while (line < last && lines.getLineBottom(line) <= room) line++
      // The end of what was measured is not yet the end of a line.
      if (whole || line < last - 1) {
        val start = lines.getLineStart(line)
        return start.takeIf { caret != null && caret >= start || text.showsFrom(start) }
      }
    } else if (whole) return null
    measured *= 3
    lineCount *= 3
  }
}

/** Each line of a note which nobody is writing on a page where it has room. */
internal fun NotebookDocument.withFlowingText(context: Context, imported: Boolean = false): NotebookDocument =
  withFlowingText({ it.layoutFigures(context, paginated = true) }, imported) { it.textEnd(context) }
