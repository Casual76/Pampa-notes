package dev.pampa.pampanotes.core.quaderno.voice

import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.text.PageTextEditor
import dev.pampa.pampanotes.core.quaderno.text.PendingTextEdits
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VoiceDraftTest {
  @get:Rule val folder = TemporaryFolder()
  private val drafts by lazy { WaveDrafts(folder.newFolder()) }
  private val library by lazy { folder.newFolder() }
  private val store by lazy { NotebookStore(library) }
  private val draft = CaptureDraft(recordingId = "lesson", partId = "active", title = "Prima lezione")

  private fun wave(ms: Int, extra: Boolean = false): File {
    val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
      .put("RIFF".encodeToByteArray()).putInt(36).put("WAVEfmt ".encodeToByteArray())
      .putInt(16).putShort(1).putShort(1).putInt(16000).putInt(32000).putShort(2).putShort(16)
      .put("data".encodeToByteArray()).putInt(0)
    return drafts.target(draft.partId).apply {
      writeBytes(header.array() + ByteArray(ms * 32 + if (extra) 1 else 0) { it.toByte() })
    }
  }

  private fun during(anchor: AudioAnchor = AudioAnchor(draft.partId, 120, 310)) = NotePage(
    text = PageText("Prova", anchors = listOf(TextAnchor(0, 5, anchor))),
    strokes = listOf(PenStroke(points = InkPoints.Builder().apply { add(100f, 130f, 0) }.build(), audio = anchor)),
  )

  @Test fun reservedIdsAndOnlyConfirmedInkAndTextSurviveAnInterruptedRecording() = runBlocking {
    val first = store.save(NotebookDocument())
    val editor = NotebookSession(first, store::save)
    assertTrue(editor.reserveRecording(draft))
    assertFalse(editor.reserveRecording(CaptureDraft()))
    assertTrue(editor.flush())
    assertEquals(setOf(first.info.id), store.catalog().recordingDrafts)
    val page = during().copy(id = editor.state.value.page.id)
    editor.edit(page)
    assertTrue(editor.mark(draft.partId, 600, "Inizio"))
    assertTrue(editor.flush())
    val file = wave(1250, extra = true)
    val target = folder.newFile()
    assertThrows(IllegalArgumentException::class.java) { store.export(listOf(first.info.id), target) }
    val next = NotebookStore(library)
    val reopened = next.load(first.info.id)
    assertEquals(page, reopened.pages.single())
    val part = requireNotNull(drafts.inspect(draft.partId))
    assertEquals(1250L, part.durationMs)
    assertEquals(40_044L, file.length())
    val finished = next.save(reopened.attachCapture(part), mapOf(part.asset.sha256 to file))
    assertTrue(file.delete())
    assertTrue(next.catalog().recordingDrafts.isEmpty())
    val final = next.load(first.info.id)
    assertEquals(finished, final)
    assertNull(final.draft)
    assertEquals(draft.recordingId, final.recordings.single().id)
    assertEquals(600L, final.recordings.single().bookmarks.single().audio.startMs)
    assertEquals(page, final.pages.single())
    assertEquals(final, final.attachCapture(part))
    val out = java.io.ByteArrayOutputStream()
    next.copyAsset(final.info.id, part.asset, out)
    val data = ByteBuffer.wrap(out.toByteArray()).order(ByteOrder.LITTLE_ENDIAN)
    assertEquals(40_036, data.getInt(4))
    assertEquals(40_000, data.getInt(40))
    assertEquals(0x03020100, data.getInt(44))
  }

  @Test fun abandonedEmptyCaptureRemovesOnlyUnusableLinksAndNeverChangesWrittenContent() {
    val page = during()
    val note = NotebookDocument(draft = draft, pages = listOf(page))
    assertNull(drafts.inspect(draft.partId))
    wave(0)
    assertNull(drafts.inspect(draft.partId))
    val clean = note.attachCapture(null)
    assertNull(clean.draft)
    assertTrue(clean.recordings.isEmpty())
    val visible = clean.pages.single()
    assertEquals("Prova", visible.text.value)
    assertTrue(visible.text.anchors.isEmpty())
    assertNull(visible.strokes.single().audio)
    assertSame(page.strokes.single().points, visible.strokes.single().points)
    clean.validate()
  }

  @Test fun theFinalSampleBoundsBothAnchorsAndBookmarksWithoutInventingLaterAudio() {
    wave(300)
    val part = requireNotNull(drafts.inspect(draft.partId))
    val note = NotebookDocument(
      draft = draft.copy(bookmarks = listOf(Bookmark(label = "", audio = AudioAnchor(draft.partId, 2000)))),
      pages = listOf(during(), during(AudioAnchor(draft.partId, 2300))),
      paginated = true,
    )
    val clean = note.attachCapture(part)
    assertEquals(300L, clean.pages.first().text.anchors.single().audio.endMs)
    assertEquals(300L, clean.pages.first().strokes.single().audio!!.endMs)
    assertNull(clean.pages.last().strokes.single().audio)
    assertTrue(clean.pages.last().text.anchors.isEmpty())
    assertTrue(clean.recordings.single().bookmarks.isEmpty())
    clean.validate()
    assertThrows(IllegalArgumentException::class.java) { note.attachCapture(part.copy(id = "another")) }
  }

  @Test fun corruptDraftIsKeptForRecoveryAndDoesNotBecomeARecording() {
    val file = wave(320)
    val corrupted = file.readBytes().also { it[20] = 8 }
    file.writeBytes(corrupted)
    assertThrows(IllegalArgumentException::class.java) { drafts.inspect(draft.partId) }
    assertArrayEquals(corrupted, file.readBytes())
    assertThrows(IllegalArgumentException::class.java) { drafts.target("../other") }
  }

  @Test fun undoAndRedoCannotResurrectADraftOrEraseTheRecording() = runBlocking {
    val editor = NotebookSession(store.save(NotebookDocument()), store::save)
    editor.rename("Corso")
    assertTrue(editor.reserveRecording(draft))
    editor.edit(during().copy(id = editor.state.value.page.id))
    assertTrue(editor.flush())
    val file = wave(900)
    val part = requireNotNull(drafts.inspect(draft.partId))
    assertTrue(editor.finishRecording(draft.partId, part, file))
    assertTrue(editor.flush())
    assertFalse(editor.finishRecording(draft.partId, part, file))
    assertTrue(file.delete())
    repeat(2) { editor.undo() }
    assertEquals("", editor.state.value.document.info.title)
    assertTrue(editor.state.value.page.text.value.isEmpty())
    assertNull(editor.state.value.document.draft)
    assertEquals(1, editor.state.value.document.recordings.size)
    repeat(2) { editor.redo() }
    assertEquals("Prova", editor.state.value.page.text.value)
    assertEquals(part.id, editor.state.value.page.strokes.single().audio!!.partId)
    assertTrue(editor.flush())
    assertEquals(1, store.load(editor.state.value.document.info.id).recordings.size)
  }

  @Test fun newTypingGetsTheClockOfItsOwnCommitAndRespectsExistingAnchors() {
    val editor = PageTextEditor(PageText("Ac"))
    val time = AudioAnchor("active", 240L)
    val edits = PendingTextEdits()
    edits.record(1, 0, 2)
    assertTrue(edits.commit(editor, "A😀c", time))
    assertEquals(listOf(TextAnchor(1, 3, time)), editor.page.anchors)
    editor.replace(3, 3, "c", AudioAnchor("active", 420))
    assertEquals(2, editor.page.anchors.size)
    assertEquals(time, editor.page.anchors[0].audio)
    assertEquals(TextAnchor(3, 4, AudioAnchor("active", 420)), editor.page.anchors[1])
    editor.replace(3, 3, "pausa")
    assertTrue(editor.page.anchors.none { it.start in 3..7 })
    editor.replace(0, editor.page.value.length, "", time)
    assertTrue(editor.page.anchors.isEmpty())
  }

  @Test fun failedFinalWriteKeepsTheWaveUntilASuccessfulRetryAndAllowsTheNextLesson() = runBlocking {
    val first = store.save(NotebookDocument())
    var fail = true
    val editor = NotebookSession(first) { document, sources ->
      if (fail && document.recordings.isNotEmpty()) throw java.io.IOException("storage full")
      store.save(document, sources)
    }
    assertTrue(editor.reserveRecording(draft))
    assertTrue(editor.flush())
    val wave = wave(1000)
    val part = requireNotNull(drafts.inspect(draft.partId))
    var cleanups = 0
    assertTrue(editor.finishRecording(draft.partId, part, wave) { cleanups++; wave.delete() })
    assertFalse(editor.flush())
    assertTrue(wave.isFile)
    assertEquals(0, cleanups)
    assertEquals(draft, store.load(first.info.id).draft)
    fail = false
    editor.retry()
    assertTrue(editor.flush())
    assertFalse(wave.exists())
    assertEquals(1, cleanups)
    assertEquals(part, store.load(first.info.id).recordings.single().parts.single())
    assertTrue(editor.reserveRecording(CaptureDraft()))
    assertTrue(editor.flush())
  }

  @Test fun aDamagedUnownedDraftDoesNotTrapTheUserInTheEditor() = runBlocking {
    val saved = store.save(NotebookDocument(draft = draft))
    val target = drafts.target(draft.partId).apply { writeBytes(ByteArray(12)) }
    val session = NotebookSession(saved, store::save)
    assertThrows(IllegalArgumentException::class.java) { drafts.inspect(draft.partId) }
    assertFalse(session.finishIfSaved(saved.revision))
    assertTrue(session.finishIfSaved(saved.revision, leaveDraft = true))
    assertEquals(12L, target.length())
    assertEquals(draft, store.load(saved.info.id).draft)
  }

  @Test fun droppingAVoiceKeepsTheSheetAndRemovesItsWordsAndBytesFromCurrentCopies() = runBlocking {
    val editor = NotebookSession(store.save(NotebookDocument()), store::save)
    assertTrue(editor.reserveRecording(draft))
    editor.edit(during().copy(id = editor.state.value.page.id))
    val file = wave(1000)
    val part = requireNotNull(drafts.inspect(draft.partId))
    assertTrue(editor.finishRecording(draft.partId, part, file))
    assertTrue(editor.flush())
    val id = editor.state.value.document.info.id
    editor.renameRecording(draft.recordingId, "Esperimento")
    editor.removeRecording(draft.recordingId)
    assertTrue(editor.flush())
    assertTrue(editor.state.value.document.recordings.isEmpty())
    assertEquals("Prova", editor.state.value.page.text.value)
    assertNull(editor.state.value.page.strokes.single().audio)
    assertTrue(editor.state.value.page.text.anchors.isEmpty())
    val out = folder.newFile()
    store.export(listOf(id), out)
    assertTrue(dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive.readCurrent(out).single().assets().isEmpty())
    editor.undo()
    assertEquals("Esperimento", editor.state.value.document.recordings.single().title)
    assertEquals(draft.partId, editor.state.value.page.strokes.single().audio?.partId)
    editor.undo()
    assertEquals(draft.title, editor.state.value.document.recordings.single().title)
    editor.redo()
    editor.redo()
    assertTrue(editor.flush())
    assertTrue(store.load(id).recordings.isEmpty())
    assertTrue(store.load(id).originals.contains(part.asset))
  }

  @Test fun manualTranscriptChoicePersistsWithItsOwnTimesAndCanBeUndone() = runBlocking {
    val file = wave(1000)
    val part = requireNotNull(drafts.inspect(draft.partId))
    val old = RecordingVersion(text = "Vecchio", model = "old")
    val recent = RecordingVersion(text = "Nuovo", model = "new", anchors =
      listOf(TextAnchor(0, 5, AudioAnchor(part.id, 500))))
    val recording = Recording(parts = listOf(part), versions = listOf(old, recent), currentVersion = old.id)
    val note = store.save(NotebookDocument(recordings = listOf(recording)), mapOf(part.asset.sha256 to file))
    val editor = NotebookSession(note, store::save)
    editor.selectTranscript(recording.id, recent.id)
    assertTrue(editor.flush())
    val reloaded = store.load(note.info.id).recordings.single()
    assertEquals(recent.id, reloaded.currentVersion)
    assertTrue(reloaded.manuallySelected)
    assertEquals(recent, reloaded.versions.last())
    editor.undo()
    assertTrue(editor.flush())
    assertEquals(old.id, store.load(note.info.id).recordings.single().currentVersion)
  }
}
