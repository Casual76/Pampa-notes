package dev.pampa.pampanotes.core.quaderno.editing

import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.model.TextAnchor
import dev.pampa.pampanotes.core.quaderno.model.TextSpan
import dev.pampa.pampanotes.core.quaderno.text.PageTextEditor
import dev.pampa.pampanotes.core.quaderno.text.PendingTextEdits

/** A delayed photo may reserve its line while the IME is still editing the old string.
 * Only skip positively identified new figure LFs. Ordinary text history still uses afterHistory. */
internal fun NotePage.afterPhotos(
  before: NotePage, edited: NotePage, batch: PendingTextEdits.Batch?,
  activeRanges: (List<TextAnchor>) -> List<TextAnchor>,
): PageText? {
  val base = before.text
  val next = edited.text
  val extra = text.value.length - base.value.length
  if (extra <= 0 || text.figures.size - base.figures.size != extra || before.images != edited.images) return null
  val known = before.images.mapTo(hashSetOf()) { it.id }
  val added = text.figures.filter { it.imageId != null && it.imageId !in known }
  if (added.size != extra) return null
  var previous = 0
  val lines = added.mapIndexed { index, figure ->
    val at = figure.offset - index
    if (!base.value.regionMatches(previous, text.value, previous + index, at - previous)) return null
    previous = at
    at
  }
  if (!base.value.regionMatches(previous, text.value, previous + extra, base.value.length - previous)) return null

  // Without a batch we know only one replacement. Intervene only if it straddles
  // a new LF. Never infer separate changes from equal letters inside the selection.
  val commands = batch ?: run {
    val start = base.value.commonPrefixWith(next.value).length
    val suffix = base.value.substring(start).commonSuffixWith(next.value.substring(start)).length
    val end = base.value.length - suffix
    if (lines.none { it > start && it < end }) return null
    val single = PendingTextEdits()
    single.record(start, end - start, next.value.length - start - suffix)
    single.batch(base.value) ?: return null
  }
  val replay = commands.replayAcrossLines ?: return null
  // The replay without a recording or typing style gives the inherited ranges.
  // Any new times in the committed page come from this one keyboard transaction.
  val inherited = commands.replay(base, next.value) ?: return null
  if (batch == null && (inherited.figures != next.figures || inherited.tables != next.tables)) return null
  val time = if (next.anchors == inherited.anchors) null else {
    val existing = inherited.anchors.toHashSet()
    next.anchors.firstOrNull { it !in existing }?.audio
  }
  val restored = replay(text, next.value, lines, time) ?: return null
  // The actual IME knew which letters were removed and typed again. Replaying a
  // correction as two edits around a photo can invent a retained suffix, or make
  // the second new letter inherit the style of the LF instead of its neighbour.
  val ids = added.mapTo(hashSetOf()) { it.imageId }
  val offsets = restored.figures.filter { it.imageId in ids }.mapIndexed { i, figure -> figure.offset - i }
  if (offsets.size != lines.size) return null
  // Recording finalization can shorten or remove provisional times while the photo is arriving.
  val projected = base.anchors.across(lines)
  val anchors = if (projected == text.anchors || activeRanges(projected) == text.anchors) {
    next.anchors.across(offsets)
  } else restored.anchors
  val spans = when {
    base.spans.across(text, lines) == text.spans -> next.spans.across(restored, offsets)
    next.spans == inherited.spans -> restored.spans
    else -> mergeStyles(
      PageText(restored.value, inherited.spans.across(restored, offsets)), restored,
      PageText(restored.value, next.spans.across(restored, offsets)),
    )
  }
  return restored.copy(spans = spans, anchors = anchors)
}

/** A line inserted at a range's start precedes the range. One inserted at its end follows it. */
private inline fun List<Int>.pieces(start: Int, end: Int, emit: (Int, Int) -> Unit) {
  var lo = 0
  var hi = size
  while (lo < hi) {
    val mid = (lo + hi) ushr 1
    if (this[mid] <= start) lo = mid + 1 else hi = mid
  }
  var from = start
  while (lo < size && this[lo] < end) {
    val cut = this[lo]
    if (from < cut) emit(from + lo, cut + lo)
    from = cut
    lo++
  }
  emit(from + lo, end + lo)
}

private fun List<TextAnchor>.across(lines: List<Int>): List<TextAnchor> = buildList {
  for (link in this@across) lines.pieces(link.start, link.end) { a, b -> add(TextAnchor(a, b, link.audio)) }
}

/** Keep the reserved photo line's own style. All other characters follow the keyboard. */
private fun List<TextSpan>.across(target: PageText, lines: List<Int>): List<TextSpan> {
  if (isEmpty() && target.spans.isEmpty()) return emptyList()
  val runs = PageTextEditor(target).runs
  val mapped = ArrayList<TextSpan>(size + lines.size)
  for (span in this) lines.pieces(span.start, span.end) { a, b -> mapped.add(TextSpan(a, b, span.style)) }
  var index = 0
  for ((i, offset) in lines.withIndex()) {
    val at = offset + i
    while (index < runs.size && runs[index].end <= at) index++
    val run = runs.getOrNull(index) ?: break
    if (run.start <= at) mapped.add(TextSpan(at, at + 1, run.style))
  }
  // Sorting also brings LF styles back between the text pieces they interrupted.
  mapped.sortBy { it.start }
  return buildList {
    for (span in mapped) {
      val last = lastOrNull()
      if (last != null && last.end == span.start && last.style == span.style) {
        this[lastIndex] = last.copy(end = span.end)
      } else add(span)
    }
  }
}
