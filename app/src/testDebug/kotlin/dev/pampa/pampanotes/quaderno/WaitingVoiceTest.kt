package dev.pampa.pampanotes.quaderno

import androidx.compose.runtime.snapshots.Snapshot
import android.app.Application
import android.net.Uri
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.SaveState
import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import dev.pampa.pampanotes.quaderno.capture.FakePcm
import dev.pampa.pampanotes.quaderno.capture.MicPhase
import dev.pampa.pampanotes.quaderno.capture.MicState
import dev.pampa.pampanotes.quaderno.capture.NotebookCapture
import dev.pampa.pampanotes.quaderno.capture.notebookRecorder
import dev.pampa.pampanotes.quaderno.library.LibraryAction
import dev.pampa.pampanotes.quaderno.library.libraryPreferences
import dev.pampa.pampanotes.quaderno.output.NotebookShare
import dev.pampa.pampanotes.quaderno.output.PreparedShare
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** Lotto AW · A voice which does not fit in its note, at every opening of the app until there is room. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class WaitingVoiceTest {
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val store = NotebookStore(File(app.filesDir, "quaderno"))
  private val wave = File(File(app.filesDir, "voice-drafts").apply { mkdirs() }, "voce.wav")

  private fun record(ms: Int) = wave.writeBytes(ByteBuffer.allocate(44 + ms * 32).order(ByteOrder.LITTLE_ENDIAN)
    .put("RIFF".encodeToByteArray()).putInt(36).put("WAVEfmt ".encodeToByteArray()).putInt(16).putShort(1).putShort(1)
    .putInt(16000).putInt(32000).putShort(2).putShort(16).put("data".encodeToByteArray()).putInt(0).array())

  private fun NotebookDocument.recover(free: Long) = runBlocking {
    NotebookRecording(app, store) { free }.recover(store.catalog()).also { assertNull(it.active) }.notice
  }

  @Test fun theVoiceWaitsUntouchedAndComesBackOnce() {
    record(2_000)
    val written = PenStroke(audio = AudioAnchor("voce", 700, 900), points = InkPoints.Builder().apply { add(9f, 9f, 0) }.build())
    val note = store.save(NotebookDocument(pages = listOf(NotePage(strokes = listOf(written))), draft = CaptureDraft(partId = "voce")))
    val bytes = wave.readBytes()
    val file = File(app.filesDir, "quaderno/${note.info.id}.pn")
    val before = file.readBytes()
    // The private file writes the voice twice before the draft can go.
    repeat(2) { assertEquals(R.string.qn_record_space, note.recover(free = bytes.size + 4L * 1024 * 1024)) }
    assertArrayEquals(bytes, wave.readBytes())
    assertArrayEquals(before, file.readBytes())
    assertEquals(R.string.qn_record_recovered, note.recover(free = bytes.size * 2 + 4L * 1024 * 1024))
    val kept = store.load(note.info.id)
    assertEquals(2_000L, kept.recordings.single().parts.single().durationMs)
    assertEquals(listOf(written), kept.pages.single().strokes)
    assertFalse(wave.exists())
    assertNull(note.recover(free = 0))
    assertEquals(kept, store.load(note.info.id))
  }

  /** Lotto BO · The app was closed while the lesson went on, and comes back on a full disk: other notes can still record. */
  @Test fun aVoiceWhichWaitsLeavesTheMicrophoneToTheNextOne() {
    val note = store.save(NotebookDocument(draft = CaptureDraft(partId = "voce")))
    val mic = FakePcm()
    val started = CoroutineScope(Dispatchers.IO).async {
      notebookRecorder.start("voce", wave, app.filesDir, { true }, { it.confirm {} }) { mic }
    }
    fun until(what: String, done: () -> Boolean) {
      val end = System.nanoTime() + 20_000_000_000L
      while (!done()) { assertTrue(what, System.nanoTime() < end); ShadowLooper.idleMainLooper(1, TimeUnit.MILLISECONDS); Thread.sleep(2) }
    }
    until("recording") { NotebookCapture.state.value.phase == MicPhase.RECORDING }
    mic.send(ShortArray(320))
    until("something heard") { started.isCompleted && NotebookCapture.elapsedMs() >= 20L }
    NotebookCapture.finish("voce")
    until("stopped") { NotebookCapture.state.value.terminal }
    assertEquals(R.string.qn_record_space, note.recover(free = 1))
    assertEquals("the next recording can begin", MicState(), NotebookCapture.state.value)
    assertTrue("and this voice is still whole", wave.length() > 44)
    // The note does not say that it is still recording, and can be tried again.
    assertEquals(R.string.qn_record_recovered, note.recover(free = Long.MAX_VALUE / 4))
    assertEquals(listOf("voce"), store.load(note.info.id).recordings.flatMap { it.parts }.map { it.id })
  }

  /** Lotto BO · It would be refused at the end of the move, with a message which does not say why. */
  @Test fun aNoteWhichWaitsForItsVoiceIsNotOfferedAnotherOne() {
    wave.writeText("not a voice")
    val lesson = store.save(NotebookDocument(info = NoteInfo(title = "Lezione"))).info.id
    val free = store.save(NotebookDocument(info = NoteInfo(title = "Libera"))).info.id
    store.save(NotebookDocument(info = NoteInfo(title = "Chimica"), draft = CaptureDraft(partId = "voce")))
    val model = opened()
    assertEquals(listOf(free), runBlocking { model.moveRecordingCandidates(lesson, sourceLocked = false) }.map { it.id })
  }

  /** Nothing to bring into the note: a full disk is not a reason to leave the recording open. */
  @Test fun anEmptyVoiceDoesNotNeedRoom() {
    record(0)
    val note = store.save(NotebookDocument(draft = CaptureDraft(partId = "voce")))
    assertEquals(R.string.qn_record_empty, note.recover(free = 0))
    assertNull(store.load(note.info.id).draft)
  }

  /** A full copy cannot leave the voice behind: it says which note is waiting, not that the folder or the words are wrong. */
  @Test fun aBackupSaysWhichNoteHoldsTheWaitingVoice() {
    wave.writeText("not a voice")
    val note = store.save(NotebookDocument(info = NoteInfo(title = "Chimica"), draft = CaptureDraft(partId = "voce")))
    assertEquals(app.getString(R.string.qn_record_backup, "Chimica"), backup())
    // D54: the name of a protected note is never shown.
    store.save(note.copy(info = note.info.copy(locked = true)))
    assertEquals(app.getString(R.string.qn_record_backup_locked), backup())
    assertEquals("not a voice", wave.readText())
    assertNotNull(store.load(note.info.id).draft)
  }

  /** Lotto AY · In the library the note stays where it is, its folder stays whole, and the reason is the voice. */
  @Test fun theLibrarySaysWhichVoiceToBringBackFirst() {
    wave.writeText("not a voice")
    runBlocking { app.libraryPreferences.updateData { LibraryPreferences().put("subject", LibraryFolder("Scienze")) } }
    val note = store.save(NotebookDocument(info = NoteInfo(title = "Chimica", folderId = "subject"), draft = CaptureDraft(partId = "voce")))
    val other = store.save(NotebookDocument(info = NoteInfo(title = "Fisica", folderId = "subject"))).info.id
    val both = listOf(note.info.id, other)
    val first = app.getString(R.string.qn_record_first, "Chimica")
    val model = opened()
    assertEquals(first, model.told { manage(listOf(note.info.id), LibraryAction.Trash) })
    assertEquals(first, model.told { manage(both, LibraryAction.Pin(true)) })
    assertEquals(first, model.told { deleteFolder("subject") })
    assertTrue(store.load(other).info.pinned)
    assertTrue(both.all { store.load(it).info.trashedAt == null })
    assertNull(runBlocking { app.libraryPreferences.data.first() }.folders.getValue("subject").trashedAt)
    // Together with a note which fails for another reason.
    val secret = store.save(NotebookDocument(info = NoteInfo(title = "Diario", folderId = "subject", locked = true))).info.id
    assertEquals(first, model.told { manage(listOf(secret, note.info.id), LibraryAction.Trash) })
    // D54: the name of a protected note is never shown, and its protection comes first where it already did.
    store.save(note.copy(info = note.info.copy(locked = true)))
    assertEquals(app.getString(R.string.qn_record_first_locked), model.told { manage(listOf(note.info.id), LibraryAction.Pin(true)) })
    assertEquals(app.getString(R.string.qlock_action_blocked), model.told { manage(listOf(note.info.id), LibraryAction.Trash) })
    assertEquals(app.getString(R.string.qlock_folder_blocked), model.told { deleteFolder("subject") })
    assertEquals("not a voice", wave.readText())
  }

  private fun until(what: String, done: () -> Boolean) {
    val end = System.nanoTime() + 30_000_000_000L
    // Here there is no screen which says that a state has changed.
    while (!done()) { assertTrue(what, System.nanoTime() < end); Snapshot.sendApplyNotifications(); ShadowLooper.idleMainLooper(5, TimeUnit.MILLISECONDS); Thread.sleep(2) }
  }

  /** Lotto CX · The person throws away a film in the gallery and comes back: nobody has to remember the lesson which was waiting. */
  @Test fun theVoiceEntersByItselfWhenThereIsRoomAgain() {
    record(2_000)
    val lesson = store.save(NotebookDocument(info = NoteInfo(title = "Lezione"), draft = CaptureDraft(partId = "voce")))
    var free = 0L
    fun started() = QuadernoViewModel(app, SavedStateHandle()).also {
      QuadernoViewModel::class.java.getDeclaredField("recording").apply { isAccessible = true }.set(it, NotebookRecording(app, store) { free })
      settle(it)
      assertEquals(app.getString(R.string.qn_record_space), it.message)
      it.message = null
    }
    val model = started()
    model.onAppResume()
    until("nothing to do") { !model.busy }
    ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS)
    assertNull("still no room, and it does not say it again", model.message)
    assertNotNull(store.load(lesson.info.id).draft)
    // In the note.
    model.open(lesson.info.id)
    until("open") { model.session?.noteId == lesson.info.id && !model.busy }
    model.onAppBackground()
    free = Long.MAX_VALUE / 4
    model.onAppResume()
    until("in the note") { !model.busy && model.session?.state?.value?.document?.recordings?.size == 1 }
    assertNull(model.session!!.state.value.document.draft)
    assertNull(model.message)

    // And from the library.
    record(1_000)
    val other = store.save(NotebookDocument(info = NoteInfo(title = "Altra"), draft = CaptureDraft(partId = "voce")))
    free = 0
    val again = started()
    free = Long.MAX_VALUE / 4
    again.onAppResume()
    until("recovered") { !again.busy && again.message != null }
    assertEquals(app.getString(R.string.qn_record_recovered), again.message)
    assertEquals(1, store.load(other.info.id).recordings.size)
  }

  /** What was lent to another app an hour ago is the first thing to go, before saying that there is no room. */
  @Test fun theAppMakesRoomOfItsOwnBeforeGivingUp() {
    record(2_000)
    val note = store.save(NotebookDocument(draft = CaptureDraft(partId = "voce")))
    val lent = File(app.cacheDir, "quaderno-share").apply { mkdirs() }
    val old = File(lent, "vecchio.pdf").apply { writeText("ieri"); setLastModified(System.currentTimeMillis() - 2 * 3_600_000L) }
    val fresh = File(lent, "adesso.pdf").apply { writeText("ora") }
    val recovery = runBlocking {
      NotebookRecording(app, store, { NotebookShare.clearOld(app) }) { if (old.exists()) 0L else Long.MAX_VALUE / 4 }.recover(store.catalog())
    }
    assertEquals(R.string.qn_record_recovered, recovery.notice)
    assertTrue("somebody can still be reading it", fresh.exists())
    assertEquals(1, store.load(note.info.id).recordings.size)

    // Coming back it is looked at in the same way, and what is about to be given to another app stays.
    record(1_000)
    val other = store.save(NotebookDocument(draft = CaptureDraft(partId = "voce")))
    old.writeText("ieri"); old.setLastModified(System.currentTimeMillis() - 2 * 3_600_000L)
    val leaving = File(lent, "in partenza.pdf").apply { writeText("aspetta"); setLastModified(System.currentTimeMillis() - 2 * 3_600_000L) }
    val again = NotebookRecording(app, store, { NotebookShare.clearOld(app, PreparedShare(leaving, "application/pdf", "Appunti")) }) { if (old.exists()) 0L else Long.MAX_VALUE / 4 }
    assertTrue(runBlocking { again.canRecover(setOf(other.info.id)) })
    assertTrue(leaving.exists())
    assertFalse("a note without a voice has nothing which waits", runBlocking { again.canRecover(setOf(note.info.id)) })
  }

  /** D54 · Of a covered note nothing moves; when its owner is back, what waited enters. */
  @Test fun aCoveredNoteWaitsForItsOwner() {
    record(2_000)
    val diary = store.save(NotebookDocument(info = NoteInfo(title = "Diario", locked = true), draft = CaptureDraft(partId = "voce")))
    var free = 0L
    val auth = NoteAuthenticator { _, _ -> NoteAuthOutcome.SUCCESS }
    val model = QuadernoViewModel(app, SavedStateHandle())
    QuadernoViewModel::class.java.getDeclaredField("recording").apply { isAccessible = true }.set(model, NotebookRecording(app, store) { free })
    settle(model)
    model.message = null
    model.open(diary.info.id, auth)
    until("open") { model.session?.noteId == diary.info.id && !model.busy && !model.relocked }
    model.onAppBackground()
    free = Long.MAX_VALUE / 4
    model.onAppResume()
    ShadowLooper.idleMainLooper(500, TimeUnit.MILLISECONDS)
    assertTrue(model.relocked)
    assertNotNull(store.load(diary.info.id).draft)
    model.unlockActiveNote(auth)
    until("in the note") { !model.busy && model.session?.state?.value?.document?.recordings?.size == 1 }
    assertNull(store.load(diary.info.id).draft)
  }

  /** A disk which says no once is asked again, once: then it waits for who is there. */
  @Test fun aSaveWhichFailedIsTriedAgainByItself() {
    val note = store.save(NotebookDocument(info = NoteInfo(title = "Lezione")))
    var refusals = 1
    var asked = 0
    val model = QuadernoViewModel(app, SavedStateHandle(), saveNote = { document, files, _ ->
      asked++
      if (refusals-- > 0) throw java.io.IOException("Not now")
      store.save(document, files)
    })
    until("ready") { !model.busy }
    model.open(note.info.id)
    until("open") { model.session != null && !model.busy }
    val session = model.session!!
    session.rename("Fisica")
    until("saved by itself") { store.load(note.info.id).info.title == "Fisica" && session.state.value.save == SaveState.SAVED }
    assertEquals(2, asked)
    refusals = 100
    asked = 0
    session.rename("Fisica 2")
    until("failed") { session.state.value.save == SaveState.FAILED }
    ShadowLooper.idleMainLooper(20, TimeUnit.SECONDS)
    until("asked again") { asked == 2 }
    ShadowLooper.idleMainLooper(60, TimeUnit.SECONDS)
    assertEquals("not for ever", 2, asked)
    refusals = 0
    model.onAppResume()
    until("whoever comes back finds it saved") { session.state.value.save == SaveState.SAVED }
    assertEquals("Fisica 2", store.load(note.info.id).info.title)
  }

  private fun QuadernoViewModel.told(action: QuadernoViewModel.() -> Unit): String {
    message = null
    action()
    settle(this)
    return message!!
  }

  private fun opened() = QuadernoViewModel(app, SavedStateHandle()).also { model ->
    settle(model)
    assertEquals(app.getString(R.string.qn_record_incomplete), model.message)
    model.message = null
  }

  private fun backup(): String {
    val model = opened()
    model.onBackupFolderPicked(Uri.parse("content://prova/tree/copie"))
    model.executeLocalBackup(LocalBackupAction.CREATE, "parole segrete".toCharArray()) { _, _ -> NoteAuthOutcome.SUCCESS }
    settle(model)
    return model.message!!
  }

  private fun settle(model: QuadernoViewModel) {
    val end = System.nanoTime() + 20_000_000_000L
    while ((model.busy || model.message == null) && System.nanoTime() < end) {
      ShadowLooper.idleMainLooper(1, TimeUnit.MILLISECONDS); Thread.sleep(2)
    }
    assertFalse(model.busy)
  }
}
