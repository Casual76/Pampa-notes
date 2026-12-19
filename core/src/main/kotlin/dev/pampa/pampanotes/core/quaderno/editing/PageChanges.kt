package dev.pampa.pampanotes.core.quaderno.editing

import dev.pampa.pampanotes.core.quaderno.ink.ErasedStrokes
import dev.pampa.pampanotes.core.quaderno.model.AudioAnchor
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.PageImage
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import dev.pampa.pampanotes.core.quaderno.model.StrokeAppend
import dev.pampa.pampanotes.core.quaderno.model.TextAnchor
import dev.pampa.pampanotes.core.quaderno.model.newId
import dev.pampa.pampanotes.core.quaderno.text.PageTextEditor
import dev.pampa.pampanotes.core.quaderno.text.PendingTextEdits

/** A view can still deliver its last gesture before the next Compose frame. */
internal fun NotebookDocument.applyPageChange(
  current: NotePage, before: NotePage, edited: NotePage, batch: PendingTextEdits.Batch? = null,
): NotePage = applyPageChange(current, before, edited, batch, null)

internal fun NotebookDocument.applyPageChange(
  current: NotePage, before: NotePage, edited: NotePage, batch: PendingTextEdits.Batch?, fragmentIds: FragmentIds?,
): NotePage {
  val split = edited.strokes as? ErasedStrokes
  val fragments = if (split != null && split !== before.strokes) split.parents else emptyMap()
  if (current === before) return avoidFragmentCollisions(edited, fragments, fragmentIds)
  val durations by lazy { recordings.flatMap { it.parts }.associate { it.id to it.durationMs } }
  fun AudioAnchor.active(): AudioAnchor? {
    if (partId == draft?.partId) return this
    val duration = durations[partId] ?: return null
    if (endMs <= duration) return this
    if (duration == 0L || startMs > duration && startMs - duration > 250L) return null
    return copy(startMs = startMs.coerceAtMost(duration), endMs = duration)
  }
  fun List<TextAnchor>.activeRanges() = mapNotNull { range ->
    val audio = range.audio.active() ?: return@mapNotNull null
    if (audio === range.audio) range else range.copy(audio = audio)
  }
  val images = current.images.applyChanges(before.images, edited.images, PageImage::id)
  val body = when {
    edited.text == before.text && (batch?.shiftsOffsets != true || current.text.figures.size <= before.text.figures.size) -> current.text
    before.text.value == current.text.value -> {
      // Equal strings can still be different revisions. Only replay the channels changed
      // by history. The others already carry the IME's exact ranges, even for a batch.
      val base = before.text
      val live = current.text
      val next = edited.text
      // Finalizing a recording can shorten every time while the IME is holding
      // several corrections. In that case the IME still knows the exact ranges.
      val audioChanged = live.anchors != base.anchors && live.anchors != base.anchors.activeRanges()
      val styleChanged = live.spans != base.spans
      val paragraphsChanged = live.paragraphs != base.paragraphs
      val tablesChanged = live.tables != base.tables
      // Match the original times before clipping them to a finished recording.
      // Clipping first could make a discarded draft anchor look like a new one.
      val replay by lazy {
        val restored = batch?.replay?.invoke(live, next.value)
        val inherited = if (styleChanged) batch?.replay?.invoke(base, next.value) else null
        when {
          restored == null -> live.afterHistory(base, next) { it }
          inherited == null -> restored
          else -> restored.copy(spans = mergeStyles(inherited, restored, next))
        }
      }
      val links = if (audioChanged) live.mergeAnchors(base, next.anchors, replay) else next.anchors
      val anchors = links.activeRanges()
      val figures = when {
        // A lasso pins only the photos it actually moved. A changed (e.g. locked)
        // photo skipped by applyChanges must retain its live text attachment.
        before.images != edited.images && base.value == next.value && base.figures != next.figures -> {
          val prior = current.images.associateBy { it.id }
          val moved = images.mapNotNullTo(hashSetOf()) { image ->
            image.id.takeIf { it in prior && prior[it] != image }
          }
          live.pinPhotos(moved).figures
        }
        live.figures != base.figures && before.images == edited.images -> replay.figures
        else -> next.figures
      }
      val tables = if (tablesChanged) replay.tables else next.tables
      val offsets = if (figures.isEmpty() || tables.isEmpty()) null else figures.mapTo(hashSetOf()) { it.offset }
      next.copy(
        anchors = anchors,
        spans = if (styleChanged) replay.spans else next.spans,
        paragraphs = if (paragraphsChanged) replay.paragraphs else next.paragraphs,
        figures = figures,
        tables = if (offsets == null) tables else tables.filterNot { it.offset in offsets },
      )
    }
    else -> {
      val replay = current.afterPhotos(before, edited, batch) { it.activeRanges() }
      when {
        replay != null -> replay.copy(anchors = replay.anchors.activeRanges())
        edited.text == before.text -> current.text
        else -> current.text.afterHistory(before.text, edited.text) { it.active() }
      }
    }
  }
  val strokes = if (before.strokes == edited.strokes) current.strokes else {
    val items = current.strokes.applyChanges(before.strokes, edited.strokes, PenStroke::id, fragments)
    val rebased = items.map { stroke ->
      val audio = stroke.audio?.active()
      if (audio === stroke.audio) stroke else stroke.copy(audio = audio)
    }
    // A view can be one or more accepted strokes behind. Preserve the append hint only if
    // reconciliation retained the entire current prefix, including all of its audio anchors.
    if (edited.strokes is StrokeAppend && rebased.size == current.strokes.size + 1 &&
      current.strokes.indices.all { rebased[it] === current.strokes[it] }) StrokeAppend(current.strokes, rebased.last())
    else rebased
  }
  return avoidFragmentCollisions(current.copy(
    text = body, strokes = strokes,
    images = images,
    // The width can have changed while a text batch was open. A paginated sheet
    // must keep its new orientation when that batch brings back the old height.
    height = if (paginated && (before.width != current.width || before.height != current.height)) current.height
      else maxOf(edited.height, current.height),
    paper = if (edited.paper != before.paper) edited.paper else current.paper,
    attributes = if (edited.attributes != before.attributes) edited.attributes else current.attributes,
  ), fragments, fragmentIds)
}

