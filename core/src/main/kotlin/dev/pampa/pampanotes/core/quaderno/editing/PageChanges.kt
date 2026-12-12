package dev.pampa.pampanotes.core.quaderno.editing

import dev.pampa.pampanotes.core.quaderno.model.AudioAnchor
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.PageImage
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import dev.pampa.pampanotes.core.quaderno.text.PageTextEditor

/** A view can still deliver its last gesture before the next Compose frame. */
internal fun NotebookDocument.applyPageChange(current: NotePage, before: NotePage, edited: NotePage): NotePage {
  if (current === before) return edited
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
      edited.text.copy(anchors = links)
    }
    else -> current.text.afterHistory(before.text, edited.text) { it.active() }
  }
  val strokes = if (before.strokes == edited.strokes) current.strokes else {
    val items = current.strokes.applyChanges(before.strokes, edited.strokes, PenStroke::id)
    items.map { stroke ->
      val audio = stroke.audio?.active()
      if (audio === stroke.audio) stroke else stroke.copy(audio = audio)
    }
  }
  return current.copy(
    text = body, strokes = strokes,
    images = current.images.applyChanges(before.images, edited.images, PageImage::id),
    height = maxOf(edited.height, current.height),
    paper = if (edited.paper != before.paper) edited.paper else current.paper,
  )
}

private fun <T> List<T>.applyChanges(before: List<T>, after: List<T>, id: (T) -> String): List<T> {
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
    after.filterTo(this) { id(it) !in old && id(it) !in known }
  }
}

private fun PageText.afterHistory(before: PageText, edited: PageText, normalize: (AudioAnchor) -> AudioAnchor?): PageText {
  val original = before.value
  if (original == edited.value) return this
  val start = original.commonPrefixWith(edited.value).length
  val suffix = original.substring(start).commonSuffixWith(edited.value.substring(start)).length
  val end = original.length - suffix
  val inserted = edited.value.substring(start, edited.value.length - suffix)
  val left = original.commonPrefixWith(value).length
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
