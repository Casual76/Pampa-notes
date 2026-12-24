package dev.pampa.pampanotes.quaderno.text

import android.content.Context
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.text.paragraphsForLayout
import dev.pampa.pampanotes.core.quaderno.text.slice
import dev.pampa.pampanotes.core.quaderno.text.withFlowingText
import dev.pampa.pampanotes.quaderno.text.NotebookTextView.Companion.MARGIN
import kotlin.math.roundToInt

/** Several sheets of ordinary words: of a long text only the first part has to be laid out to know where its page ends. */
private const val MEASURED = 6_000

/**
 * D78 · The beginning of the first line which has no room on this page, or null when all of them do. The lines are the
 * ones which are printed. An empty line at the end counts only with a sign on it, or with the [caret] of who writes.
 */
internal fun NotePage.textEnd(context: Context, caret: Int? = null): Int? {
  val length = text.value.length
  if (length == 0 || width.roundToInt() <= 2 * MARGIN) return null
  val room = height.toInt() - 2 * MARGIN
  var measured = MEASURED
  while (true) {
    var take = minOf(length, measured)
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
        if (start < length) return start
        val item = text.paragraphsForLayout().lastOrNull()?.takeIf { it.start == length }
        return start.takeIf { caret == length || item != null && (item.marker.isNotEmpty() || item.style.quote) }
      }
    } else if (whole) return null
    measured *= 3
  }
}

/** Each line of a note which nobody is writing on a page where it has room. */
internal fun NotebookDocument.withFlowingText(context: Context): NotebookDocument =
  withFlowingText({ it.layoutFigures(context, paginated = true) }) { it.textEnd(context) }
