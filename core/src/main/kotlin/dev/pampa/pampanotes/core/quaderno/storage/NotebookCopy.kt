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
  val sessions = recordings.map { it.duplicated(parts, id) }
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

/** The same voice as another one, with [parts] as the new names of its files. */
private fun Recording.duplicated(parts: Map<String, String>, id: () -> String): Recording {
  fun audio(anchor: AudioAnchor) = anchor.copy(partId = parts.getValue(anchor.partId))
  val ids = versions.associate { it.id to id() }
  return copy(
    id = id(),
    currentVersion = currentVersion?.let(ids::getValue),
    parts = this.parts.map { it.copy(id = parts.getValue(it.id)) },
    versions = versions.map { version ->
      version.copy(
        id = ids.getValue(version.id),
        anchors = version.anchors.map { it.copy(audio = audio(it.audio)) },
        voices = version.voices.map { it.copy(partId = parts.getValue(it.partId)) },
      )
    },
    bookmarks = bookmarks.map { it.copy(id = id(), audio = audio(it.audio)) },
  )
}

/** The voices which some pages take with them to another note. [added]: the ones which were not there yet. [names]: how each file is called there. */
internal class VoicesAlong(val added: List<Recording>, val names: Map<String, String>)

/**
 * What was written on [pages] while listening leads to these voices of this note. A voice which is already in the other note, because
 * other pages of the same lesson have gone there, is not taken twice.
 */
internal fun NotebookDocument.voicesOf(pages: List<NotePage>, present: List<Recording>): VoicesAlong {
  val used = pages.flatMapTo(hashSetOf()) { page -> page.text.anchors.map { it.audio.partId } + page.strokes.mapNotNull { it.audio?.partId } }
  val names = hashMapOf<String, String>()
  val added = mutableListOf<Recording>()
  // Also if it has been cut there in the meantime: it is the same file, and the minutes are counted from its beginning.
  fun Recording.files() = parts.map { it.asset.sha256 to it.durationMs }
  for (recording in recordings) {
    if (recording.parts.none { it.id in used }) continue
    val there = present.firstOrNull { it.files() == recording.files() }
    if (there != null) recording.parts.zip(there.parts) { mine, other -> names[mine.id] = other.id }
    else {
      recording.parts.forEach { names[it.id] = newId() }
      // A transcription which is still on its way is for the note which has asked for it.
      added += recording.copy(deferred = emptyList()).duplicated(names, ::newId)
    }
  }
  return VoicesAlong(added, names)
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
