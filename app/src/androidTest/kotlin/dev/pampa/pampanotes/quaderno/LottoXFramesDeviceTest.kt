package dev.pampa.pampanotes.quaderno

import android.graphics.Canvas
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.Choreographer
import android.view.FrameMetrics
import android.view.ViewGroup
import android.view.Window
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dev.pampa.pampanotes.core.quaderno.S07
import dev.pampa.pampanotes.core.quaderno.diagnostics.MemorySnapshot
import dev.pampa.pampanotes.core.quaderno.diagnostics.N7Status
import dev.pampa.pampanotes.core.quaderno.diagnostics.PerfSeries
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.diagnostics.QuadernoMetrics
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import dev.pampa.pampanotes.quaderno.editor.SheetBitmaps
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import java.io.File
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.math.ceil
import kotlin.math.sin
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

/** Use one instrumentation process per method. The activity has no application library. */
class LottoXFramesDeviceTest : LongNoteDeviceBench() {
  @Test fun x01S07WithPhotos() = probe("X01") {
    val store = NotebookStore(library)
    val page = store.load(id).pages.single()
    assertEquals(S07.SAMPLES, page.strokes.sumOf { it.points.size })
    scroll(page, media = NotebookMedia(context, store))
  }

  @Test fun x02ShortControl() = probe("X02", generate = false) {
    val marker = pairFile()
    marker.delete()
    val key = UUID.randomUUID().toString()
    val before = memory()
    scroll(strip(1), before, pair = key)
    marker.writeText(key)
  }

  @Test fun x03TenTimesAsLong() = probe("X03", generate = false) {
    val marker = pairFile()
    val key = if (marker.isFile && marker.length() == 36L) UUID.fromString(marker.readText()).toString()
      else "standalone"
    if (marker.exists()) check(marker.delete())
    val before = memory()
    scroll(strip(10), before, pair = key)
  }

