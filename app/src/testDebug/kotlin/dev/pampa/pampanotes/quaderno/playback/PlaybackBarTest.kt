package dev.pampa.pampanotes.quaderno.playback

import android.app.Application
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.ThemeMode
import dev.antigravity.fluidengine.ui.fluid.*
import dev.pampa.pampanotes.quaderno.editor.PlaybackBar
import dev.pampa.pampanotes.ui.theme.PampaTheme
import io.mockk.mockk
import io.mockk.verifySequence
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w320dp-h640dp-mdpi")
class PlaybackBarTest {
  @get:Rule val rule = createComposeRule()
  private val player = mockk<NotebookPlayer>(relaxUnitFun = true)

  private fun show(status: Playback, rtl: Boolean) {
    rule.setContent {
      val input = LocalInputModeManager.current
      SideEffect { input.requestInputMode(InputMode.Keyboard) }
      CompositionLocalProvider(
        LocalDensity provides Density(1f, 2f),
        LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
      ) {
        PampaTheme(EngineSettings(themeMode = if (rtl) ThemeMode.DARK else ThemeMode.LIGHT)) {
          val host = rememberFluidGlassModalHostState()
          val backdrop = rememberGlassBackdrop()
          CompositionLocalProvider(LocalFluidGlassModalHostState provides host) {
            Box(Modifier.fillMaxSize()) {
              PlaybackBar(player, status, follow = true, onFollow = { error("Follow changed") })
              FluidGlassModalHost(state = host, backdrop = backdrop)
            }
          }
        }
      }
    }
  }

  @Test fun keyboardCanChooseAValueAtDoubleSizeInRtl() {
    show(Playback("p", 123, 1000), rtl = true)
    val button = rule.onNodeWithContentDescription("Velocità di riproduzione, \u20661×\u2069")
    button.assertIsDisplayed().requestFocus()
    button.performKeyInput { pressKey(Key.Enter) }
    rule.onNode(hasText("\u20661×\u2069") and isSelected()).assertIsDisplayed()
    val target = hasText("\u20661,25×\u2069")
    for (i in NotebookPlayer.SPEEDS.indices) {
      if (rule.onAllNodes(target and isFocused()).fetchSemanticsNodes().isNotEmpty()) break
      rule.onRoot().performKeyInput { pressKey(Key.Tab) }
    }
    rule.onNode(target).assertIsDisplayed().assertIsFocused().performKeyInput { pressKey(Key.Enter) }
    rule.waitForIdle()
    verifySequence { player.setSpeed(1.25f) }
  }

  @Test @Config(qualifiers = "en-w320dp-h640dp-mdpi")
  fun englishWarningReflectsTheActualSpeedAndTheMenuStillWorks() {
    show(Playback("p", 450, 1000, speed = 1.5f, speedUnavailable = true), rtl = false)
    rule.onNodeWithText("Speed unavailable. Using 1.5×.").assertIsDisplayed()
    rule.onNodeWithContentDescription("Playback speed, 1.5×").assertIsDisplayed().performClick()
    rule.onNode(hasText("1.5×") and isSelected()).assertIsDisplayed()
    rule.onNodeWithText("0.75×").assertIsDisplayed().performClick()
    verifySequence { player.setSpeed(0.75f) }
  }
}
