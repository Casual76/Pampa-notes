package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.*
import java.io.ByteArrayOutputStream
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LibraryOperationsTest {
  @get:Rule val folder = TemporaryFolder()
  private val store by lazy { NotebookStore(folder.newFolder()) }

  private fun mixed(): NotebookDocument {
    val wave = folder.newFile().apply { writeText("riferimento audio") }
    val asset = Asset(NotebookArchive.sha256(wave), wave.length(), "audio/wav")
    val part = RecordingPart(asset = asset, durationMs = 5780)
    val version = RecordingVersion(text = "Appunti elaborati", model = "pc",
      voices = listOf(VoiceSpan(0, 7, part.id, "Docente")))
    val old = RecordingVersion(text = "privato", model = "previous")
    val now = AudioAnchor(part.id, 420L)
    val recording = Recording(parts = listOf(part), currentVersion = version.id, versions = listOf(old, version),
      bookmarks = listOf(Bookmark(label = "Soluzione", audio = now)))
    val text = PageText("Quantità di moto", anchors = listOf(TextAnchor(0, 5, now)))
    val stroke = PenStroke(points = InkPoints.Builder().apply { add(100f, 90f, 0) }.build(), audio = now)
    val note = NotebookDocument(
      info = NoteInfo(title = "Riepilogo", tags = setOf("fisica"), pinned = true),
      pages = listOf(NotePage(text = text, strokes = listOf(stroke))),
      recordings = listOf(recording),
    )
    return store.save(note, mapOf(asset.sha256 to wave))
  }

  @Test fun lookupIncludesCurrentWordsButNoArchivedVersionsOrMedia() {
    val note = mixed()
    val key = note.info.id
    assertEquals(5780L, store.catalog().durations.getValue(key))
    for (term in listOf(" riepilogo ", "QUANTITA", "fisica", "soluzione", "elaborati")) {
      assertEquals(setOf(key), store.search(term))
    }
    for (term in listOf("privato", "riferimento audio", "   ")) assertTrue(store.search(term).isEmpty())
    assertThrows(CancellationException::class.java) { store.search("a") { throw CancellationException() } }
  }

  @Test fun trashedNotesCanOnlyBeRestoredAndAreHiddenFromQueriesAndDelivery() {
    val note = mixed()
    val id = note.info.id
    val trashed = store.save(note.copy(info = note.info.copy(trashedAt = 150L)))
    assertTrue(store.search("moto").isEmpty())
    assertEquals(150L, store.catalog().notes.single().trashedAt)
    assertFalse(store.catalog().durations.containsKey(id))
    assertThrows(IllegalArgumentException::class.java) { store.duplicate(id, "Copia") }
    assertThrows(IllegalArgumentException::class.java) { store.export(listOf(id), folder.newFile()) }
    assertThrows(IllegalArgumentException::class.java) { store.revisions(listOf(id)) }
    store.save(trashed.copy(info = note.info))
    assertEquals(setOf(id), store.search("moto"))
  }

  @Test fun duplicatesHaveTheirOwnIdentityMediaAndReferences() {
    val note = mixed()
    val copy = store.duplicate(note.info.id, "Copia")
    assertNotEquals(note.info.id, copy.info.id)
    assertFalse(copy.info.pinned)
    assertEquals("Copia", copy.info.title)
    assertNotEquals(note.pages.first().id, copy.pages.first().id)
    assertNotEquals(note.recordings.first().id, copy.recordings.first().id)
    val recording = copy.recordings.single()
    val part = recording.parts.single()
    val page = copy.pages.single()
    assertNotEquals(note.recordings.first().parts.first().id, part.id)
    assertEquals(part.id, page.strokes.single().audio!!.partId)
    assertEquals(part.id, page.text.anchors.single().audio.partId)
    assertEquals(part.id, recording.bookmarks.single().audio.partId)
    assertEquals(part.id, recording.versions.single { it.id == recording.currentVersion }.voices.single().partId)
    assertEquals(copy, store.load(copy.info.id))
    assertEquals(note, store.load(note.info.id))
    val out = ByteArrayOutputStream()
    store.copyAsset(copy.info.id, part.asset, out)
    assertEquals("riferimento audio", out.toString("UTF-8"))
  }

  @Test fun unreadableBodiesReportAnIncompleteSearchAndKeepTheOtherResults() {
    val note = mixed()
    val readable = store.save(NotebookDocument(pages = listOf(NotePage(text = PageText("Quantità")))))
    val source = folder.root.walkTopDown().single { it.name == note.info.id + ".pn" }
    val replacement = folder.newFile()
    java.util.zip.ZipFile(source).use { input ->
      java.util.zip.ZipOutputStream(replacement.outputStream()).use { output ->
        for (entry in input.entries()) {
          val raw = input.getInputStream(entry).use { it.readBytes() }
          output.putNextEntry(java.util.zip.ZipEntry(entry.name))
          if (entry.name.startsWith("blobs/") && raw.first().toInt() == 123) raw[0] = 45
          output.write(raw)
          output.closeEntry()
        }
      }
    }
    replacement.copyTo(source, overwrite = true)
    val issue = assertThrows(IncompleteSearch::class.java) { store.search("quantita") }
    assertEquals(setOf(readable.info.id), issue.matches)
  }

  @Test fun anInterruptedDirectorySyncAfterGroupPublicationDoesNotCreateAnotherCopy() {
    val directory = folder.newFolder()
    var prepared = 0
    val recovering = NotebookStore(directory, afterImportMove = {
      prepared++
      throw java.io.IOException("uncertain directory sync")
    })
    val note = recovering.save(NotebookDocument())
    val copy = recovering.duplicate(note.info.id, "Copia")
    assertEquals(1, prepared)
    val reopened = NotebookStore(directory)
    assertEquals(setOf(note.info.id, copy.info.id), reopened.list().map { it.id }.toSet())
    assertEquals(copy, reopened.load(copy.info.id))
  }

  @Test fun ariaTextReviewCannotMatchOrReturnOnlySpokenWords() {
    val note = mixed()
    val key = note.info.id
    val current = dev.pampa.pampanotes.core.quaderno.aria.NoteRevision(key, note.revision)
    val selection = dev.pampa.pampanotes.core.quaderno.aria.NoteSelection(current)
    assertTrue(store.searchWritten("elaborati", { true }).isEmpty())
    assertTrue(store.searchWritten("Soluzione", { true }).isEmpty())
    assertTrue(store.searchWritten("privato", { true }).isEmpty())
    assertEquals(setOf(key), store.searchWritten("quantita", { true }))
    assertTrue(store.searchWritten("quantita", { false }).isEmpty())
    val body = store.writtenContext(selection, 200) { true }
    assertEquals("Quantità di moto", body.excerpts.single().text)
    assertThrows(SecurityException::class.java) { store.writtenContext(selection, 200) { false } }
    store.save(note.copy(info = note.info.copy(title = "Other")))
    assertThrows(StaleRevision::class.java) { store.writtenContext(selection, 200) { true } }
  }

  @Test fun ariaTextReviewSkipsDraftsAndTheTrash() {
    val note = mixed()
    val reference = dev.pampa.pampanotes.core.quaderno.aria.NoteRevision(note.info.id, note.revision)
    val selection = dev.pampa.pampanotes.core.quaderno.aria.NoteSelection(reference)
    val draft = store.save(note.copy(draft = dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft()))
    assertTrue(store.searchWritten("Quantità", { true }).isEmpty())
    assertThrows(Exception::class.java) {
      store.writtenContext(selection.copy(note = reference.copy(revision = draft.revision)), 200) { true }
    }
    store.save(draft.copy(info = note.info.copy(trashedAt = 123), draft = null))
    assertTrue(store.searchWritten("Quantità", { true }).isEmpty())
  }

  @Test fun graphicReviewDoesNotMaterializeVoiceVersionsOrTheirLinks() {
    val note = mixed()
    val key = dev.pampa.pampanotes.core.quaderno.aria.NoteRevision(note.info.id, note.revision)
    val selections = listOf(dev.pampa.pampanotes.core.quaderno.aria.NoteSelection(key))
    val limit = dev.pampa.pampanotes.core.quaderno.aria.ContextBudget(200, 2, 4_000_000L)
    val context = store.visualContext(selections, limit) { true }
    val region = context.chat.images.single()
    assertEquals(1, context.pageNumbers[region])
    assertEquals("Quantità di moto", context.chat.typed.excerpts.single().text)
    val page = store.visualPage(region) { true }
    assertTrue(page.text.anchors.isEmpty())
    assertNull(page.strokes.single().audio)
    assertEquals(note.pages.single().strokes.single().points, page.strokes.single().points)
    val path = folder.root.walkTopDown().single { it.name == note.info.id + ".pn" }
    java.util.zip.ZipFile(path).use { zip ->
      val read = NotebookArchive.visual(zip, key, emptySet(), NotebookArchive.ReadBudget()) { true }
      assertTrue(read.recordings.isEmpty())
      assertTrue(read.originals.isEmpty())
    }
    assertThrows(SecurityException::class.java) { store.visualContext(selections, limit) { false } }
    store.save(note.copy(info = note.info.copy(title = "Other")))
    assertThrows(StaleRevision::class.java) { store.visualPage(region) { true } }
  }

  @Test fun largeHistoriesStayInPrivateBlocksOutsideTheWrittenAndGraphicReadBudgets() {
    val voice = RecordingVersion(text = "v".repeat(9 shl 20), model = "pc")
    val session = Recording(parts = emptyList(), versions = listOf(voice), currentVersion = voice.id)
    val ids = List(2) { index ->
      val doc = store.save(NotebookDocument(pages = listOf(NotePage(text = PageText("Nota $index"))),
        recordings = listOf(session)))
      assertEquals(voice, store.load(doc.info.id).recordings.single().versions.single())
      dev.pampa.pampanotes.core.quaderno.aria.NoteSelection(
        dev.pampa.pampanotes.core.quaderno.aria.NoteRevision(doc.info.id, doc.revision))
    }
    val limit = dev.pampa.pampanotes.core.quaderno.aria.ContextBudget(200, 1, 2000L)
    val reviewed = store.visualContext(ids, limit) { true }
    assertEquals(listOf("Nota 0", "Nota 1"), reviewed.chat.typed.excerpts.map { it.text })
    assertTrue(reviewed.chat.images.isEmpty())
    for (selection in ids) {
      val file = folder.root.walkTopDown().single { it.name == selection.note.id + ".pn" }
      java.util.zip.ZipFile(file).use { zip ->
        assertTrue(zip.entries().asSequence().count { it.size > (9L shl 20) } == 1)
        val budget = NotebookArchive.ReadBudget()
        val doc = NotebookArchive.visual(zip, selection.note, emptySet(), budget) { true }
        assertTrue(budget.metadata < 4096L)
        assertTrue(doc.recordings.isEmpty())
      }
    }
  }

  @Test fun selectingOnlyTextNeverDecodesTheInkBlocksOfAMixedNote() {
    val note = mixed()
    val key = dev.pampa.pampanotes.core.quaderno.aria.NoteRevision(note.info.id, note.revision)
    val file = folder.root.walkTopDown().single { it.name == note.info.id + ".pn" }
    java.util.zip.ZipFile(file).use { zip ->
      val page = note.pages.single()
      val budget = NotebookArchive.ReadBudget()
      budget.ink.points = 0
      val read = NotebookArchive.visual(zip, key, setOf(page.id), budget, textOnly = setOf(page.id)) { true }
      assertEquals(page.text.value, read.pages.single().text.value)
      assertTrue(read.pages.single().strokes.isEmpty())
    }
  }
}
