package dev.pampa.pampanotes.core.quaderno.voice

import dev.pampa.pampanotes.core.quaderno.model.*
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable
import java.util.IdentityHashMap

@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class CaptureDraft(
  val recordingId: String = newId(),
  val partId: String = newId(),
  val title: String = "",
  val startedAt: Long = System.currentTimeMillis(),
  val bookmarks: List<Bookmark> = emptyList(),
  @EncodeDefault(EncodeDefault.Mode.NEVER) val append: Boolean = false,
)

fun NotebookDocument.attachCapture(part: RecordingPart?): NotebookDocument =
  draft?.let { CaptureEnd(it, part).finish(this) } ?: this

/** A moment survives as far as its voice goes: the clock under the pen may run a little ahead of the samples. */
internal fun AudioAnchor.within(duration: Long): AudioAnchor? = when {
  duration == 0L || startMs > duration + 250L -> null
  endMs <= duration -> this
  else -> copy(startMs = startMs.coerceAtMost(duration), endMs = duration)
}

/**
 * Finish the same draft across adjacent history states. Reuse unchanged
 * pages, and keep appended strokes sharing the same packed prefixes.
 * The maps live only while finishing this one recording.
 */
internal class CaptureEnd(private val draft: CaptureDraft, private val part: RecordingPart?) {
  init { require(part == null || part.id == draft.partId) }

  private val duration = part?.durationMs ?: 0L
  private val pages = IdentityHashMap<NotePage, NotePage>()
  private val lists = IdentityHashMap<List<PenStroke>, List<PenStroke>>()
  private val recordings = IdentityHashMap<List<Recording>, List<Recording>>()

  /** A deletion can restore a previous prefix as a later edit. Settle
   * shorter lists first even when their history order is reversed. */
  fun prepare(history: Sequence<NotebookDocument>) {
    for (document in history) if (document.draft?.partId == draft.partId) {
      for (page in document.pages) if (page.strokes.isNotEmpty()) lists[page.strokes] = page.strokes
    }
    for (source in lists.keys.sortedBy { it.size }) lists[source] = settle(source)
  }

  fun finish(document: NotebookDocument): NotebookDocument {
    if (document.draft?.partId != draft.partId) return document
    val bounded = document.pages.map { page ->
      pages.getOrPut(page) {
        val anchors = page.text.anchors.mapNotNull { range ->
          val value = range.audio.finished() ?: return@mapNotNull null
          if (value === range.audio) range else range.copy(audio = value)
        }
        val text = if (anchors == page.text.anchors) page.text else page.text.copy(anchors = anchors)
        val ink = lists.getOrPut(page.strokes) { settle(page.strokes) }
        if (ink === page.strokes && text === page.text) page else page.copy(text = text, strokes = ink)
      }
    }
    val audio = recordings.getOrPut(document.recordings) { attach(document.recordings) }
    return document.copy(pages = bounded, recordings = audio, draft = null)
  }

  private fun AudioAnchor.finished(): AudioAnchor? = if (partId != draft.partId) this else within(duration)

  private fun PenStroke.finished(): PenStroke {
    val result = audio?.finished()
    return if (result === audio) this else copy(audio = result)
  }

  private fun settle(source: List<PenStroke>): List<PenStroke> {
    if (source is StrokeAppend) {
      val previous = source.predecessor
      val bounded = lists[previous]
      if (bounded != null) {
        val next = source.appended.finished()
        return if (bounded === previous && next === source.appended) source else StrokeAppend(bounded, next)
      }
    }
    var changed: MutableList<PenStroke>? = null
    for (i in source.indices) {
      val item = source[i]
      val next = item.finished()
      if (next !== item) {
        if (changed == null) changed = source.toMutableList()
        changed[i] = next
      }
    }
    if (changed == null) return source
    if (source !is StrokeAppend) return changed
    // The oldest retained state may already have lost its predecessor.
    val previous = source.predecessor?.takeIf { old -> old.indices.all { old[it] === changed[it] } }
    return StrokeAppend(previous ?: changed.subList(0, changed.lastIndex), changed.last())
  }

  private fun attach(existing: List<Recording>): List<Recording> {
    if (part == null) return existing
    val marks = draft.bookmarks.mapNotNull { mark ->
      mark.audio.finished()?.let { mark.copy(audio = it) }
    }.sortedBy { it.audio.startMs }
    return if (draft.append && existing.any { it.id == draft.recordingId }) {
      existing.map { voice ->
        if (voice.id != draft.recordingId) voice
        else voice.copy(parts = voice.parts + part, bookmarks = voice.bookmarks + marks)
      }
    } else {
      existing + Recording(id = draft.recordingId, title = draft.title, parts = listOf(part),
        bookmarks = marks, startedAt = draft.startedAt)
    }
  }
}
