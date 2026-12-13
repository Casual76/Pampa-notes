package dev.pampa.pampanotes.quaderno.editor

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Choreographer
import android.view.FrameMetrics
import android.view.InputDevice
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.Window
import android.widget.FrameLayout
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import dev.pampa.pampanotes.quaderno.QuadernoActivity
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * N1 sull'emulatore: 200 tratti scelti col lazo seguono il dito fotogramma per fotogramma. Un evento per fotogramma,
 * consegnato prima del disegno come l'input vero: ogni disegno deve mostrare l'ultimo evento (zero fotogrammi indietro),
 * senza ricostruire geometrie. I tempi dei fotogrammi si registrano e basta: l'emulatore software non dice niente del
 * Tab S9.
 */
@RunWith(AndroidJUnit4::class)
class SelectionLiveDeviceTest {
  private val runner = InstrumentationRegistry.getInstrumentation()

  @Test fun twoHundredSelectedStrokesFollowTheDragOnEveryFrame() {
    val context = runner.targetContext
    assumeTrue(context.packageName == "dev.pampa.pampanotes.quaderno")
    ActivityScenario.launch(QuadernoActivity::class.java).use { scenario ->
      lateinit var sheet: NotebookSheet
      var recording = false
      var still = false
      var expected = 0f
      var startLeft = 0f
      var edits = 0
      val lags = Collections.synchronizedList(ArrayList<Float>())
      val frames = Collections.synchronizedList(ArrayList<Long>())
      val stillFrames = Collections.synchronizedList(ArrayList<Long>())
      val strokes = List(200) { i ->
        PenStroke("s$i", Brush.MONOLINE, Color.BLACK, 4f, InkPoints.Builder().apply {
          add(100f + (i % 20) * 20f, 100f + (i / 20) * 20f, 0, .5f)
          add(112f + (i % 20) * 20f, 100f + (i / 20) * 20f, 20, .5f)
        }.build())
      }
      scenario.onActivity { activity ->
        sheet = NotebookSheet(activity)
        sheet.onChange = { edits++ }
        sheet.bind(NotePage(strokes = strokes), NotebookTools(selected = EditorTool.LASSO, lassoPartial = false,
          writingGuide = false), dark = false, paginated = false)
        val host = FrameLayout(activity)
        host.setBackgroundColor(Color.WHITE)
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        host.addView(sheet, FrameLayout.LayoutParams(match, match))
        activity.addContentView(host, ViewGroup.LayoutParams(match, match))
        sheet.viewTreeObserver.addOnDrawListener(ViewTreeObserver.OnDrawListener {
          if (!recording) return@OnDrawListener
          val outline = sheet.selectionOutline() ?: return@OnDrawListener
          lags += expected - (outline.left - startLeft)
        })
        activity.window.addOnFrameMetricsAvailableListener(Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
          if (recording) frames += metrics.getMetric(FrameMetrics.TOTAL_DURATION)
          if (still) stillFrames += metrics.getMetric(FrameMetrics.TOTAL_DURATION)
        }, Handler(Looper.getMainLooper()))
      }
      val deadline = SystemClock.uptimeMillis() + 60_000
      var ready = false
      while (!ready && SystemClock.uptimeMillis() < deadline) {
        runner.runOnMainSync { ready = sheet.transform != null && sheet.width > 0 }
        if (!ready) SystemClock.sleep(100)
      }
      assertTrue("Il foglio non è pronto", ready)

      var down = 0L
      fun dispatch(action: Int, at: SheetPoint) {
        val view = requireNotNull(sheet.transform)
        val screen = view.toScreen(at)
        val now = SystemClock.uptimeMillis()
        if (action == MotionEvent.ACTION_DOWN) down = now
        val props = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_STYLUS }
        val coords = MotionEvent.PointerCoords().apply { x = screen.x.toFloat(); y = screen.y.toFloat(); pressure = .6f }
        val event = MotionEvent.obtain(down, now, action, 1, arrayOf(props), arrayOf(coords), 0, 0, 1f, 1f, 0, 0,
          InputDevice.SOURCE_STYLUS, 0)
        try { sheet.dispatchTouchEvent(event) } finally { event.recycle() }
      }
      fun send(action: Int, x: Double, y: Double) = runner.runOnMainSync { dispatch(action, SheetPoint(x, y)) }

      // Il lazo a rettangolo attorno ai 200 tratti.
      send(MotionEvent.ACTION_DOWN, 80.0, 80.0)
      send(MotionEvent.ACTION_MOVE, 520.0, 80.0)
      send(MotionEvent.ACTION_MOVE, 520.0, 320.0)
      send(MotionEvent.ACTION_MOVE, 80.0, 320.0)
      send(MotionEvent.ACTION_UP, 80.0, 320.0)
      var selected = 0
      runner.runOnMainSync { selected = sheet.selectedObjects()?.first?.size ?: 0 }
      assertEquals(200, selected)
      SystemClock.sleep(500)