private fun NotebookDocument.avoidFragmentCollisions(
  page: NotePage, fragments: Map<String, String>, ids: FragmentIds?,
): NotePage {
  if (fragments.isEmpty()) return page
  return (ids ?: FragmentIds(this, fragments.keys)).reserve(page, fragments)
}

/** A deterministic child id may now belong to another object. Check the note only once per pass. */
internal class FragmentIds(note: NotebookDocument, fragments: Set<String>) {
  private val conflicts = hashSetOf<String>()
  private val occupied = mutableMapOf<String, PenStroke>()

  init {
    with(note) {
      fun check(id: String) { if (id in fragments) conflicts.add(id) }
      check(info.id)
      for (other in pages) {
        check(other.id)
        for (stroke in other.strokes) if (stroke.id in fragments) {
          conflicts.add(stroke.id)
          occupied[stroke.id] = stroke
        }
        other.images.forEach { check(it.id) }
        other.text.tables.forEach { check(it.id) }
      }
      draft?.let { active ->
        check(active.recordingId)
        check(active.partId)
        active.bookmarks.forEach { check(it.id) }
      }
      for (recording in recordings) {
        check(recording.id)
        recording.parts.forEach { check(it.id) }
        recording.versions.forEach { check(it.id) }
        recording.deferred.forEach { check(it.id) }
        recording.bookmarks.forEach { check(it.id) }
      }
    }
  }

  fun reserve(page: NotePage, fragments: Map<String, String>): NotePage {
    var replacements: MutableList<PenStroke>? = null
    for ((index, stroke) in page.strokes.withIndex()) {
      if (stroke.id !in fragments || occupied[stroke.id] === stroke || conflicts.add(stroke.id)) continue
      if (replacements == null) replacements = page.strokes.toMutableList()
      replacements[index] = stroke.copy(id = newId())
    }
    return replacements?.let { page.copy(strokes = it) } ?: page
  }
}

private fun <T> List<T>.applyChanges(
  before: List<T>, after: List<T>, id: (T) -> String, parents: Map<String, String> = emptyMap(),
): List<T> {
  if (before == after) return this
  if (this == before) return after
  val old = before.associateBy(id)
  val updates = after.associateBy(id)
  val known = mapTo(mutableSetOf(), id)
  // Like EraseGesture.rebase, accept all pieces of a cut or none, in the root's
  // drawing position. The first piece shares its id with the root. A whole erase,
  // a trim and a lasso move have no child ids but require the same content check.
  val children = if (parents.isEmpty()) emptyMap() else
    after.filter { id(it) in parents }.groupBy { parents.getValue(id(it)) }
  return buildList {
    for (item in this@applyChanges) {
      val key = id(item)
      val update = updates[key]
      if (item != old[key] || item == update) add(item)
      else if (update != null) {
        add(update)
        children[key]?.let(::addAll)
      }
    }
    after.filterTo(this) {
      val key = id(it)
      key !in old && key !in known && key !in parents
    }
  }
}

/** Replay only the timings that history changed. Preserve the IME's exact ranges for
 * all other timings, including separate corrections and overlapping imported anchors. */
private fun PageText.mergeAnchors(before: PageText, incoming: List<TextAnchor>, replay: PageText): List<TextAnchor> {
  if (incoming.isEmpty()) return replay.anchors
  val old = before.anchors.groupBy { it.audio }
  val live = anchors.groupBy { it.audio }
  val changed = (old.keys + live.keys).filterTo(hashSetOf()) { old[it] != live[it] }
  return (incoming.filterNot { it.audio in changed } + replay.anchors.filter { it.audio in changed })
    .sortedBy { it.start }
}

