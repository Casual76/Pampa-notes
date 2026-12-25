package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.audio.FluidPcmSource
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.editing.SaveState
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import dev.pampa.pampanotes.quaderno.capture.MicPhase
import dev.pampa.pampanotes.quaderno.capture.NotebookCapture
import dev.pampa.pampanotes.quaderno.capture.notebookRecorder
import dev.pampa.pampanotes.quaderno.editor.SideBySide
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** A microphone in a hurry: each sample says which one it is, so a gap or a repetition in the file is visible. */
internal class CountingMicrophone : FluidPcmSource {
  override var onInterrupted: (() -> Unit)? = null
  @Volatile var heard = 0L
  override fun start(sampleRate: Int) = true
  override fun read(frame: ShortArray): Int {
    Thread.sleep(2)
    for (i in frame.indices) frame[i] = ((heard + i) % PERIOD).toShort()
    heard += frame.size
    return frame.size
  }
  override fun stop() = Unit
  companion object { const val PERIOD = 30_011L }
}

/** Lotto AW · A lesson recorded while writing: whatever happens, neither the voice nor the ink goes missing. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w1280dp-h1280dp-mdpi")
class WholeLessonTest {
  @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
  private val desk by lazy {
    SideBySide(rule, ApplicationProvider.getApplicationContext(), { ShadowLooper.idleMainLooper(it, TimeUnit.MILLISECONDS) })
  }
  private val part = "dal-vivo"
  private val mic = CountingMicrophone()
  private val pen = MotionEvent.TOOL_TYPE_STYLUS
  private fun tick() = ShadowLooper.idleMainLooper(1, TimeUnit.MILLISECONDS)
  private fun wait(done: () -> Boolean) = rule.waitUntil(20_000L) { tick(); done() }
  private fun phase(expected: MicPhase) = wait { NotebookCapture.state.value.phase == expected }
  private val SideBySide.drafts get() = File(app.filesDir, "voice-drafts").apply { mkdirs() }
  private val SideBySide.wave get() = File(drafts, "$part.wav")

  @After fun silence() {
    NotebookCapture.finish(part)
    val end = System.nanoTime() + 5_000_000_000L
    while (NotebookCapture.state.value.phase !in setOf(MicPhase.IDLE, MicPhase.STOPPED, MicPhase.FAILED) &&
      System.nanoTime() < end) { tick(); Thread.sleep(2) }
    NotebookCapture.release(part)
  }

  private fun SideBySide.record(append: String? = null): NotebookSession {
    val session = model.session!!
    val draft = CaptureDraft(partId = part, title = "Lezione", append = append != null)
    assertTrue(session.reserveRecording(if (append == null) draft else draft.copy(recordingId = append)))
    waitForTheFile()
    CoroutineScope(Dispatchers.IO).async {
      notebookRecorder.start(part, wave, app.filesDir, { true }, { it.confirm {} }) { mic }
    }
    phase(MicPhase.RECORDING)
    listen(100)
    return session
  }
  private fun listen(ms: Long) { val from = NotebookCapture.elapsedMs(); wait { NotebookCapture.elapsedMs() >= from + ms } }
  private fun SideBySide.stop() { NotebookCapture.finish(part); phase(MicPhase.IDLE); settle() }
  private fun SideBySide.note() = model.store.load(lesson.info.id)
  private fun List<PenStroke>.since(before: Set<String>) = filter { it.id !in before }
  private fun SideBySide.ids() = strokes().mapTo(hashSetOf()) { it.id }

  /** What the disk holds at this moment, for a process which does not see the next one. */
  private fun SideBySide.disk(): () -> Unit {
    val folders = listOf(File(app.filesDir, "quaderno"), drafts, File(app.noBackupFilesDir, "quaderno-ink"))
    val copy = File(app.cacheDir, "disk").apply { deleteRecursively() }
    // The microphone may still be writing, so a file is whatever it holds when it is read.
    folders.forEachIndexed { i, root -> root.walk().filter { it.exists() }.forEach { file ->
      val target = File(copy, "$i").resolve(file.relativeTo(root))
      if (file.isDirectory) target.mkdirs() else target.writeBytes(file.readBytes())
    } }
    return { folders.forEachIndexed { i, it -> it.deleteRecursively(); File(copy, "$i").let { old -> if (old.exists()) old.copyRecursively(it) } } }
  }

  /** The samples of this part in order, from the first one, with nothing missing in the middle. */
  private fun SideBySide.samples(voice: RecordingPart): Long {
    val out = java.io.ByteArrayOutputStream()
    model.store.copyAsset(lesson.info.id, voice.asset, out)
    val wav = ByteBuffer.wrap(out.toByteArray()).order(ByteOrder.LITTLE_ENDIAN)
    val count = (wav.limit() - 44) / 2
    for (i in 0 until count) assertEquals("sample $i", (i % CountingMicrophone.PERIOD).toShort(), wav.getShort(44 + i * 2))
    return count.toLong()
  }

  // ---------- 1 · The process dies ----------

  private fun killed(append: Boolean) = desk.run {
    openBoth()
    var earlier = emptyList<RecordingPart>()
    if (append) {
      record(); stop()
      // The first half is already in the note; the second one gets a name of its own.
      val voice = note().recordings.single()
      earlier = voice.parts.map { it.copy(id = "prima") }
      val old = note()
      val renamed = old.copy(recordings = listOf(voice.copy(parts = earlier)),
        pages = old.pages.map { page -> page.copy(strokes = page.strokes.map { s ->
          if (s.audio?.partId == part) s.copy(audio = s.audio!!.copy(partId = "prima")) else s }) })
      rule.runOnUiThread { model.close() }; settle()
      if (model.session != null) { rule.runOnUiThread { model.close() }; settle() }
      model.store.save(renamed)
      open(lesson)
      mic.heard = 0
    }
    val before = ids()
    record(append = note().recordings.firstOrNull()?.id)
    draw(at(editor(), .25f, .6f)); listen(200); draw(at(editor(), .25f, .7f))
    waitForTheFile()
    val written = strokes().since(before)
    assertEquals(2, written.size)
    assertTrue(written.all { it.audio?.partId == part })
    listen(1_300)
    val elapsed = NotebookCapture.elapsedMs()
    val image = disk()
    stop()
    rule.runOnUiThread { model.message = null }
    dieAndReturn(image)
    println("[aw] killed at $elapsed ms, kept ${note().recordings.last().parts.last().durationMs} ms")
    assertEquals(app.getString(R.string.qn_record_recovered), model.message)
    val kept = note()
    assertNull(kept.draft)
    val voice = kept.recordings.single()
    assertEquals(earlier.map { it.id } + part, voice.parts.map { it.id })
    assertTrue("no more than a reading of the microphone is missing", voice.parts.last().durationMs >= elapsed - 40)
    assertEquals(voice.parts.last().durationMs, samples(voice.parts.last()) / 16)
    assertEquals("the same ink at the same moments", written, strokes().since(before))
    assertEquals(before.size + 2, strokes().size)
    assertEquals(emptyList<String>(), drafts.list()!!.toList())
    rule.runOnUiThread { model.message = null }
    dieAndReturn()
    assertNull("it is said once", model.message)
    assertEquals(kept, note())
  }
  @Test fun aProcessWhichDiesWhileRecordingLeavesTheLessonUpToThatMoment() = killed(append = false)
  @Test fun aProcessWhichDiesInTheSecondHalfKeepsTheFirstOne() = killed(append = true)

  /** The note cannot be written any more: whatever the pen does now is only on the disk if it has a place of its own. */
  private fun SideBySide.stuck(event: () -> Unit): () -> Unit {
    val next = File(app.filesDir, "quaderno/${lesson.info.id}.pn.next")
    check(File(next, "busy").apply { parentFile!!.mkdirs() }.createNewFile())
    event()
    rule.runOnUiThread { model.message = null }; settle()
    for (y in listOf(.55f, .65f, .75f)) draw(at(editor(), .25f, y))
    wait { model.session!!.state.value.save != SaveState.SAVING }
    assertNotEquals(SaveState.SAVED, model.session!!.state.value.save)
    val end = System.nanoTime() + 1_000_000_000L
    while (System.nanoTime() < end) { tick(); Thread.sleep(5) }
    val image = disk()
    return { image(); assertTrue(next.deleteRecursively()) }
  }

  /** Lotto AX · Every stroke is there once, in order, with the moment it had. */
  private fun killedWithTheNoteBehind(event: SideBySide.() -> Unit, linked: Boolean) = desk.run {
    openBoth()
    val before = ids()
    record()
    draw(at(editor(), .25f, .45f)); listen(1_300); waitForTheFile()
    val image = stuck { event() }
    val written = strokes().since(before)
    assertEquals(4, written.size)
    assertEquals(listOf(part) + List(3) { part.takeIf { linked } }, written.map { it.audio?.partId })
    assertTrue(File(app.filesDir, "quaderno/${lesson.info.id}.pn.next").deleteRecursively())
    if (NotebookCapture.state.value.phase != MicPhase.IDLE) NotebookCapture.finish(part)
    wait { NotebookCapture.state.value.phase in setOf(MicPhase.IDLE, MicPhase.STOPPED) }; settle()
    // Had it lived, the same process would have saved everything by itself.
    rule.runOnUiThread { model.session!!.retry() }; waitForTheFile()
    assertEquals(written.map { it.id }, saved(lesson).since(before).map { it.id })
    rule.runOnUiThread { model.message = null }
    dieAndReturn(image)
    assertEquals(app.getString(R.string.qn_record_recovered), model.message)
    val kept = note()
    assertNull(kept.draft)
    assertEquals(written, kept.pages.flatMap { it.strokes }.since(before))
    assertEquals(kept.pages.flatMap { it.strokes }, strokes())
    assertEquals(1, kept.recordings.single().parts.size)
    assertTrue(File(app.noBackupFilesDir, "quaderno-ink").walk().none { it.isFile })
    rule.runOnUiThread { model.message = null }
    dieAndReturn()
    assertNull("it is said once", model.message)
    assertEquals(kept, note())
  }
  @Test fun theInkOfALessonIsThereEvenIfTheNoteWasNeverSavedAgain() = killedWithTheNoteBehind({}, linked = true)
  @Test fun theInkWrittenDuringAPauseIsThereToo() =
    killedWithTheNoteBehind({ NotebookCapture.pause(part); phase(MicPhase.PAUSED); settle() }, linked = false)
  @Test fun theInkWrittenWhileTheVoiceCannotEnterTheNoteIsThereToo() = killedWithTheNoteBehind(
    { NotebookCapture.finish(part); wait { NotebookCapture.state.value.phase in setOf(MicPhase.IDLE, MicPhase.STOPPED) }; settle() },
    linked = false)

  // ---------- 3 · No room for the voice in the note ----------

  /** A disk on which a voice needs its own size twice, as the private file does when it grows. */
  private fun QuadernoViewModel.almostFull(free: () -> Long) {
    val save: (NotebookDocument, Map<String, File>, (Long) -> Unit) -> NotebookDocument = { document, files, _ ->
      if (files.values.sumOf { it.length() } * 2 > free()) throw IOException("No space left on device")
      store.save(document, files)
    }
    QuadernoViewModel::class.java.getDeclaredField("saveNote").apply { isAccessible = true }.set(this, save)
    val voice = QuadernoViewModel::class.java.getDeclaredField("recording").apply { isAccessible = true }.get(this)
    // Without this field nobody asks the disk before moving the voice.
    runCatching { NotebookRecording::class.java.getDeclaredField("available").apply { isAccessible = true } }.getOrNull()
      ?.set(voice, { _: File -> free() })
  }

  @Test fun aFullDiskAtTheEndKeepsTheVoiceApartAndTheNoteGoesOnSaving() = desk.run {
    var free = Long.MAX_VALUE / 4
    openBoth { almostFull { free } }
    val before = ids()
    record()
    draw(at(editor(), .25f, .6f)); listen(500)
    waitForTheFile()
    free = 9L * 1024 * 1024 / 1024
    stop()
    val told = model.message
    rule.runOnUiThread { model.message = null }; settle()
    assertTrue("the voice is still on the disk", wave.length() > 44)
    draw(at(editor(), .25f, .7f))
    rule.waitUntil(20_000L) { tick(); model.session!!.state.value.save != SaveState.SAVING }
    assertEquals("the note still saves what is written", SaveState.SAVED, model.session!!.state.value.save)
    assertEquals(app.getString(R.string.qn_record_space), told)
    assertEquals("linked to the voice which is waiting", listOf(part, null), saved(lesson).since(before).map { it.audio?.partId })
    rule.mainClock.advanceTimeBy(1_500)
    rule.onNodeWithText(app.getString(R.string.qn_record_waiting)).assertExists()
    // Room again: the same button as after an interruption.
    free = Long.MAX_VALUE / 4
    tap(R.string.qn_record_retry)
    waitForTheFile()
    assertNull(model.session!!.state.value.document.draft)
    val voice = note().recordings.single().parts.single()
    assertEquals(voice.durationMs, samples(voice) / 16)
    assertEquals(listOf(part, null), saved(lesson).since(before).map { it.audio?.partId })
    assertFalse(wave.exists())
  }

  private fun waiting(then: SideBySide.() -> Unit) = desk.run {
    var free = Long.MAX_VALUE / 4
    openBoth { almostFull { free } }
    record(); draw(at(editor(), .25f, .6f)); listen(500); waitForTheFile()
    free = 9L * 1024
    stop()
    assertEquals(app.getString(R.string.qn_record_space), model.message)
    rule.runOnUiThread { model.message = null }; settle()
    assertEquals(MicPhase.IDLE, NotebookCapture.state.value.phase)
    then()
    // Nothing is left to the next test.
    free = Long.MAX_VALUE / 4
    rule.runOnUiThread { model.message = null }; settle()
    tap(R.string.qn_record_retry); waitForTheFile()
    assertNull(model.session!!.state.value.document.draft)
  }
  /** There is no recording to end and no «Termina» to tap. */
  @Test fun aWaitingVoiceIsNotCalledARecordingInProgress() = waiting {
    val told = listOf<() -> Unit>(
      { model.preparePrint() }, { model.shareActivePdf() }, { model.shareActivePage() }, { model.startExport(listOf(lesson.info.id)) },
    ).map { action ->
      rule.runOnUiThread { model.message = null; action() }; settle()
      model.message
    }
    assertTrue("$told", told.none { it == app.getString(R.string.qn_record_block) })
  }
  @Test fun theBarSaysWhenThereIsLittleRoomLeftToRecord() = desk.run {
    val disk = notebookRecorder.javaClass.getDeclaredField("available").apply { isAccessible = true }
    val real = disk.get(notebookRecorder)
    // At 32 kB a second, and every minute takes the room of three: it is written twice more before it is in the note.
    var free = (8L shl 20) + 3 * 63 * 60 * 32_000L
    disk.set(notebookRecorder, { _: File -> free })
    try {
      openBoth(); record(); settle()
      fun told(minutes: Int) = rule.onAllNodesWithText(app.getString(R.string.qn_record_left, minutes)).fetchSemanticsNodes().size
      fun room(minutes: Int) = rule.onAllNodesWithText(app.getString(R.string.qn_record_room, minutes)).fetchSemanticsNodes().size
      assertEquals("a whole lesson fits", 0, room(60))
      // Said in time to free some, without the red of the last minutes.
      free -= 3 * 20 * 60 * 32_000L
      rule.mainClock.advanceTimeBy(11_000)
      wait { room(40) == 1 }
      assertEquals(0, told(43) + told(40))
      free -= 3 * 31 * 60 * 32_000L
      rule.mainClock.advanceTimeBy(11_000)
      wait { told(12) == 1 }
      assertEquals(0, room(10))
      NotebookCapture.pause(part); phase(MicPhase.PAUSED); settle()
      assertEquals("nothing grows during a pause", 0, told(12))
    } finally {
      disk.set(notebookRecorder, real)
    }
    stop()
  }

  // ---------- 5 · The pen is down ----------

  private fun penDown(event: () -> Unit, after: MicPhase) = desk.run {
    openBoth()
    val before = ids()
    record()
    draw(at(editor(), .25f, .5f))
    val from = NotebookCapture.elapsedMs()
    var heard = 0L
    Contacts().run {
      val nib = down(at(editor(), .25f, .7f), pen)
      write(nib, 1..6); listen(60)
      heard = NotebookCapture.elapsedMs()
      event(); phase(after); settle()
      write(nib, 7..12); up(nib)
    }
    settle(); waitForTheFile()
    val ink = strokes().since(before)
    assertEquals("both strokes", 2, ink.size)
    assertEquals(part, ink[0].audio?.partId)
    val late = ink[1].audio
    assertNotNull("the second one was begun while the voice was recorded", late)
    assertEquals(part, late!!.partId)
    assertTrue("$late begins after $from", late.startMs in from..from + 400)
    assertTrue("$late reaches $heard", late.endMs >= heard)
    if (after != MicPhase.IDLE) stop()
    waitForTheFile()
    val kept = note()
    assertEquals(strokes(), kept.pages.flatMap { it.strokes })
    assertTrue(kept.recordings.single().parts.single().durationMs >= late.endMs)
  }
  @Test fun aStrokeUnderThePenWhenTheLessonEndsKeepsItsMoment() = penDown({ NotebookCapture.finish(part) }, MicPhase.IDLE)
  @Test fun aStrokeUnderThePenWhenItIsPausedKeepsItsMoment() = penDown({ NotebookCapture.pause(part) }, MicPhase.PAUSED)
  @Test fun aStrokeUnderThePenWhenACallArrivesKeepsItsMoment() =
    penDown({ mic.onInterrupted!!.invoke() }, MicPhase.PAUSED)

  // ---------- 2 · The microphone goes away ----------

  private fun taken() = rule.onAllNodesWithText(desk.app.getString(R.string.qn_record_taken)).fetchSemanticsNodes().isNotEmpty()

  @Test fun whoeverIsWritingIsToldThatTheVoiceStopped() = desk.run {
    openBoth()
    record()
    NotebookCapture.pause(part); phase(MicPhase.PAUSED); settle()
    assertFalse("a pause of one's own needs no notice", taken())
    NotebookCapture.resume(part); phase(MicPhase.RECORDING)
    mic.onInterrupted!!.invoke(); phase(MicPhase.PAUSED); settle()
    assertTrue(taken())
    tap(R.string.qn_record_resume); phase(MicPhase.RECORDING); listen(100)
    stop(); waitForTheFile()
    assertNull("nothing else to say", model.message)
    val voice = note().recordings.single().parts.single()
    assertEquals(voice.durationMs, samples(voice) / 16)
  }

  /** The notice is in the bar: it takes no stroke, and goes away by itself. */
  @Test fun whoGoesOnWritingWhenACallArrivesLosesNoStroke() = desk.run {
    openBoth(); val before = ids(); record()
    draw(at(editor(), .25f, .5f))
    mic.onInterrupted!!.invoke(); phase(MicPhase.PAUSED); settle()
    rule.mainClock.advanceTimeBy(1_000)
    repeat(3) { draw(at(editor(), .25f, .55f + it * .05f)) }
    assertEquals(4, strokes().since(before).size)
    assertTrue(taken())
    NotebookCapture.resume(part); phase(MicPhase.RECORDING); settle()
    assertFalse("resumed from the notification", taken())
    mic.onInterrupted!!.invoke(); phase(MicPhase.PAUSED); settle()
    stop(); waitForTheFile()
    assertFalse("nothing left to resume", taken())
    assertNull(model.message)
  }

  // ---------- 4 · The note, the window and the app change around the recording ----------

  @Test fun theLessonGoesOnWhateverHappensAroundIt() = desk.run {
    openBoth()
    val session = record()
    val before = ids()
    fun held(what: String, leave: () -> Unit) {
      rule.runOnUiThread { model.message = null; leave() }; settle()
      assertSame(what, session, model.session)
      assertEquals(what, app.getString(R.string.qn_record_block), model.message)
      rule.runOnUiThread { model.message = null }; settle()
    }
    held("close") { model.close() }
    held("another note") { model.switchTo(exercises.info.id, auth) }
    held("search") { model.searchAllNotesFromEditor("onde") }
    draw(at(editor(), .25f, .5f))
    recreate(); settle()
    resize(480); draw(at(editor(), .25f, .5f)); resize(1280)
    home()
    // Protected while it is being recorded: away from the screen the note is covered, the microphone is not.
    rule.runOnUiThread { model.toggleActiveNoteLock(auth) }; settle()
    rule.runOnUiThread { model.message = null }; settle()
    rule.runOnUiThread { model.onAppBackground() }; settle()
    assertTrue("covered", model.relocked)
    val covered = NotebookCapture.elapsedMs()
    listen(300)
    assertEquals(MicPhase.RECORDING, NotebookCapture.state.value.phase)
    // «Termina» from the notification, with the note still covered.
    stop()
    rule.runOnUiThread { model.onAppResume(); model.unlockActiveNote(auth) }; settle()
    assertFalse(model.relocked)
    waitForTheFile()
    assertTrue(note().info.locked)
    val voice = note().recordings.single().parts.single()
    assertTrue(voice.durationMs >= covered + 300)
    assertEquals(voice.durationMs, samples(voice) / 16)
    assertEquals(listOf<String?>(part, part), saved(lesson).since(before).map { it.audio?.partId })
  }

  /** The app is swiped away: its page and its model are gone, the service still holds the microphone. */
  private fun swipedAway(meanwhile: SideBySide.() -> Unit) = desk.run {
    openBoth()
    val before = ids()
    record()
    draw(at(editor(), .25f, .5f)); waitForTheFile()
    val old = model
    dieAndReturn {
      androidx.lifecycle.ViewModelStore().run { put("quaderno", old); clear() }
      meanwhile()
    }
    if (NotebookCapture.state.value.phase == MicPhase.RECORDING) {
      assertNull("nothing to recover while it goes on", model.message)
      assertEquals(part, model.session!!.state.value.document.draft?.partId)
      draw(at(editor(), .25f, .7f)); listen(100)
      stop()
    } else {
      assertEquals(app.getString(R.string.qn_record_recovered), model.message)
      rule.runOnUiThread { model.message = null }; settle()
      draw(at(editor(), .25f, .7f))
    }
    waitForTheFile()
    val ink = saved(lesson).since(before)
    assertEquals(2, ink.size)
    assertEquals(part, ink.first().audio?.partId)
    val voice = note().recordings.single().parts.single()
    assertEquals(mic.heard, samples(voice))
    assertEquals(emptyList<String>(), drafts.list()!!.toList())
  }
  @Test fun anAppSwipedAwayFindsTheLessonStillBeingRecorded() = swipedAway { listen(300) }
  @Test fun aLessonEndedFromTheNotificationWithTheAppGoneIsInTheNote() =
    swipedAway { listen(300); NotebookCapture.finish(part); phase(MicPhase.STOPPED) }

  // ---------- 6 · The word and the moment ----------

  /** The voice says which sample it is: what a stroke points to is compared with what was heard under the pen. */
  @Test fun everyStrokePointsToWhatWasHeardUnderThePen() = desk.run {
    openBoth()
    val heard = mutableMapOf<String, Long>()
    val known = ids()
    fun write(y: Float) {
      val from = mic.heard / 16
      draw(at(editor(), .25f, y))
      strokes().single { known.add(it.id) }.let { heard[it.id] = from }
    }
    record()
    write(.45f); listen(400); write(.5f)
    NotebookCapture.pause(part); phase(MicPhase.PAUSED); android.os.SystemClock.setCurrentTimeMillis(1_000_000_000L)
    NotebookCapture.resume(part); phase(MicPhase.RECORDING); write(.55f)
    mic.onInterrupted!!.invoke(); phase(MicPhase.PAUSED); settle()
    rule.runOnUiThread { model.message = null }; settle()
    NotebookCapture.resume(part); phase(MicPhase.RECORDING); write(.6f); listen(700); write(.65f)
    stop(); waitForTheFile()
    val kept = note()
    val errors = kept.pages.flatMap { it.strokes }.filter { it.id in heard }.map { it.audio!!.startMs - heard.getValue(it.id) }
    println("[aw] anchor errors in ms, microphone ten times faster: $errors")
    assertEquals(5, errors.size)
    // The clock runs ten times faster here, so a slow frame counts ten times.
    assertTrue("$errors", errors.all { it in -20L..1_500L })
  }
}
