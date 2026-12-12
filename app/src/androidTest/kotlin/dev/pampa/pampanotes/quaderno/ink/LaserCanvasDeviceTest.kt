package dev.pampa.pampanotes.quaderno.ink

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.View
import android.view.ViewGroup
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import dev.pampa.pampanotes.quaderno.QuadernoActivity
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** PixelCopy reads only the white, synthetic test panel in this app's own window. */
@RunWith(AndroidJUnit4::class)
class LaserCanvasDeviceTest {
  @Test fun anAcceleratedWindowShowsThreeDistinctTrailsAndAChangingSpectrum() {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    assumeTrue(context.packageName == "dev.pampa.pampanotes.quaderno")
    ActivityScenario.launch(QuadernoActivity::class.java).use { scenario ->
      val ready = CountDownLatch(1)
      var accelerated = false
      lateinit var panel: View
      scenario.onActivity { activity ->
        panel = object : View(activity) {
          private val light = LaserTrail()
          private val stroke = PenStroke(brush = Brush.MONOLINE, points = InkPoints.Builder(2).apply {
            add(20f, 0f, 0)
            add(232f, 0f, 156)
          }.build())
          private val transform = Matrix()
          override fun onDraw(canvas: Canvas) {
            accelerated = canvas.isHardwareAccelerated
            canvas.drawColor(Color.WHITE)
            for ((i, type) in listOf(LaserStyle.SOLID, LaserStyle.OUTLINE, LaserStyle.DOT, LaserStyle.SOLID).withIndex()) {
              transform.setTranslate(0f, 28f + i * 44)
              light.draw(canvas, stroke, transform, 1f, type, i == 3, Color.RED)
            }
            postOnAnimation { ready.countDown() }
          }
        }
        val host = android.widget.FrameLayout(activity)
        host.addView(panel, android.widget.FrameLayout.LayoutParams(256, 200, android.view.Gravity.CENTER))
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        activity.addContentView(host, ViewGroup.LayoutParams(match, match))
      }
      assertTrue("No frame was submitted", ready.await(60, TimeUnit.SECONDS))
      assertTrue("This test needs a hardware Canvas", accelerated)
      val frame = createBitmap(256, 200, Bitmap.Config.ARGB_8888)
      try {
        val copied = CountDownLatch(1)
        var code = -1
        scenario.onActivity { activity ->
          val at = IntArray(2)
          panel.getLocationInWindow(at)
          assertEquals(frame.width, panel.width)
          assertEquals(frame.height, panel.height)
          val clip = Rect(at[0], at[1], at[0] + panel.width, at[1] + panel.height)
          PixelCopy.request(activity.window, clip, frame, {
            code = it
            copied.countDown()
          }, Handler(Looper.getMainLooper()))
        }
        assertTrue("No PixelCopy callback", copied.await(60, TimeUnit.SECONDS))
        assertEquals(PixelCopy.SUCCESS, code)
        fun red(x: Int, y: Int) = frame.getPixel(x, y).let { Color.red(it) > Color.blue(it) + 60 }
        assertTrue("Solid center", red(180, 28))
        assertEquals("Hollow center", Color.WHITE, frame.getPixel(180, 72))
        assertTrue("Hollow upper rail", (67..69).any { red(180, it) })
        assertTrue("Hollow lower rail", (75..77).any { red(180, it) })
        assertTrue("Dot center", red(232, 116))
        assertTrue("Dot leaves no trail", (109..123).all { frame.getPixel(180, it) == Color.WHITE })
        val colors = (50..221 step 4).map { frame.getPixel(it, 160) }
        assertTrue(colors.any { Color.green(it) > Color.red(it) + 32 })
        assertTrue(colors.any { Color.red(it) > Color.green(it) + 32 })
      } finally { frame.recycle() }
    }
  }
}
