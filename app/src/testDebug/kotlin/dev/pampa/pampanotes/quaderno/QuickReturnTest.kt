package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.view.MotionEvent
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.quaderno.editor.SideBySide
import dev.pampa.pampanotes.quaderno.tools.EditorTool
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
 * Lotto AT · A note which comes back while its page is still leaving. What is written afterwards must reach the
 * document and the file: these tests always read the file again.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w1280dp-h1280dp-mdpi")
class QuickReturnTest {
  @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
  private val desk by lazy {
    SideBySide(rule, ApplicationProvider.getApplicationContext(), { ShadowLooper.idleMainLooper(it, TimeUnit.MILLISECONDS) })
  }
  private val swap = R.string.qlotto6_split_swap
  private val pen = MotionEvent.TOOL_TYPE_STYLUS

  /** Two strokes, Undo, Redo and the eraser, each found again in the document and in the file. */
  private fun SideBySide.writes(note: NotebookDocument) {
    assertEquals(note.info.id, model.session!!.noteId)
    val before = strokes().map { it.id }
    fun check(what: String, count: Int) {
      settle()
      assertEquals("$what, in the document", before.size + count, strokes().size)
      waitForTheFile()
      assertEquals("$what, in the file", strokes().map { it.id }, saved(note).map { it.id })
      assertTrue("$what: the ink already there stays", saved(note).map { it.id }.containsAll(before))
    }
    val at = at(editor(), .25f, .8f)
    draw(at); check("first stroke", 1)
    draw(at(editor(), .25f, .6f)); check("second stroke", 2)
    tap(R.string.qtools_undo); check("Undo", 1)
    tap(R.string.qtools_redo); check("Redo", 2)
    select(EditorTool.ERASER); draw(at); select(EditorTool.PEN); check("eraser", 1)
  }

  private fun SideBySide.select(tool: EditorTool) {
    tap(if (tool == EditorTool.ERASER) R.string.qtools_eraser else R.string.qtools_pen)
    assertEquals(tool, rule.runOnIdle { editor().tools.selected })
  }

  private fun twoSwaps(between: Long, then: SideBySide.() -> Unit) = desk.run {
    openBoth(); val (left, right) = readBoth()
    hurry {
      rule.runOnUiThread { model.swapWithReference(auth) }; opened(exercises); moving(between)
      assertNotNull("the first page is still leaving", model.closing)
      rule.runOnUiThread { model.swapWithReference(auth) }; opened(lesson); moving(between)
    }
    assertPlace("lesson", left, editor()); assertPlace("exercises", right, pane())
    then()
  }

  @Test fun twoSwapsIn32Milliseconds() = twoSwaps(32) { writes(lesson) }
  @Test fun twoSwapsIn200Milliseconds() = twoSwaps(200) { writes(lesson) }

  @Test fun theTextAfterTwoQuickSwaps() = twoSwaps(32) {
    tap(R.string.qtools_keyboard)
    Contacts().tap(at(editor(), .3f, .2f)); settle()
    assertTrue("the text has the focus", rule.runOnIdle { editor().editor.hasFocus() })
    rule.runOnIdle { editor().editor.text!!.insert(0, "XYZ ") }; settle()
    waitForTheFile()
    fun page(note: NotebookDocument) = note.pages[2].text.value.take(4)
    assertEquals("in the document", "XYZ ", page(model.session!!.state.value.document))
    assertEquals("in the file", "XYZ ", page(model.store.load(lesson.info.id)))
  }

  /** Two real taps on the same point. [ready] says when the second one comes, while the first page still leaves. */
  private fun SideBySide.twoTaps(ready: (Offset) -> Boolean) {
    openBoth()
    val button = onPane(swap)
    hurry {
      Contacts().tap(button); opened(exercises)
      until("the arriving pane") { pane()?.noteId == lesson.info.id }
      var frames = 0
      while (!ready(button)) { assertTrue("the pages stopped", ++frames < 200); moving(16) }
      Contacts().tap(button)
      repeat(60) { ShadowLooper.idleMainLooper(1, TimeUnit.MILLISECONDS); rule.mainClock.advanceTimeByFrame(); Thread.sleep(4) }
    }
  }

