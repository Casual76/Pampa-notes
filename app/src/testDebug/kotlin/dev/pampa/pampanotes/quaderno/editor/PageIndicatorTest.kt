package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.ui.theme.PampaTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** N2a · «Pagina N di M» compare a ogni cambio, si annuncia senza rubare il fuoco e se ne va. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "it-w411dp-h860dp-xhdpi")
class PageIndicatorTest {
  @get:Rule val rule = createComposeRule()
  private val app = ApplicationProvider.getApplicationContext<Application>()

  @Test fun theIndicatorAnnouncesTheNewPageAndThenFadesKeepingItsLiveRegion() {
    var index by mutableIntStateOf(0)
    rule.mainClock.autoAdvance = false
    rule.setContent { PampaTheme(EngineSettings()) { PageIndicator(index, 5) } }
    rule.mainClock.advanceTimeBy(300)
    rule.onNodeWithContentDescription(app.getString(R.string.qn_page, 1, 5)).assertExists()
    rule.mainClock.advanceTimeBy(VISIBLE_MS + 2_000)
    // Recensione N2a · Il nodo resta: svanisce solo la trasparenza, e la regione viva non si ricrea a ogni cambio.
    rule.onNodeWithContentDescription(app.getString(R.string.qn_page, 1, 5))
      .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    rule.runOnUiThread {
      index = 1
      Snapshot.sendApplyNotifications()
    }
    rule.mainClock.advanceTimeBy(300)
    rule.onNodeWithContentDescription(app.getString(R.string.qn_page, 2, 5))
      .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
    rule.onNodeWithContentDescription(app.getString(R.string.qn_page, 1, 5)).assertDoesNotExist()
    rule.mainClock.advanceTimeBy(VISIBLE_MS + 2_000)
    rule.onNodeWithContentDescription(app.getString(R.string.qn_page, 2, 5)).assertExists()
  }
}
