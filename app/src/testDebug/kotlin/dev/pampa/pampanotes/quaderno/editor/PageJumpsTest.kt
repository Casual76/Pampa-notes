package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import android.view.accessibility.AccessibilityManager
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalHost
import dev.antigravity.fluidengine.ui.fluid.LocalFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.QuadernoApp
import dev.pampa.pampanotes.quaderno.QuadernoViewModel
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.ui.theme.PampaTheme
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

/** Lotto DA · «Page 214», says the teacher: one gets there by its number, and from any long jump one comes back. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w411dp-h860dp-xhdpi")
class PageJumpsTest {
  @get:Rule val rule = createComposeRule()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private fun handout(pages: Int) = NotebookDocument(info = NoteInfo(title = "Dispensa"), paginated = true, pages = List(pages) { NotePage(id = "p$it") })
  private fun session(pages: Int) = NotebookSession(handout(pages)) { next, _ -> next.copy(revision = next.revision + 1) }

  @Test fun oneGoesBackToWhereTheWorkWasAndNotToTheLastPlaceLookedAt() {
    val session = session(30)
    val back = WayBack()
    fun jump(to: Int) {
      back.jumped(session.state.value, to)
      session.showPage(to)
      back.reached(session.state.value.page.id)
    }
    session.showPage(20)
    jump(18)
    assertNull("two pages are turned", back.place(session.state.value))
    session.showPage(20)
    jump(3)
    assertEquals(20, back.place(session.state.value))
    jump(12)
    assertEquals("still looking", 20, back.place(session.state.value))
    // Somebody writes here: this is now where the work is.
    session.edit(session.state.value.page.copy(text = PageText("Teorema")))
    assertEquals(20, back.place(session.state.value))
    jump(28)
    assertEquals(12, back.place(session.state.value))
    jump(12)
    assertNull("back", back.place(session.state.value))
    // Moved in the meantime, it is found where it is now.
    jump(0)
    session.movePages(setOf("p12"), 20)
    assertEquals(session.state.value.document.pages.indexOfFirst { it.id == "p12" }, back.place(session.state.value))
    jump(back.place(session.state.value)!!)
    assertNull(back.place(session.state.value))
    // Or thrown away.
    jump(0)
    val at = back.place(session.state.value)!!
    assertEquals("p12", session.state.value.document.pages[at].id)
    session.showPage(at)
    session.removePages(setOf("p12"))
    assertNull(back.place(session.state.value))
  }

  /** What is left of the window over the keyboard. */
  private var room by mutableStateOf(Dp.Unspecified)
  private lateinit var keyboard: InputModeManager

  private fun list(session: NotebookSession, readingOnly: Boolean = false, fontScale: Float = 1f): () -> Boolean {
    var open by mutableStateOf(true)
    val media = NotebookMedia(app, NotebookStore(File(app.filesDir, "jumps")))
    rule.setContent {
      PampaTheme(EngineSettings()) {
        keyboard = LocalInputModeManager.current
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(LocalFluidGlassModalHostState provides host, LocalDensity provides Density(LocalDensity.current.density, fontScale)) {
          Box(Modifier.fillMaxWidth().then(if (room.isSpecified) Modifier.height(room) else Modifier.fillMaxHeight())) {
            val state by session.state.collectAsState()
            PageList(state, session, open, media, readingOnly) { open = false }
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
    rule.waitForIdle()
    return { open }
  }

  private val field get() = rule.onNode(hasSetTextAction() and (hasTestTag("qpage:goto") or hasAnyAncestor(hasTestTag("qpage:goto"))))
  private val refusal get() = rule.onAllNodesWithText(app.getString(R.string.qlottoda_range, 25), substring = true).fetchSemanticsNodes().size

  @Test fun aNumberOpensThatPageAndOneWhichDoesNotExistIsSaid() {
    val session = session(25)
    val open = list(session)
    field.performTextInput("0")
    field.performImeAction()
    rule.waitForIdle()
    assertTrue(open() && refusal > 0)
    rule.onNodeWithTag("qpage:goto").assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Error))
    field.performTextReplacement("26")
    rule.waitForIdle()
    assertEquals("a new number is not wrong yet", 0, refusal)
    field.performImeAction()
    rule.waitForIdle()
    assertTrue(open() && refusal > 0)
    assertEquals(0, session.state.value.index)
    field.performTextReplacement("pag. 19")
    field.performImeAction()
    rule.waitForIdle()
    assertEquals(18, session.state.value.index)
    assertFalse(open())
  }

  @Test fun whoeverOnlyReadsGoesThereToo() {
    val session = session(11)
    val open = list(session, readingOnly = true)
    field.performTextInput("11")
    field.performImeAction()
    rule.waitForIdle()
    assertEquals(10, session.state.value.index)
    assertFalse(open())
  }

  /** Only for whoever wants to look at them: QUADERNO_SHOTS is a folder. */
  private fun shot(name: String) {
    val folder = System.getenv("QUADERNO_SHOTS") ?: return
    rule.runOnUiThread {
      val view = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).single().window.decorView
      val picture = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
      view.draw(Canvas(picture))
      File(folder).apply { mkdirs() }.resolve("$name.png").outputStream().use { picture.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
  }

  private val grid get() = rule.onNode(hasScrollToIndexAction())
  private fun page(number: Int) = hasContentDescription(app.getString(R.string.qn_page, number, 25), substring = true) and hasClickAction()
  /** How much of it is seen, in dp. */
  private fun seen(what: SemanticsMatcher) = rule.onAllNodes(what).fetchSemanticsNodes().maxOfOrNull { it.boundsInRoot.height / it.layoutInfo.density.density } ?: 0f
  private val tools get() = seen(hasContentDescription(app.getString(R.string.qn_add_page)))
  private val number get() = seen(hasSetTextAction())

  /** The keyboard comes up under the finger that touched the number: whatever it leaves, down to nothing, the app goes on. */
  private fun writing(fontScale: Float, steps: List<Int>) {
    val session = session(25)
    val open = list(session, fontScale = fontScale)
    field.performClick()
    rule.waitForIdle()
    for (left in steps + 160) {
      room = left.dp
      rule.waitForIdle()
    }
    shot("basso-$fontScale-${steps.size}")
    assertTrue("$number", number >= 40f)
    field.performTextInput("0")
    field.performImeAction()
    rule.waitForIdle()
    val refused = seen(hasText(app.getString(R.string.qlottoda_range, 25)))
    assertTrue("the reason is said where it is read: $refused", refused >= 12f)
    field.performTextReplacement("19")
    rule.waitForIdle()
    assertTrue("$number", number >= 40f)
    field.performImeAction()
    rule.waitForIdle()
    assertEquals(18, session.state.value.index)
    assertFalse(open())
  }
  private val rising = listOf(360, 300, 240, 200, 170, 150, 130, 110, 90, 60, 20)

  @Test @Config(qualifiers = "it-w800dp-h360dp-land-xhdpi") fun onAPhoneOnItsSideTheKeyboardLeavesTheNumber() = writing(1f, rising)
  @Test @Config(qualifiers = "it-w800dp-h360dp-land-xhdpi") fun andWithLargeLettersToo() = writing(2f, rising)
  @Test fun alsoWhenItComesUpAllAtOnce() = writing(1f, emptyList())
  @Test fun andAllAtOnceWithLargeLetters() = writing(2f, emptyList())

  /** What is above the pages goes up with them, and they take the whole window. It is back at the first page. */
  @Test @Config(qualifiers = "it-w800dp-h360dp-land-xhdpi") fun onAPhoneOnItsSideThePagesAreSeen() {
    val session = session(25)
    val open = list(session)
    shot("coricato")
    assertTrue(tools > 40f && number > 30f && seen(page(1)) > 80f)
    grid.performTouchInput { swipe(Offset(centerX, 200f), Offset(centerX, -400f), 600) }
    rule.waitForIdle()
    shot("coricato-scorso")
    assertEquals(0f, tools, 0f)
    assertTrue(seen(hasContentDescription("Pagina", substring = true) and hasClickAction()) >= 120f)
    for (again in 1..12) if (tools < 40f) {
      grid.performTouchInput { swipe(Offset(centerX, 100f), Offset(centerX, 260f), 400) }
      rule.waitForIdle()
    }
    assertTrue("$tools", open() && tools > 40f && number > 30f)
    grid.performScrollToIndex(13)
    rule.onNode(page(14)).assertIsDisplayed().performClick()
    rule.waitForIdle()
    assertEquals(13, session.state.value.index)
    assertFalse(open())
  }

  @Test @Config(qualifiers = "it-w800dp-h360dp-land-xhdpi") fun theLastPageIsSeenAsTheListOpensThere() {
    val session = session(25)
    session.showPage(24)
    list(session)
    assertTrue("${seen(page(25))}", seen(page(25)) > 80f && tools > 40f && number > 30f)
  }

  @Test @Config(qualifiers = "it-w800dp-h360dp-land-xhdpi") fun theKeysGoToTheEndsAndSkipNothing() {
    list(session(25))
    fun press(key: Key) { rule.onRoot().performKeyInput { pressKey(key) }; rule.waitForIdle() }
    val before = seen(page(1))
    press(Key.PageDown)
    assertTrue("the second row is not skipped", before > 80f && seen(page(6)) > 80f)
    press(Key.MoveEnd)
    assertTrue("${seen(page(25))}", seen(page(25)) > 120f && tools == 0f)
    press(Key.MoveHome)
    assertTrue(seen(page(1)) > 80f && tools > 40f && number > 30f)
    repeat(4) { press(Key.PageDown) }
    assertEquals(0f, tools, 0f)
    repeat(9) { press(Key.PageUp) }
    assertTrue(seen(page(1)) > 80f && tools > 40f)
  }

  @Test @Config(qualifiers = "it-w800dp-h360dp-land-xhdpi") fun aPageIsCarriedToTheEndByHoldingItAtTheEdge() {
    val session = session(25)
    list(session)
    rule.onNode(page(1)).performTouchInput {
      down(center)
      advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
      // Down to what is seen of the grid, and still there.
      repeat(20) { moveBy(Offset(0f, 5f), delayMillis = 4) }
      advanceEventTime(4_000)
      up()
    }
    rule.waitForIdle()
    val at = session.state.value.document.pages.indexOfFirst { it.id == "p0" }
    assertTrue("$at", at >= 15)
  }

  @Test @Config(qualifiers = "it-w800dp-h360dp-land-xhdpi") fun choosingPagesAndEndingLeavesTheButtonsInSight() {
    list(session(25))
    grid.performTouchInput { swipe(Offset(centerX, 200f), Offset(centerX, -400f), 600) }
    rule.waitForIdle()
    assertEquals(0f, tools, 0f)
    rule.onNode(page(8)).performTouchInput { longClick() }
    rule.waitForIdle()
    rule.onNodeWithContentDescription(app.getString(R.string.qpage_done)).assertIsDisplayed().performClick()
    rule.waitForIdle()
    assertTrue(tools > 40f && number > 30f)
  }

  /** Not even a row left for the pages: a finger beside the buttons finds them all the same. */
  @Test @Config(qualifiers = "it-w800dp-h360dp-land-xhdpi") fun withNoRoomAtAllAFingerFindsThePages() {
    room = 230.dp
    val session = session(25)
    val open = list(session, fontScale = 2f)
    val pages = hasContentDescription("Pagina", substring = true) and hasClickAction()
    assertTrue("${seen(pages)}", tools > 40f && seen(pages) < 20f)
    // Beside the buttons: one that is pressed keeps its finger, as everywhere.
    val add = rule.onNodeWithContentDescription(app.getString(R.string.qn_add_page)).fetchSemanticsNode().boundsInRoot
    rule.onRoot().performTouchInput { swipe(Offset(add.left - 60f, add.center.y), Offset(add.left - 60f, add.center.y - 500f), 600) }
    rule.waitForIdle()
    assertTrue("${seen(pages)}", seen(pages) > 70f && tools == 0f)
    // Up and down among them, and back at the first one: they are still what is seen, not the buttons.
    for (way in listOf(-150f, -150f, 150f, 150f, 150f)) {
      grid.performTouchInput { swipe(center, center + Offset(0f, way), 300) }
      rule.waitForIdle()
      if (seen(page(1)) > 40f) break
    }
    assertTrue("${seen(pages)}", open() && seen(pages) > 60f)
    // Thrown there, or by the keys: the same.
    fun press(key: Key) { rule.onRoot().performKeyInput { pressKey(key) }; rule.waitForIdle() }
    val ways = listOf<() -> Unit>({ grid.performTouchInput { swipe(topCenter, topCenter + Offset(0f, 600f), 60) } }, { press(Key.MoveHome) }, { repeat(9) { if (seen(page(1)) < 60f) press(Key.PageUp) } })
    for ((i, way) in ways.withIndex()) {
      grid.performScrollToIndex(10)
      rule.waitForIdle()
      way()
      rule.waitForIdle()
      assertTrue("$i ${seen(page(1))}", open() && seen(page(1)) > 60f)
    }
    // The last rest of the way, and then once more.
    press(Key.PageUp); press(Key.PageUp)
    assertTrue("asked again, they come", tools > 40f)
  }

  private fun away(by: Float = 400f) {
    grid.performTouchInput { swipe(Offset(centerX, 200f), Offset(centerX, 200f - by), 600) }
    rule.waitForIdle()
    assertEquals(0f, tools, 0f)
  }

  /** TalkBack goes back to the first page without a finger: what stands over the pages comes back by itself. */
  @Test @Config(qualifiers = "it-w800dp-h360dp-land-xhdpi") fun whoeverListensFindsTheButtonsAgain() {
    val listening = shadowOf(app.getSystemService(AccessibilityManager::class.java))
    list(session(25))
    away()
    grid.performScrollToIndex(24)
    grid.performScrollToIndex(0)
    rule.waitForIdle()
    assertEquals("for whoever sees, they stay where they were left", 0f, tools, 0f)
    listening.setTouchExplorationEnabled(true)
    grid.performScrollToIndex(24)
    grid.performScrollToIndex(0)
    rule.waitForIdle()
    assertTrue(tools > 40f && number > 30f)
  }

  @Test @Config(qualifiers = "it-w800dp-h360dp-land-xhdpi") fun aPageIsCarriedBackToTheFirstPlace() {
    val session = session(25)
    list(session)
    away()
    grid.performScrollToIndex(15)
    rule.waitForIdle()
    rule.onNode(page(18)).performTouchInput {
      down(center)
      advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
      repeat(60) { moveBy(Offset(-if (it < 48) 6f else 0f, -4f), delayMillis = 4) }
      advanceEventTime(5_000)
      up()
    }
    rule.waitForIdle()
    val at = session.state.value.document.pages.indexOfFirst { it.id == "p17" }
    assertTrue("$at", at in 0..4)
  }

  @Test @Config(qualifiers = "it-w800dp-h360dp-land-xhdpi") fun aPageIsCarriedAlsoInAGridLowerThanTwoEdges() {
    val session = session(25)
    list(session, fontScale = 2f)
    val height = seen(hasScrollToIndexAction())
    assertTrue("$height", height in 20f..90f)
    rule.onNode(page(1)).performTouchInput {
      down(Offset(centerX, 20f))
      advanceEventTime(viewConfiguration.longPressTimeoutMillis + 100)
      repeat(((height * 2 - 30) / 5).toInt()) { moveBy(Offset(0f, 5f), delayMillis = 4) }
      advanceEventTime(6_000)
      up()
    }
    rule.waitForIdle()
    val at = session.state.value.document.pages.indexOfFirst { it.id == "p0" }
    assertTrue("$at", at >= 10)
  }

  @Test @Config(qualifiers = "it-w800dp-h360dp-land-xhdpi") fun aButtonGoneUpIsNotPressedUnseen() {
    val session = session(25)
    list(session)
    val before = rule.onNodeWithContentDescription(app.getString(R.string.qlottoe_page_insert_before))
    // With a finger as the last thing used, buttons do not take the focus.
    rule.runOnUiThread { assertTrue(keyboard.requestInputMode(InputMode.Keyboard)) }
    for (key in listOf(Key.Tab, Key.Enter, Key.Spacebar)) {
      before.performSemanticsAction(SemanticsActions.RequestFocus)
      rule.waitForIdle()
      before.assertIsFocused()
      away()
      rule.onRoot().performKeyInput { pressKey(key) }
      rule.waitForIdle()
      assertTrue("$key", tools > 40f)
      assertEquals("$key", 25, session.state.value.document.pages.size)
    }
    // A number refused after it went away says why where it is seen.
    field.performTextInput("0")
    rule.waitForIdle()
    away()
    field.performImeAction()
    rule.waitForIdle()
    assertTrue(number > 30f && seen(hasText(app.getString(R.string.qlottoda_range, 25))) > 12f)
  }

  /** Slides are low: with the buttons gone up they end before the window does, and the sheet stays where it is. */
  @Test @Config(qualifiers = "it-w800dp-h360dp-land-xhdpi") fun theSheetDoesNotGoDownUnderTheFinger() {
    val slides = NotebookDocument(info = NoteInfo(title = "Lucidi"), paginated = true, pages = List(11) { NotePage(id = "p$it", width = 1600f, height = 900f) })
    list(NotebookSession(slides) { next, _ -> next.copy(revision = next.revision + 1) })
    val title = rule.onNodeWithText(app.getString(R.string.qn_pages))
    val before = title.getUnclippedBoundsInRoot().top
    grid.performTouchInput { swipe(Offset(centerX, 150f), Offset(centerX, -250f), 600) }
    rule.waitForIdle()
    assertTrue(tools == 0f)
    assertEquals(before.value, title.getUnclippedBoundsInRoot().top.value, 1f)
    fun press(key: Key) { rule.onRoot().performKeyInput { pressKey(key) }; rule.waitForIdle() }
    // They are all in sight once the buttons are away: no key brings the buttons back over them, but the ones that go up.
    val last = hasContentDescription(app.getString(R.string.qn_page, 11, 11), substring = true) and hasClickAction()
    for (listening in listOf(false, true)) {
      shadowOf(app.getSystemService(AccessibilityManager::class.java)).setTouchExplorationEnabled(listening)
      for (key in listOf(Key.PageUp, Key.PageDown, Key.MoveHome, Key.MoveEnd, Key.PageUp)) {
        press(key)
        val up = key == Key.PageUp || key == Key.MoveHome
        assertEquals("$key $listening", up, tools > 40f)
        if (!up) assertTrue("$key $listening ${seen(last)}", seen(last) > 40f)
      }
    }
  }

  @Test fun whenTheWindowGrowsAgainEverythingIsBack() {
    room = 330.dp
    list(session(25))
    grid.performTouchInput { swipe(Offset(centerX, 100f), Offset(centerX, -300f), 600) }
    rule.waitForIdle()
    assertEquals(0f, tools, 0f)
    room = Dp.Unspecified
    rule.waitForIdle()
    assertTrue(tools > 40f && number > 30f)
  }

  @Test fun whatIsAwayStaysAwayWhenItsHeightChanges() {
    val over = OverPages()
    fun up(by: Float) = over.scrolling.onPreScroll(Offset(0f, -by), NestedScrollSource.UserInput).y
    over.measured(280, true, true); over.needed(true)
    assertEquals(-100f, up(100f), 0f)
    over.hide()
    over.measured(160, true, true)
    assertEquals(160f, over.hidden, 0f)
    assertEquals("nothing is given back to who goes up", 0f, up(10f), 0f)
    over.measured(200, true, true)
    assertEquals(200f, over.hidden, 0f)
    over.show(); up(150f)
    over.measured(120, true, true)
    assertEquals(120f, over.hidden, 0f)
    over.measured(120, false, true)
    assertEquals(0f, over.hidden, 0f)
  }

  /** Where there is room nothing moves, large letters or not. */
  @Test fun standingUpNothingGoesAway() {
    list(session(25), fontScale = 2f)
    grid.performTouchInput { swipe(Offset(centerX, bottom - 40f), Offset(centerX, top + 40f), 600) }
    rule.waitForIdle()
    assertTrue(tools > 40f && number > 50f && seen(page(1)) < 60f)
  }

  @Test fun aShortNoteIsAsItWas() {
    list(session(10))
    rule.onAllNodesWithTag("qpage:goto").assertCountEquals(0)
  }

  @Test fun theWayBackIsBesideTheNumberOfThePageUntilItIsTaken() = backAndForth {
    rule.onNodeWithContentDescription(app.getString(R.string.qlottoda_back_page, 3)).performClick()
  }

  /** Where there is room it says it in words, and once. */
  @Test @Config(qualifiers = "it-w800dp-h1280dp-mdpi") fun onATabletItIsWritten() = backAndForth {
    rule.onNodeWithTag("qpage:back").assert(hasText(app.getString(R.string.qlottoda_back, 3)))
      .assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ContentDescription)).performClick()
  }

  private fun backAndForth(back: () -> Unit) {
    lateinit var model: QuadernoViewModel
    rule.runOnUiThread { model = QuadernoViewModel(app, SavedStateHandle()) }
    rule.setContent { QuadernoApp(model) }
    fun settle() {
      rule.waitUntil(20_000L) { ShadowLooper.idleMainLooper(); !model.busy }
      rule.waitForIdle()
    }
    settle()
    val note = model.store.save(handout(25))
    rule.runOnIdle { model.open(note.info.id) }
    settle()
    val session = model.session!!
    fun go(number: Int) {
      rule.onNode(hasText(app.getString(R.string.qn_page, session.state.value.index + 1, 25)) and hasClickAction()).performClick()
      settle()
      field.performTextInput("$number")
      field.performImeAction()
      settle()
      assertEquals(number - 1, session.state.value.index)
    }
    rule.onAllNodesWithTag("qpage:back").assertCountEquals(0)
    go(3)
    rule.onAllNodesWithTag("qpage:back").assertCountEquals(0)
    go(21)
    rule.onNodeWithTag("qpage:back").assertIsDisplayed().assertHasClickAction()
    back()
    settle()
    assertEquals(2, session.state.value.index)
    rule.onAllNodesWithTag("qpage:back").assertCountEquals(0)
  }
}