      var builds = 0
      var scale = 1.0
      runner.runOnMainSync {
        builds = sheet.inkGeometryBuilds
        scale = requireNotNull(sheet.transform).scale
        startLeft = requireNotNull(sheet.selectionOutline()).left
      }
      // Il riferimento: la stessa pagina ridisegnata ferma, un fotogramma alla volta.
      val baseline = CountDownLatch(1)
      runner.runOnMainSync {
        still = true
        Choreographer.getInstance().postFrameCallback(object : Choreographer.FrameCallback {
          var step = 0
          override fun doFrame(frameTimeNanos: Long) {
            step++
            sheet.invalidate()
            if (step < 30) Choreographer.getInstance().postFrameCallback(this) else baseline.countDown()
          }
        })
      }
      assertTrue(baseline.await(120, TimeUnit.SECONDS))
      SystemClock.sleep(500)
      runner.runOnMainSync { still = false }
      val steps = 60
      val finished = CountDownLatch(1)
      runner.runOnMainSync {
        dispatch(MotionEvent.ACTION_DOWN, SheetPoint(300.0, 200.0))
        recording = true
        Choreographer.getInstance().postFrameCallback(object : Choreographer.FrameCallback {
          var step = 0
          override fun doFrame(frameTimeNanos: Long) {
            step++
            dispatch(MotionEvent.ACTION_MOVE, SheetPoint(300.0 + step * 5, 200.0 + step * 2))
            expected = (step * 5 * scale).toFloat()
            if (step < steps) Choreographer.getInstance().postFrameCallback(this) else finished.countDown()
          }
        })
      }
      assertTrue(finished.await(120, TimeUnit.SECONDS))
      SystemClock.sleep(500)
      runner.runOnMainSync { recording = false }

      var after = 0
      var origin = SheetPoint(0.0, 0.0)
      runner.runOnMainSync {
        after = sheet.inkGeometryBuilds
        origin = requireNotNull(sheet.transform).toScreen(SheetPoint(0.0, 0.0)).let { SheetPoint(it.x, it.y) }
      }
      assertEquals("Geometrie ricostruite durante lo spostamento", builds, after)
      // Prima del sollevamento il foglio non ha ancora cambiato pagina, ma sullo schermo il lavoro è già spostato.
      assertEquals(0, edits)
      val moving = windowPixels(scenario, sheet)
      save(moving, "n1-selection-moving.png")
      fun at(x: Double, y: Double) = intArrayOf((origin.x + x * scale).roundToInt(), (origin.y + y * scale).roundToInt())
      // Un tratto in mezzo alla selezione (s105): agli angoli le maniglie coprono la carta.
      val moved = at(206.0 + steps * 5, 200.0 + steps * 2)
      val left = at(206.0, 200.0)
      assertTrue("Il tratto spostato non c'è", dark(moving, moved[0], moved[1], 3))
      assertFalse("Il tratto è rimasto anche al suo posto", dark(moving, left[0], left[1], 1))

      send(MotionEvent.ACTION_UP, 300.0 + steps * 5, 200.0 + steps * 2)
      var first = 0f
      runner.runOnMainSync { first = sheet.page.strokes.first().points.x(0) }
      assertEquals(1, edits)
      assertEquals(100f + steps * 5, first, .01f)
      SystemClock.sleep(500)
      val lifted = windowPixels(scenario, sheet)
      save(lifted, "n1-selection-lifted.png")
      assertTrue("Al sollevamento il tratto è saltato", dark(lifted, moved[0], moved[1], 3))

      val drawn = synchronized(lags) { lags.toList() }
      val behind = drawn.count { it > 5 * scale * 1.01 }
      val totals = synchronized(frames) { frames.toList() }.map { it / 1e6 }.sorted()
      val idle = synchronized(stillFrames) { stillFrames.toList() }.map { it / 1e6 }.sorted()
      val report = ("N1 lazo, 200 tratti: disegni %d, indietro di più di un evento %d; fotogrammi in movimento %d " +
        "p50=%.1f p95=%.1f max=%.1f ms; ferma %d p50=%.1f p95=%.1f ms")
        .format(drawn.size, behind, totals.size, totals.getOrElse(totals.size / 2) { -1.0 },
          totals.getOrElse(totals.size * 95 / 100) { -1.0 }, totals.lastOrNull() ?: -1.0, idle.size,
          idle.getOrElse(idle.size / 2) { -1.0 }, idle.getOrElse(idle.size * 95 / 100) { -1.0 })
      Log.i("QuadernoSelection", report)
      runner.sendStatus(0, android.os.Bundle().apply { putString("selectionLive", report) })
      assertTrue("Nessun disegno durante lo spostamento", drawn.isNotEmpty())
      assertEquals("Disegni rimasti indietro: $report", 0, behind)
    }
  }

  private fun save(pixels: Bitmap, name: String) {
    java.io.File(runner.targetContext.filesDir, name).outputStream().use {
      pixels.compress(Bitmap.CompressFormat.PNG, 100, it)
    }
  }

  private fun windowPixels(scenario: ActivityScenario<QuadernoActivity>, sheet: NotebookSheet): Bitmap {
    lateinit var frame: Bitmap
    val copied = CountDownLatch(1)
    var code = -1
    scenario.onActivity { activity ->
      val at = IntArray(2)
      sheet.getLocationInWindow(at)
      frame = createBitmap(sheet.width, sheet.height)
      PixelCopy.request(activity.window, Rect(at[0], at[1], at[0] + sheet.width, at[1] + sheet.height), frame, {
        code = it
        copied.countDown()
      }, Handler(Looper.getMainLooper()))
    }
    assertTrue(copied.await(30, TimeUnit.SECONDS))
    assertEquals(PixelCopy.SUCCESS, code)
    return frame
  }

  private fun dark(pixels: Bitmap, x: Int, y: Int, radius: Int): Boolean {
    for (dy in -radius..radius) for (dx in -radius..radius) {
      val px = x + dx
      val py = y + dy
      if (px !in 0 until pixels.width || py !in 0 until pixels.height) continue
      val c = pixels.getPixel(px, py)
      if (Color.red(c) < 90 && Color.green(c) < 90 && Color.blue(c) < 90) return true
    }
    return false
  }
}
