package dev.pampa.pampanotes.quaderno.ink

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import androidx.core.graphics.createBitmap
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.quaderno.QuadernoActivity
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import dev.pampa.pampanotes.quaderno.tools.PenPreset
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * D40 sull'emulatore: il tratto in corso è sullo schermo (strato bagnato) prima che il foglio lo disegni, e dopo la
 * pausa passa al foglio senza sparire. Misura anche, per ogni punto, evento → fine del disegno sullo strato contro
 * evento → primo disegno del foglio. Solo eventi sintetici su una pagina vuota; la latenza vera si giudica sul tablet.
 */
@RunWith(AndroidJUnit4::class)
class WetInkDeviceTest {
  private val runner = InstrumentationRegistry.getInstrumentation()

  @Test fun theStrokeInProgressReachesTheScreenBeforeTheSheetDrawsItAndStaysAfterTheHandoff() {
    val context = runner.targetContext
    assumeTrue(context.packageName == "dev.pampa.pampanotes.quaderno")
    assumeTrue("Il front buffer chiede Android 10", Build.VERSION.SDK_INT >= 29)
    ActivityScenario.launch(QuadernoActivity::class.java).use { scenario ->
      lateinit var sheet: NotebookSheet
      val draws = Collections.synchronizedList(ArrayList<Long>())
      val wet = Collections.synchronizedList(ArrayList<LongArray>())
      scenario.onActivity { activity ->
        sheet = NotebookSheet(activity)
        sheet.bind(NotePage(), NotebookTools(pen = PenPreset(Brush.MONOLINE, Color.BLACK, 6f), shapes = false,
          writingGuide = false), dark = false, paginated = false)
        sheet.wet.latency.listener = { event, received, drawn -> wet += longArrayOf(event, received, drawn) }
        val host = FrameLayout(activity)
        host.setBackgroundColor(Color.WHITE)
        host.addView(sheet, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        activity.addContentView(host, ViewGroup.LayoutParams(match, match))
        sheet.viewTreeObserver.addOnDrawListener(ViewTreeObserver.OnDrawListener { draws += System.nanoTime() })
      }
      val deadline = SystemClock.uptimeMillis() + 60_000
      var ready = false
      while (!ready && SystemClock.uptimeMillis() < deadline) {
        runner.runOnMainSync { ready = sheet.wet.available && sheet.transform != null }
        if (!ready) SystemClock.sleep(100)
      }
      assertTrue("Lo strato bagnato non è pronto", ready)

      var down = 0L
      fun send(action: Int, x: Float, y: Float) {
        runner.runOnMainSync {
          val now = SystemClock.uptimeMillis()
          if (action == MotionEvent.ACTION_DOWN) down = now
          val props = MotionEvent.PointerProperties().apply {
            id = 0
            toolType = MotionEvent.TOOL_TYPE_STYLUS
          }
          val coords = MotionEvent.PointerCoords().apply {
            this.x = x
            this.y = y
            pressure = .7f
          }
          val event = MotionEvent.obtain(down, now, action, 1, arrayOf(props), arrayOf(coords), 0, 0, 1f, 1f, 0, 0,
            InputDevice.SOURCE_STYLUS, 0)
          try { sheet.dispatchTouchEvent(event) } finally { event.recycle() }
        }
      }

      val y = 300f
      send(MotionEvent.ACTION_DOWN, 120f, y)
      send(MotionEvent.ACTION_MOVE, 121f, y)
      var firstWet: java.lang.ref.WeakReference<Any>? = null
      runner.runOnMainSync { firstWet = java.lang.ref.WeakReference(requireNotNull(sheet.wet.currentWet)) }
      for (i in 1..40) {
        SystemClock.sleep(16)
        send(MotionEvent.ACTION_MOVE, 120f + i * 12f, y + (i % 4) * 3f)
      }
      // Sull'emulatore senza KVM il disegno arranca: si aspetta che lo strato abbia smaltito gli eventi.
      var seen = -1
      val settle = SystemClock.uptimeMillis() + 30_000
      while (SystemClock.uptimeMillis() < settle && seen != wet.size) {
        seen = wet.size
        SystemClock.sleep(1000)
      }
      // graphics-core tiene ogni gettone finché lo strato non si svuota: il primo tratto bagnato non deve restarci.
      repeat(10) {
        Runtime.getRuntime().gc()
        if (firstWet?.get() != null) SystemClock.sleep(100)
      }
      assertNull("Il primo tratto bagnato è ancora trattenuto", firstWet?.get())
      var drawing = false
      runner.runOnMainSync { drawing = sheet.wet.drawing }
      assertTrue("Il tratto in corso non è sullo strato", drawing)
      // Sullo schermo il tratto c'è; nella finestra del foglio no: lo mostra solo lo strato.
      val shown = screenshot()
      val window = windowPixels(scenario, sheet)
      val at = IntArray(2)
      runner.runOnMainSync { sheet.getLocationOnScreen(at) }
      val inkX = 120 + 5 * 12
      val inkY = y.toInt() + 3
      var state = ""
      runner.runOnMainSync {
        val child = (0 until sheet.childCount).map { sheet.getChildAt(it) }.firstOrNull { it is android.view.SurfaceView }
        state = "punti sullo strato ${wet.size}, a schermo ${at.toList()}, foglio ${sheet.width}x${sheet.height} " +
          "scala ${sheet.transform?.scale}, strato ${child?.width}x${child?.height} " +
          "spostato ${child?.translationX},${child?.translationY} valido ${sheet.wet.available}"
      }
      save(shown, "wet-screen.png")
      save(window, "wet-window.png")
      Log.i("QuadernoInk", state)
      assertTrue("Tratto assente dallo schermo: $state", dark(shown, at[0] + inkX, at[1] + inkY, radius = 6))
      assertFalse("Il foglio disegna ancora il tratto in corso", dark(window, inkX, inkY, radius = 6))

      send(MotionEvent.ACTION_UP, 120f + 41 * 12f, y)
      var pending = emptySet<String>()
      runner.runOnMainSync { pending = sheet.wet.pending }
      assertEquals(1, pending.size)
      assertTrue(dark(screenshot(), at[0] + inkX, at[1] + inkY, radius = 6))
      // Dopo la pausa il foglio lo disegna da sé, e sullo schermo non è mai sparito.
      var handed = false
      val wait = SystemClock.uptimeMillis() + 30_000
      while (!handed && SystemClock.uptimeMillis() < wait) {
        SystemClock.sleep(250)
        runner.runOnMainSync {
          val child = (0 until sheet.childCount).map { sheet.getChildAt(it) }.firstOrNull { it is android.view.SurfaceView }
          handed = sheet.wet.pending.isEmpty() && child?.translationX == 0f
        }
      }
      assertTrue("Il passaggio al foglio non si è concluso", handed)
      val after = windowPixels(scenario, sheet)
      save(after, "wet-after.png")
      assertTrue(dark(after, inkX, inkY, radius = 6))
      assertTrue(dark(screenshot(), at[0] + inkX, at[1] + inkY, radius = 6))
      var strokes = 0
      runner.runOnMainSync { strokes = sheet.page.strokes.size }
      assertEquals(1, strokes)

      // Quanto prima del foglio arriva lo strato: per ogni punto, il primo disegno del foglio dopo la consegna.
      val samples = synchronized(wet) { wet.toList() }
      val frames = synchronized(draws) { draws.toList() }.sorted()
      assertTrue("Nessun punto disegnato sullo strato", samples.isNotEmpty())
      val wetMs = samples.map { (it[2] - it[1]) / 1e6 }.sorted()
      val sheetMs = samples.mapNotNull { s -> frames.firstOrNull { it > s[1] }?.let { (it - s[1]) / 1e6 } }.sorted()
      val earlier = samples.count { s -> frames.firstOrNull { it > s[1] }?.let { s[2] < it } ?: true }
      val report = "consegna→strato p50=%.1f p95=%.1f ms | consegna→disegno del foglio p50=%.1f p95=%.1f ms | prima del foglio %d/%d"
        .format(wetMs[wetMs.size / 2], wetMs[wetMs.size * 95 / 100], sheetMs.getOrElse(sheetMs.size / 2) { -1.0 },
          sheetMs.getOrElse(sheetMs.size * 95 / 100) { -1.0 }, earlier, samples.size)
      Log.i("QuadernoInk", report)
      runner.sendStatus(0, android.os.Bundle().apply { putString("wetInk", report) })
      // Il confronto con il foglio si registra e basta: sull'emulatore software (nessun front buffer vero, i disegni
      // superati si saltano) i tempi non dicono niente della latenza sul tablet.

      // Due altri tratti: dove lo strato resta indietro (qui), il ripiego riporta la penna al foglio senza perdere niente.
      for (row in 1..2) {
        val rowY = y + row * 80f
        send(MotionEvent.ACTION_DOWN, 120f, rowY)
        for (i in 1..6) {
          SystemClock.sleep(16)
          send(MotionEvent.ACTION_MOVE, 120f + i * 20f, rowY)
        }
        send(MotionEvent.ACTION_UP, 260f, rowY)
        SystemClock.sleep(1000)
      }
      var enabled = true
      runner.runOnMainSync {
        enabled = sheet.wet.enabled
        strokes = sheet.page.strokes.size
      }
      assertEquals(3, strokes)
      runner.sendStatus(0, android.os.Bundle().apply { putString("wetInkAfterThreeStrokes", if (enabled) "acceso" else "spento") })
      Log.i("QuadernoInk", "strato dopo tre tratti: ${if (enabled) "acceso" else "spento"}")
      if (!enabled) {
        // Spento, il foglio disegna da sé il tratto in corso e quelli finiti.
        SystemClock.sleep(1000)
        assertTrue(dark(windowPixels(scenario, sheet), 240, (y + 160f).toInt(), radius = 6))
      }
    }
  }

  private fun save(pixels: Bitmap, name: String) {
    val dir = runner.targetContext.filesDir
    java.io.File(dir, name).outputStream().use { pixels.compress(Bitmap.CompressFormat.PNG, 100, it) }
  }

  private fun screenshot(): Bitmap = requireNotNull(runner.uiAutomation.takeScreenshot())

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
