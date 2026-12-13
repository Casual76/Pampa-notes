package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.*
import java.text.Normalizer

internal fun NotebookDocument.duplicateContent(title: String): NotebookDocument {
  require(info.trashedAt == null && draft == null && recordings.all { it.deferred.isEmpty() })
  val now = System.currentTimeMillis()
  val newInfo = info.copy(id = newId(), title = title, createdAt = now, updatedAt = now, pinned = false)
  val parts = recordings.flatMap { it.parts }.associate { it.id to newId() }
  fun audio(anchor: AudioAnchor) = anchor.copy(partId = parts.getValue(anchor.partId))
  fun range(span: TextAnchor) = span.copy(audio = audio(span.audio))
  val sessions = recordings.map { recording ->
    val ids = recording.versions.associate { it.id to newId() }
    recording.copy(
      id = newId(),
      currentVersion = recording.currentVersion?.let(ids::getValue),
      parts = recording.parts.map { it.copy(id = parts.getValue(it.id)) },
      versions = recording.versions.map { version ->
        version.copy(
          id = ids.getValue(version.id),
          anchors = version.anchors.map(::range),
          voices = version.voices.map { it.copy(partId = parts.getValue(it.partId)) },
        )
      },
      bookmarks = recording.bookmarks.map { it.copy(id = newId(), audio = audio(it.audio)) },
    )
  }
  val sheets = pages.map { page ->
    val photos = page.images.associate { it.id to newId() }
    page.copy(
      id = newId(),
      text = page.text.copy(anchors = page.text.anchors.map(::range),
        figures = page.text.figures.map { it.copy(imageId = it.imageId?.let(photos::getValue)) },
        tables = page.text.tables.map { it.copy(id = newId()) }),
      strokes = page.strokes.map { it.copy(id = newId(), audio = it.audio?.let(::audio)) },
      images = page.images.map { it.copy(id = photos.getValue(it.id)) },
    )
  }
  return copy(info = newInfo, revision = 0, pages = sheets, recordings = sessions)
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
