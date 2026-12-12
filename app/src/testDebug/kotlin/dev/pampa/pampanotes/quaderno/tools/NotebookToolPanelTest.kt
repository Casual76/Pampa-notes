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

  private fun compose(font: Float = 1f, rtl: Boolean = false) {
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
            NotebookToolDock(
              tools, { tools = it }, dark = rtl, canUndo = false, canRedo = false,
              onUndo = {}, onRedo = {}, onWheel = {}, modifier = Modifier.align(Alignment.BottomCenter),
            )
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
    val control = row(R.string.qtools_monoline).assertIsDisplayed().getUnclippedBoundsInRoot()
    assertTrue("$pen / $control", control.right - control.left <= 360.dp && control.bottom < pen.top &&
      (pen.left + pen.right) / 2 in control.left..control.right)
    rule.onRoot().performKeyInput { pressKey(Key.Escape) }
    row(R.string.qtools_monoline).assertDoesNotExist()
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
}
