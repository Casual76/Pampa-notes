package dev.pampa.pampanotes.quaderno

import android.app.Application
import androidx.activity.ComponentActivity
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import dev.pampa.pampanotes.quaderno.editor.SideBySide
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import java.io.File
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** Lotto DR · Two places of the same note next to each other: the exercise, and the formulas thirty pages before. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w1280dp-h1280dp-mdpi")
class LottoDRSameNoteTest {
  @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val desk by lazy { SideBySide(rule, app, { ShadowLooper.idleMainLooper(it, TimeUnit.MILLISECONDS) }) }
  private val close = R.string.qlotto6_split_close
  private val swap = R.string.qlottodr_swap

  @After fun clean() {
    for (name in listOf("quaderno.device", "quaderno.ink", "quaderno.reading")) app.getSharedPreferences(name, Application.MODE_PRIVATE).edit().clear().commit()
    File(app.filesDir, "quaderno").deleteRecursively()
  }

  private fun SideBySide.choose() {
    // With something at the side already, it is chosen from there.
    if (pane() == null) command(R.string.qlotto6_split_open) else tapPane(R.string.qlottoe_ref_change_note)
    rule.onNode(hasText(app.getString(R.string.qlottodr_itself)) and hasClickAction()).performScrollTo().performClick()
    settle()
  }

  /** The lesson, read away from its beginning, and itself at the side. */
  private fun SideBySide.lessonTwice(prepare: QuadernoViewModel.() -> Unit = {}) {
    openBoth(prepare); readBoth(); tapPane(close)
    assertNull(pane())
    choose()
    assertEquals(lesson.info.id, pane()?.noteId)
  }

  /** The side catches up with the pen a few times a second. */
  private fun SideBySide.catchUp() { rule.mainClock.advanceTimeBy(400); settle() }

  private fun SideBySide.edit(change: QuadernoViewModel.() -> Unit) { rule.runOnUiThread { model.change() }; settle(); catchUp() }

  @Test fun itBeginsWhereTheNoteIsBeingReadAndEachSideThenGoesItsOwnWay() = desk.run {
    lessonTwice()
    assertNull("it is not another note", model.referenceDoc)
    val start = half(editor())
    assertPlace("the same place at the side", start, pane())
    repeat(2) { tapPane(R.string.qn_prev) }
    val side = half(pane())
    assertTrue("$start, $side", side.page < start.page)
    assertPlace("the editor does not follow", start, editor())
    rule.runOnIdle { editor().scrollToPage(5) }; settle()
    assertPlace("the side does not follow", side, pane())

    // Closed and opened again, the note is where one was writing.
    val written = half(editor())
    tapPane(close)
    assertNull(pane()); assertNull(model.ownPlaces)
    rule.runOnUiThread { model.close() }; settle()
    open(lesson)
    assertEquals(written.page, half(editor()).page)
  }

  @Test fun whatIsWrittenShowsAtTheSideToo() = desk.run {
    lessonTwice()
    val before = strokes().size
    draw(at(editor(), .3f, .4f))
    catchUp()
    assertEquals(before + 1, strokes().size)
    assertEquals(strokes().map { it.id }, rule.runOnIdle { pane()!!.pages.flatMap { it.strokes }.map { it.id } })
    // It is only looked at: the pen does nothing there.
    draw(at(pane()!!, .3f, .4f))
    assertEquals(before + 1, strokes().size)
  }

  private fun SideBySide.exchange() {
    repeat(2) { tapPane(R.string.qn_prev) }
    val left = half(editor()); val right = half(pane())
    assertNotEquals(left.page, right.page)
    val session = model.session
    tapPane(swap)
    assertSame("nothing is closed", session, model.session)
    assertPlace("one writes where one was looking", right, editor())
    assertPlace("and has at the side the place of before", left, pane())
    assertEquals(right.page, session!!.state.value.index)
    val before = strokes()
    draw(at(editor(), .3f, .4f))
    assertEquals(before.size + 1, strokes().size)
    val page = session.state.value.document.pages.single { page -> page.strokes.any { one -> before.none { it.id == one.id } } }
    assertEquals("the ink goes there", right.page, session.state.value.document.pages.indexOf(page))
    tapPane(swap)
    assertPlace("back", left, editor())
  }

  @Test fun theTwoPlacesAreExchanged() = desk.run { lessonTwice(); exchange() }

  @Test fun theTwoPlacesAreExchangedAPageAtATime() = desk.run {
    lessonTwice { device.choosePageScrollMode(PageScrollMode.HORIZONTAL) }
    exchange()
  }

  @Test fun aSheetWithoutPagesHasTwoPlacesToo() = desk.run {
    start()
    val long = model.store.save(NotebookDocument(info = NoteInfo(title = "Foglio continuo", folderId = NoteInfo.ROOT),
      pages = listOf(NotePage(text = PageText((1..200).joinToString("\n") { "Riga $it" })))))
    fun scroll(sheet: () -> NotebookSheet, times: Int) = repeat(times) {
      Contacts().run {
        val from = at(sheet(), .5f, .8f); val finger = down(from)
        for (i in 1..12) move(finger to from + Offset(0f, -i * 40f))
        up(finger)
      }
      settle(); rule.mainClock.advanceTimeBy(2_000); ShadowLooper.idleMainLooper(2, TimeUnit.SECONDS); settle()
    }
    // Away from the top: narrower, the side shows more paper, and cannot have the first line in the middle.
    open(long); scroll({ editor() }, 1); choose()
    scroll({ pane()!! }, 2)
    val top = half(editor()); val below = half(pane())
    assertTrue("$top, $below", below.y > top.y + 200)
    tapPane(swap)
    assertPlace("below, to write", below, editor())
    assertPlace("above, to look at", top, pane())
  }