/** Among equivalent positions in a run of repeated letters, prefer a new timing
 * or the displacement of an existing one. For a deletion we compare in reverse. */
private fun PageText.insertionOffset(before: PageText, prefix: Int): Int? {
  val length = value.length - before.value.length
  if (length <= 0 || prefix == 0 || anchors.isEmpty()) return null
  val left = before.value.length - before.value.commonSuffixWith(value).length
  if (left >= prefix) return null
  val existing = before.anchors.mapTo(hashSetOf()) { it.audio }
  val fresh = anchors.singleOrNull { it.end - it.start == length && it.start in left..prefix && it.audio !in existing }
  if (fresh != null) return fresh.start
  for ((index, old) in before.anchors.withIndex()) {
    val moved = anchors.getOrNull(index) ?: break
    if (moved == old) continue
    if (moved.audio != old.audio) break
    // A shifted anchor may itself occupy the apparent insertion range.
    if (moved.start == old.start + length && moved.end == old.end + length) {
      return old.start.takeIf { it in left..prefix }
    }
    val tail = anchors.getOrNull(index + 1) ?: break
    if (moved.start == old.start && moved.end < old.end && tail.audio == old.audio &&
      tail.start == moved.end + length && tail.end == old.end + length) return moved.end.takeIf { it in left..prefix }
    break
  }
  return null
}

private fun PageText.afterHistory(before: PageText, edited: PageText, normalize: (AudioAnchor) -> AudioAnchor?): PageText {
  val original = before.value
  if (original == edited.value) {
    val formatted = if (original == value && before.spans != spans) {
      copy(spans = mergeStyles(before, this, edited))
    } else this
    if (before.tables == edited.tables) return formatted
    // Apply edits to existing tables by id at their current offsets.
    val beforeById = before.tables.associateBy { it.id }
    val editedById = edited.tables.associateBy { it.id }
    val updated = tables.mapNotNull { tbl ->
      val old = beforeById[tbl.id]
      if (old == null || old == editedById[tbl.id]) tbl
      else editedById[tbl.id]?.copy(offset = tbl.offset)
    }
    return if (updated == tables) formatted else formatted.copy(tables = updated)
  }
  val prefix = original.commonPrefixWith(edited.value).length
  val start = when {
    edited.value.length > original.length -> edited.insertedBlockOffset(before) ?: edited.insertionOffset(before, prefix)
    edited.value.length < original.length -> before.insertedBlockOffset(edited) ?: before.insertionOffset(edited, prefix)
    else -> null
  } ?: prefix
  val suffix = original.substring(start).commonSuffixWith(edited.value.substring(start)).length
  val end = original.length - suffix
  val inserted = edited.value.substring(start, edited.value.length - suffix)
  val left = if (original == value) original.length
    else insertedBlockOffset(before) ?: original.commonPrefixWith(value).length
  val right = original.length - original.substring(left).commonSuffixWith(value.substring(left)).length
  val delta = value.length - original.length
  // At the same insertion point keep the restored text first. An overlapping deletion
  // must never remove characters that were absent from the editable view.
  val from = when {
    start >= right -> start + delta
    start < left -> start
    else -> right + delta
  }
  val to = when {
    start >= right -> end + delta
    end <= left -> end
    else -> from
  }
  val timing = edited.anchors.firstOrNull { it.start == start && it.end == start + inserted.length }
  val editor = PageTextEditor(this)
  editor.replace(from, to, inserted, timing?.audio?.let(normalize))
  if (original == value && before.spans == spans) return editor.page
  if (before.spans.isEmpty() && edited.spans.isEmpty()) return editor.page
  val inherited = PageTextEditor(PageText(original, before.spans))
  inherited.replace(start, end, inserted)
  val styles = if (original == value) mergeStyles(inherited.page, editor.page, edited)
    else mergeStyles(inherited.page, editor.page, edited, start, from, inserted.length)
  return editor.page.copy(spans = styles)
}

/** When the inserted LF is next to other LFs the text alone cannot tell which was new. */
private fun PageText.insertedBlockOffset(before: PageText): Int? {
  if (value.length != before.value.length + 1) return null
  val at = when {
    figures.size == before.figures.size + 1 -> {
      val known = before.figures.mapNotNullTo(hashSetOf()) { it.imageId }
      figures.singleOrNull { it.imageId != null && it.imageId !in known }?.offset
    }
    tables.size == before.tables.size + 1 -> {
      val known = before.tables.mapTo(hashSetOf()) { it.id }
      tables.singleOrNull { it.id !in known }?.offset
    }
    else -> null
  } ?: return null
  return at.takeIf {
    value.regionMatches(0, before.value, 0, at) &&
      value.regionMatches(at + 1, before.value, at, before.value.length - at)
  }
}
