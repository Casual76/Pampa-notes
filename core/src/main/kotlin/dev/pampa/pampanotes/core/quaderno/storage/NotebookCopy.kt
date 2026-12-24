package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.*
import java.text.Normalizer
import dev.pampa.pampanotes.core.quaderno.text.linkedAs

internal fun NotebookDocument.duplicateContent(
  title: String, now: Long = System.currentTimeMillis(), id: () -> String = ::newId,
): NotebookDocument {
  require(info.trashedAt == null && draft == null && recordings.all { it.deferred.isEmpty() })
  val newInfo = info.copy(id = id(), title = title, createdAt = now, updatedAt = now, pinned = false)
  val parts = recordings.flatMap { it.parts }.associate { it.id to id() }
  fun audio(anchor: AudioAnchor) = anchor.copy(partId = parts.getValue(anchor.partId))
  fun range(span: TextAnchor) = span.copy(audio = audio(span.audio))
  val sessions = recordings.map { recording ->
    val ids = recording.versions.associate { it.id to id() }
    recording.copy(
      id = id(),
      currentVersion = recording.currentVersion?.let(ids::getValue),
      parts = recording.parts.map { it.copy(id = parts.getValue(it.id)) },
      versions = recording.versions.map { version ->
        version.copy(
          id = ids.getValue(version.id),
          anchors = version.anchors.map(::range),
          voices = version.voices.map { it.copy(partId = parts.getValue(it.partId)) },
        )
      },
      bookmarks = recording.bookmarks.map { it.copy(id = id(), audio = audio(it.audio)) },
    )
  }
  val sheets = pages.map { page ->
    val photos = page.images.associate { it.id to id() }
    page.copy(
      id = id(),
      text = page.text.copy(anchors = page.text.anchors.map(::range),
        figures = page.text.figures.map { it.copy(imageId = it.imageId?.let(photos::getValue)) },
        tables = page.text.tables.map { it.copy(id = id()) }),
      strokes = page.strokes.map { it.copy(id = id(), audio = it.audio?.let(::audio)) },
      images = page.images.map { it.copy(id = photos.getValue(it.id)) },
    )
  }
  return copy(info = newInfo, revision = 0, pages = sheets.linkedAs(pages), recordings = sessions)
}

/** Whether [other] holds the same pages and recordings, as a copy of this one does: every id in it is new. */
fun NotebookDocument.hasTheContentOf(other: NotebookDocument): Boolean =
  // A copy which lacks media [other] has is not that version: the media would never come back.
  missingMedia.all { it in other.missingMedia } && contentOnly() == other.contentOnly()

/** The same document with ids which only count the things in it, and nothing about where it is kept. */
private fun NotebookDocument.contentOnly(): NotebookDocument {
  var next = 0
  return copy(info = NoteInfo(id = "0", createdAt = 0, updatedAt = 0), missingMedia = emptySet())
    .duplicateContent("", now = 0) { "${next++}" }
}

private val combiningMarks = Regex("\\p{M}+")

internal fun String.searchTerm(): String {
  // Compare case in the same way as tag admission, including dotless i and
  // final sigma. Case folding is not a locale-sensitive lowercase conversion.
  val plain = Normalizer.normalize(this, Normalizer.Form.NFD).replace(combiningMarks, "")
  return buildString(plain.length) {
    var offset = 0
    while (offset < plain.length) {
      val code = plain.codePointAt(offset)
      appendCodePoint(Character.toLowerCase(Character.toUpperCase(code)))
      offset += Character.charCount(code)
    }
  }
}
