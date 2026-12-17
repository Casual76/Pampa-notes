package dev.pampa.pampanotes.quaderno.tools

import android.app.Application
import android.content.Context
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.ui.fluid.FluidGlassModalHost
import dev.antigravity.fluidengine.ui.fluid.LocalFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberFluidGlassModalHostState
import dev.antigravity.fluidengine.ui.fluid.rememberGlassBackdrop
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.input.ScreenPoint
import dev.pampa.pampanotes.core.quaderno.input.WheelPlacement
import dev.pampa.pampanotes.ui.theme.PampaTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w411dp-h860dp-mdpi")
class NotebookToolsTest {
  @get:Rule val rule = createComposeRule()
  private val context = ApplicationProvider.getApplicationContext<Context>()
  private var tools by mutableStateOf(NotebookTools())
  private val initial = ScreenPoint(150.0, 200.0)
  private var placement by mutableStateOf(WheelPlacement(initial, initial, 116.0))
  private var sheetTaps = 0
  private var undoCount = 0
  private var dismissCount = 0

  private fun showWheel(fontScale: Float = 1f) {
    rule.setContent {
      PampaTheme(settings = EngineSettings()) {
        CompositionLocalProvider(
          LocalDensity provides Density(1f, fontScale),
          LocalLayoutDirection provides LayoutDirection.Rtl,
        ) {
          Box(Modifier.fillMaxSize()) {
            Box(Modifier.matchParentSize().pointerInput(Unit) { detectTapGestures { sheetTaps++ } })
            NotebookWheel(
              placement, tools, { tools = it }, dark = true,
              canUndo = true, canRedo = false, onUndo = { undoCount++ }, onRedo = {},
              onDismiss = { dismissCount++ },
            )
          }
        }
      }
    }
  }

  private fun button(label: Int) = rule.onNodeWithContentDescription(context.getString(label))