  @Test fun twoTapsOnTheSwapBeforeTheFirstPageIsGone() = desk.run {
    twoTaps { (onPane(swap) - it).getDistance() < 12f && model.closing != null }
    writes(lesson)
  }

  /**
   * A little earlier the arriving page still slides, and under the finger there is «change the note beside». Its window
   * opens, the pen which touches outside closes it, and the next stroke is an ordinary one: no ink was lost.
   */
  @Test fun aTapOnAMovingPageOpensAWindowAndLosesNoInk() = desk.run {
    twoTaps { (onPane(R.string.qlottoe_ref_change_note) - it).getDistance() < 12f }
    fun choosing() = rule.onAllNodesWithText(app.getString(R.string.qlotto6_split_picker_title)).fetchSemanticsNodes().isNotEmpty()
    assertEquals("no second swap", exercises.info.id, model.session!!.noteId)
    assertTrue("the choice of another note is open", choosing())
    val before = strokes().size
    draw(at(editor(), .25f, .8f))
    assertFalse("the touch outside closed it", choosing())
    assertEquals(before, strokes().size)
    writes(exercises)
  }

  private fun reopen(between: Long, middle: SideBySide.() -> Unit = {}) = desk.run {
    openBoth(); tapPane(R.string.qlotto6_split_close)
    hurry {
      rule.runOnUiThread { model.close() }; until("the library") { model.session == null }; moving(between)
      middle()
      rule.runOnUiThread { model.open(lesson.info.id, auth) }; opened(lesson)
    }
    writes(lesson)
  }

  @Test fun theSameNoteOpenedAgainAfter50Milliseconds() = reopen(50)
  @Test fun theSameNoteOpenedAgainAfter200Milliseconds() = reopen(200)
  @Test fun theSameNoteOpenedAgainAtRest() = reopen(1500)

  @Test fun anotherNoteAndThenTheFirstOne() = reopen(50) {
    rule.runOnUiThread { model.open(exercises.info.id, auth) }; opened(exercises); moving(50)
    rule.runOnUiThread { model.close() }; until("the library") { model.session == null }; moving(50)
  }.also { desk.run {
    assertEquals("nothing went into the other note", exercises.pages.sumOf { it.strokes.size }, saved(exercises).size)
  } }

  @Test fun theActivityIsRecreatedWhileThePageLeaves() = desk.run {
    openBoth()
    hurry {
      rule.runOnUiThread { model.swapWithReference(auth) }; opened(exercises); moving(50)
      recreate(); moving(32)
      rule.runOnUiThread { model.swapWithReference(auth) }; opened(lesson); moving(50)
      recreate(); moving(32)
    }
    writes(lesson)
    assertEquals(exercises.info.id, pane()?.noteId)
  }

  @Test fun twoRecreationsInARowKeepBothPlacesAndTheTools() = desk.run {
    openBoth(); val (left, right) = readBoth()
    tap(R.string.qn_reading)
    val reading = rule.runOnIdle { editor().readingOnly }
    assertTrue(reading)
    hurry { recreate(); moving(16); recreate() }
    assertTrue("still reading", rule.runOnIdle { editor().readingOnly })
    assertPlace("lesson", left, editor()); assertPlace("exercises", right, pane())
    tap(R.string.qn_reading_leave)
    writes(lesson)
  }

