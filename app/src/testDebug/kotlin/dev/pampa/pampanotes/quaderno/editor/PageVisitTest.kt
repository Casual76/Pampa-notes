package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import android.graphics.Bitmap
import android.os.Looper
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalHost
import dev.antigravity.fluidengine.ui.fluid.LocalFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.ui.theme.PampaTheme
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w411dp-h860dp-xhdpi")
class PageVisitTest {
  @get:Rule val rule = createComposeRule()
  @get:Rule val folder = TemporaryFolder()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val store by lazy { NotebookStore(folder.newFolder()) }
  private val media by lazy { NotebookMedia(app, store) }
  private val thumbnails = PageThumbnails { _, _ -> Bitmap.createBitmap(64, 90, Bitmap.Config.ARGB_8888) }
  private lateinit var session: NotebookSession
  private val note get() = session.state.value.document
  private var visible by mutableStateOf(true)
  private var readingOnly by mutableStateOf(false)
  private val entered = CountDownLatch(1)
  private val resume = CountDownLatch(1)
  @Volatile private var hold = false

  private fun open(keyboard: Boolean = false) {
    // Hold the worker while it reads the first stroke, before any change
    // can be published. The assertions never depend on the speed of a copy.
    val ink = PenStroke(id = "s", brush = Brush.MONOLINE, points = InkPoints.Builder().apply {
      add(120f, 60f, 0)
      add(210f, 160f, 10)
    }.build())
    val delayed = object : AbstractList<PenStroke>() {
      override val size = 1
      override fun get(index: Int): PenStroke {
        if (hold && Looper.myLooper() != Looper.getMainLooper()) {
          entered.countDown()
          check(resume.await(20, TimeUnit.SECONDS))
        }
        check(index == 0)
        return ink
      }
    }
    val doc = store.save(NotebookDocument(info = NoteInfo(id = "grid"), paginated = true, pages = List(6) {
      NotePage(id = "q$it", text = PageText("Foglio $it"), strokes = if (it == 0) delayed else emptyList())
    }))
    session = NotebookSession(doc) { next, files -> store.save(next, files) }
    rule.setContent {
      if (keyboard) {
        val input = LocalInputModeManager.current
        SideEffect { input.requestInputMode(InputMode.Keyboard) }
      }
      PampaTheme(EngineSettings()) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        val state by session.state.collectAsState()
        CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
          Box(Modifier.fillMaxSize()) {
            PageList(state, session, visible, media, readingOnly, thumbnails = thumbnails,
              isOpen = { visible }, isReadingOnly = { readingOnly }) { visible = false }
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
    rule.waitForIdle()
  }

  private fun action(id: Int) = rule.onNodeWithContentDescription(app.getString(id))
  private fun page(number: Int) = rule.onNodeWithContentDescription(app.getString(R.string.qn_page, number, 6), substring = true)
  private fun confirm() = rule.onAllNodes(hasText(app.getString(R.string.qpage_delete)) and hasClickAction())

  private fun verify(count: Int) {
    rule.waitForIdle()
    assertTrue(runBlocking { withTimeout(12_000) { session.flush() } })
    assertEquals(count, note.pages.size)
    assertEquals(note, store.load(session.noteId))
  }

  private fun select() {
    open()
    action(R.string.qpage_select).performClick()
    page(3).performClick()
  }

  @Test fun leavingWhileSelectingCanStillOpenAnotherPageInReadingMode() {
    select()
    rule.runOnIdle { visible = false }
    rule.waitForIdle()
    rule.runOnIdle {
      readingOnly = true
      visible = true
    }
    page(3).performClick()
    verify(6)
    assertFalse(visible)
    assertEquals("q2", session.state.value.page.id)
  }

  @Test fun aDeleteConfirmationEndsWithTheVisit() = interruptDelete { visible = false }

  @Test fun aDeleteConfirmationCannotSurviveAChangeToReadOnly() = interruptDelete { readingOnly = true }

  @Test fun losingOneSelectedPageCannotConfirmDeletionOfTheRest() = interruptDelete(5) {
    assertTrue(session.removePages(setOf("q2")))
  }

  private fun interruptDelete(count: Int = 6, interrupt: () -> Unit) {
    select()
    action(R.string.qpage_delete).performClick()
    val oldClick = checkNotNull(confirm().onLast().fetchSemanticsNode().config[SemanticsActions.OnClick].action)
    rule.runOnIdle(interrupt)
    rule.waitForIdle()
    confirm().assertCountEquals(0)
    // An input event could already have been delivered to the outgoing button.
    rule.runOnIdle { oldClick() }
    verify(count)
    assertEquals("q0", note.pages.first().id)
  }

  @Test fun aLateBookmarkDoesNotMarkADifferentSheetAfterReorder() {
    open()
    val mark = checkNotNull(action(R.string.qlottoe_page_bookmark_add).fetchSemanticsNode()
      .config[SemanticsActions.OnClick].action)
    rule.runOnIdle {
      assertTrue(session.movePages(setOf("q0"), 4))
      mark()
    }
    verify(6)
    assertFalse(note.pages.first { it.id == "q1" }.isBookmarked)
  }

  @Test fun duplicateLeavesTheFirstCopyOpen() {
    select()
    action(R.string.qpage_duplicate).performClick()
    rule.waitUntil(20_000) { ShadowLooper.idleMainLooper(); !visible }
    verify(8)
    val book = session.state.value
    assertEquals(1, book.index)
    assertEquals("Foglio 0", book.page.text.value)
    assertNotEquals("q0", book.page.id)
    assertEquals("Foglio 2", note.pages[4].text.value)
    session.undo()
    verify(6)
    session.redo()
    verify(8)
    assertEquals(book.page.id, session.state.value.page.id)
  }

  @Test fun changingTheSelectionRetiresThePendingCopy() {
    select()
    try {
      hold = true
      action(R.string.qpage_duplicate).performClick()
      assertTrue(entered.await(8, TimeUnit.SECONDS))
      action(R.string.qpage_duplicate).assertIsNotEnabled()
      page(4).performClick()
      page(4).assertIsOn()
      action(R.string.qpage_duplicate).assertIsEnabled()
    } finally { resume.countDown() }
    verify(6)
  }

  @Test fun aNewVisitCannotInheritAnUnfinishedCopy() {
    select()
    try {
      hold = true
      action(R.string.qpage_duplicate).performClick()
      assertTrue(entered.await(8, TimeUnit.SECONDS))
      rule.runOnIdle { visible = false }
      rule.waitForIdle()
      rule.runOnIdle { visible = true }
      action(R.string.qlottoe_page_duplicate_current).assertIsEnabled()
    } finally { resume.countDown() }
    verify(6)
  }

  // D47 · A command acts on what it was drawn for, or not at all.

  private val original = List(6) { "q$it" }
  private val ids get() = note.pages.map { it.id }
  private fun SemanticsNodeInteraction.late() = checkNotNull(fetchSemanticsNode().config[SemanticsActions.OnClick].action)
  private fun drain() = repeat(30) { Thread.sleep(8); ShadowLooper.idleMainLooper(); rule.waitForIdle() }

  /** The worker holds the copy or the rotation; [change] lands before any frame; then the worker finishes. */
  private fun beforeAFrame(command: Int, change: () -> Unit) {
    try {
      hold = true
      action(command).performClick()
      assertTrue(entered.await(8, TimeUnit.SECONDS))
      rule.waitForIdle()
      rule.mainClock.autoAdvance = false
      rule.runOnUiThread(change)
      resume.countDown()
      repeat(30) { Thread.sleep(8); ShadowLooper.idleMainLooper() }
    } finally {
      resume.countDown()
      rule.mainClock.autoAdvance = true
    }
    drain()
    verify(6)
  }

  @Test fun aPendingCopyStopsWhenTheSheetClosesBeforeAFrame() {
    select()
    beforeAFrame(R.string.qpage_duplicate) { visible = false }
    assertEquals(original, ids)
  }

  @Test fun aPendingCopyStopsWhenTheNoteLocksBeforeAFrame() {
    select()
    beforeAFrame(R.string.qpage_duplicate) { readingOnly = true }
    assertEquals(original, ids)
  }

  @Test fun aPendingCopyStopsWhenTheSheetClosesAndReopensBeforeAFrame() {
    select()
    beforeAFrame(R.string.qpage_duplicate) { visible = false; visible = true }
    assertEquals(original, ids)
    action(R.string.qlottoe_page_duplicate_current).assertIsEnabled()
  }

  @Test fun aPendingRotationStopsWhenTheNoteLocksBeforeAFrame() {
    open()
    val width = note.pages[0].width
    beforeAFrame(R.string.qlottoe_page_rotate) { readingOnly = true }
    assertEquals(width, note.pages[0].width)
  }

  @Test fun aDeleteConfirmationCannotOutliveALockBeforeAFrame() {
    select()
    action(R.string.qpage_delete).performClick()
    val delete = confirm().onLast().late()
    rule.runOnIdle { readingOnly = true; delete() }
    verify(6)
  }

  @Test fun aSelectionCopyDoesNothingOnceTheSelectionEnds() {
    select()
    val copy = action(R.string.qpage_duplicate).late()
    val done = action(R.string.qpage_done).late()
    rule.runOnIdle { done(); copy() }
    drain()
    verify(6)
    // Also when the bar has redrawn itself for the open page, on the same glass.
    action(R.string.qpage_select).performClick()
    val again = action(R.string.qpage_duplicate).late()
    action(R.string.qpage_done).performClick()
    action(R.string.qlottoe_page_duplicate_current).assertExists()
    rule.runOnIdle { again() }
    drain()
    verify(6)
    assertEquals(original, ids)
  }

  @Test fun aMoveToTheEndIgnoresAPageChosenMeanwhile() {
    select()
    val fourth = page(4).late()
    action(R.string.qpage_move).performClick()
    val atEnd = rule.onNodeWithText(app.getString(R.string.qpage_at_end)).late()
    rule.runOnIdle { fourth(); atEnd() }
    verify(6)
    assertEquals(original, ids)
  }

  @Test fun deselectingDuringADragRetiresIt() = dragWhile { page(3).late() }

  @Test fun finishingTheSelectionDuringADragRetiresIt() = dragWhile { action(R.string.qpage_done).late() }

  /** Page 1 is chosen with page 3, and lifted over page 5 when [change] arrives. */
  private fun dragWhile(change: () -> () -> Boolean) {
    select()
    val from = page(1).fetchSemanticsNode().boundsInRoot.center
    val over = page(5).fetchSemanticsNode().boundsInRoot.center
    val late = change()
    try {
      rule.mainClock.autoAdvance = false
      rule.onRoot().performTouchInput { down(from); advanceEventTime(700); moveBy(Offset(0.1f, 0.1f)) }
      rule.mainClock.advanceTimeBy(720)
      rule.onRoot().performTouchInput { moveTo(over, 50) }
      rule.mainClock.advanceTimeBy(64)
      rule.runOnUiThread { late() }
      ShadowLooper.idleMainLooper()
      rule.mainClock.advanceTimeBy(64)
      rule.onRoot().performTouchInput { up() }
    } finally { rule.mainClock.autoAdvance = true }
    verify(6)
    assertEquals(original, ids)
  }

  @Test fun aTalkBackMoveDrawnBeforeSelectingIsRetired() {
    open()
    val later = page(2).fetchSemanticsNode().config[SemanticsActions.CustomActions]
      .single { it.label == app.getString(R.string.qpage_move_later) }.action
    action(R.string.qpage_select).performClick()
    page(3).performClick()
    rule.runOnIdle { later() }
    verify(6)
    assertEquals(original, ids)
  }

  @Test fun closingAndReopeningInOneTurnLeavesTheGridWorking() {
    open()
    val first = page(1).late()
    rule.runOnIdle { first(); assertFalse(visible); visible = true }
    rule.waitForIdle()
    page(3).performClick()
    verify(6)
    assertEquals("q2", session.state.value.page.id)
    assertFalse(visible)
  }

  @Test fun choosingAndUnchoosingAPageRetiresTheDeleteConfirmation() {
    select()
    val fourth = page(4).late()
    action(R.string.qpage_delete).performClick()
    val delete = confirm().onLast().late()
    rule.runOnIdle { fourth(); fourth(); delete() }
    verify(6)
    assertEquals(original, ids)
  }

  @Test fun changingAndRestoringTheSelectionInOneFrameRetiresTheConfirmation() {
    select()
    val fourth = page(4).late()
    action(R.string.qpage_delete).performClick()
    val delete = confirm().onLast().late()
    rule.runOnIdle { fourth(); fourth() }
    rule.waitForIdle()
    confirm().assertCountEquals(0)
    rule.runOnIdle { delete() }
    verify(6)
    assertEquals(original, ids)
    assertEquals("s", note.pages.first().strokes.single().id)
    assertFalse(session.state.value.canUndo)
  }

  @Test fun aMoveDestinationDoesNotReturnWhenTheLastChangeWasReversed() {
    select()
    val third = page(3).late()
    action(R.string.qpage_move).performClick()
    val end = rule.onNodeWithText(app.getString(R.string.qpage_at_end))
    val move = end.late()
    rule.runOnIdle { third(); third() }
    rule.waitForIdle()
    end.assertDoesNotExist()
    rule.runOnIdle { move() }
    verify(6)
    assertEquals(original, ids)
  }

  @Test fun aFingerAlreadyOnDuplicateCannotAddAnotherPageToTheCopies() {
    select()
    val fourth = page(4).late()
    val button = action(R.string.qpage_duplicate).fetchSemanticsNode().boundsInRoot.center
    rule.onRoot().performTouchInput { down(button) }
    rule.runOnIdle { fourth() }
    rule.onAllNodes(isOn()).assertCountEquals(3)
    rule.onRoot().performTouchInput { up() }
    drain()
    verify(6)
    assertEquals(original, ids)
    assertFalse(session.state.value.canUndo)
  }

  @Test fun aRotationDrawnForThePreviousVisitCannotTurnThePageJustOpened() {
    open()
    val rotate = action(R.string.qlottoe_page_rotate).late()
    val go = page(3).late()
    rule.runOnIdle { go(); visible = true }
    rule.waitForIdle()
    rule.runOnIdle { rotate() }
    drain()
    verify(6)
    assertEquals("q2", session.state.value.page.id)
    assertFalse(session.state.value.canUndo)
  }

  @Test fun aPageCommandCannotRunBehindTheFormatChooser() {
    open()
    val next = page(2).fetchSemanticsNode().config[SemanticsActions.CustomActions]
      .single { it.label == app.getString(R.string.qpage_move_later) }.action
    action(R.string.qn_add_page).performClick()
    val same = rule.onNodeWithText(app.getString(R.string.qpage_same))
    val insert = same.late()
    rule.runOnIdle { next() }
    rule.runOnIdle { visible = false; visible = true }
    rule.waitForIdle()
    same.assertDoesNotExist()
    rule.runOnIdle { insert() }
    verify(6)
    assertEquals(original, ids)
    assertFalse(session.state.value.canUndo)
  }

  @Test fun aPendingCopyAlsoStopsWhenReadOnlyIsAppliedAsASnapshot() {
    select()
    beforeAFrame(R.string.qpage_duplicate) { Snapshot.withMutableSnapshot { readingOnly = true } }
    assertEquals(original, ids)
    assertFalse(session.state.value.canUndo)
  }

  @Test fun leavingAndReturningToTheSamePageBeforeAFrameDoesNotReviveDelete() {
    select()
    action(R.string.qpage_delete).performClick()
    val delete = confirm().onLast().late()
    rule.runOnIdle {
      session.showPage(2)
      session.showPage(0)
      delete()
    }
    verify(6)
    assertEquals(original, ids)
    assertEquals("s", note.pages.first().strokes.single().id)
    assertFalse(session.state.value.canUndo)
    confirm().assertCountEquals(0)
  }

  @Test fun anOldCopyCannotBeDeliveredAfterRotationAndUndo() {
    open()
    val copy = action(R.string.qlottoe_page_duplicate_current).late()
    val before = note.pages
    action(R.string.qlottoe_page_rotate).performClick()
    rule.waitUntil(10_000) {
      ShadowLooper.idleMainLooper()
      before.first().width != note.pages.first().width
    }
    rule.runOnIdle { session.undo() }
    rule.waitForIdle()
    assertEquals(before, note.pages)
    rule.runOnIdle { copy() }
    drain()
    verify(6)
    assertEquals(before, note.pages)
    assertTrue(session.state.value.canRedo)
  }

  @Test fun switchingBackDuringAPendingCopyDoesNotPublishIt() {
    select()
    beforeAFrame(R.string.qpage_duplicate) {
      session.showPage(3)
      session.showPage(0)
    }
    assertEquals(original, ids)
    assertFalse(session.state.value.canUndo)
  }

  @Test fun aPressOnSelectCannotFollowTheUserToAnotherPage() {
    open()
    val button = action(R.string.qpage_select).fetchSemanticsNode().boundsInRoot.center
    rule.onRoot().performTouchInput { down(button) }
    rule.runOnIdle { session.showPage(3) }
    rule.waitForIdle()
    rule.onRoot().performTouchInput { up() }
    rule.onAllNodes(isOn()).assertCountEquals(0)
    assertEquals(3, session.state.value.index)
    assertFalse(session.state.value.canUndo)
  }

  @Test fun enterCanUndoThePreviousBookmarkOrSelectionWithoutTabbingAgain() {
    open(keyboard = true)
    fun press(id: Int) = action(id).assertIsFocused().performKeyInput { pressKey(Key.Enter) }
    action(R.string.qlottoe_page_bookmark_add).performSemanticsAction(SemanticsActions.RequestFocus)
    press(R.string.qlottoe_page_bookmark_add)
    verify(6)
    assertTrue(note.pages.first().isBookmarked)
    press(R.string.qlottoe_page_bookmark_remove)
    verify(6)
    assertFalse(note.pages.first().isBookmarked)
    action(R.string.qpage_select).performSemanticsAction(SemanticsActions.RequestFocus)
    press(R.string.qpage_select)
    press(R.string.qpage_done)
    action(R.string.qpage_select).assertIsFocused()
  }
}
