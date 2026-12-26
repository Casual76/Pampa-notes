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
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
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

  private fun list(session: NotebookSession, readingOnly: Boolean = false, fontScale: Float = 1f): () -> Boolean {
    var open by mutableStateOf(true)
    val media = NotebookMedia(app, NotebookStore(File(app.filesDir, "jumps")))
    rule.setContent {
      PampaTheme(EngineSettings()) {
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

  private fun onALowWindow(fontScale: Float) {
    val session = session(25)
    val open = list(session, fontScale = fontScale)
    field.performClick()
    rule.waitForIdle()
    // The keyboard comes up: whatever it leaves, down to almost nothing, the app goes on.
    for (left in listOf(360, 300, 240, 200, 170, 150, 130, 110, 90, 60, 20)) {
      room = left.dp
      rule.waitForIdle()
    }
    room = 160.dp
    rule.waitForIdle()
    shot("basso-$fontScale")
    val seen = field.assertIsDisplayed().getUnclippedBoundsInRoot()
    assertTrue("$seen", seen.height >= 20.dp && seen.bottom <= 160.dp)
    field.performTextInput("19")
    field.performImeAction()
    rule.waitForIdle()
    assertEquals(18, session.state.value.index)
    assertFalse(open())
  }

  @Test @Config(qualifiers = "it-w800dp-h360dp-land-xhdpi") fun onAPhoneOnItsSideTheKeyboardLeavesTheNumber() = onALowWindow(1f)

  @Test @Config(qualifiers = "it-w800dp-h360dp-land-xhdpi") fun andWithLargeLettersToo() = onALowWindow(2f)

  /** With little room, what is above the pages goes up with them: the pages keep the whole window. */
  @Test @Config(qualifiers = "it-w800dp-h360dp-land-xhdpi") fun onAPhoneOnItsSideThePagesAreSeen() {
    val session = session(25)
    val open = list(session)
    fun page(number: Int) = rule.onNode(hasContentDescription(app.getString(R.string.qn_page, number, 25), substring = true) and hasClickAction())
    shot("coricato")
    field.assertIsDisplayed()
    val add = rule.onNodeWithContentDescription(app.getString(R.string.qn_add_page))
    add.assertIsDisplayed()
    rule.onNode(hasScrollToIndexAction()).performTouchInput { swipe(Offset(centerX, 60f), Offset(centerX, -400f), 600) }
    rule.waitForIdle()
    rule.onAllNodesWithContentDescription(app.getString(R.string.qn_add_page)).fetchSemanticsNodes().let { nodes ->
      assertTrue(nodes.isEmpty() || nodes.single().boundsInRoot.isEmpty)
    }
    shot("coricato-scorso")
    val whole = rule.onAllNodes(hasContentDescription("Pagina", substring = true) and hasClickAction()).fetchSemanticsNodes().maxOf { it.boundsInRoot.height }
    assertTrue("$whole", whole >= 280f)
    rule.onNode(hasScrollToIndexAction()).performScrollToIndex(13)
    val page = page(14)
    val seen = page.assertIsDisplayed().getUnclippedBoundsInRoot()
    assertTrue("$seen", seen.top >= 0.dp && seen.bottom <= 360.dp)
    page.performClick()
    rule.waitForIdle()
    assertEquals(13, session.state.value.index)
    assertFalse(open())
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