  /** The returning note has a new sheet, not a new page: the one on screen goes back from where it was. */
  @Test fun thePageTurnsBackWithoutAJump() = desk.run {
    openBoth(); tapPane(R.string.qlotto6_split_close)
    fun left() = rule.runOnUiThread<Int> { IntArray(2).also(editor()::getLocationInWindow)[0] }
    val rest = left(); val places = mutableListOf<Int>()
    hurry {
      rule.runOnUiThread { model.close() }; until("the library") { model.session == null }
      until("the page to leave") { IntArray(2).also(editor()::getLocationInWindow)[0] > rest + 40 }
      places += left()
      rule.runOnUiThread { model.open(lesson.info.id, auth) }
      while (rule.runOnUiThread<Boolean> { model.session == null || model.busy }) {
        ShadowLooper.idleMainLooper(1, TimeUnit.MILLISECONDS); moving(16); places += left(); Thread.sleep(1)
      }
      repeat(90) { moving(16); places += left() }
    }
    val jump = places.zipWithNext { a, b -> kotlin.math.abs(a - b) }.max()
    assertTrue("$jump px in one frame: $places", jump < 250)
    assertEquals(rest, places.last())
  }

  @Test fun theSameJourneyAsOnTheTablet() { assertEquals(2, desk.quickReturn()) }

  // ---------- A closed note refuses every change, and says so ----------

  @Test fun aChangeToAClosedNoteIsRefusedAloud() = desk.run {
    openBoth(); tapPane(R.string.qlotto6_split_close)
    val sheet = editor(); val before = saved(lesson)
    hurry {
      rule.runOnUiThread { model.close() }; until("the library") { model.session == null }; moving(32)
      rule.runOnUiThread {
        assertNull("closing is silent", model.message)
        val page = sheet.page
        sheet.change(page.copy(strokes = page.strokes + PenStroke(points = before.first().points)))
      }
      assertEquals(app.getString(R.string.qn_closed_edit), rule.runOnUiThread<String?> { model.message })
    }
    assertEquals("the file does not change", before.map { it.id }, saved(lesson).map { it.id })
  }

  /** ⇄ closes a full lesson: until its page leaves, the eraser can still pass where there is nothing to erase. */
  @Test fun theEraserOnEmptyPaperOfAClosedNoteSaysNothing() = desk.run {
    start()
    lesson = model.store.save(NotebookDocument(info = NoteInfo(title = "Lezione piena", folderId = NoteInfo.ROOT),
      pages = List(4) { NotePage(strokes = List(700) { s -> PenStroke(points = InkPoints.Builder().apply {
        for (i in 0..119) add(60f + (s * 7 + i * 1.7f) % 900f, 60f + (s * 13 + i) % 300f, i * 4, .3f + (i % 7) * .1f)
      }.build()) }) }, paginated = true))
    exercises = model.store.save(NotebookDocument(info = NoteInfo(title = "Esercizi", folderId = NoteInfo.ROOT)))
    open(lesson); beside(exercises)
    select(EditorTool.ERASER)
    val blank = at(editor(), .25f, .93f)
    hurry {
      val active = model.session!!
      rule.runOnUiThread { model.swapWithReference(auth) }
      val end = System.nanoTime() + 20_000_000_000L
      while (!active.closed) { assertTrue(System.nanoTime() < end); ShadowLooper.idleMainLooper(1, TimeUnit.MILLISECONDS) }
      assertSame("the page is still there", active, rule.runOnUiThread<Any?> { model.session })
      Contacts().run { val nib = down(blank, pen); write(nib, 1..6); up(nib) }
      opened(exercises)
    }
    assertNull(model.message)
  }

  @Test fun anOrdinaryCloseSaysNothing() = desk.run {
    openBoth()
    tap(R.string.qtools_keyboard)
    Contacts().tap(at(editor(), .3f, .2f)); settle()
    rule.runOnIdle { editor().editor.text!!.insert(0, "XYZ ") }
    Contacts().run { val nib = down(at(editor(), .25f, .7f), pen); write(nib, 1..6); tap(onPane(swap)); write(nib, 7..12); up(nib) }
    settle()
    assertNull(model.message)
    rule.runOnUiThread { model.close() }; settle()
    assertNull(model.message)
    assertTrue(model.store.load(lesson.info.id).pages.first().text.value.startsWith("XYZ "))
  }
}
