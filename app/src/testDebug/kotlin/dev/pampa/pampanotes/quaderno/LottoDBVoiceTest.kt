package dev.pampa.pampanotes.quaderno

import android.app.Application
import androidx.compose.runtime.snapshots.Snapshot
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.SaveState
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import dev.pampa.pampanotes.core.quaderno.voice.WaveDrafts
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowLooper

/** Lotto DB · Whatever is chosen and whenever the app ends, a recording is never thrown away. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LottoDBVoiceTest {
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val store = NotebookStore(File(app.filesDir, "quaderno"))
  private fun wave(part: String) = File(app.filesDir, "voice-drafts/$part.wav").apply { parentFile!!.mkdirs() }

  private fun record(part: String, ms: Int, tone: Int = 1) = wave(part).writeBytes(ByteBuffer.allocate(44 + ms * 32).order(ByteOrder.LITTLE_ENDIAN).apply {
    put("RIFF".toByteArray()); putInt(36 + ms * 32); put("WAVEfmt ".toByteArray()); putInt(16); putShort(1); putShort(1)
    putInt(16_000); putInt(32_000); putShort(2); putShort(16); put("data".toByteArray()); putInt(ms * 32)
    repeat(ms * 16) { putShort((it % 100 * tone).toShort()) }
  }.array())

  private fun until(what: String, done: () -> Boolean) {
    val end = System.nanoTime() + 30_000_000_000L
    while (!done()) { assertTrue(what, System.nanoTime() < end); Snapshot.sendApplyNotifications(); ShadowLooper.idleMainLooper(5, TimeUnit.MILLISECONDS); Thread.sleep(2) }
  }

  /** The recording ends, and at the same moment somebody else has written the note: [theirs] is what they left on the disk. */
  private fun conflict(theirs: (NotebookDocument) -> NotebookDocument): Pair<QuadernoViewModel, String> {
    val lesson = store.save(NotebookDocument(info = NoteInfo(title = "Fisica"), pages = listOf(NotePage(text = PageText("Prima")))))
    val model = QuadernoViewModel(app, SavedStateHandle())
    until("ready") { !model.busy }
    model.open(lesson.info.id)
    until("open") { model.session != null && !model.busy }
    val session = model.session!!
    assertTrue(session.reserveRecording(CaptureDraft(partId = "voce", title = "Lezione")))
    assertTrue(runBlocking { session.flush() })
    record("voce", 2_000)
    val part = WaveDrafts(wave("voce").parentFile!!).inspect("voce")!!
    val other = NotebookStore(File(app.filesDir, "quaderno"))
    other.save(theirs(other.load(lesson.info.id)))
    val file = wave("voce")
    assertTrue(session.finishRecording("voce", part, file) { file.delete() })
    until("conflict") { session.state.value.save == SaveState.CONFLICT }
    assertTrue(file.exists())
    model.resolveConflictUseDisk()
    until("read again") { !model.busy && model.session != null && model.session !== session }
    return model to lesson.info.id
  }

  private fun voices() = store.catalog().notes.map { store.load(it.id) }.flatMap { note -> note.recordings.flatMap { it.parts }.map { note.info.title to it } }

  @Test fun theVersionOfTheDiskDoesNotCostTheLessonJustRecorded() {
    val (model, id) = conflict { it.copy(draft = null, pages = listOf(NotePage(text = PageText("Altrove")))) }
    assertEquals("Altrove", model.session!!.state.value.document.pages.single().text.value)
    val (title, part) = voices().single()
    assertEquals(app.getString(R.string.qlottodb_voice_title, "Fisica"), title)
    assertEquals(2_000L, part.durationMs)
    assertEquals(app.getString(R.string.qlottodb_voice_apart, title), model.message)
    store.verifyAsset(store.catalog().notes.single { it.id != id }.id, part.asset)
    assertFalse("it is in a note now", wave("voce").exists())
  }

  @Test fun aNoteWhichStillWaitsForItsVoiceTakesIt() {
    val (model, id) = conflict { it.copy(pages = listOf(NotePage(text = PageText("Altrove")))) }
    until("the voice enters") { !model.busy && model.session!!.state.value.document.recordings.size == 1 }
    assertTrue(runBlocking { model.session!!.flush() })
    assertEquals(listOf(id), store.catalog().notes.map { it.id })
    assertEquals(2_000L, voices().single().second.durationMs)
  }

  /** The heading is the first thing which is written: cut at any point it has no voice in it, and the note can record again. */
  @Test fun aHeadingCutAnywhereIsNotAVoice() {
    record("intera", 500)
    val whole = wave("intera").readBytes()
    for (length in 0..44) {
      wave("mozza").writeBytes(whole.copyOf(length))
      assertNull("$length", WaveDrafts(wave("mozza").parentFile!!).inspect("mozza"))
    }
    wave("mozza").writeBytes(ByteArray(12) { 9 })
    assertThrows("not ours", Exception::class.java) { WaveDrafts(wave("mozza").parentFile!!).inspect("mozza") }
  }

  /** No note has a button for it, and the backup does not know of it: it must be said. */
  @Test fun aVoiceWithoutRoomIsSaidAndWaits() {
    store.save(NotebookDocument(info = NoteInfo(title = "Altra")))
    record("sola", 1_500)
    fun recover(free: Long) = runBlocking { NotebookRecording(app, store) { free }.recover(store.catalog()) }.notice
    repeat(2) { assertEquals(R.string.qlottodb_voice_room, recover(free = 0)) }
    assertTrue(wave("sola").exists() && voices().isEmpty())
    assertEquals(R.string.qlottodb_voice_found, recover(free = Long.MAX_VALUE))
    assertEquals(1_500L, voices().single().second.durationMs)
  }

  @Test fun aVoiceWhichIsInNoNoteGetsOneOfItsOwn() {
    record("sola", 1_500)
    record("buttata", 1_000, tone = 2)
    wave("mozza").writeBytes(wave("sola").readBytes().copyOf(20))
    // In the trash it is still in a note.
    val part = WaveDrafts(wave("buttata").parentFile!!).inspect("buttata")!!
    store.save(NotebookDocument(info = NoteInfo(title = "Buttata", trashedAt = 5L), recordings = listOf(Recording(parts = listOf(part)))), mapOf(part.asset.sha256 to wave("buttata")))
    // This one waits, and has nothing to wait for.
    val waiting = store.save(NotebookDocument(info = NoteInfo(title = "In attesa"), draft = CaptureDraft(partId = "mozza")))
    val recovery = runBlocking { NotebookRecording(app, store).recover(store.catalog()) }
    assertNull(store.load(waiting.info.id).draft)
    assertEquals("what was found is worth more than what was not there", R.string.qlottodb_voice_found, recovery.notice)
    val found = store.catalog().notes.single { it.title == app.getString(R.string.qlottodb_voice_alone) }
    assertFalse(found.locked)
    assertEquals(1_500L, store.load(found.id).recordings.single().parts.single().durationMs)
    assertFalse(wave("sola").exists())
    assertFalse("whole in its note, also in the trash", wave("buttata").exists())
    assertEquals("and only once", 2, voices().size)
    // The app ended after a note had taken it, and before the draft was thrown away: the note has it.
    val saved = store.load(found.id).recordings.single().parts.single()
    record("sola", 1_500)
    store.save(store.load(found.id).let { note -> note.copy(recordings = note.recordings.map { it.copy(parts = listOf(saved.copy(id = "sola"))) }) })
    assertNull(runBlocking { NotebookRecording(app, store).recover(store.catalog()) }.notice)
    assertEquals(2, voices().size)
    // Moved to another note it has another name, and it is the same voice.
    record("altrove", 900, tone = 5)
    val there = WaveDrafts(wave("altrove").parentFile!!).inspect("altrove")!!
    store.save(NotebookDocument(info = NoteInfo(title = "Spostata"), recordings = listOf(Recording(parts = listOf(there.copy(id = "altro-nome"))))), mapOf(there.asset.sha256 to wave("altrove")))
    assertNull(runBlocking { NotebookRecording(app, store).recover(store.catalog()) }.notice)
    assertFalse(wave("altrove").exists())
    assertEquals(3, voices().size)
    // D54: it could have been said in a protected note.
    store.save(NotebookDocument(info = NoteInfo(title = "Diario", locked = true)))
    record("segreta", 700, tone = 3)
    assertEquals(R.string.qlottodb_voice_found, runBlocking { NotebookRecording(app, store).recover(store.catalog()) }.notice)
    assertEquals(2, store.catalog().notes.count { it.locked })
  }
}
