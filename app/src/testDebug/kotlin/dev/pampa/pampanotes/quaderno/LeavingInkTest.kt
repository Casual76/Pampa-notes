package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.editing.SaveState
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.quaderno.editor.SideBySide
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
 * Lotto AU · A full lesson takes time to read and to write. Whatever the pen leaves on its page while the note is
 * closing must be in the file: these tests draw with real contacts and always read the file again.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w1280dp-h1280dp-mdpi")
class LeavingInkTest {
  @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
  private val desk by lazy {
    SideBySide(rule, ApplicationProvider.getApplicationContext(), { ShadowLooper.idleMainLooper(it, TimeUnit.MILLISECONDS) })
  }
  private val pen = MotionEvent.TOOL_TYPE_STYLUS

  private fun SideBySide.fullLesson() {
    start()
    lesson = model.store.save(NotebookDocument(info = NoteInfo(title = "Lezione piena", folderId = NoteInfo.ROOT),
      pages = List(4) { NotePage(text = PageText("Appunti"), strokes = List(700) { s -> PenStroke(points = InkPoints.Builder().apply {
        for (i in 0..119) add(60f + (s * 7 + i * 1.7f) % 900f, 60f + (s * 13 + i) % 300f, i * 4, .3f + (i % 7) * .1f)
      }.build()) }) }, paginated = true))
    exercises = model.store.save(NotebookDocument(info = NoteInfo(title = "Esercizi", folderId = NoteInfo.ROOT)))
    open(lesson); beside(exercises)
  }

  private fun tick() = ShadowLooper.idleMainLooper(1, TimeUnit.MILLISECONDS)
  private fun SideBySide.active() = rule.runOnUiThread<NotebookSession?> { model.session }

  /**
   * Starts [leave] and draws: while the note is being saved, and whenever its page is still the active one although the
   * note is closed. The last stroke never lifts: the page leaves from under it. Every stroke which was seen on the page
   * must be in the file.
   */
  private fun leaving(leave: SideBySide.() -> Unit, arrived: SideBySide.() -> Boolean) = desk.run {
    fullLesson()
    val before = saved(lesson).size
    val session = model.session!!
    var seen = 0
    var late = 0
    val trace = StringBuilder()
    fun stroke() = Contacts().run {
      val sheet = editor()
      val nib = down(at(sheet, .25f, .5f + seen * .05f), pen)
      var most = 0
      for (i in 0..6) {
        if (i > 0) write(nib, i..i)
        val live = rule.runOnUiThread<Int?> { sheet.liveStroke?.points?.size } ?: 0
        trace.append(if (active() === session) live.toString() else "($live)").append(' ')
        most = maxOf(most, live)
      }
      up(nib)
      trace.append("| ")
      if (most > 0) seen++
    }
    val last = Contacts()
    var nib = -1
    var samples = 0
    hurry {
      // The file is still being written when the note is asked to close.
      stroke()
      rule.runOnUiThread { leave() }
      val end = System.nanoTime() + 20_000_000_000L
      while (active() === session) {
        assertTrue("the note never closes", System.nanoTime() < end)
        if (session.closed) { if (late < 2) { late++; stroke() } }
        else if (session.state.value.save == SaveState.SAVING && seen < 3) stroke()
        else if (nib < 0) { nib = last.down(at(editor(), .25f, .9f), pen); seen++ }
        else if (samples < 30) last.write(nib, ++samples..samples)
        tick()
      }
      until("the next page") { arrived() }
      assertTrue("the last stroke began on the open note", nib >= 0 && samples > 0)
      last.write(nib, samples + 1..samples + 6); last.up(nib)
    }
    assertTrue("the pen was writing", seen >= 2)
    val file = saved(lesson)
    assertEquals("every stroke seen on the page is in the file, live points: $trace", before + seen, file.size)
    assertTrue("the last one up to where the page left it", file.last().points.size > 1)
    assertNull(model.message)
    assertEquals("the page never stays on screen with its note closed", 0, late)
    assertTrue("nothing lands in the other note", saved(exercises).isEmpty())
  }

