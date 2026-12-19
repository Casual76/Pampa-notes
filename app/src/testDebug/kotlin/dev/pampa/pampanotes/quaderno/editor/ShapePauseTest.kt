package dev.pampa.pampanotes.quaderno.editor

import android.app.Activity
import android.app.Application
import android.os.Looper
import android.widget.FrameLayout
import java.time.Duration
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w1080dp-h780dp-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ShapePauseTest {
  @get:Rule val folder = TemporaryFolder()

  private fun trace(gesture: ShapeLesson.Gesture, wet: Boolean = false, highlighter: Boolean = false) = runBlocking {
    for (zoom in listOf(.75, 1.0, 3.0)) {
      val activity = Robolectric.buildActivity(Activity::class.java).setup()
      try {
        val surface = FrameLayout(activity.get())
        val sheet = NotebookSheet(activity.get())
        sheet.wet.surfaceFactory = { _, scene -> if (wet) FakeWetSurface(sheet.context, scene) else null }
        activity.get().setContentView(surface)
        surface.addView(sheet, FrameLayout.LayoutParams(1080, 780))
        val looper = shadowOf(Looper.getMainLooper())
        looper.idle()
        if (wet) sheet.wet.attach()
        ShapeLesson(folder.newFolder()).write(sheet, gesture, zoom, highlighter, checkWet = wet) { looper.idleFor(Duration.ofMillis(it)) }
      } finally { activity.close() }
    }
  }

  @Test fun theLastSmallMovementIsPartOfTheLine() = trace(ShapeLesson.Gesture.SHORT_END)
  @Test fun aStationaryTipCanKeepChangingPressure() = trace(ShapeLesson.Gesture.PRESSURE, wet = true)
  @Test fun slowInkKeepsTheWholeTrace() = trace(ShapeLesson.Gesture.SLOW)
  @Test fun slowMarkerKeepsTheWholeTrace() = trace(ShapeLesson.Gesture.SLOW, highlighter = true)
  @Test fun aPauseWithSmallOscillationsCanRestoreTheWholeOriginal() = trace(ShapeLesson.Gesture.HOLD)
  @Test fun aSlowRestartAfterAnActualPauseRestoresTheCurve() = trace(ShapeLesson.Gesture.RESUME)
  @Test fun aSlowRestartRemovesTheStraightPreviewFromWetInk() = trace(ShapeLesson.Gesture.RESUME, wet = true)
  @Test fun aRealPauseIsRecognizedOnTheWetLayer() = trace(ShapeLesson.Gesture.HOLD, wet = true)
}