  // A one-use random value, scoped to this test app's cache across two processes.
  // Never send a device identifier, and never write any part of the notebook here.
  private fun pairFile() = File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir,
    "quaderno-x02-scroll-pair")

  /** Five strokes per row. No shared sample arrays, full-size intermediate S07 or external files. */
  private fun strip(blocks: Int) = NotePage(
    id = "strip", width = S07.WIDTH, height = S07.HEIGHT * blocks,
    strokes = List(blocks * 1_000) { i ->
      val x = 70f + 300f * (i % 5)
      val y = 55f + S07.HEIGHT * (i / 5) / 200f
      val points = InkPoints.Builder(121)
      repeat(121) { j ->
        points.add(x + j * 1.8f, y + sin(j * .17).toFloat() * 14f, j * 3, .65f)
      }
      val brush = when ((i % 1_000) % 25) {
        0 -> Brush.HIGHLIGHTER
        in 1..8 -> Brush.MONOLINE
        else -> Brush.FOUNTAIN
      }
      PenStroke(id = "s-$i", brush = brush, width = if (brush == Brush.HIGHLIGHTER) 14f else 3.5f,
        points = points.buildOwned())
    },
  )

  private suspend fun memory() = QuadernoMetrics.measureProcessMemory(QuadernoMetrics.measureMemory())

  private suspend fun Lab.scroll(
    page: NotePage, before: MemorySnapshot? = null, media: NotebookMedia? = null, pair: String = "standalone",
  ) {
    val loaded = memory()
    val jobs = SupervisorJob()
    val cache = media?.let { SheetBitmaps(id, it, CoroutineScope(jobs + Dispatchers.Main.immediate)) }
    val trips = if (emulated) 1 else 5
    val times = PerfSeries(4096)
    val total = PerfSeries(4096)
    val draw = PerfSeries(4096)
    var active: ScrollJourney? = null
    var failures = 0
    var rendered = 0
    var peakCache = 0
    val observed = hashSetOf<Asset>()
    val available = hashSetOf<Asset>()
    var trackPhotos = false
    val listener = Window.OnFrameMetricsAvailableListener { w, metrics, lost ->
      val trip = active ?: return@OnFrameMetricsAvailableListener
      val deadline = if (Build.VERSION.SDK_INT >= 31) metrics.getMetric(FrameMetrics.DEADLINE) else 0L
      val duration = if (metrics.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 1L) -1L
        else metrics.getMetric(FrameMetrics.TOTAL_DURATION)
      trip.report(metrics.getMetric(FrameMetrics.VSYNC_TIMESTAMP), duration,
        metrics.getMetric(FrameMetrics.DRAW_DURATION), QuadernoMetrics.measuredRefreshHz(w), deadline, lost)
    }
    lateinit var host: FrameLayout
    lateinit var window: Window
    lateinit var sheet: NotebookSheet
    try {
      ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
        scenario.onActivity { activity ->
          window = activity.window
          host = FrameLayout(activity)
          val fill = ViewGroup.LayoutParams.MATCH_PARENT
          activity.addContentView(host, ViewGroup.LayoutParams(fill, fill))
          window.addOnFrameMetricsAvailableListener(listener, Handler(Looper.getMainLooper()))
        }
        try {
          withTimeout(600_000L) {
            withContext(Dispatchers.Main.immediate) {
              do { frame() } while (!host.isLaidOut || !host.hasWindowFocus())
              assertTrue(host.isHardwareAccelerated)
              val empty = memory()
              sheet = object : NotebookSheet(host.context) {
                override fun onDraw(canvas: Canvas) {
                  super.onDraw(canvas)
                  active?.drew()
                  rendered++
                }
              }
              if (cache != null) {
                cache.onFailure = { failures++ }
                sheet.onVisiblePages = { pages, next -> cache.bindVisible(pages, next, sheet = sheet) }
                sheet.bitmap = { asset, index ->
                  cache.get(sheet, asset, index, true).also { bitmap ->
                    if (bitmap != null) {
                      if (trackPhotos) available.add(asset)
                      if (active != null) observed.add(asset)
                    }
                  }
                }
              }
              sheet.bind(page, NotebookTools(), dark = false, paginated = false)
              host.addView(sheet)
              do { frame() } while (!sheet.isLaidOut || sheet.transform == null || rendered == 0)
              val area = sheet.height.toDouble() * page.width / sheet.width
              val travel = page.height - area
              require(travel > 0)
              // On hardware adjacent views overlap by at least 20% including landscape.
              val steps = if (emulated) 3 else ceil(travel / (.8 * area)).toInt().coerceAtLeast(2)
              val changes = 2 * steps + 2
              fun move(step: Int, zoom: Double = 1.0) {
                val visible = area / zoom
                val top = (page.height - visible) * step / steps
                val start = System.nanoTime()
                sheet.restore(SheetPoint(page.width * .5, top + visible * .5), zoom)
                if (active != null) times.record(System.nanoTime() - start)
                assertEquals(zoom, requireNotNull(sheet.transform).zoom, .001)
                val band = requireNotNull(sheet.visibleVerticalBand())
                assertEquals(top, band.first.toDouble(), .5)
                assertEquals(visible, band.second.toDouble(), .5)
              }
              suspend fun awaitPhotos() {
                if (cache == null) return
                withTimeout(30_000L) {
                  do {
                    sheet.invalidate()
                    frame()
                    assertEquals(0, failures)
                  } while (!available.containsAll(sheet.loadableImageAssets))
                }
                peakCache = maxOf(peakCache, cache.cachedBytes)
                assertTrue(peakCache <= cache.budgetBytes)
              }
              trackPhotos = true
              awaitPhotos()
              trackPhotos = false
              repeat(3) { sheet.invalidate(); frame() }
              val peaks = Peaks(empty)
              peaks.observe(memory())
              val density = sheet.resources.displayMetrics.densityDpi
              report("phase=sheet pair=$pair api=" + Build.VERSION.SDK_INT + " density=$density width=" + sheet.width + " height=" + sheet.height +
                " strokes=" + page.strokes.size + " points=" + page.strokes.sumOf { it.points.size } +
                " images=" + page.images.size + " emulated=$emulated thresholds=$enforceThresholds trips=$trips steps=$steps")
              repeat(trips) { number ->
                observed.clear()
                val trip = ScrollJourney(changes, total, draw)
                active = trip
                suspend fun timed(step: Int, zoom: Double = 1.0) {
                  trip.change(frame())
                  move(step, zoom)
                }
                for (i in 1..steps) timed(i)
                timed(steps, 3.0)
                for (i in steps downTo 0) timed(i)
                trip.finish(frame())
                // Wait for a later report, including notifications dropped at the last boundary.
                withTimeout(30_000L) {
                  while (!trip.closed) { sheet.invalidate(); frame() }
                }
                active = null
                val frames = trip.summary()
                report("phase=window trip=" + (number + 1) + " changes=$changes draws=" + trip.draws +
                  " changesDrawn=" + trip.covered + " measured=" + frames.totalFrames +
                  " lost=" + trip.lostReports + " unmeasured=" + trip.unmeasured +
                  " deadlines=" + frames.deadlineFrames + " hz=" + frames.refreshHz +
                  " timely=" + frames.withinBudgetFrames + " observedPercent=" + frames.withinBudgetPercent +
                  " imagesDrawn=" + observed.size + " measuredStatus=" + trip.verdict())
                assertEquals(changes, trip.covered)
                assertTrue("No valid frame reports within the journey", frames.totalFrames > 0)
                if (enforceThresholds) assertEquals(N7Status.PASS, trip.verdict())
              }
              // Separate pass, after each draw and at full zoom. The process map
              // and image waits must not perturb the timed frame measurements.
              val visiblePhotos = hashSetOf<Asset>()
              trackPhotos = true
              suspend fun sample(step: Int, zoom: Double = 1.0) {
                frame()
                val prior = rendered
                available.clear()
                move(step, zoom)
                sheet.invalidate()
                frame()
                assertTrue("Missing traversal at step $step", rendered > prior)
                awaitPhotos()
                visiblePhotos.addAll(available)
                peaks.observe(memory())
              }
              for (i in 0..steps) sample(i)
              sample(steps, 3.0)
              for (i in steps downTo 0) sample(i)
              report("phase=photos loaded=" + visiblePhotos.size + " cacheMaxBytes=$peakCache" +
                " geometryBuilds=" + sheet.inkGeometryBuilds + " tapeBuilds=" + sheet.inkTapeBuilds)
              if (cache != null) {
                assertTrue(visiblePhotos.isNotEmpty())
                if (!emulated) assertEquals(S07.IMAGES, visiblePhotos.size)
              }
              report("phase=memory samples=" + peaks.count + " processBefore=" + before?.processPssBytes +
                " heapBefore=" + before?.javaUsedBytes + " heapLoaded=" + loaded.javaUsedBytes +
                " processLoaded=" + loaded.processPssBytes + " " + peaks.numbers())
              assertEquals(0, failures)
              assertSame(page, sheet.page)
            }
          }
        } finally {
          scenario.onActivity {
            active = null
            window.removeOnFrameMetricsAvailableListener(listener)
          }
        }
      }
    } finally {
      jobs.cancel()
      withContext(NonCancellable + Dispatchers.Main.immediate) { cache?.dispose() }
      jobs.join()
    }
    for ((name, series) in listOf("window" to total, "draw" to draw, "move" to times)) {
      val s = series.summary()
      report("phase=summary series=$name n=" + s.count + " retained=" + s.sampleSize + " p50Ms=" +
        s.p50Ms + " p95Ms=" + s.p95Ms + " maxMs=" + s.maxMs)
    }
  }

  private class Peaks(private val empty: MemorySnapshot) {
    private var heap = empty.javaUsedBytes
    private var native = empty.nativeHeapBytes.takeIf { it > 0 }
    private var graphics = empty.graphicsBytes
    private var process = empty.processPssBytes
    var count = 0
      private set

    fun observe(sample: MemorySnapshot) {
      count++
      heap = maxOf(heap, sample.javaUsedBytes)
      native = native?.let { old -> sample.nativeHeapBytes.takeIf { it > 0 }?.let { maxOf(it, old) } }
      graphics = graphics?.let { old -> sample.graphicsBytes?.let { maxOf(it, old) } }
      process = process?.let { old -> sample.processPssBytes?.let { maxOf(it, old) } }
    }

    fun numbers() = "heapBase=" + empty.javaUsedBytes + " heapMax=$heap " +
      "nativeBase=" + empty.nativeHeapBytes + " nativeMax=$native " +
      "graphicsBase=" + empty.graphicsBytes + " graphicsMax=$graphics " +
      "processBase=" + empty.processPssBytes + " processMax=$process"
  }

  private suspend fun frame(): Long = suspendCancellableCoroutine { continuation ->
    Choreographer.getInstance().postFrameCallback { if (continuation.isActive) continuation.resume(it) }
  }
}
