package dev.pampa.pampanotes.quaderno.tools

import android.app.Application
import android.content.Context
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.view.drawToBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.*
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.ui.theme.PampaTheme
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w1220dp-h780dp-land-mdpi")
class NotebookToolPanelTest {
  @get:Rule val rule = createComposeRule()
  private val context = ApplicationProvider.getApplicationContext<Context>()
  private var tools by mutableStateOf(NotebookTools())
  private var touches = 0
  private lateinit var root: android.view.View

  private var tapesRemoved = 0

  private fun compose(font: Float = 1f, rtl: Boolean = false, removable: Boolean = false) {
    rule.setContent {
      PampaTheme(settings = EngineSettings()) {
        root = androidx.compose.ui.platform.LocalView.current
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(
          LocalDensity provides Density(1f, font),
          LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
          LocalFluidGlassModalHostState provides host,
        ) {
          Box(Modifier.fillMaxSize()) {
            Box(Modifier.matchParentSize().clickable { touches++ })
            DockCapsule(Modifier.align(Alignment.BottomCenter)) {
              toolDock(
                tools, { tools = it }, dark = rtl, canUndo = false, canRedo = false,
                onUndo = {}, onRedo = {}, onWheel = {},
                clearTapes = if (removable) ({ tapesRemoved++ }) else null,
              )
            }
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
  }

  private fun button(label: Int) = rule.onNodeWithContentDescription(context.getString(label))
  private fun row(label: Int) = rule.onNodeWithText(context.getString(label))

  // A software bitmap cannot host API 33 RuntimeShaders. Use the same fallback as an Android 11 tablet.
  @Config(sdk = [30])
  @Test fun guideOpensAboveItsButtonAndAFirstOutsideTapOnlyDismissesIt() {
    compose()
    val key = rule.onNodeWithContentDescription("Guida alla scrittura")
    val origin = key.getUnclippedBoundsInRoot()
    fun inkPixels(): Int {
      val shot = rule.runOnIdle { root.drawToBitmap().asImageBitmap().toPixelMap() }
      var ink = 0
      for (y in origin.top.value.toInt() until origin.bottom.value.toInt()) {
        for (x in origin.left.value.toInt() until origin.right.value.toInt()) {
          val color = shot[x, y]
          if (color.alpha > .5f && color.green < .65f) ink++
        }
      }
      return ink
    }
    val resting = inkPixels()
    assertTrue(resting > 12)
    key.performTouchInput { click() }
    val control = rule.onNodeWithText("Mostra la riga").assertIsOn().getUnclippedBoundsInRoot()
    assertTrue("$origin / $control", control.right - control.left <= 360.dp && control.bottom < origin.top &&
      (origin.left + origin.right) / 2 in control.left..control.right)
    assertTrue("The guide icon disappeared while its controls were open", inkPixels() >= resting / 2)
    rule.onNodeWithText("Lasciala visibile nelle pause").performClick()
    rule.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress)).onFirst()
      .performSemanticsAction(SemanticsActions.SetProgress) { it(83f) }
    rule.runOnIdle { assertEquals(NotebookTools(keepGuide = true, guideStrength = 83), tools) }
    rule.onRoot().performTouchInput { click(Offset(22f, 160f)) }
    rule.onNodeWithText("Mostra la riga").assertDoesNotExist()
    rule.runOnIdle { assertEquals(0, touches) }
    rule.onRoot().performTouchInput { click(Offset(22f, 160f)) }
    rule.runOnIdle { assertEquals(1, touches) }
  }

  @Test fun keyboardCanImmediatelyDismissAnAnchoredPalette() {
    compose()
    val pen = button(R.string.qtools_pen).assertIsDisplayed().getUnclippedBoundsInRoot()
    button(R.string.qtools_pen).performClick()
    val control = button(R.string.qtools_monoline).assertIsDisplayed().getUnclippedBoundsInRoot()
    assertTrue("$pen / $control", control.right - control.left >= 48.dp && control.bottom < pen.top)
    rule.onRoot().performKeyInput { pressKey(Key.Escape) }
    button(R.string.qtools_monoline).assertDoesNotExist()
    rule.runOnIdle { assertEquals(NotebookTools(), tools) }
  }

  @Config(qualifiers = "en-w360dp-h490dp-mdpi")
  @Test fun narrowWindowKeepsAReadableGuideSwitchAndCloseAtDoubleType() {
    compose(font = 2f, rtl = true)
    rule.onNodeWithContentDescription("Handwriting guide").performScrollTo().performClick()
    val guide = rule.onNodeWithText("Show baseline")
    guide.performScrollTo().assertIsOn().performClick()
    guide.assertIsOff()
    rule.onNodeWithContentDescription("Close panel").performScrollTo().performClick()
    guide.assertDoesNotExist()
    rule.runOnIdle { assertEquals(NotebookTools(writingGuide = false), tools) }
  }

  @Test fun changingLaserShapeAndColorModeDoesNotChangePenHighlighterOrTape() {
    compose()
    button(R.string.qtools_laser).performScrollTo().performClick()
    button(R.string.qtools_laser).performClick()
    button(R.string.qtools_laser_outline).assertIsSelected()
    row(R.string.qtools_laser_rainbow).assertIsSelected()
    button(R.string.qtools_laser_dot).assertIsDisplayed().performClick()
    row(R.string.qtools_laser_tint).performScrollTo().performClick()
    val next = NotebookTools(EditorTool.LASER, laserStyle = dev.pampa.pampanotes.quaderno.ink.LaserStyle.DOT,
      laserRainbow = false)
    rule.runOnIdle {
      assertEquals(next, tools)
      val settings = ToolPreferences(context)
      settings.save(tools)
      assertEquals(next.copy(selected = EditorTool.PEN), ToolPreferences(context).load())
    }
    button(R.string.qtools_laser_solid).performScrollTo().performClick()
    button(R.string.qtools_laser_solid).assertIsSelected()
    button(R.string.qtools_panel_close).performScrollTo().performClick()
    button(R.string.qtools_laser_outline).assertDoesNotExist()
  }

  @Test fun penCanBeFavoritedDirectlyAfterAdjustingTheTipAndItsWidth() {
    compose()
    button(R.string.qtools_pen).performClick()
    button(R.string.qtools_pencil).performClick()
    val width = context.getString(R.string.qtools_width)
    val more = rule.onNodeWithContentDescription(context.getString(R.string.qtools_tip_more, width))
    more.performScrollTo().performClick()
    rule.runOnIdle {
      assertEquals(4f, tools.pen.width, 0f)
      assertEquals(dev.pampa.pampanotes.core.quaderno.model.Brush.PENCIL, tools.pen.brush)
    }
    button(R.string.qtools_add_favorite).performScrollTo().performClick()
    button(R.string.qtools_remove_favorite).assertExists()
    rule.runOnIdle { assertTrue(tools.pen in ToolPreferences(context).favorites(emptyList())) }
    button(R.string.qtools_remove_favorite).performClick()
    button(R.string.qtools_panel_close).performScrollTo().performClick()
    button(R.string.qtools_pen).assertIsSelected()
  }

  @Config(qualifiers = "en-w360dp-h490dp-mdpi")
  @Test fun markerHasAnIndependentOpacityAndTheEraserHasANumericStep() {
    compose(font = 2f, rtl = true)
    repeat(2) { button(R.string.qtools_highlighter).performScrollTo().performClick() }
    val opacity = rule.onNodeWithContentDescription(context.getString(R.string.qtools_opacity))
    opacity.performScrollTo().performSemanticsAction(SemanticsActions.SetProgress) { it(25f) }
    rule.runOnIdle {
      assertEquals(64, tools.marker.color ushr 24)
      assertEquals(NotebookTools().pen, tools.pen)
    }
    button(R.string.qtools_panel_close).performScrollTo().performClick()
    repeat(2) { button(R.string.qtools_eraser).performScrollTo().performClick() }
    val radius = context.getString(R.string.qtools_radius)
    rule.onNodeWithContentDescription(context.getString(R.string.qtools_tip_less, radius)).performScrollTo().performClick()
    rule.runOnIdle {
      assertEquals(15f, tools.eraserRadius, 0f)
      assertEquals(64, tools.marker.color ushr 24)
    }
  }

  @Test fun upperColorRespectsTheActiveKeyboardAndNeverLeaksOpacityBetweenTips() {
    val original = NotebookTools(EditorTool.TEXT)
    val color = androidx.compose.ui.graphics.Color(0x40a08333)
    val pen = original.pickInk(color, false)
    assertEquals(EditorTool.TEXT, pen.selected)
    assertEquals(0x40a08333, pen.pen.color)
    val marker = original.copy(selected = EditorTool.HIGHLIGHTER)
    for (alpha in listOf(0f, .25f, 1f)) {
      val updated = marker.pickInk(color.copy(alpha = alpha), false)
      assertEquals(marker.marker.color ushr 24, updated.marker.color ushr 24)
      assertEquals(0x00a08333, updated.marker.color and 0xffffff)
      val light = original.copy(selected = EditorTool.LASER).pickInk(color.copy(alpha = alpha), false)
      assertEquals(255, light.laserColor ushr 24)
      assertFalse(light.laserRainbow)
      assertEquals(original.pen, light.pen)
    }
  }

  @Test fun tabAndArrowsAdjustOpacityWithoutTouchOrForcingFocus() {
    compose(rtl = true)
    repeat(2) { button(R.string.qtools_highlighter).performScrollTo().performClick() }
    val start = tools.marker.color ushr 24
    for (i in 0 until 24) {
      rule.onRoot().performKeyInput {
        pressKey(Key.Tab)
        pressKey(Key.DirectionLeft)
      }
      rule.waitForIdle()
      if (tools.marker.color ushr 24 != start) break
    }
    assertTrue("Tab never reached opacity", tools.marker.color ushr 24 > start)
    rule.onRoot().performKeyInput { pressKey(Key.DirectionRight) }
    rule.waitForIdle()
    assertEquals(start, tools.marker.color ushr 24)
  }

  // D59: three thicknesses always in view, the one in use announced; fitting is a switch.
  @Test fun theTapePanelOffersThreeThicknessesFitPatternsAndRemovesAllTape() {
    tools = NotebookTools(EditorTool.TAPE)
    compose(removable = true)
    button(R.string.qtools_tape).performScrollTo().performClick()
    button(R.string.qtools_tape_preview).assertExists()
    row(R.string.qtools_tape_straight).performScrollTo().assertIsOn()
    val chosen = context.getString(R.string.qtools_tape_thickness_chosen)
    button(R.string.qtools_tape_thick).performScrollTo().assertIsSelected()
      .assert(SemanticsMatcher.expectValue(androidx.compose.ui.semantics.SemanticsProperties.StateDescription, chosen))
    button(R.string.qtools_tape_thin).assertIsNotSelected()
    button(R.string.qtools_tape_medium).assertIsNotSelected().performClick()
    button(R.string.qtools_tape_medium).assertIsSelected()
    row(R.string.qtools_width).assertDoesNotExist()
    row(R.string.qtools_tape_fit).performScrollTo().performClick()
    rule.onNodeWithText(context.getString(R.string.qtools_tape_patterns)).performScrollTo().performClick()
    button(R.string.qtools_tape_waves).performScrollTo().performClick()
    val waves = dev.pampa.pampanotes.quaderno.ink.TapePalette.presets
      .first { it.first == dev.pampa.pampanotes.core.quaderno.model.TapePattern.WAVES }.second
    rule.runOnIdle {
      assertEquals(NotebookTools(EditorTool.TAPE, tapeFitText = true,
        tapePattern = dev.pampa.pampanotes.core.quaderno.model.TapePattern.WAVES,
        tape = NotebookTools().tape.copy(color = waves, width = TapeThickness.MEDIUM.width)), tools)
    }
    button(R.string.qtools_tape_waves).assertIsSelected()
    rule.onNodeWithText(context.getString(R.string.qtools_tape_remove_all)).performScrollTo().performClick()
    rule.runOnIdle { assertEquals(1, tapesRemoved) }
    // The panel closes for the confirmation, and nothing else changed.
    button(R.string.qtools_tape_preview).assertDoesNotExist()
    rule.runOnIdle { assertEquals(0, touches) }
  }

  @Test fun withoutTapeOnThePageThereIsNothingToRemove() {
    tools = NotebookTools(EditorTool.TAPE)
    compose()
    button(R.string.qtools_tape).performScrollTo().performClick()
    button(R.string.qtools_tape_preview).assertExists()
    rule.onNodeWithText(context.getString(R.string.qtools_tape_remove_all)).assertDoesNotExist()
  }

  // A picture of the panel for review next to Samsung's (build/tape-work/renders), and a check
  // that the preview really paints the tape's colour.
  @Config(sdk = [30])
  @Test fun theTapePanelPaintsItsPreviewInTheTapeColour() {
    tools = NotebookTools(EditorTool.TAPE, tapeFitText = true,
      tapePattern = dev.pampa.pampanotes.core.quaderno.model.TapePattern.DOTS,
      tape = NotebookTools().tape.copy(color = 0xffffd6c2.toInt()))
    compose(removable = true)
    button(R.string.qtools_tape).performScrollTo().performClick()
    val preview = button(R.string.qtools_tape_preview).getUnclippedBoundsInRoot()
    fun shot(name: String): android.graphics.Bitmap {
      val bitmap = rule.runOnIdle { root.drawToBitmap() }
      val out = generateSequence(java.io.File(System.getProperty("user.dir")!!).absoluteFile) { it.parentFile }
        .firstOrNull { java.io.File(it, "settings.gradle").exists() }?.let { java.io.File(it, "build/tape-work/renders") }
      if (out != null) {
        out.mkdirs()
        java.io.File(out, "$name.png").outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
      }
      return bitmap
    }
    val first = shot("pannello-1")
    val peach = 0xffffd6c2.toInt()
    var tinted = 0
    for (y in preview.top.value.toInt() until preview.bottom.value.toInt()) {
      for (x in preview.left.value.toInt() until preview.right.value.toInt()) if (first.getPixel(x, y) == peach) tinted++
    }
    assertTrue("$tinted pixels of the tape in the preview", tinted > 400)
    rule.onNodeWithText(context.getString(R.string.qtools_tape_patterns)).performScrollTo().performClick()
    button(R.string.qtools_tape_confetti).performScrollTo()
    shot("pannello-2")
    rule.onNodeWithText(context.getString(R.string.qtools_tape_remove_all)).performScrollTo()
    shot("pannello-3")
  }
}
