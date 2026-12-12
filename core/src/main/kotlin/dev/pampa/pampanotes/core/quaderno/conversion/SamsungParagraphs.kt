package dev.pampa.pampanotes.core.quaderno.conversion

import dev.pampa.pampanotes.core.quaderno.model.ParagraphAlignment
import dev.pampa.pampanotes.core.quaderno.model.ParagraphSpan
import dev.pampa.pampanotes.core.quaderno.model.ParagraphStyle
import dev.pampa.pampanotes.core.quaderno.samsung.SamsungRange
import dev.pampa.pampanotes.core.quaderno.text.isRtlParagraph
import java.util.TreeSet

/**
 * The two positions in a paragraph record index paragraphs. For the PN we need
 * UTF-16 starts. Walk the body once in order, never expand every overlapping range.
 */
internal fun samsungParagraphs(
  text: String,
  properties: List<SamsungRange>,
  report: ImportReport,
  budget: ImportBudget,
  checkCancelled: () -> Unit,
): List<ParagraphSpan> {
  if (properties.isEmpty() || properties.all { it.kind == 6 }) return emptyList()
  val lines = 1 + text.count { it == '\n' }
  val changes = LongArray(2 * properties.size)
  var size = 0
  for ((index, span) in properties.withIndex()) {
    if (index % 256 == 0) checkCancelled()
    if (span.kind == 6) continue // Parser state, no visible style.
    val known = when (span.kind) {
      2 -> span.flags in 0..ParagraphStyle.MAX_INDENT && span.value in 0L..1L
      3 -> span.flags in 0..2 && span.value == 0L
      else -> false
    }
    if (!known || span.start !in 0 until span.endExclusive || span.endExclusive > lines) {
      report.warn(SamsungWarning.PARAGRAPH_STYLE_SKIPPED)
      continue
    }
    if (span.kind == 2 && span.flags != 0) {
      // Keep the level. The second word has not yet been calibrated against an RTL source.
      report.warn(SamsungWarning.INDENT_DIRECTION_UNVERIFIED)
    }
    changes[size++] = (span.start.toLong() shl 32) or index.toLong()
    changes[size++] = (span.endExclusive.toLong() shl 32) or index.toLong()
  }
  if (size == 0) return emptyList()
  changes.sort(0, size)
  val alignments = TreeSet<Int>()
  val indents = TreeSet<Int>()
  fun code(active: TreeSet<Int>) = if (active.isEmpty()) null else properties[active.last()].flags
  var event = 0
  var start = 0
  return buildList {
    for (line in 0 until lines) {
      if (line % 256 == 0) checkCancelled()
      while (event < size && (changes[event] ushr 32).toInt() == line) {
        val index = changes[event++].toInt()
        val span = properties[index]
        val active = if (span.kind == 2) indents else alignments
        if (span.start == line) active.add(index) else active.remove(index)
      }
      if (event == size && indents.isEmpty() && alignments.isEmpty()) break
      val end = text.indexOf('\n', start).takeIf { it >= 0 } ?: text.length
      val position = code(alignments)
      val relative = when {
        position == null -> ParagraphAlignment.START
        position == 2 -> ParagraphAlignment.CENTER
        (position == 1) != text.isRtlParagraph(start, end) -> ParagraphAlignment.END
        else -> ParagraphAlignment.START
      }
      val indent = code(indents) ?: 0
      if (relative != ParagraphAlignment.START || indent > 0) {
        budget.metadata(192)
        add(ParagraphSpan(start, ParagraphStyle(alignment = relative, indent = indent)))
      }
      start = end + 1
    }
  }
}
