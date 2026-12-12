package dev.pampa.pampanotes.quaderno.tools

import android.app.Application
import android.content.Context
import android.view.View
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.view.drawToBitmap
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.fluid.FluidMotionPolicy
import dev.antigravity.fluidengine.ui.fluid.LocalFluidMotionPolicy
import dev.pampa.pampanotes.core.quaderno.model.Brush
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
@Config(sdk = [35], application = Application::class, qualifiers = "it-w420dp-h660dp-mdpi")
class PenTipStripTest {
  @get:Rule val rule = createComposeRule()
  private val context = ApplicationProvider.getApplicationContext<Context>()
  private val initial = NotebookTools(pen = PenPreset(Brush.FOUNTAIN, 0xff1460ca.toInt(), 5.7f), shapes = false)
  private var tools by mutableStateOf(initial)
  private var changes = 0
  private lateinit var root: View
  private val scroll = ScrollState(0)

  private fun compose(width: Int = 280, rtl: Boolean = false, dark: Boolean = false, reduced: Boolean = false) {
    rule.setContent {
      PampaTheme(EngineSettings(themeMode = if (dark) ThemeMode.DARK else ThemeMode.LIGHT)) {
        CompositionLocalProvider(
          LocalDensity provides Density(1f, 2f),
          LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
          LocalFluidMotionPolicy provides FluidMotionPolicy(if (reduced) 0f else 1f),
        ) {
          root = LocalView.current
          val input = LocalInputModeManager.current
          SideEffect { input.requestInputMode(InputMode.Keyboard) }
          Column(Modifier.width(width.dp).height(210.dp).background(MaterialTheme.colorScheme.surface)
            .verticalScroll(scroll)) {
            PenTipStrip(tools, { tools = it; changes++ }, dark, Modifier.testTag("tips"))
            Spacer(Modifier.height(480.dp))
          }
        }
      }
    }
  }

  private fun tip(brush: Brush) = rule.onNodeWithContentDescription(context.getString(penStyles.getValue(brush)))
  private fun strip() = rule.onNodeWithTag("tips")

