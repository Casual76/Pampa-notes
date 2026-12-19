package dev.pampa.pampanotes.quaderno

import android.graphics.Canvas
import android.graphics.Color
import android.os.Build
import android.os.Debug
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.Trace
import android.view.Choreographer
import android.view.FrameMetrics
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.Window
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import dev.pampa.pampanotes.core.quaderno.S07
import dev.pampa.pampanotes.core.quaderno.diagnostics.N7Thresholds
import dev.pampa.pampanotes.core.quaderno.diagnostics.PerfSeries
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import dev.pampa.pampanotes.quaderno.ink.ColdDrawStats
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import dev.pampa.pampanotes.quaderno.tools.PenPreset
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test

/** Independent synthetic sheet. No capture of the window, clipboard access, or note publication. */
class LottoPFramesDeviceTest : LongNoteDeviceBench() {
  @Test fun p02HandwritingAndGuideOnAWarmSheet() = probe("P02", generate = false) {
    val page = S07.page()
    val steps = if (emulated) 18 else 120
    val dispatch = PerfSeries()
    val frames = PerfSeries()
    val recording = PerfSeries()
    val wet = PerfSeries()
    var enabled = false
    var dropped = 0
    var excluded = 0
    var noBudget = 0
    var draws = 0
    var timely = 0
    var hz = 0f
    var front = false
    var frontMoves = 0
    var deadlines = 0
    var handedBack = false
    var down = 0L
    val listener = Window.OnFrameMetricsAvailableListener { target, metrics, lost ->
      if (enabled) {
        dropped += lost
        val total = metrics.getMetric(FrameMetrics.TOTAL_DURATION)
        val draw = metrics.getMetric(FrameMetrics.DRAW_DURATION)
        if (metrics.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 1L || total <= 0L || draw !in 0L..total) {
          excluded++
        } else {
          frames.record(total)
          recording.record(draw)
          val deadline = if (Build.VERSION.SDK_INT >= 31) metrics.getMetric(FrameMetrics.DEADLINE) else 0L
          if (deadline > 0) {
            deadlines++
            if (total <= deadline) timely++
          } else {
            val current = target.peekDecorView()?.display?.refreshRate ?: 0f
            if (!current.isFinite() || current <= 0f) noBudget++
            else if (total <= (N7Thresholds.frameBudgetMs(current) * 1e6).toLong()) timely++
          }
        }
      }
    }
    val props = arrayOf(MotionEvent.PointerProperties().apply {
      id = 4
      toolType = MotionEvent.TOOL_TYPE_STYLUS
    })
    val coords = arrayOf(MotionEvent.PointerCoords().apply { pressure = .62f })
    lateinit var sheet: NotebookSheet
    lateinit var window: Window
    fun send(action: Int, x: Int, y: Int) {
      val p = checkNotNull(sheet.transform).toScreen(SheetPoint(x.toDouble(), y.toDouble()))
      coords[0].x = p.x.toFloat()
      coords[0].y = p.y.toFloat()
      assertTrue(p.x >= 0 && p.x < sheet.width && p.y >= 0 && p.y < sheet.height)
      val now = SystemClock.uptimeMillis()
      if (action == MotionEvent.ACTION_DOWN) down = now
      val event = MotionEvent.obtain(down, now, action, 1, props, coords, 0, 0, 1f, 1f, 0, 0,
        InputDevice.SOURCE_STYLUS, 0)
      Trace.beginSection("Quaderno.P02.pen")
      try {
        val start = System.nanoTime()
        val accepted = sheet.dispatchTouchEvent(event)
        dispatch.record(System.nanoTime() - start)
        assertTrue(accepted)
      } finally {
        Trace.endSection()
        event.recycle()
      }
    }
    ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
      scenario.onActivity { activity ->
        window = activity.window
        sheet = object : NotebookSheet(activity) {
          override fun onDraw(canvas: Canvas) {
            if (enabled) draws++
            super.onDraw(canvas)
          }
        }
        sheet.bind(page, NotebookTools(pen = PenPreset(Brush.FOUNTAIN, Color.BLACK, 3f),
          shapes = false, writingGuide = true, keepGuide = true), dark = false, paginated = false)
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        activity.addContentView(FrameLayout(activity).apply {
          setBackgroundColor(Color.WHITE)
          addView(sheet, FrameLayout.LayoutParams(match, match))
        }, ViewGroup.LayoutParams(match, match))
        sheet.wet.latency.listener = { _, received, drawn -> wet.record(drawn - received) }
        window.addOnFrameMetricsAvailableListener(listener, Handler(Looper.getMainLooper()))
      }
      try {
        // Leave time for the software emulator to complete the initial draw.
        withTimeout(if (emulated) 1_200_000L else 240_000L) {
          withContext(Dispatchers.Main) {
            do { frame() } while (sheet.transform == null || !sheet.isLaidOut)
            val layout = checkNotNull(sheet.transform)
            report("phase=laidOut width=" + sheet.width + " height=" + sheet.height + " scale=" + layout.scale)
            hz = sheet.display.refreshRate
            assertTrue(sheet.isHardwareAccelerated)
            repeat(2) { sheet.invalidate(); frame() }
            val built = sheet.inkGeometryBuilds
            repeat(2) { sheet.invalidate(); frame() }
            frame()
            front = sheet.wet.available
            val rebuilt = sheet.inkGeometryBuilds - built
            report("phase=warm steps=$steps built=$built rebuilt=$rebuilt")
            assertEquals("Visible geometry must be reused on a stationary sheet", 0, rebuilt)
            enabled = true
            send(MotionEvent.ACTION_DOWN, 225, 200)
            for (step in 1..steps) {
              frame()
              val y = when (step) {
                1 -> 220
                2 -> 203
                else -> 201 + (step * 7) % 20
              }
              send(MotionEvent.ACTION_MOVE, 225 + 4 * step, y)
              if (sheet.wet.drawing) frontMoves++ else if (frontMoves > 0) handedBack = true
            }
            assertTrue(sheet.writing.active)
            frame()
            send(MotionEvent.ACTION_UP, 230 + 4 * steps, 224)
            if (frontMoves > 0 && sheet.wet.pending.isEmpty()) handedBack = true
            sheet.settleInk()
            repeat(5) { frame() }
            enabled = false
            assertEquals(S07.STROKES + 1, sheet.page.strokes.size)
            val committed = sheet.page.strokes.last().points
            assertEquals(steps + 2, committed.size)
            assertEquals(224f, committed.y(steps + 1), .05f)
            assertSame(committed, committed.compacted())
          }
        }
      } finally {
        scenario.onActivity {
          enabled = false
          window.removeOnFrameMetricsAvailableListener(listener)
          sheet.wet.latency.listener = null
        }
      }
      assertTrue("No frames received", frames.summary().count > 0L)
      assertTrue("The sheet did not draw", draws > 0)
      val mem = Debug.MemoryInfo().also { Debug.getMemoryInfo(it) }
      val sampled = wet.summary().count
      report("phase=window hz=$hz frontAvailable=$front frontMoves=$frontMoves fallback=$handedBack " +
        "wetSamples=$sampled steps=$steps sheetDraws=$draws withinBudget=$timely deadlines=$deadlines " +
        "lostReports=$dropped excluded=$excluded noBudget=$noBudget pssKiB=${mem.totalPss} javaKiB=${mem.getMemoryStat("summary.java-heap")} " +
        "nativeKiB=${mem.getMemoryStat("summary.native-heap")} graphicsKiB=${mem.getMemoryStat("summary.graphics")}")
      for ((key, series) in listOf("dispatch" to dispatch, "window" to frames, "draw" to recording, "wet" to wet)) {
        val s = series.summary()
        report("phase=summary series=$key count=${s.count} p50Ms=${s.p50Ms} p95Ms=${s.p95Ms} maxMs=${s.maxMs}")
      }
    }
  }

  @Test fun p03OnlyBuildVisibleInkInTheRecordingWindow() = probe("P03", generate = false) {
    // At 1x the viewport covers exactly the first 2,400 of 38,454 units.
    val page = NotePage(width = S07.WIDTH, height = S07.HEIGHT, strokes = List(256) { i ->
      val x = 70f + 150f * (i % 10)
      val y = if (i < 10) 150f else 3_000f + 125f * i
      PenStroke(id = "s-$i", brush = Brush.FOUNTAIN, width = 3f, points = InkPoints.Builder().apply {
        add(x, y, 0)
        add(x + 24f, y + 20f, 4)
      }.build())
    })
    var draws = 0
    var visible = 0
    var built = 0
    var repeated = 0
    lateinit var sheet: NotebookSheet
    ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
      scenario.onActivity { activity ->
        sheet = object : NotebookSheet(activity) {
          override fun onDraw(canvas: Canvas) {
            if (transform == null) return super.onDraw(canvas)
            val bounds = canvas.clipBounds
            val stats = ColdDrawStats()
            drawStats = stats
            val before = inkGeometryBuilds
            super.onDraw(canvas)
            drawStats = null
            val added = inkGeometryBuilds - before
            visible = stats.visible
            if (draws++ == 0) {
              built = added
              report("phase=first width=$width height=$height clip=" + bounds.toShortString().replace(' ', '_') +
                " strokes=" + page.strokes.size + " visible=$visible built=$built")
            } else repeated += added
          }
        }
        sheet.bind(page, NotebookTools(), dark = false, paginated = false)
        val match = ViewGroup.LayoutParams.MATCH_PARENT
        activity.addContentView(FrameLayout(activity).apply {
          addView(sheet, FrameLayout.LayoutParams(400, 600))
        }, ViewGroup.LayoutParams(match, match))
      }
      withTimeout(120_000L) {
        withContext(Dispatchers.Main) {
          do { sheet.invalidate(); frame() } while (draws < 2)
          assertTrue(sheet.isHardwareAccelerated)
          assertEquals(400, sheet.width)
          assertEquals(600, sheet.height)
          report("phase=repeat draws=$draws rebuilt=$repeated")
          assertEquals(10, visible)
          assertEquals(10, built)
          assertEquals(0, repeated)
          suspend fun visit(y: Double, zoom: Double, expected: Int) {
            val current = draws
            sheet.restore(SheetPoint(800.0, y), zoom)
            sheet.invalidate()
            do { frame() } while (draws == current)
            report("phase=visit y=$y zoom=$zoom visible=$visible")
            assertEquals(expected, visible)
          }
          // Page coordinates 18,800..21,200 intersect strokes 127..145.
          visit(20_000.0, 1.0, 19)
          val middle = sheet.inkGeometryBuilds
          // At 4x only strokes 134, 135 and 136 occupy the visible column.
          visit(20_000.0, 4.0, 3)
          visit(0.0, 1.0, 10)
          assertEquals(middle, sheet.inkGeometryBuilds)
        }
      }
    }
  }

  private suspend fun frame(): Unit = suspendCancellableCoroutine { continuation ->
    Choreographer.getInstance().postFrameCallback { if (continuation.isActive) continuation.resume(Unit) }
  }
}
