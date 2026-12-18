package dev.pampa.pampanotes.core.quaderno.editing

import dev.pampa.pampanotes.core.quaderno.model.AudioAnchor
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.PageImage
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import dev.pampa.pampanotes.core.quaderno.model.StrokeAppend
import dev.pampa.pampanotes.core.quaderno.text.PageTextEditor
import dev.pampa.pampanotes.core.quaderno.ink.ErasedStrokes
import dev.pampa.pampanotes.core.quaderno.model.newId

/** A view can still deliver its last gesture before the next Compose frame. */
internal fun NotebookDocument.applyPageChange(current: NotePage, before: NotePage, edited: NotePage): NotePage {
  val split = edited.strokes as? ErasedStrokes
  val fragments = if (split != null && split !== before.strokes) split.parents else emptyMap()
  if (current === before) return avoidFragmentCollisions(edited, fragments)
  val durations by lazy { recordings.flatMap { it.parts }.associate { it.id to it.durationMs } }
  fun AudioAnchor.active(): AudioAnchor? {
    if (partId == draft?.partId) return this
    val duration = durations[partId] ?: return null
    if (endMs <= duration) return this
    if (duration == 0L || startMs > duration && startMs - duration > 250L) return null
    return copy(startMs = startMs.coerceAtMost(duration), endMs = duration)
  }
  val body = when {
    edited.text == before.text -> current.text
    before.text.value == current.text.value -> {
      val links = edited.text.anchors.mapNotNull { range ->
        val audio = range.audio.active() ?: return@mapNotNull null
        if (audio === range.audio) range else range.copy(audio = audio)
      }
      val result = edited.text.copy(anchors = links)
      val rebaseFigures = current.text.figures != before.text.figures && before.images == edited.images
      val rebaseTables = current.text.tables != before.text.tables
      if (!rebaseFigures && !rebaseTables) result
      else {
        // H4 · Riusa un unico rebase `afterHistory` per figure e tabelle così modifiche/eliminazioni/Undo in `current`
        // sopravvivono e traslano i propri offset rispetto a eventuali callback IME ritardate.
        val rebased = current.text.afterHistory(before.text, edited.text) { it.active() }
        val nextFigures = if (rebaseFigures) rebased.figures else result.figures
        val figureOffsets = if (nextFigures.isEmpty()) null else nextFigures.mapTo(hashSetOf()) { it.offset }
        val rawTables = if (rebaseTables) rebased.tables else result.tables
        val nextTables = if (figureOffsets == null) rawTables else rawTables.filterNot { it.offset in figureOffsets }
        if (result.figures == nextFigures && result.tables == nextTables) result
        else result.copy(figures = nextFigures, tables = nextTables)
      }
    }
    else -> current.text.afterHistory(before.text, edited.text) { it.active() }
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
    images = current.images.applyChanges(before.images, edited.images, PageImage::id),
    height = maxOf(edited.height, current.height),
    paper = if (edited.paper != before.paper) edited.paper else current.paper,
    attributes = if (edited.attributes != before.attributes) edited.attributes else current.attributes,
  ), fragments)
}

private fun NotebookDocument.avoidFragmentCollisions(page: NotePage, fragments: Map<String, String>): NotePage {
  if (fragments.isEmpty()) return page
  var replacements: MutableList<PenStroke>? = null
  val conflicts = hashSetOf<String>()
  fun check(id: String) { if (id in fragments) conflicts.add(id) }
  check(info.id)
  for (other in pages) {
    check(other.id)
    if (other.id == page.id) continue
    other.strokes.forEach { check(it.id) }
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
  if (conflicts.isEmpty()) return page
  for ((index, stroke) in page.strokes.withIndex()) if (stroke.id in conflicts) {
    if (replacements == null) replacements = page.strokes.toMutableList()
    replacements[index] = stroke.copy(id = newId())
  }
  return replacements?.let { page.copy(strokes = it) } ?: page
}

private fun <T> List<T>.applyChanges(
  before: List<T>, after: List<T>, id: (T) -> String, parents: Map<String, String> = emptyMap(),
): List<T> {
  if (before == after) return this
  if (this == before) return after
  val old = before.associateBy(id)
  val updates = after.associateBy(id)
  val known = mapTo(mutableSetOf(), id)
  return buildList {
    for (item in this@applyChanges) {
      val key = id(item)
      if (key !in old || old[key] == updates[key]) add(item) else updates[key]?.let(::add)
    }
    after.filterTo(this) {
      val key = id(it)
      val parent = parents[key]
      key !in old && key !in known && (parent == null || parent in known)
    }
  }
}

private fun PageText.afterHistory(before: PageText, edited: PageText, normalize: (AudioAnchor) -> AudioAnchor?): PageText {
  val original = before.value
  if (original == edited.value) {
    // H4 · Modifica o eliminazione di sola tabella mentre il testo è cambiato in `this`: applica per id sugli offset attuali.
    if (before.tables == edited.tables) return this
    val beforeById = before.tables.associateBy { it.id }
    val editedById = edited.tables.associateBy { it.id }
    val updated = tables.mapNotNull { tbl ->
      val old = beforeById[tbl.id]
      if (old == null || old == editedById[tbl.id]) tbl
      else editedById[tbl.id]?.copy(offset = tbl.offset)
    }
    return if (updated == tables) this else copy(tables = updated)
  }
  val start = original.commonPrefixWith(edited.value).length
  val suffix = original.substring(start).commonSuffixWith(edited.value.substring(start)).length
  val end = original.length - suffix
  val inserted = edited.value.substring(start, edited.value.length - suffix)
  val left = insertedBlockOffset(before) ?: original.commonPrefixWith(value).length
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
  for (span in edited.spans) {
    val spanStart = maxOf(start, span.start)
    val spanEnd = minOf(start + inserted.length, span.end)
    if (spanStart < spanEnd) {
      editor.select(from + spanStart - start, from + spanEnd - start)
      editor.format { span.style }
    }
  }
  return editor.page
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
