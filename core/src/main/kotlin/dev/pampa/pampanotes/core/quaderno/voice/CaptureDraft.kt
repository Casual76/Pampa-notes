package dev.pampa.pampanotes.core.quaderno.voice

import dev.pampa.pampanotes.core.quaderno.model.*
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.Serializable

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

fun NotebookDocument.attachCapture(part: RecordingPart?): NotebookDocument {
  val draft = draft ?: return this
  require(part == null || part.id == draft.partId)
  val duration = part?.durationMs ?: 0L

  fun AudioAnchor.finished(): AudioAnchor? {
    if (partId != draft.partId) return this
    if (duration == 0L || startMs > duration + 250L) return null
    if (endMs <= duration) return this
    return copy(startMs = startMs.coerceAtMost(duration), endMs = duration)
  }

  val bounded = pages.map { page ->
    val anchors = page.text.anchors.mapNotNull { range ->
      val value = range.audio.finished() ?: return@mapNotNull null
      if (value === range.audio) range else range.copy(audio = value)
    }
    val strokes = page.strokes.map { stroke ->
      val audio = stroke.audio?.finished()
      if (audio === stroke.audio) stroke else stroke.copy(audio = audio)
    }
    page.copy(text = page.text.copy(anchors = anchors), strokes = strokes)
  }
  val saved = if (part == null) recordings else {
    val marks = draft.bookmarks.mapNotNull { mark ->
      mark.audio.finished()?.let { mark.copy(audio = it) }
    }.sortedBy { it.audio.startMs }
    if (draft.append && recordings.any { it.id == draft.recordingId }) {
      recordings.map { existing ->
        if (existing.id != draft.recordingId) existing
        else existing.copy(
          parts = existing.parts + part,
          bookmarks = existing.bookmarks + marks,
        )
      }
    } else {
      recordings + Recording(id = draft.recordingId, title = draft.title, parts = listOf(part),
        bookmarks = marks, startedAt = draft.startedAt)
    }
  }
  return copy(pages = bounded, recordings = saved, draft = null)
}