  @org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
  @Test fun dockOptionsConfigureTheEraserWithoutChangingThePens() {
    rule.setContent {
      PampaTheme(settings = EngineSettings()) {
        val host = rememberFluidGlassModalHostState()
        val backdrop = rememberGlassBackdrop()
        CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
          Box(Modifier.fillMaxSize()) {
            DockCapsule(Modifier.align(Alignment.BottomCenter)) {
              toolDock(
                tools, { tools = it }, dark = false, canUndo = false, canRedo = false,
                onUndo = {}, onRedo = {}, onWheel = {},
              )
            }
            FluidGlassModalHost(state = host, backdrop = backdrop)
          }
        }
      }
    }
    button(R.string.qtools_eraser).performScrollTo().performClick()
    button(R.string.qtools_settings).performClick()
    rule.onNodeWithText(context.getString(R.string.qtools_area)).performClick()
    rule.onNodeWithText(context.getString(R.string.qtools_marker_only)).performClick()
    rule.runOnIdle {
      assertEquals(NotebookTools(selected = EditorTool.ERASER, wholeStroke = false, eraseHighlighterOnly = true), tools)
    }
  }

  @Test fun physicalPositionSurvivesRtlAndOnlyTheWheelTakesTouches() {
    showWheel()
    button(R.string.qtools_redo).assertIsNotEnabled()
    button(R.string.qtools_undo).performTouchInput { click() }
    rule.onRoot().performTouchInput { click(Offset(36f, 86f)) }
    rule.onRoot().performTouchInput { click(Offset(150f, 200f)) }
    rule.runOnIdle {
      assertEquals(1, undoCount)
      assertEquals(1, sheetTaps)
      assertEquals(1, dismissCount)
      val point = ScreenPoint(220.0, 455.0)
      placement = WheelPlacement(point, point, 120.0)
    }
    rule.onRoot().performTouchInput { click(Offset(150f, 200f)) }
    rule.onRoot().performTouchInput { click(Offset(220f, 455f)) }
    rule.runOnIdle {
      assertEquals(2, sheetTaps)
      assertEquals(2, dismissCount)
      assertEquals(NotebookTools(), tools)
    }
  }

  @Test fun compactWheelKeepsAllToolsReachableWithLargeType() {
    placement = WheelPlacement(ScreenPoint(0.0, 0.0), ScreenPoint(90.0, 90.0), 90.0)
    showWheel(fontScale = 2f)
    button(R.string.qtools_tools).performScrollTo().assertIsDisplayed().performClick()
    button(R.string.qtools_lasso).performScrollTo().assertIsDisplayed().performClick()
    rule.runOnIdle { assertEquals(EditorTool.LASSO, tools.selected) }
    button(R.string.qtools_close).performScrollTo().performClick()
    rule.runOnIdle { assertEquals(1, dismissCount) }
  }

  @Test fun favoriteMatchesTheWholePresetWhenItsPageIsReopened() {
    tools = tools.withTipSize(4.5f)
    showWheel()
    button(R.string.qtools_favorites).performClick()
    button(R.string.qtools_add_favorite).performClick()
    button(R.string.qtools_back).performClick()
    button(R.string.qtools_favorites).performClick()
    button(R.string.qtools_remove_favorite).assertIsDisplayed()
    rule.runOnIdle { tools = tools.withTipSize(4.6f) }
    button(R.string.qtools_add_favorite).assertIsDisplayed()
    rule.runOnIdle { tools = tools.withTipSize(4.5f) }
    button(R.string.qtools_remove_favorite).performClick()
    button(R.string.qtools_add_favorite).assertIsDisplayed()
  }

  @Test fun darkPaletteAndWidthsNeverChangeTheOtherTip() {
    val original = NotebookTools()
    val marker = original.copy(selected = EditorTool.HIGHLIGHTER)
    val white = original.pen.displayColor(dark = true)
    val blackMarker = marker.marker.withDisplayColor(white.copy(alpha = marker.marker.displayColor(true).alpha), true)
    val updated = marker.withPreset(blackMarker).withTipSize(marker.tipSizes.last())
    assertEquals(original.pen, updated.pen)
    assertEquals(original.marker.color ushr 24, updated.marker.color ushr 24)
    assertEquals(0, updated.marker.color and 0xffffff)
    assertEquals(marker.tipSizes.last(), updated.marker.width, 0f)
    assertEquals(original.pen, original.pen.withDisplayColor(white, true))
    val eraser = updated.copy(selected = EditorTool.ERASER)
    assertEquals(eraser.copy(eraserRadius = 9f), eraser.withTipSize(9f))
  }

  @Test fun penWidthsFavoritesAndFiltersSurviveASecondLibrarySession() {
    val preferences = ToolPreferences(context)
    val tool = NotebookTools(selected = EditorTool.ERASER,
      pen = PenPreset(Brush.PENCIL, 0xff63270a.toInt(), 5f),
      eraseHighlighterOnly = true, wholeStroke = false, lassoImages = false, rectangle = true,
      drawWithFinger = true)
    preferences.save(tool)
    preferences.saveFavorites(listOf(tool.marker, tool.pen))
    val reopened = ToolPreferences(context)
    assertEquals(tool.copy(selected = EditorTool.PEN, drawWithFinger = false), reopened.load())
    assertEquals(listOf(tool.marker, tool.pen), reopened.favorites(emptyList()))
    reopened.saveFavorites(emptyList())
    assertTrue(ToolPreferences(context).favorites(listOf(tool.marker)).isEmpty())
  }

  // The wheel says what the panel says: the tape's three thicknesses by name, not as numbers.
  @Test fun theWheelNamesTheTapeThicknessesLikeThePanel() {
    tools = NotebookTools(EditorTool.TAPE)
    showWheel()
    val thick = context.getString(R.string.qtools_tape_thick)
    rule.onNode(SemanticsMatcher("tip state") {
      it.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.StateDescription)?.startsWith(thick) == true
    }).assertExists()
    button(R.string.qtools_width).performClick()
    for (name in listOf(R.string.qtools_tape_thin, R.string.qtools_tape_medium, R.string.qtools_tape_thick)) {
      button(name).assertExists()
    }
    button(R.string.qtools_tape_medium).performClick()
    rule.runOnIdle { assertEquals(TapeThickness.MEDIUM.width, tools.tape.width, 0f) }
  }
}