  @Test fun thePageAtTheSideStaysWhenOthersComeOrGo() = desk.run {
    lessonTwice()
    val shown = rule.runOnIdle { pane()!!.page.id }
    val first = model.session!!.state.value.document.pages.first().id
    edit { session!!.removePages(setOf(first)) }
    assertEquals(shown, rule.runOnIdle { pane()!!.page.id })
    tap(R.string.qtools_undo); catchUp()
    assertEquals(shown, rule.runOnIdle { pane()!!.page.id })
    // The page itself goes away: something of the note is still there, and Undo brings it back.
    edit { session!!.removePages(setOf(shown)) }
    assertNotEquals(shown, rule.runOnIdle { pane()!!.page.id })
    assertTrue(rule.runOnIdle { pane()!!.page.id in model.session!!.state.value.document.pages.map { it.id } })
  }

  @Test fun itLastsThroughATurnANarrowWindowAndTheEndOfTheProcess() = desk.run {
    lessonTwice()
    repeat(2) { tapPane(R.string.qn_prev) }
    val side = half(pane())
    resize(700); assertNull(pane()); resize(1280)
    assertPlace("after a narrow window", side, pane())
    recreate(); settle()
    assertPlace("after a turn", side, pane())
    dieAndReturn()
    assertEquals("the same note again", lesson.info.id, pane()?.noteId)
    tapPane(close)
    dieAndReturn()
    assertNull("closed, it stays closed", pane())
  }

  @Test fun aProtectedNoteIsCoveredOnBothSidesAndLeavesNothing() = desk.run {
    start()
    val secret = model.store.save(NotebookDocument(info = NoteInfo(title = "Diario", folderId = NoteInfo.ROOT, locked = true),
      pages = List(4) { NotePage(text = PageText("Pagina $it")) }, paginated = true))
    open(secret); choose()
    assertNotNull(pane())
    home()
    assertTrue(model.relocked)
    assertNull(pane())
    rule.runOnUiThread { model.unlockActiveNote(auth) }; settle()
    assertEquals(secret.info.id, pane()?.noteId)
    dieAndReturn()
    assertNull(model.ownPlaces)
    assertNull(handle.get<String>("reference"))
  }

  @Test fun anotherNoteTakesItsPlaceAndItLeavesWithTheNote() = desk.run {
    lessonTwice()
    beside(exercises)
    assertNull(model.ownPlaces)
    assertEquals(exercises.info.id, pane()?.noteId)
    choose()
    assertNull(model.referenceDoc)
    assertEquals(lesson.info.id, pane()?.noteId)
    rule.runOnUiThread { model.switchTo(exercises.info.id, auth) }; settle()
    assertEquals(exercises.info.id, model.session!!.noteId)
    assertNull("the side belongs to the note which was left", model.ownPlaces)
    assertNull(pane())
  }

  /** The keyboard is open on one page and one looks at another: the exchange does not take the words elsewhere. */
  @Test fun whileTypingTheWordsStayOnTheirPage() = desk.run {
    lessonTwice()
    repeat(2) { tapPane(R.string.qn_prev) }
    val right = half(pane())
    tap(R.string.qtools_keyboard)
    assertEquals(EditorTool.TEXT, rule.runOnIdle { editor().tools.selected })
    val typed = model.session!!.state.value.index
    rule.runOnUiThread { editor().editor.requestFocus(); editor().editor.append("fine della pagina") }
    settle()
    tapPane(swap)
    assertPlace("the other place", right, editor())
    val pages = model.session!!.state.value.document.pages
    assertTrue(pages[typed].text.value.endsWith("fine della pagina"))
    assertFalse(pages[right.page].text.value.contains("fine della pagina"))
  }

  /** The answer is uncovered at the side and stays covered where one writes it again from memory. */
  @Test fun eachSideUncoversItsOwnTapes() = desk.run {
    start()
    val tape = PenStroke(id = "risposta", brush = Brush.TAPE, color = 0xff3068be.toInt(), width = 48f,
      points = InkPoints.Builder().apply { add(80f, 120f, 0); add(320f, 120f, 60) }.build())
    val note = model.store.save(NotebookDocument(info = NoteInfo(title = "Ripasso", folderId = NoteInfo.ROOT),
      pages = listOf(NotePage(text = PageText("Domanda"), strokes = listOf(tape)))))
    open(note); choose()
    rule.runOnIdle { pane()!!.study.revealAll() }; settle()
    fun check(stage: String) = rule.runOnIdle {
      assertTrue(stage, pane()!!.study.isRevealed("risposta"))
      assertFalse(stage, editor().study.isRevealed("risposta"))
    }
    check("uncovered")
    recreate(); settle()
    check("after a turn")
    resize(700); resize(1280)
    check("after a narrow window")
  }
}
