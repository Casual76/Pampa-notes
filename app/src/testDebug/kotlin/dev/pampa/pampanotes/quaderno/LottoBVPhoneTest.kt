package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.core.graphics.Insets
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.SavedStateHandle
import androidx.test.core.app.ApplicationProvider
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalHost
import dev.antigravity.fluidengine.ui.fluid.FluidTextField
import dev.antigravity.fluidengine.ui.fluid.LocalFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import dev.pampa.pampanotes.quaderno.editor.OutlineSheet
import dev.pampa.pampanotes.quaderno.editor.PlaybackBar
import dev.pampa.pampanotes.quaderno.editor.WritingSheet
import dev.pampa.pampanotes.quaderno.editor.playbackFitsOneRow
import dev.pampa.pampanotes.quaderno.playback.NotebookPlayer
import dev.pampa.pampanotes.quaderno.playback.Playback
import dev.pampa.pampanotes.ui.theme.PampaTheme
import io.mockk.mockk
import io.mockk.verify
import java.io.File
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowLooper

private const val PORTRAIT = "it-w360dp-h740dp-mdpi"
private const val LANDSCAPE = "it-w740dp-h360dp-land-mdpi"

/** Lotto BV · On a phone: with a finger, in landscape and with the keyboard open there is always a sheet to write on. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
// Without shaders the glass can be drawn in a picture too.
@Config(sdk = [32], application = Application::class, qualifiers = PORTRAIT)
class LottoBVPhoneTest {
  @get:Rule val rule = createComposeRule()
  private val restore = StateRestorationTester(rule)
  private val context = ApplicationProvider.getApplicationContext<Application>()
  private lateinit var model: QuadernoViewModel
  @Before fun receivers() {
    org.robolectric.Shadows.shadowOf(context).grantPermissions("${context.packageName}.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION")
  }
  private fun text(id: Int, vararg values: Any) = context.getString(id, *values)
  private fun button(label: Int) = rule.onNodeWithContentDescription(text(label))
  private fun row(label: Int) = rule.onNodeWithText(text(label))

  private fun ready() {
    rule.waitUntil(20_000L) { ShadowLooper.idleMainLooper(); !model.busy }
    rule.waitForIdle()
    assertNull(model.message)
  }

  private fun open(pages: Int = 0, fontScale: Float = 1f) {
    rule.runOnUiThread { model = QuadernoViewModel(context, SavedStateHandle()) }
    restore.setContent { CompositionLocalProvider(LocalDensity provides Density(1f, fontScale)) { QuadernoApp(model) } }
    ready()
    another(pages)
  }
  private fun another(pages: Int = 0) {
    val note = model.store.save(NotebookDocument(info = NoteInfo(title = "Lezione 12 · Fisica"), paginated = pages > 0,
      pages = List(pages.coerceAtLeast(1)) { NotePage() }))
    rule.runOnIdle { model.open(note.info.id) }
    ready()
  }

  private fun sheet(): NotebookSheet {
    fun find(view: View): NotebookSheet? {
      if (view is NotebookSheet) return view
      if (view is ViewGroup) for (i in 0 until view.childCount) find(view.getChildAt(i))?.let { return it }
      return null
    }
    return checkNotNull(find(ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).single().window.decorView))
  }

  private fun insets(keyboard: Int, floating: Boolean = false) {
    rule.runOnUiThread {
      var view: View = sheet()
      while (view !is ComposeView) view = view.parent as View
      view.dispatchApplyWindowInsets(WindowInsetsCompat.Builder()
        .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, 24, 0, 0))
        .setInsets(WindowInsetsCompat.Type.ime(), Insets.of(0, 0, 0, keyboard))
        .setVisible(WindowInsetsCompat.Type.ime(), keyboard > 0 || floating).build().toWindowInsets())
    }
    rule.waitForIdle()
  }

  /** What one finger does on the sheet, up by two hundred. Or a pen, or a mouse. */
  private fun swipe(tool: Int = MotionEvent.TOOL_TYPE_FINGER) {
    rule.runOnUiThread {
      val sheet = sheet()
      fun send(action: Int, y: Float, at: Long) {
        val props = arrayOf(MotionEvent.PointerProperties().apply { id = 0; toolType = tool })
        val coords = arrayOf(MotionEvent.PointerCoords().apply { x = 160f; this.y = y; pressure = 1f; size = .05f })
        val event = MotionEvent.obtain(1_000, at, action, 1, props, coords, 0, 0, 1f, 1f, 0, 0, when (tool) {
          MotionEvent.TOOL_TYPE_STYLUS -> InputDevice.SOURCE_STYLUS
          MotionEvent.TOOL_TYPE_MOUSE -> InputDevice.SOURCE_MOUSE
          else -> InputDevice.SOURCE_TOUCHSCREEN
        }, 0)
        try { sheet.dispatchTouchEvent(event) } finally { event.recycle() }
      }
      send(MotionEvent.ACTION_DOWN, 320f, 1_000)
      for (step in 1..8) send(MotionEvent.ACTION_MOVE, 320f - step * 25f, 1_000L + step * 16)
      send(MotionEvent.ACTION_UP, 120f, 1_140)
    }
    rule.waitForIdle()
  }

  /** Only for whoever wants to look at them: QUADERNO_SHOTS is a folder. */
  private fun shot(name: String) {
    val folder = System.getenv("QUADERNO_SHOTS") ?: return
    File(folder).mkdirs()
    rule.runOnUiThread {
      val view = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).single().window.decorView
      val image = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
      view.draw(Canvas(image))
      File(folder, "$name.png").outputStream().use { image.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
  }

  @Test fun drawingWithAFingerIsChosenOnceForEveryNote() {
    open()
    assertFalse(rule.runOnIdle { sheet().tools.drawWithFinger })
    button(R.string.qn_options).performClick()
    row(R.string.qn_finger_on).performScrollTo().performClick()
    assertTrue(rule.runOnIdle { sheet().tools.drawWithFinger })
    assertTrue(model.device.defaultDrawWithFinger)
    rule.runOnIdle { model.close() }; ready()
    another()
    assertTrue("the next note", rule.runOnIdle { sheet().tools.drawWithFinger })
    button(R.string.qn_options).performClick()
    row(R.string.qn_finger_off).performScrollTo().performClick()
    assertFalse(model.device.defaultDrawWithFinger)
  }

  @Test fun aFingerWhichOnlyScrollsIsToldOnceHowToWrite() {
    open()
    val hint = text(R.string.qlottobv_finger_hint)
    rule.onNodeWithText(hint).assertDoesNotExist()
    swipe()
    rule.waitUntil(5_000) { rule.onAllNodesWithText(hint).fetchSemanticsNodes().isNotEmpty() }
    shot("dito-avviso")
    // Turned around while it is there, the phone still says it.
    restore.emulateSavedInstanceStateRestore()
    rule.waitUntil(5_000) { rule.onAllNodesWithText(hint).fetchSemanticsNodes().isNotEmpty() }
    rule.onNodeWithText(text(R.string.qtools_draw_with_finger)).performClick()
    rule.waitForIdle()
    assertTrue(rule.runOnIdle { sheet().tools.drawWithFinger })
    val before = model.session!!.state.value.page.strokes.size
    swipe()
    assertEquals("and now it writes", before + 1, model.session!!.state.value.page.strokes.size)
    // Turned off again, it was already said.
    rule.runOnIdle { model.device.chooseDrawWithFinger(false) }
    rule.waitForIdle()
    assertFalse(rule.runOnIdle { sheet().tools.drawWithFinger })
    swipe()
    rule.mainClock.advanceTimeBy(1_000)
    rule.onNodeWithText(hint).assertDoesNotExist()
  }

  private fun assertNobodyIsTold() {
    swipe()
    rule.mainClock.advanceTimeBy(1_000)
    rule.waitForIdle()
    rule.onNodeWithText(text(R.string.qlottobv_finger_hint)).assertDoesNotExist()
  }

  @Test fun whoHasAPenKnowsHowToWrite() {
    open()
    val before = model.session!!.state.value.page.strokes.size
    swipe(MotionEvent.TOOL_TYPE_STYLUS)
    assertEquals(before + 1, model.session!!.state.value.page.strokes.size)
    assertNobodyIsTold()
  }

  @Test fun whoHasTurnedItOffIsNotAskedAgain() {
    open()
    rule.runOnIdle { model.device.chooseDrawWithFinger(true); model.device.chooseDrawWithFinger(false) }
    rule.waitForIdle()
    assertNobodyIsTold()
  }

  @Test fun aMouseIsNotAFinger() {
    open()
    swipe(MotionEvent.TOOL_TYPE_MOUSE)
    rule.mainClock.advanceTimeBy(1_000)
    rule.waitForIdle()
    rule.onNodeWithText(text(R.string.qlottobv_finger_hint)).assertDoesNotExist()
  }

  @Test fun theTitleHasRoomOnANarrowPhone() {
    open()
    val title = rule.onNodeWithTag("note-title", useUnmergedTree = true).getUnclippedBoundsInRoot()
    assertTrue("${title.width}", title.width >= 92.dp)
    button(R.string.qnav_switch).assertDoesNotExist()
    shot("intestazione")
    button(R.string.qn_options).performClick()
    row(R.string.qnav_switch).performScrollTo().assertIsDisplayed().performClick()
    rule.waitForIdle()
    rule.onNodeWithText(text(R.string.qnav_switch)).assertExists()
  }

  @Config(qualifiers = LANDSCAPE)
  @Test fun inLandscapeTheKeyboardLeavesTheSheetInSight() {
    open(pages = 3)
    insets(keyboard = 0)
    button(R.string.qtools_keyboard).performScrollTo().performClick()
    rule.waitForIdle()
    button(R.string.qn_title).assertExists()
    insets(keyboard = 180)
    button(R.string.qn_title).assertDoesNotExist()
    button(R.string.qn_next).assertDoesNotExist()
    button(R.string.qn_bold).assertIsDisplayed()
    shot("tastiera-orizzontale")
    val height = rule.runOnIdle { sheet().height }
    assertTrue("$height", height >= 72)
    insets(keyboard = 0)
    button(R.string.qn_title).assertExists()
    button(R.string.qn_next).assertExists()
    // The name of the note is written up there: its bar stays as long as one writes it.
    button(R.string.qn_title).performClick()
    rule.waitForIdle()
    button(R.string.qn_title).assertIsFocused()
    insets(keyboard = 180)
    button(R.string.qn_title).assertIsFocused()
  }

  /** The keyboard of a tablet can float: it is open, and it takes nothing away. */
  @Config(qualifiers = LANDSCAPE)
  @Test fun aFloatingKeyboardLeavesEverythingInItsPlace() {
    open(pages = 3)
    button(R.string.qtools_keyboard).performScrollTo().performClick()
    insets(keyboard = 0, floating = true)
    button(R.string.qn_title).assertExists()
    button(R.string.qn_next).assertExists()
  }

  @Test fun listeningTakesOneRowOnlyWhereItFits() {
    assertTrue(playbackFitsOneRow(740.dp, 1f) && playbackFitsOneRow(740.dp, 2f) && playbackFitsOneRow(560.dp, 1f))
    // Half of a phone in portrait, and a small tablet with the largest words.
    assertFalse(playbackFitsOneRow(360.dp, 1f) || playbackFitsOneRow(411.dp, 1f) || playbackFitsOneRow(600.dp, 2f))
  }

  @Test fun inPortraitTheKeyboardTakesNothingElseAway() {
    open(pages = 3)
    button(R.string.qtools_keyboard).performScrollTo().performClick()
    insets(keyboard = 280)
    button(R.string.qn_title).assertExists()
    button(R.string.qn_next).assertExists()
  }

  @Config(qualifiers = LANDSCAPE)
  @Test fun twoNotesAreNotOfferedOnALowScreen() {
    open()
    button(R.string.qn_options).performClick()
    row(R.string.qn_find).performScrollTo().assertExists()
    row(R.string.qlotto6_split_open).assertDoesNotExist()
  }

  @Config(qualifiers = "it-w800dp-h600dp-land-mdpi")
  @Test fun twoNotesAreOfferedOnASmallTablet() {
    open()
    button(R.string.qn_options).performClick()
    row(R.string.qlotto6_split_open).performScrollTo().assertExists()
  }

  private fun show(fontScale: Float = 1f, content: @Composable () -> Unit) = rule.setContent {
    CompositionLocalProvider(LocalDensity provides Density(1f, fontScale)) {
      PampaTheme(EngineSettings()) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
          Box(Modifier.fillMaxSize()) {
            content()
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
  }

  @Config(qualifiers = LANDSCAPE)
  @Test fun listeningTakesOneRowInLandscape() = listening(740.dp, 1f, slider = 200.dp)

  @Config(qualifiers = LANDSCAPE)
  @Test fun listeningKeepsItsCursorWithLargeWords() = listening(740.dp, 2f, slider = 120.dp)

  @Config(qualifiers = LANDSCAPE)
  @Test fun listeningKeepsItsCursorWhereItJustFits() = listening(560.dp, 1f, slider = 120.dp)

  @Config(qualifiers = LANDSCAPE)
  @Test fun whileItLoadsEveryButtonIsStillThere() {
    show(fontScale = 1.3f) {
      Box(Modifier.width(600.dp)) {
        PlaybackBar(mockk(relaxUnitFun = true), Playback("p", 0, 60_000, playing = false, wanted = true, loading = true), follow = false, onFollow = {}, compact = true)
      }
    }
    for (label in listOf(R.string.qn_listen_resume, R.string.qn_listen_earlier, R.string.qn_listen_follow, R.string.qn_listen_stop)) {
      val bounds = button(label).assertIsDisplayed().getUnclippedBoundsInRoot()
      assertTrue("$bounds", bounds.right <= 600.dp && bounds.width >= 40.dp)
    }
    rule.onNodeWithText(text(R.string.qn_working)).assertIsDisplayed()
  }

  private fun listening(width: Dp, fontScale: Float, slider: Dp) {
    val player = mockk<NotebookPlayer>(relaxUnitFun = true)
    val marks = listOf(Bookmark("b1", "Onde", AudioAnchor("p", 5_000)), Bookmark("b2", "Luce", AudioAnchor("p", 40_000)))
    val added = mutableListOf<Long>()
    val jumps = mutableListOf<Long>()
    show(fontScale) {
      Box(Modifier.width(width)) {
        PlaybackBar(player, Playback("p", 12_000, 60_000, playing = true, wanted = true), follow = false, onFollow = {},
          onAddBookmark = { _, at -> added += at }, bookmarks = marks, onJumpBookmark = { jumps += it.startMs }, compact = true)
      }
    }
    shot("ascolto-orizzontale-${width.value.toInt()}-$fontScale")
    val row = rule.onNodeWithContentDescription(text(R.string.qn_listen_position)).assertIsDisplayed().getUnclippedBoundsInRoot()
    assertTrue("$row", row.bottom <= 60.dp && row.width >= slider)
    for (label in listOf(R.string.qn_listen_pause, R.string.qn_listen_earlier, R.string.qn_listen_follow, R.string.qn_listen_stop)) {
      val bounds = button(label).assertIsDisplayed().getUnclippedBoundsInRoot()
      assertTrue("$bounds", bounds.bottom <= 60.dp && bounds.right <= width)
    }
    fun more(what: SemanticsMatcher) {
      rule.onNodeWithTag("qvoice:playback-more").performClick()
      rule.onNode(what).performScrollTo().performClick()
      rule.waitForIdle()
    }
    more(hasText(text(R.string.qlottoc_bookmark_add)))
    more(hasText(text(R.string.qlottoe_playback_next_bookmark)))
    more(hasText(text(R.string.qlottoe_playback_prev_bookmark)))
    more(hasText("1,5×"))
    assertEquals(listOf(12_000L), added)
    assertEquals(listOf(40_000L, 5_000L), jumps)
    verify { player.setSpeed(1.5f) }
  }

  private fun writing(height: Dp) = show {
    Box(Modifier.width(360.dp).height(height)) {
      WritingSheet(title = "Etichette", message = "Sulle note scelte", actions = {
        FluidButton("Aggiungi", {}, fillWidth = true); FluidButton("Togli", {}, fillWidth = true); FluidButton("Annulla", {}, fillWidth = true)
      }) { FluidTextField(value = "fisica", onValueChange = {}, label = "Nome"); Text("Suggerite") }
    }
  }

  @Test fun theFieldOfALowSheetIsNotSqueezedByItsButtons() {
    writing(height = 170.dp)
    val field = rule.onNode(hasSetTextAction()).assertIsDisplayed().getUnclippedBoundsInRoot()
    assertTrue("$field", field.height >= 40.dp && field.bottom <= 170.dp)
    rule.onNodeWithText("Annulla").performScrollTo().assertIsDisplayed()
  }

  /** Without the keyboard there is the bar of the system under a low sheet too. */
  @Test fun theLastButtonOfALowSheetIsNotUnderTheSystemBar() {
    writing(height = 300.dp)
    rule.runOnUiThread {
      val root = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).single().window.decorView
      fun find(view: View): ComposeView? = view as? ComposeView ?: (view as? ViewGroup)?.let { group ->
        (0 until group.childCount).firstNotNullOfOrNull { find(group.getChildAt(it)) }
      }
      checkNotNull(find(root)).dispatchApplyWindowInsets(WindowInsetsCompat.Builder()
        .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, 48)).build().toWindowInsets())
    }
    rule.waitForIdle()
    val last = rule.onNodeWithText("Annulla").performScrollTo().getUnclippedBoundsInRoot()
    assertTrue("$last", last.bottom <= (300 - 48).dp)
  }

  @Test fun theButtonsOfATallSheetStayAtTheBottom() {
    writing(height = 600.dp)
    rule.onNode(hasSetTextAction()).assertIsDisplayed()
    for (label in listOf("Aggiungi", "Togli", "Annulla")) rule.onNodeWithText(label).assertIsDisplayed()
  }

  @Test fun theOutlineOfABookShowsOnlyTheRowsInSight() {
    val pages = List(300) { NotePage(id = "p$it", text = PageText("Capitolo $it", spans = listOf(TextSpan(0, "Capitolo $it".length, TextStyle(bold = true, fontSize = 48f))))) }
    val jumps = mutableListOf<Int>()
    show { OutlineSheet(visible = true, note = NotebookDocument(paginated = true, pages = pages), onJump = { jumps += it.pageIndex }, onDismiss = {}) }
    rule.waitForIdle()
    rule.onNodeWithText("Capitolo 0").assertIsDisplayed()
    rule.onNodeWithText("Capitolo 299").assertDoesNotExist()
    rule.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Capitolo 299"))
    rule.onNodeWithText("Capitolo 299").assertIsDisplayed().performClick()
    assertEquals(listOf(299), jumps)
  }
}
