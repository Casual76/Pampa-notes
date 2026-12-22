package dev.pampa.pampanotes.core.quaderno

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.duplicateContent
import dev.pampa.pampanotes.core.quaderno.storage.hasTheContentOf
import org.junit.Assert.*
import org.junit.Test

/** Lotto BK · A copy is recognised by what is in it: every id in it is new. */
class LottoBKCopyTest {
  private val asset = Asset("a".repeat(64), 32, "audio/mp4")
  private val anchor = AudioAnchor("parte", 1_000L)
  private val lesson = NotebookDocument(
    info = NoteInfo(title = "Lezione"),
    paginated = true,
    pages = listOf(NotePage(
      text = PageText("Parole\n\n", anchors = listOf(TextAnchor(0, 6, anchor)),
        tables = listOf(TextTable(offset = 7, rows = listOf(listOf("a", "b"))))),
      strokes = listOf(PenStroke(points = InkPoints.Builder().apply { add(1f, 2f, 0); add(3f, 4f, 10) }.build(), audio = anchor)),
      images = listOf(PageImage(asset = asset.copy(mime = "image/png"), left = 1f, top = 1f, width = 5f, height = 5f)),
    ), NotePage()),
    recordings = listOf(Recording(title = "Voce", parts = listOf(RecordingPart("parte", asset, 15_000L)),
      versions = listOf(RecordingVersion(id = "v", text = "Parole dette", model = "Locale", anchors = listOf(TextAnchor(0, 6, anchor)))),
      currentVersion = "v", bookmarks = listOf(Bookmark(label = "Formula", audio = anchor)))),
  )

  @Test fun aCopyHasTheContentOfItsNoteWhereverItIsKept() {
    val copy = lesson.duplicateContent("Lezione (backup)")
    assertNotEquals(lesson.pages.first().id, copy.pages.first().id)
    assertTrue(copy.hasTheContentOf(lesson))
    assertTrue(copy.copy(info = copy.info.copy(folderId = "altra", pinned = true, locked = true, trashedAt = 5L), revision = 9).hasTheContentOf(lesson))
  }

  @Test fun anyChangeMakesItAnotherNote() {
    val copy = lesson.duplicateContent("Lezione (backup)")
    val first = copy.pages.first()
    fun with(page: NotePage) = copy.copy(pages = listOf(page) + copy.pages.drop(1))
    val changed = mapOf(
      "a word" to with(first.copy(text = first.text.copy(tables = emptyList()))),
      "a stroke" to with(first.copy(strokes = emptyList())),
      "its colour" to with(first.copy(strokes = first.strokes.map { it.copy(color = 1) })),
      "a photo" to with(first.copy(images = first.images.map { it.copy(rotation = 90f) })),
      "a page" to copy.copy(pages = copy.pages.take(1)),
      "the voice" to copy.copy(recordings = copy.recordings.map { it.copy(title = "Altro") }),
      "a bookmark" to copy.copy(recordings = copy.recordings.map { it.copy(bookmarks = emptyList()) }),
    )
    for ((what, note) in changed) assertFalse(what, note.hasTheContentOf(lesson))
  }

  @Test fun aCopyWithoutTheMediaIsNotTheVersionWhichHasThem() {
    val photo = NotebookDocument(info = NoteInfo(title = "Foto"),
      pages = listOf(NotePage(images = listOf(PageImage(asset = asset.copy(mime = "image/png"), left = 1f, top = 1f, width = 5f, height = 5f)))))
    val copy = photo.duplicateContent("Foto (backup)").copy(missingMedia = setOf(asset.sha256))
    assertFalse("the version with the photo must come back", copy.hasTheContentOf(photo))
    assertTrue(copy.hasTheContentOf(photo.copy(missingMedia = setOf(asset.sha256))))
  }
}