  @Test fun fourNamedRadiosSelectOnlyTheBrushByTouchAndAccessibility() {
    compose()
    val bounds = strip().getUnclippedBoundsInRoot()
    assertTrue(bounds.bottom - bounds.top <= 128.dp)
    rule.onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.RadioButton)).assertCountEquals(4)
    for (brush in penStyles.keys) {
      tip(brush).assertIsDisplayed().assertHasClickAction().assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
    }
    val description = tip(Brush.FOUNTAIN).assertIsSelected().fetchSemanticsNode()
      .config[SemanticsProperties.StateDescription]
    assertTrue(description, description.contains("5,7"))
    tip(Brush.PENCIL).performTouchInput { click() }
    tip(Brush.PENCIL).assertIsSelected()
    tip(Brush.FOUNTAIN).assertIsNotSelected()
    rule.runOnIdle { assertEquals(initial.copy(pen = initial.pen.copy(brush = Brush.PENCIL)), tools) }
    tip(Brush.BRUSH).performClick().assertIsSelected()
    rule.onAllNodes(isSelected()).assertCountEquals(1)
    rule.runOnIdle {
      assertEquals(2, changes)
      assertEquals(initial.copy(pen = initial.pen.copy(brush = Brush.BRUSH)), tools)
    }
  }

  @Test fun rtlAtDoubleTypeKeepsKeyboardFocusAndSelectionIndependent() {
    compose(width = 320, rtl = true, reduced = true)
    val first = tip(Brush.FOUNTAIN).getUnclippedBoundsInRoot()
    val second = tip(Brush.MONOLINE).getUnclippedBoundsInRoot()
    assertTrue(first.left >= second.right)
    tip(Brush.FOUNTAIN).requestFocus().assertIsFocused().performKeyInput { pressKey(Key.DirectionLeft) }
    tip(Brush.MONOLINE).assertIsFocused().assertIsNotSelected().performKeyInput { pressKey(Key.Enter) }
    tip(Brush.MONOLINE).assertIsFocused().assertIsSelected()
    rule.runOnIdle { assertEquals(initial.copy(pen = initial.pen.copy(brush = Brush.MONOLINE)), tools) }
  }

  @Test fun verticalSwipeStartingOnAPenScrollsTheSheetWithoutChangingTools() {
    compose()
    tip(Brush.BRUSH).performTouchInput { swipeUp() }
    rule.runOnIdle {
      assertTrue(scroll.value > 0)
      assertEquals(0, changes)
    }
  }

  @Test fun aNarrowerWindowKeepsTheLastTargetReachable() {
    compose(width = 152)
    val before = tip(Brush.BRUSH).getUnclippedBoundsInRoot()
    tip(Brush.MONOLINE).performTouchInput { swipeLeft() }
    val after = tip(Brush.BRUSH).getUnclippedBoundsInRoot()
    assertTrue(after.left < before.left)
    rule.runOnIdle { assertEquals(0, changes) }
    tip(Brush.BRUSH).performScrollTo().assertIsDisplayed().assertWidthIsAtLeast(48.dp).performTouchInput { click() }
    tip(Brush.BRUSH).assertIsSelected()
  }

  // Sample only the writing above the targets. A colored barrel can't satisfy this check.
  private fun sample(match: (Color) -> Boolean): List<Int> {
    val bounds = strip().getUnclippedBoundsInRoot()
    val end = tip(Brush.FOUNTAIN).getUnclippedBoundsInRoot().top.value.toInt()
    val pixels = rule.runOnIdle { root.drawToBitmap().asImageBitmap().toPixelMap() }
    return (bounds.left.value.toInt() + 16 until bounds.right.value.toInt() - 16).map { x ->
      (bounds.top.value.toInt() + 2 until end - 2).count { y -> match(pixels[x, y]) }
    }
  }

  @Test fun changingNibWidthAndColorRedrawsTheActualInk() {
    compose()
    fun blue() = sample { it.blue - it.red > .32f }
    val lines = penStyles.keys.associateWith { brush ->
      tip(brush).performClick()
      val columns = blue()
      assertTrue(brush.name, columns.count { it > 0 } >= 160)
      columns
    }
    assertEquals(4, lines.values.distinct().size)
    // The light entry of the gesture should be much thinner with pressure than with a uniform nib.
    fun entry(brush: Brush) = lines.getValue(brush).dropWhile { it == 0 }.take(18).sum()
    assertTrue(entry(Brush.BRUSH) * 2 < entry(Brush.MONOLINE))
    rule.runOnIdle { tools = tools.copy(pen = initial.pen.copy(brush = Brush.BRUSH, width = 1f)) }
    val fine = blue().sum()
    assertTrue("fine=$fine", fine > 50 && fine < lines.getValue(Brush.BRUSH).sum() / 2)
    rule.runOnIdle { tools = tools.copy(pen = tools.pen.copy(width = 10f, color = 0xffc52645.toInt())) }
    assertEquals(0, blue().sum())
    assertTrue(sample { it.red - it.blue > .35f }.sum() > fine * 4)
  }

  @Test fun eachSelectedTipRisesAndWearsTheInkColor() {
    compose(reduced = true)
    fun profile(brush: Brush): Pair<Int, Int> {
      val bounds = tip(brush).getUnclippedBoundsInRoot()
      val pixels = rule.runOnIdle { root.drawToBitmap().asImageBitmap().toPixelMap() }
      val x = bounds.left.value.toInt() + 8 until bounds.right.value.toInt() - 8
      val y = bounds.top.value.toInt() until bounds.bottom.value.toInt()
      val top = y.first { row -> x.any { pixels[it, row].luminance() < .6f } }
      val ink = y.sumOf { row -> x.count { pixels[it, row].blue - pixels[it, row].red > .5f } }
      return top to ink
    }
    for (brush in listOf(Brush.MONOLINE, Brush.PENCIL, Brush.BRUSH, Brush.FOUNTAIN)) {
      val resting = profile(brush)
      tip(brush).performClick()
      val lifted = profile(brush)
      assertTrue("$brush: $resting -> $lifted", resting.first - lifted.first >= 7 && lifted.second > resting.second + 30)
    }
  }

  @Test fun blackAndWhiteInkSwapOnDarkPagesAndBothStayVisible() {
    compose(dark = true)
    rule.runOnIdle { tools = NotebookTools() }
    assertTrue(sample { it.luminance() > .85f }.sum() in 200..2000)
    rule.runOnIdle { tools = tools.copy(pen = tools.pen.copy(color = 0xffffffff.toInt())) }
    assertTrue(sample { it.luminance() < .01f }.sum() in 200..2000)
  }

  @Test fun paleInkOnLightPaperKeepsItsOwnHueAndAContrastingGround() {
    compose()
    rule.runOnIdle { tools = tools.copy(pen = tools.pen.copy(color = 0xffffe369.toInt())) }
    assertTrue(sample { it.red > .95f && it.green > .8f && it.blue < .5f }.sum() in 200..2500)
    assertTrue(sample { it.luminance() < .25f }.sum() > 6000)
  }
}
