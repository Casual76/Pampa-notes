package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.view.InputDevice
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.SaveState
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import dev.pampa.pampanotes.core.quaderno.voice.WaveDrafts
import dev.pampa.pampanotes.quaderno.editor.SideBySide
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/**
 * Lotto AU · A gesture which is still going on when its paper moves or its note leaves: the eraser and a selection being
 * carried end as a stroke does, with what was already done, in one step of Undo. What follows touches nothing.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w1280dp-h1280dp-mdpi")
class ClosingGestureTest {
  @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
  private val desk by lazy {
    SideBySide(rule, ApplicationProvider.getApplicationContext(), { ShadowLooper.idleMainLooper(it, TimeUnit.MILLISECONDS) })
  }
  private val pen = MotionEvent.TOOL_TYPE_STYLUS
  private val finger = MotionEvent.TOOL_TYPE_FINGER
  private fun tick() = ShadowLooper.idleMainLooper(1, TimeUnit.MILLISECONDS)
  private fun SideBySide.ids() = strokes().map { it.id }
  /** The window changes at once, everything else needs [SideBySide.hurry]: the page must still be there. */
  private fun SideBySide.going(leaves: Boolean, steps: () -> Unit) { if (leaves) hurry(steps) else { steps(); settle() } }
  private fun SideBySide.swapped() { rule.runOnUiThread { model.swapWithReference(auth) }; opened(exercises) }
  private fun SideBySide.closed() { rule.runOnUiThread { model.close() }; until("the library") { model.session == null } }

  /** A short stroke which starts [samples] samples after [from]. */
  private fun SideBySide.short(from: Offset, samples: Int): String {
    val before = ids().toSet()
    Contacts().run { val nib = down(from + Offset(samples * 15f, 0f), pen); write(nib, 1..3); up(nib) }
    settle(); waitForTheFile()
    return ids().single { it !in before }
  }

  // ---------- The eraser ----------

  /** Two marks in a row. The eraser passes over the first one, [event], then the hand goes on over the second. */
  private fun erasing(tool: Int = pen, end: SideBySide.Contacts.(Int) -> Unit = { up(it) }, gone: Boolean = true,
    leaves: Boolean = false, event: SideBySide.() -> Unit) = desk.run {
    openBoth { device.chooseDrawWithFinger(tool == finger) }
    val start = at(editor(), .2f, .75f)
    val first = short(start, 0); val second = short(start, 9)
    val before = saved(lesson).map { it.id }
    tap(R.string.qtools_eraser)
    going(leaves) {
      Contacts().run {
        val tip = down(start, tool); write(tip, 1..6)
        event()
        write(tip, 7..12); end(tip)
      }
    }
    val here = model.session?.noteId == lesson.info.id
    if (here) { waitForTheFile(); resize(1280, 800) }
    val expected = if (gone) before - first else before
    assertEquals("what disappeared on the page, and nothing after that", expected, saved(lesson).map { it.id })
    assertTrue(second in expected)
    assertEquals(exercises.pages.flatMap { it.strokes }, saved(exercises)); assertNull(model.message)
    if (here) {
      if (gone) { tap(R.string.qtools_undo); assertEquals("one Undo", before, ids()) }
      // Nothing else was left behind: the step before is the second mark.
      tap(R.string.qtools_undo); assertEquals(before - second, ids())
    }
  }
  @Test fun theEraserWhenTheLessonGoesToThePane() = erasing(leaves = true) { swapped() }
  @Test fun theEraserWhenTheNoteCloses() = erasing(leaves = true) { closed() }
  @Test fun aFingerWhichErasesWhenTheNoteCloses() = erasing(finger, leaves = true) { closed() }
  @Test fun theEraserAndAnotherWidth() = erasing { resize(1000, settle = false) }
  @Test fun theEraserAndAnotherHeight() = erasing { resize(1280, 600, settle = false) }
  @Test fun theEraserAndManyWidths() = erasing { for (width in listOf(1100, 1000, 700, 900)) resize(width, settle = false) }
  @Test fun aFingerWhichErasesAndAnotherWidth() = erasing(finger) { resize(1000, settle = false) }
  @Test fun aFingerWhichErasesAndAnotherHeight() = erasing(finger) { resize(1280, 600, settle = false) }
  @Test fun aWithdrawnFingerErasesNothing() = erasing(finger, { cancel() }, gone = false) { resize(1000, settle = false) }
  @Test fun aPalmErasesNothing() = erasing(finger, { grow(it, 90f); up(it) }, gone = false) { resize(1000, settle = false) }
  /** As always, when nothing happens to the paper: Android takes the contact back and the pass with it. */
  @Test fun aWithdrawnPenErasesNothing() = erasing(end = { cancel() }, gone = false) { }

  // ---------- A selection being carried ----------

  private fun carrying(tool: Int = pen, end: SideBySide.Contacts.(Int) -> Unit = { up(it) }, moved: Float? = 90f,
    leaves: Boolean = false, event: SideBySide.() -> Unit) = desk.run {
    openBoth { device.chooseDrawWithFinger(tool == finger) }
    val start = at(editor(), .25f, .75f)
    val before = ids().toSet()
    draw(start); waitForTheFile()
    val mine = strokes().single { it.id !in before }
    tap(R.string.qtools_lasso)
    val scale = rule.runOnUiThread<Double> { editor().selection.select(setOf(mine.id)); editor().transform!!.scale }
    going(leaves) {
      Contacts().run {
        val tip = down(start + Offset(90f, 0f), tool); write(tip, 1..6)
        event()
        write(tip, 7..12); end(tip)
      }
    }
    val here = model.session?.noteId == lesson.info.id
    if (here) { waitForTheFile(); resize(1280, 800) }
    val now = saved(lesson).single { it.id == mine.id }
    assertEquals("where it was carried", (moved ?: 0f) / scale.toFloat(), now.points.x(0) - mine.points.x(0), 6f)
    assertEquals(exercises.pages.flatMap { it.strokes }, saved(exercises)); assertNull(model.message)
    if (here && moved != null) {
      rule.runOnIdle { model.session!!.undo() }; settle()
      assertEquals("one Undo", mine.points.x(0), strokes().single { it.id == mine.id }.points.x(0), .01f)
    }
  }
  @Test fun aSelectionWhenTheLessonGoesToThePane() = carrying(leaves = true) { swapped() }
  @Test fun aSelectionWhenTheNoteCloses() = carrying(leaves = true) { closed() }
  @Test fun aSelectionAndAnotherWidth() = carrying { resize(1000, settle = false) }
  @Test fun aFingerWhichCarriesAndAnotherWidth() = carrying(finger) { resize(1000, settle = false) }
  @Test fun aWithdrawnFingerCarriesNothing() = carrying(finger, { cancel() }, moved = null) { resize(1000, settle = false) }

  // ---------- The hand is already there, the pen lands on the closed note ----------

  /** Straight to the sheet: both contacts belong to one gesture, which began while the note was open. */
  private fun handThenPen(closing: Boolean, size: Float) = desk.run {
    openBoth(); tapPane(R.string.qlotto6_split_close); moving(600)
    val sheet = editor(); val before = saved(lesson).size
    val start = android.os.SystemClock.uptimeMillis()
    val hand = floatArrayOf(sheet.width * .7f, sheet.height * .85f)
    val nib = floatArrayOf(sheet.width * .25f, sheet.height * .5f)
    fun send(action: Int, count: Int) = rule.runOnUiThread {
      val ids = Array(count) { i -> MotionEvent.PointerProperties().apply { id = i; toolType = if (i == 0) finger else pen } }
      val places = Array(count) { i -> MotionEvent.PointerCoords().apply {
        val at = if (i == 0) hand else nib
        x = at[0]; y = at[1]; pressure = .6f
        touchMajor = if (i == 0) size else 0f; touchMinor = touchMajor
      } }
      val event = MotionEvent.obtain(start, android.os.SystemClock.uptimeMillis(), action, count, ids, places, 0, 0, 1f, 1f, 0, 0,
        InputDevice.SOURCE_TOUCHSCREEN, 0)
      sheet.dispatchTouchEvent(event); event.recycle()
    }
    val second = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
    var live: Any? = null
    hurry {
      send(MotionEvent.ACTION_DOWN, 1)
      if (closing) closed()
      send(MotionEvent.ACTION_POINTER_DOWN or second, 2)
      repeat(8) { tick(); tick(); nib[0] += 15f; send(MotionEvent.ACTION_MOVE, 2) }
      live = rule.runOnUiThread<Any?> { sheet.liveStroke }
      send(MotionEvent.ACTION_POINTER_UP or second, 2); send(MotionEvent.ACTION_UP, 1)
    }
    if (closing) assertNull("nothing is drawn where nothing is kept", live) else { assertNotNull(live); waitForTheFile() }
    assertEquals(if (closing) before else before + 1, saved(lesson).size)
    assertNull(model.message)
  }
  @Test fun aFingerThenThePenOnAnOpenNote() = handThenPen(false, 8f)
  @Test fun aPalmThenThePenOnAnOpenNote() = handThenPen(false, 90f)
  @Test fun aFingerThenThePenOnAClosedNote() = handThenPen(true, 8f)
  @Test fun aPalmThenThePenOnAClosedNote() = handThenPen(true, 90f)

  // ---------- Many swaps ----------

  @Test fun manySwapsWithThePenDown() = desk.run {
    openBoth()
    val first = saved(lesson).size; val second = saved(exercises).size
    val drawn = mutableMapOf(lesson.info.id to 0, exercises.info.id to 0)
    hurry {
      repeat(6) { turn ->
        val here = rule.runOnUiThread<String> { model.session!!.noteId }
        until("the sheet") { editor().noteId == here && editor().width > 0 }
        moving(400)
        val sheet = editor()
        Contacts().run {
          val nib = down(at(sheet, .25f, .4f + turn * .07f), pen); write(nib, 1..6)
          if (rule.runOnUiThread<Boolean> { sheet.liveStroke != null }) drawn[here] = drawn.getValue(here) + 1
          rule.runOnUiThread { model.swapWithReference(auth) }
          write(nib, 7..9); up(nib)
        }
        until("⇄ $turn") { model.session != null && model.session!!.noteId != here }
      }
    }
    assertEquals(6, drawn.values.sum())
    assertEquals(first + drawn.getValue(lesson.info.id), saved(lesson).size)
    assertEquals(second + drawn.getValue(exercises.info.id), saved(exercises).size)
    for (note in listOf(lesson, exercises)) assertEquals("no doubles", saved(note).size, saved(note).map { it.id }.toSet().size)
    assertNull(model.message)
  }

  // ---------- A conflict ----------

  private fun SideBySide.changedElsewhere(): NotebookDocument {
    openBoth()
    val now = model.store.load(lesson.info.id)
    val other = model.store.save(now.copy(info = now.info.copy(title = "Da un altro dispositivo")))
    draw(at(editor(), .25f, .6f))
    rule.waitUntil(20_000L) { tick(); model.session!!.state.value.save == SaveState.CONFLICT }
    return other
  }

  @Test fun aRefusedChoiceLeavesTheOtherVersionInTheFile() = desk.run {
    val other = changedElsewhere()
    val mine = strokes().size
    val nib = Contacts(); val id = nib.down(at(editor(), .25f, .8f), pen); nib.write(id, 1..6)
    rule.runOnUiThread { model.resolveConflictKeepLocal(auth) }; settle()
    assertEquals(app.getString(R.string.qn_wait), model.message)
    model.store.load(lesson.info.id).let {
      assertEquals("it said no: nothing was written", other.revision, it.revision)
      assertEquals("Da un altro dispositivo", it.info.title)
    }
    nib.write(id, 7..12); nib.up(id); settle()
    rule.runOnUiThread { model.message = null; model.resolveConflictKeepLocal(auth) }; settle()
    assertEquals(mine + 1, saved(lesson).size)
    assertEquals("Analisi, lezione 12", model.store.inspect(lesson.info.id).info.title)
    assertNull(model.message)
  }

  @Test fun refusedCopiesDoNotStayInTheLibrary() = desk.run {
    changedElsewhere()
    val mine = strokes().size
    val notes = model.store.catalog().notes.map { it.id }.toSet()
    fun copies() = model.store.catalog().notes.filter { it.id !in notes }
    val nib = Contacts(); val id = nib.down(at(editor(), .25f, .8f), pen); nib.write(id, 1..6)
    repeat(2) {
      rule.runOnUiThread { model.message = null; model.keepLocalCopy() }; settle()
      assertEquals(app.getString(R.string.qn_wait), model.message)
      assertTrue("it said no: no copy", copies().isEmpty())
    }
    nib.write(id, 7..12); nib.up(id); settle()
    rule.runOnUiThread { model.message = null; model.keepLocalCopy() }; settle()
    assertEquals("with the last stroke too", mine + 1, saved(copies().single().let { lesson.copy(info = it) }).size)
  }

  /** The choice was accepted, and the pen lands while the file is being written: there is no going back any more. */
  @Test fun aStrokeBegunWhileMyVersionIsWrittenIsInTheFile() = desk.run {
    changedElsewhere()
    val mine = strokes().size
    val written = CountDownLatch(1); val go = CountDownLatch(1)
    val notify = model.store.onNoteChanged
    var first = true
    model.store.onNoteChanged = {
      if (first) { first = false; written.countDown(); go.await(30, TimeUnit.SECONDS) }
      notify?.invoke(it)
    }
    hurry {
      rule.runOnUiThread { model.resolveConflictKeepLocal(auth) }
      val end = System.nanoTime() + 20_000_000_000L
      while (written.count > 0) { assertTrue(System.nanoTime() < end); tick() }
      val nib = Contacts(); val id = nib.down(at(editor(), .25f, .8f), pen); nib.write(id, 1..6)
      assertNotNull(rule.runOnUiThread<Any?> { editor().liveStroke })
      go.countDown()
      until("the note again") { model.session?.state?.value?.save == SaveState.SAVED }
      nib.write(id, 7..12); nib.up(id)
    }
    assertEquals("the stroke which was on the page", mine + 1, saved(lesson).size)
    assertEquals("Analisi, lezione 12", model.store.inspect(lesson.info.id).info.title)
    assertEquals(lesson.info.id, model.session?.noteId); assertNull(model.message)
  }

  /** Lotto DB · The version of the disk, and the lesson just recorded is being copied to a note of its own: nobody has thrown away what the pen begins now. */
  @Test fun aStrokeBegunWhileTheVoiceIsCopiedIsWhole() = desk.run {
    openBoth()
    val session = model.session!!
    assertTrue(session.reserveRecording(CaptureDraft(partId = "voce", title = "Lezione")))
    rule.waitUntil(20_000L) { tick(); session.state.value.save == SaveState.SAVED }
    val wave = File(app.filesDir, "voice-drafts/voce.wav").apply { parentFile!!.mkdirs() }
    wave.writeBytes(ByteBuffer.allocate(44 + 64_000).order(ByteOrder.LITTLE_ENDIAN).apply {
      put("RIFF".toByteArray()); putInt(36 + 64_000); put("WAVEfmt ".toByteArray()); putInt(16); putShort(1); putShort(1)
      putInt(16_000); putInt(32_000); putShort(2); putShort(16); put("data".toByteArray()); putInt(64_000)
    }.array())
    val now = model.store.load(lesson.info.id)
    model.store.save(now.copy(draft = null, info = now.info.copy(title = "Da un altro dispositivo")))
    assertTrue(session.finishRecording("voce", WaveDrafts(wave.parentFile!!).inspect("voce"), wave) { wave.delete() })
    rule.waitUntil(20_000L) { tick(); session.state.value.save == SaveState.CONFLICT }
    val mine = strokes().size
    val copied = CountDownLatch(1); val go = CountDownLatch(1)
    val notify = model.store.onNoteChanged
    var first = true
    model.store.onNoteChanged = {
      if (first) { first = false; copied.countDown(); go.await(30, TimeUnit.SECONDS) }
      notify?.invoke(it)
    }
    hurry {
      rule.runOnUiThread { model.resolveConflictUseDisk(auth) }
      val end = System.nanoTime() + 20_000_000_000L
      while (copied.count > 0) { assertTrue(System.nanoTime() < end); tick() }
      val nib = Contacts(); val id = nib.down(at(editor(), .25f, .8f), pen); nib.write(id, 1..6)
      go.countDown()
      until("the answer") { !model.busy }
      assertSame("the pen is on this note", session, model.session)
      assertEquals(app.getString(R.string.qn_wait), model.message)
      nib.write(id, 7..12); nib.up(id)
    }
    settle()
    assertEquals(mine + 1, strokes().size)
    fun voices() = model.store.catalog().notes.count { model.store.load(it.id).recordings.isNotEmpty() }
    assertEquals(1, voices())
    rule.runOnUiThread { model.message = null; model.resolveConflictUseDisk(auth) }
    until("the version of the disk") { !model.busy && model.session != null && model.session !== session }
    assertEquals("asked twice, the voice is copied once", 1, voices())
  }

  // ---------- D54: the other note is protected while this one is being saved ----------

  private fun whileTheLessonIsSaved(change: (NotebookDocument) -> NotebookDocument, check: SideBySide.() -> Unit) = desk.run {
    val disk = SlowDisk()
    start { disk.slow(this) }
    lesson = model.store.save(NotebookDocument(info = NoteInfo(title = "Lezione", folderId = NoteInfo.ROOT)))
    exercises = model.store.save(NotebookDocument(info = NoteInfo(title = "Diario", folderId = NoteInfo.ROOT),
      pages = listOf(NotePage(text = PageText("parole private")))))
    open(lesson); beside(exercises)
    disk.held = lesson.info.id
    hurry {
      Contacts().run { val nib = down(at(editor(), .25f, .5f), pen); write(nib, 1..6); up(nib) }
      rule.runOnUiThread { model.swapWithReference(null) }
      disk.letGo(600)
      assertEquals("⇄ waits for the file", lesson.info.id, rule.runOnUiThread<String?> { model.session?.noteId })
      model.store.save(change(model.store.load(exercises.info.id)))
      disk.release()
      until("⇄") { true }
    }
    check()
    assertEquals("the stroke of the lesson", 1, saved(lesson).size)
  }
  @Test fun theOtherNoteProtectedWhileTheLessonIsSaved() =
    whileTheLessonIsSaved({ it.copy(info = it.info.copy(locked = true)) }) {
      assertFalse("its words without a fingerprint", model.session?.noteId == exercises.info.id && !model.relocked)
      // The lesson may be shown beside it: it was never protected.
      assertEquals(lesson.info.id, model.referenceDoc?.info?.id)
    }
  @Test fun theOtherNoteInTheBinWhileTheLessonIsSaved() =
    whileTheLessonIsSaved({ it.copy(info = it.info.copy(trashedAt = System.currentTimeMillis())) }) {
      assertEquals("the lesson stays", lesson.info.id, model.session?.noteId)
      assertNull(model.referenceDoc)
      assertEquals("and says why", app.getString(R.string.qn_beside_gone), model.message)
      rule.onNodeWithText(app.getString(R.string.qn_ok)).performClick(); settle()
      assertNull(model.message)
      draw(at(editor(), .25f, .8f)); waitForTheFile()
      assertEquals("and can still be written on", 2, saved(lesson).size)
      model.store.save(model.store.load(lesson.info.id).let { it.copy(pages = it.pages.map { page -> page.copy(strokes = page.strokes.take(1)) }) })
    }
  @Test fun theOtherNoteWrittenWhileTheLessonIsSaved() =
    whileTheLessonIsSaved({ it.copy(pages = it.pages.map { page -> page.copy(text = PageText("scritto altrove")) }) }) {
      assertEquals(exercises.info.id, model.session?.noteId)
      assertEquals("scritto altrove", model.session!!.state.value.document.pages.first().text.value)
    }
}