  @Test fun inkDuringASwap() {
    leaving({ model.swapWithReference(auth) }) { model.session?.noteId == exercises.info.id }
    desk.run {
      val shown = rule.runOnIdle { model.referenceDoc!! }
      assertEquals("the pane shows the file", model.store.load(lesson.info.id).pages, shown.pages)
      assertEquals(model.store.inspect(lesson.info.id).revision, shown.revision)
    }
  }
  @Test fun inkWhileTheNoteCloses() = leaving({ model.close() }) { model.session == null }
  @Test fun inkWhileAnotherNoteOpens() = leaving({ model.switchTo(exercises.info.id, auth) }) { model.session?.noteId == exercises.info.id }
  @Test fun inkWhileTheLibrarySearchOpens() = leaving({ model.searchAllNotesFromEditor("derivate") }) { model.session == null }

  /** Bold changes no letter. Pressed while the file is still being written for ⇄, it is in the file. */
  @Test fun boldDuringASwap() = desk.run {
    val disk = SlowDisk()
    start { disk.slow(this) }
    lesson = model.store.save(NotebookDocument(info = NoteInfo(title = "Lezione", folderId = NoteInfo.ROOT),
      pages = listOf(NotePage(text = PageText("Appunti di oggi")))))
    exercises = model.store.save(NotebookDocument(info = NoteInfo(title = "Esercizi", folderId = NoteInfo.ROOT)))
    open(lesson); beside(exercises)
    tap(R.string.qtools_keyboard)
    Contacts().tap(at(editor(), .3f, .05f)); settle()
    val button = rule.onNodeWithContentDescription(app.getString(R.string.qn_bold), useUnmergedTree = true)
      .fetchSemanticsNode().boundsInWindow.center
    // Android's handle for the cursor arrives late and would shrink the selection: both belong to the same instant.
    fun press() = rule.runOnUiThread {
      editor().editor.setSelection(0, 7)
      val now = android.os.SystemClock.uptimeMillis()
      for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
        val event = MotionEvent.obtain(now, now + action * 40L, action, button.x, button.y, 0)
        root.dispatchTouchEvent(event); event.recycle()
      }
    }
    val session = model.session!!
    fun bold() = rule.runOnUiThread<Boolean> { session.state.value.document.pages.first().text.spans.any { it.style.bold } }
    disk.held = lesson.info.id
    hurry {
      rule.runOnUiThread { session.rename("Lezione di oggi"); model.swapWithReference(auth) }
      disk.letGo(600)
      assertSame("⇄ waits for the file", session, active())
      assertEquals(SaveState.SAVING, session.state.value.save)
      press(); disk.letGo(100)
      // A machine which is busy takes longer to draw. The file is still held: the note has not left.
      repeat(300) { if (!bold()) disk.letGo(100) }
      assertTrue("the button answered on the open note", bold())
      disk.release(); opened(exercises)
    }
    val file = model.store.load(lesson.info.id)
    assertEquals("Lezione di oggi", file.info.title)
    assertTrue("and the file has it", file.pages.first().text.spans.any { it.style.bold })
    assertNull(model.message)
  }

  /** The pen never lifts: it was writing before the swap, it still writes when the note closes. */
  @Test fun aStrokeWhichNeverLiftsStaysWhereItBegan() = desk.run {
    fullLesson()
    val before = saved(lesson).size
    hurry {
      val nib = Contacts(); val id = nib.down(at(editor(), .25f, .5f), pen)
      rule.runOnUiThread { model.swapWithReference(auth) }
      nib.write(id, 1..6)
      opened(exercises); moving(32)
      nib.write(id, 7..12); nib.up(id)
    }
    assertEquals(before + 1, saved(lesson).size)
    assertTrue(saved(exercises).isEmpty())
    assertNull(model.message)
  }

  /** In the same frame in which the note closed, before its page begins to leave. */
  @Test fun aContactOnAClosedNoteDoesNotDraw() = desk.run {
    openBoth()
    val before = saved(lesson).size
    val sheet = editor(); val here = at(sheet, .25f, .5f)
    hurry {
      rule.runOnUiThread { model.close() }
      while (active() != null) tick()
      Contacts().run {
        val nib = down(here, pen); write(nib, 1..6)
        assertNull("nothing is drawn where nothing is kept", rule.runOnUiThread<Any?> { sheet.liveStroke })
        up(nib)
      }
    }
    assertEquals(before, saved(lesson).size)
    assertNull(model.message)
  }

  // ---------- What the pane may show after a swap ----------

  private fun swapAfter(change: (NotebookDocument) -> NotebookDocument) = desk.run {
    openBoth()
    model.store.save(change(model.store.load(lesson.info.id)))
    rule.runOnUiThread { model.swapWithReference(auth) }; settle()
    assertEquals(exercises.info.id, model.session!!.noteId)
    rule.runOnIdle { model.visibleReferenceDoc }
  }
  @Test fun aNoteChangedElsewhereIsShownAsItIsNow() {
    assertEquals("Nuovo titolo", swapAfter { it.copy(info = it.info.copy(title = "Nuovo titolo")) }?.info?.title)
  }
  @Test fun aNoteProtectedElsewhereDoesNotStayInThePane() {
    assertNull(swapAfter { it.copy(info = it.info.copy(locked = true)) })
    assertNull(desk.model.referenceDoc)
  }
  @Test fun aNoteInTheTrashDoesNotStayInThePane() {
    assertNull(swapAfter { it.copy(info = it.info.copy(trashedAt = System.currentTimeMillis())) })
  }
  @Test fun aNoteInAnUnknownFolderDoesNotStayInThePane() {
    assertNull(swapAfter { it.copy(info = it.info.copy(folderId = java.util.UUID.randomUUID().toString())) })
  }
  @Test fun theAppInTheBackgroundDuringASwapHidesAProtectedLesson() = desk.run {
    start()
    lesson = model.store.save(NotebookDocument(info = NoteInfo(title = "Diario", folderId = NoteInfo.ROOT, locked = true)))
    exercises = model.store.save(NotebookDocument(info = NoteInfo(title = "Esercizi", folderId = NoteInfo.ROOT)))
    open(lesson); beside(exercises)
    rule.runOnUiThread { model.swapWithReference(auth); model.onAppBackground(); model.onAppResume() }; settle()
    assertNull(rule.runOnIdle { model.visibleReferenceDoc })
  }

  // ---------- A conflict: the copy is made while the pen is down ----------

  private fun conflict(resolve: SideBySide.() -> Unit) = desk.run {
    openBoth()
    val now = model.store.load(lesson.info.id)
    model.store.save(now.copy(info = now.info.copy(title = "Da un altro dispositivo")))
    draw(at(editor(), .25f, .6f))
    rule.waitUntil(20_000L) { tick(); model.session!!.state.value.save == SaveState.CONFLICT }
    val before = strokes().size
    val whole = strokes().last().points.size
    val nib = Contacts(); val id = nib.down(at(editor(), .25f, .8f), pen)
    nib.write(id, 1..6)
    rule.runOnUiThread { resolve() }; settle()
    assertEquals("the note stays under the pen", lesson.info.id, model.session?.noteId)
    nib.write(id, 7..12); nib.up(id); settle()
    assertEquals("the whole stroke", before + 1, strokes().size)
    assertEquals("as long as any other", whole, strokes().last().points.size)
    assertNotNull("and the writer knows why", model.message)
    // Once the pen rests the same choice goes through, with that stroke.
    rule.runOnUiThread { model.message = null; resolve() }; settle()
    val files = model.store.catalog().notes.map { model.store.load(it.id) }
    assertTrue("the stroke is in a file", files.any { note -> note.pages.sumOf { it.strokes.size } == before + 1 })
  }
  @Test fun aConflictKeptTwiceDoesNotCutTheStroke() = conflict { model.keepLocalCopy() }
  @Test fun aConflictWonByThisDeviceDoesNotCutTheStroke() = conflict { model.resolveConflictKeepLocal(auth) }
}
