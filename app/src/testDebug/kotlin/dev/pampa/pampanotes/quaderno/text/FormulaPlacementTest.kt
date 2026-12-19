package dev.pampa.pampanotes.quaderno.text

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.quaderno.checkFormulaPlacement
import dev.pampa.pampanotes.quaderno.checkPaperBaselines
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
// Robolectric shadows AndroidBidi on 26 with a constant LTR result. AB01 runs the same Arabic assertion on Android 8.
@Config(sdk = [30, 34, 35], application = Application::class)
class FormulaPlacementTest {
  @Test fun changingTheSystemLayoutDirectionKeepsFormulaeOnTheirPrintedSide() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    checkPaperBaselines(app)
    for (width in listOf(420, 713, 1080)) {
      checkFormulaPlacement(app, width, dark = false)
      checkFormulaPlacement(app, width, dark = true)
    }
  }
}
