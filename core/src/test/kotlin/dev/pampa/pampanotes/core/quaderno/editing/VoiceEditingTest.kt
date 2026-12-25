package dev.pampa.pampanotes.core.quaderno.editing

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class VoiceEditingTest {
  @get:Rule val folder = TemporaryFolder()
  private val store by lazy { NotebookStore(folder.newFolder()) }
  private val source by lazy { folder.newFile().also { it.writeText("audio example") } }
  private val asset by lazy { Asset(NotebookArchive.sha256(source), source.length(), "audio/wav") }
  private val part by lazy { RecordingPart(asset = asset, durationMs = 8000) }
  private val cue by lazy { AudioAnchor(part.id, 350, 750) }
  private val original by lazy { RecordingVersion(text = "Luce verde", model = "Locale",
    anchors = listOf(TextAnchor(0, 10, cue)), voices = listOf(VoiceSpan(0, 10, part.id, "Voce 1"))) }
  private val voice by lazy { Recording(parts = listOf(part), versions = listOf(original), currentVersion = original.id) }
  private val page by lazy { NotePage(text = PageText("Prisma", anchors = listOf(TextAnchor(0, 6, cue)))) }
  private fun start(recording: Recording = voice): NotebookSession {
    val note = store.save(NotebookDocument(pages = listOf(page), recordings = listOf(recording)),
      mapOf(asset.sha256 to source))
    return NotebookSession(note, store::save)
  }

  private suspend fun saved(session: NotebookSession): Recording {
    assertTrue(withTimeout(5000) { session.flush() })
    val opened = store.load(session.noteId)
    assertEquals(page, opened.pages.single())
    store.verifyAsset(session.noteId, asset)
    return opened.recordings.single()
  }

  @Test fun correctionsAndNamesAreSeparateUndoStepsAndOnlyTheChosenResultIsExported() = runBlocking {
    val session = start()
    assertTrue(session.correctWords(voice.id, original, 5, 10, "rosa"))
    val first = saved(session)
    assertTrue(first.manuallySelected)
    assertEquals(original, first.versions.first())
    val changed = first.versions.last()
    assertEquals("Luce rosa", changed.text)
    assertEquals(changed.id, first.currentVersion)
    assertTrue(session.correctSpeaker(voice.id, changed, "Voce 1", "Docente"))
    val second = saved(session)
    assertEquals(3, second.versions.size)
    val version = second.versions.last()
    assertEquals("Docente", version.voices.single().label)
    assertEquals(cue, version.anchors.single().audio)
    session.undo()
    assertEquals(first, saved(session))
    session.undo()
    assertEquals(voice, saved(session))
    session.redo()
    session.redo()
    assertEquals(second, saved(session))
    val target = folder.newFile()
    store.export(listOf(session.noteId), target, audio = { _, input, out ->
      input.copyTo(out, overwrite = true)
      "audio/wav"
    })
    val delivered = NotebookArchive.readCurrent(target).single().recordings.single()
    assertEquals(listOf(version), delivered.versions)
    assertEquals(version.id, delivered.currentVersion)
  }

  /** Lotto CR. */
  @Test fun wordsWhichArriveAreNotAStepToUndo() = runBlocking {
    val heard = original.copy(id = newId())
    val session = start(Recording(voice.id, parts = listOf(part)))
    session.renameRecording(voice.id, "Ottica")
    session.renameRecording(voice.id, "Ottica 2")
    session.undo()
    val gone = NotebookSession.Reception.GONE
    val taken = NotebookSession.Reception.TAKEN
    assertEquals("another recording by now", gone, session.receiveTranscript(voice.id, listOf(part.copy(trimStartMs = 100)), heard))
    assertEquals(taken, session.receiveTranscript(voice.id, listOf(part), heard))
    assertEquals("once", taken, session.receiveTranscript(voice.id, listOf(part), heard))
    assertEquals(listOf(heard), saved(session).versions)
    session.undo()
    saved(session).let { assertEquals("", it.title); assertEquals(heard.id, it.currentVersion); assertFalse(it.manuallySelected) }
    session.redo()
    session.redo()
    saved(session).let { assertEquals("Ottica 2", it.title); assertEquals(listOf(heard), it.versions) }
    // Who had chosen another version keeps it.
    val better = original.copy(id = newId(), text = "Luce viola")
    assertEquals(NotebookSession.Reception.BESIDE, session.receiveTranscript(voice.id, listOf(part), better))
    assertEquals(heard.id, saved(session).currentVersion)
    // What a file cannot hold does not enter, not even in the steps to undo.
    val huge = original.copy(id = newId(), text = "x".repeat(NotebookArchive.MAX_METADATA), anchors = emptyList(), voices = emptyList())
    assertEquals(NotebookSession.Reception.TOO_LARGE, session.receiveTranscript(voice.id, listOf(part), huge))
    // Protecting the note, or cancelling, has begun while the words were being looked at.
    var free = true
    val next = original.copy(id = newId())
    assertEquals(NotebookSession.Reception.LATER, session.receiveTranscript(voice.id, listOf(part), next, allowed = { free }, wanted = { free = false; true }))
    assertEquals(NotebookSession.Reception.GONE, session.receiveTranscript(voice.id, listOf(part), next, wanted = { false }))
    session.renameRecording(voice.id, "Ancora scrivibile")
    assertEquals(2, saved(session).versions.size)
    assertTrue(session.changeLock(true) { true }.commandSaved)
    assertEquals(NotebookSession.Reception.LATER, session.receiveTranscript(voice.id, listOf(part), original.copy(id = newId())))
  }

  @Test fun aStaleCorrectionDoesNotReplaceNewWorkAfterARecordingWasDeletedOrChanged() = runBlocking {
    val newer = original.copy(id = newId(), text = "Luce viola")
    val session = start(voice.copy(versions = listOf(original, newer)))
    session.selectTranscript(voice.id, newer.id)
    assertFalse(session.correctWords(voice.id, original, 0, 4, "Onde"))
    assertFalse(session.correctWords(voice.id, newer.copy(model = "Other"), 0, 4, "Onde"))
    assertEquals(newer.id, saved(session).currentVersion)
    session.removeRecording(voice.id)
    assertFalse(session.correctSpeaker(voice.id, newer, "Voce 1", "Ada"))
    assertTrue(session.flush())
    assertTrue(store.load(session.noteId).recordings.isEmpty())
    session.undo()
    assertEquals(newer.id, saved(session).currentVersion)
  }

  @Test fun draftsAndNoChangeCannotCreateAnEmptyUndoStep() = runBlocking {
    val session = start()
    assertFalse(session.correctWords(voice.id, original, 5, 10, "verde"))
    assertFalse(session.correctSpeaker(voice.id, original, "Sconosciuta", "Ada"))
    assertFalse(session.state.value.canUndo)
    val draft = CaptureDraft()
    assertTrue(session.reserveRecording(draft))
    assertFalse(session.correctWords(voice.id, original, 0, 4, "LINEA"))
    assertFalse(session.state.value.canUndo)
    assertTrue(session.finishRecording(draft.partId, null, null))
    assertEquals(voice, saved(session))
  }

  @Test fun aCorrectionTooLargeForThePrivateHistoryNeverPoisonsTheSession() = runBlocking {
    val large = original.copy(text = "a".repeat(8 * 1024 * 1024))
    val session = start(voice.copy(versions = listOf(large)))
    assertFalse(session.correctWords(voice.id, large, 0, 1, "b"))
    assertFalse(session.state.value.canUndo)
    session.rename("Ancora scrivibile")
    assertTrue(session.flush())
    assertEquals(large.id, saved(session).currentVersion)
  }

  @Test fun capacityIncludesThousandsOfRepeatedSpeakerLabelsInUtf8() = runBlocking {
    val count = if (System.getenv("PAMPA_QUADERNO_STRESS") == "1") 180_000 else 25_000
    val spoken = RecordingVersion(text = "a".repeat(count), model = "pc",
      voices = List(count) { VoiceSpan(it, it + 1, "p", "A") })
    val session = start(voice.copy(parts = listOf(part.copy(id = "p"), part),
      versions = listOf(spoken), currentVersion = spoken.id))
    assertFalse(session.correctSpeaker(voice.id, spoken, "p", "A", "界".repeat(256)))
    assertFalse(session.state.value.canUndo)
    assertTrue(session.flush())
  }

  @Test fun speakerIdentityIsScopedToItsPartAndSurvivesACleanPn() = runBlocking {
    val another = part.copy(id = "other")
    val shared = original.copy(voices = listOf(VoiceSpan(0, 4, part.id, "Voce 1"), VoiceSpan(5, 10, another.id, "Voce 1")))
    val session = start(voice.copy(parts = listOf(part, another), versions = listOf(shared)))
    assertTrue(session.correctSpeaker(voice.id, shared, another.id, "Voce 1", "Docente"))
    val current = saved(session).versions.last()
    assertEquals(listOf("Voce 1", "Docente"), current.voices.map { it.label })
    val target = folder.newFile()
    store.export(listOf(session.noteId), target, audio = { _, input, out ->
      input.copyTo(out, overwrite = true)
      "audio/wav"
    })
    assertEquals(listOf(current), NotebookArchive.readCurrent(target).single().recordings.single().versions)
  }

  @Test fun theReceiptThatSurvivesAnEditAlsoCountsTowardsThePrivateLimit() = runBlocking {
    val text = RecordingVersion(text = "Cielo", model = "Locale")
    val next = text.copy(id = newId(), text = "Piano")
    val initial = Recording(parts = emptyList(), versions = listOf(text), currentVersion = text.id)
    val amended = initial.copy(versions = listOf(text, next), manuallySelected = true, currentVersion = next.id)
    val root = folder.newFolder()
    val clean = NotebookDocument(recordings = listOf(amended))
    val sample = NotebookStore(root).save(clean)
    val total = java.util.zip.ZipFile(root.resolve(sample.info.id + ".pn")).use { zip ->
      zip.entries().asSequence().filterNot { it.name == "pampa-note.json" }.sumOf { it.size }.toInt()
    }
    val padding = "x".repeat(NotebookArchive.MAX_METADATA - total - 24)
    val document = clean.copy(recordings = listOf(initial),
      pages = listOf(clean.pages.single().copy(text = PageText(padding))))
    val loaded = store.receiveRevision(document, "ae".repeat(32)) { true }
    val session = NotebookSession(loaded, store::save)
    assertFalse(session.correctWords(initial.id, text, 0, 5, "Piano"))
    assertFalse(session.state.value.canUndo)
    assertTrue(session.flush())
    assertEquals(loaded, store.load(session.noteId))
  }
}
