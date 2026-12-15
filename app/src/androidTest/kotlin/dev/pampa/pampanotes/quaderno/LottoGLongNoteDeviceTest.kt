package dev.pampa.pampanotes.quaderno

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Build
import android.os.Debug
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View.MeasureSpec
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.pampa.pampanotes.core.quaderno.S07
import dev.pampa.pampanotes.core.quaderno.diagnostics.N7Thresholds
import dev.pampa.pampanotes.core.quaderno.diagnostics.PerfSeries
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.editing.SaveState
import dev.pampa.pampanotes.core.quaderno.editing.SaveTiming
import dev.pampa.pampanotes.core.quaderno.ink.InkEdits
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.editor.Grip
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import dev.pampa.pampanotes.quaderno.editor.SheetBitmaps
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import kotlin.random.Random
import kotlin.system.measureNanoTime
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** S07 sintetico. Ogni metodo possiede una sola directory privata e un foglio software senza finestra. */
@RunWith(AndroidJUnit4::class)
class LottoGLongNoteDeviceTest {
  private val emulated = Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish" ||
    Build.FINGERPRINT.startsWith("generic")
  private val enforceThresholds = !emulated &&
    !InstrumentationRegistry.getArguments().getString("quadernoNoThresholds").toBoolean()
  private val viewportWidth = if (emulated) 400 else 1600
  private val viewportHeight = if (emulated) 600 else 2400

  /** Come use, ma con chiusura sospendibile anche se la prova è stata annullata. */
  private suspend fun withCleanup(cleanup: suspend () -> Unit, body: suspend () -> Unit) {
    var failure: Throwable? = null
    try {
      body()
    } catch (error: Throwable) {
      failure = error
      throw error
    } finally {
      try {
        withContext(NonCancellable) { cleanup() }
      } catch (error: Throwable) {
        if (failure == null) throw error
        if (failure !== error) failure.addSuppressed(error)
      }
    }
  }

  private fun probe(name: String, test: suspend Lab.() -> Unit) = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    assumeTrue(context.packageName == "dev.pampa.pampanotes.quaderno")
    val root = File(context.cacheDir, "lotto-g-${UUID.randomUUID()}")
    check(root.mkdir())
    withCleanup({
      val deleted = root.deleteRecursively()
      Log.i("QuadernoLongNote", "$name.cleanup=$deleted")
      check(deleted) { "$name: pulizia incompleta" }
    }) {
      val lab = Lab(name, context, root)
      lab.metric("emulated", if (emulated) 1 else 0)
      lab.metric("api", Build.VERSION.SDK_INT)
      lab.metric("thresholds", if (enforceThresholds) 1 else 0)
      lab.metric("viewportWidthPx", viewportWidth)
      lab.metric("viewportHeightPx", viewportHeight)
      lab.generate()
      lab.test()
      val reopened = NotebookStore(lab.library).load(lab.id)
      lab.verify(reopened)
      val page = reopened.pages.single()
      lab.metric("strokes", page.strokes.size)
      lab.metric("samples", page.strokes.sumOf { it.points.size })
      lab.metric("images", page.images.size)
    }
  }

  private inner class Lab(val name: String, base: Context, root: File) {
    val library = File(root, "library").apply { check(mkdir()) }
    private val sources = File(root, "sources").apply { check(mkdir()) }
    private val scratch = File(root, "scratch").apply { check(mkdir()) }
    val context = object : ContextWrapper(base) {
      override fun getApplicationContext(): Context = this
      override fun getCacheDir(): File = scratch
    }
    val id = "s07"
    val pn = File(library, "$id.pn")

    fun metric(key: String, value: Number) {
      Log.i("QuadernoLongNote", "$name.$key=$value")
    }

    fun summary(key: String, times: List<Long>): Double {
      check(times.isNotEmpty())
      val series = PerfSeries(times.size)
      times.forEach(series::record)
      val stats = series.summary()
      metric("$key.count", stats.count)
      metric("$key.p50Ms", stats.p50Ms)
      metric("$key.p95Ms", stats.p95Ms)
      metric("$key.maxMs", stats.maxMs)
      return stats.p95Ms
    }

    fun generate() {
      val files = mutableMapOf<String, File>()
      val images = List(S07.IMAGES) { i ->
        val file = File(sources, "$i.png")
        writePhoto(i, file)
        val asset = Asset(NotebookArchive.sha256(file), file.length(), "image/png")
        check(files.put(asset.sha256, file) == null)
        PageImage(id = "photo-$i", asset = asset, left = 132f + (i % 3) * 268f,
          top = 70f + 696f * i - (if (i % 8 == 1) 435f else 0f), width = 800f, height = 504f,
          crop = if (i % 3 == 0) Crop(.05f, .08f, .92f, .94f) else Crop(),
          rotation = when (i % 7) { 0 -> 12f; 4 -> -17f; else -> 0f })
      }
      val note = NotebookDocument(info = NoteInfo(id = id), pages = listOf(S07.page(images)))
      NotebookStore(library).save(note, files)
      files.values.forEach { check(it.delete()) }
      check(sources.list()?.isEmpty() == true)
      metric("pnBytes", pn.length())
    }

    fun verify(note: NotebookDocument, added: Int = 0) {
      assertFalse(note.paginated)
      assertTrue(note.missingMedia.isEmpty())
      val page = note.pages.single()
      assertEquals(S07.WIDTH, page.width, 0f)
      assertEquals(S07.HEIGHT, page.height, 0f)
      assertEquals(S07.STROKES + added, page.strokes.size)
      assertEquals(S07.SAMPLES + added * 122, page.strokes.sumOf { it.points.size })
      assertEquals(S07.IMAGES, page.images.size)
      assertEquals(S07.IMAGES, page.images.map { it.asset.sha256 }.toSet().size)
      assertEquals(7, page.strokes.count { it.id.startsWith("formula-") && it.points.y(0) > 38_000f })
    }

    suspend fun closeSession(session: NotebookSession) {
      withCleanup({
        val closed = session.finishIfSaved(session.state.value.document.revision)
        Log.i("QuadernoLongNote", "$name.finish=$closed")
        check(closed) { "$name: sessione non chiusa" }
      }) {
        val flushed = session.flush()
        Log.i("QuadernoLongNote", "$name.flush=$flushed")
        check(flushed) { "$name: salvataggio non confermato" }
      }
    }

    /** Apertura nuova per ogni giro, senza riferimenti allo store o ai buffer usati per la generazione. */
    suspend fun open(
      times: MutableMap<String, Long> = mutableMapOf(),
      onLoad: suspend () -> Unit = {},
      beforeSave: () -> Unit = {},
      cacheBytes: Int? = null,
      body: suspend ViewportRun.() -> Unit,
    ) {
      val start = System.nanoTime()
      val store = NotebookStore(library)
      val media = NotebookMedia(context, store)
      val loading = System.nanoTime()
      val note = store.load(id)
      times["load"] = System.nanoTime() - loading
      onLoad()
      val sessionStart = System.nanoTime()
      val session = NotebookSession(note) { doc, files ->
        beforeSave()
        store.save(doc, files)
      }
      times["session"] = System.nanoTime() - sessionStart
      withCleanup({ closeSession(session) }) {
        withContext(Dispatchers.Main.immediate) {
          val run = ViewportRun(this@Lab, media, session, start, cacheBytes)
          withCleanup({
            run.close()
            Log.i("QuadernoLongNote", "$name.viewportClosed=true")
          }) {
            assertEquals(0L, run.cache.photoRequests)
            assertEquals(0L, run.media.photoDecodes)
            run.body()
          }
        }
        verify(note)
      }
    }
  }

  /** PNG con fondo traslucido, bordi trasparenti, tratteggio sottile e numero di fascia leggibile. */
  private fun writePhoto(i: Int, file: File) {
    val image = Bitmap.createBitmap(800, 504, Bitmap.Config.ARGB_8888)
    try {
      val canvas = Canvas(image)
      val paint = Paint(Paint.ANTI_ALIAS_FLAG)
      val random = Random(707 + i)
      paint.color = Color.HSVToColor(160, floatArrayOf((i * 43 % 360).toFloat(), .6f, .9f))
      canvas.drawRect(25f, 20f, 775f, 484f, paint)
      paint.color = Color.DKGRAY
      paint.strokeWidth = 1f
      repeat(96) {
        val x = random.nextInt(50, 730).toFloat()
        val y = random.nextInt(70, 430).toFloat()
        canvas.drawLine(x, y, x + 20f, y + random.nextInt(-16, 16), paint)
      }
      paint.textSize = 64f
      canvas.drawText("S07 / ${i + 1}", 200f, 250f, paint)
      file.outputStream().use { check(image.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    } finally { image.recycle() }
  }

  private inner class ViewportRun(
    lab: Lab, val media: NotebookMedia, val session: NotebookSession, val startNs: Long, cacheBytes: Int?,
  ) {
    private val jobs = SupervisorJob()
    private val scope = CoroutineScope(jobs + Dispatchers.Main.immediate)
    val cache = if (cacheBytes == null) SheetBitmaps(lab.id, media, scope)
      else SheetBitmaps(lab.id, media, scope, maxBytes = cacheBytes)
    val target = Bitmap.createBitmap(viewportWidth, viewportHeight, Bitmap.Config.ARGB_8888)
    private val canvas = Canvas(target)
    private val drawn = hashSetOf<Asset>()
    private var targetY = 0.0
    private var targetZoom = 1.0
    var readyAtNs = 0L
      private set
    private var failed = false
    val sheet = NotebookSheet(lab.context).apply {
      cache.onFailure = { failed = true }
      onVisiblePages = { pages, prefetch -> cache.bindVisible(pages, prefetch, sheet = this) }
      bitmap = { asset, index ->
        val load = session.state.value.save == SaveState.SAVED
        cache.get(this, asset, index, load).also { if (it != null) drawn.add(asset) }
      }
      commitPage = { before, after -> session.editFrom(before, after) }
      bind(session.state.value.page, NotebookTools(), dark = false, paginated = false)
      measure(MeasureSpec.makeMeasureSpec(viewportWidth, MeasureSpec.EXACTLY),
        MeasureSpec.makeMeasureSpec(viewportHeight, MeasureSpec.EXACTLY))
      layout(0, 0, measuredWidth, measuredHeight)
    }

    fun move(y: Double, zoom: Double = 1.0) {
      targetY = y
      targetZoom = zoom
      sheet.restore(SheetPoint(800.0, y), zoom)
    }

    // Riferimento indipendente dal filtro e dalla trasformazione della vista. Intersezione esatta
    // del rettangolo richiesto con le foto ruotate della fixture tramite il lazo lineare, senza grafia.
    private fun checkDrawnPhotos(requirePhotos: Boolean) {
      val width = S07.WIDTH / targetZoom
      val height = width * viewportHeight / viewportWidth
      val left = (S07.WIDTH - width) / 2
      val top = (targetY - height / 2).coerceIn(0.0, S07.HEIGHT - height)
      val polygon = listOf(SheetPoint(left, top), SheetPoint(left + width, top),
        SheetPoint(left + width, top + height), SheetPoint(left, top + height))
      val page = session.state.value.page
      val expected = InkEdits.select(page, polygon, pens = false, highlighters = false, images = true, partial = true)
      if (targetZoom == 1.0 && targetY == 0.0) assertEquals((0..3).map { "photo-$it" }.toSet(), expected)
      if (targetZoom == 1.0 && targetY == S07.HEIGHT.toDouble()) {
        assertEquals((51..54).map { "photo-$it" }.toSet(), expected)
      }
      if (requirePhotos) assertTrue(expected.isNotEmpty())
      val actual = page.images.filter { it.asset in drawn }.mapTo(hashSetOf()) { it.id }
      if (targetZoom == 1.0 && (targetY == 0.0 || targetY == S07.HEIGHT.toDouble())) assertEquals(expected, actual)
      else assertTrue("Foto mancanti: ${expected - actual}", actual.containsAll(expected))
    }

    fun draw(): Long {
      drawn.clear()
      return measureNanoTime { sheet.draw(canvas) }
    }

    suspend fun ready(requirePhotos: Boolean = true): Long {
      jobs.children.toList().joinAll()
      val elapsed = draw()
      // Un ripiego già disegnabile può aver richiesto una risoluzione superiore in questo stesso draw.
      jobs.children.toList().joinAll()
      readyAtNs = System.nanoTime()
      assertFalse(failed)
      checkDrawnPhotos(requirePhotos)
      assertTrue(cache.cachedBytes <= cache.budgetBytes)
      return elapsed
    }

    suspend fun close() {
      cache.dispose()
      jobs.cancelAndJoin()
      cache.pdf.dispose()
      target.recycle()
    }
  }

  @Test fun g01OpenToFirstUsableBand() = probe("G01") {
    val count = if (emulated) 2 else 20
    metric("openings", count)
    val samples = List(count) { mutableMapOf<String, Long>() }
    for (sample in samples) {
      open(sample) {
        var checked = 0
        sample["index"] = measureNanoTime {
          checked = sheet.inkIndex.prepareSnapshot(sheet.page.strokes, Rect(0, 0, 1600, 2400))
        }
        assertTrue(checked in 1 until S07.STROKES)
        assertEquals(1, sheet.inkIndex.rebuilds)
        sample["firstDraw"] = draw()
        ready()
        sample["usable"] = readyAtNs - startNs
        assertTrue(media.photoDecodes in 1L until S07.IMAGES.toLong())
      }
    }
    for (key in samples.first().keys) {
      metric("$key.firstMs", samples.first().getValue(key) / 1e6)
      summary("$key.repeat", samples.drop(1).map { it.getValue(key) })
    }
    val p95 = summary("usable", samples.map { it.getValue("usable") })
    if (enforceThresholds) assertTrue("Prima zona p95 $p95 ms", p95 <= N7Thresholds.OPEN_P95_TARGET_MS)
  }

  @Test fun g02MemoryAcrossOpenScrollZoomAndClose() = probe("G02") {
    val baseline = mutableMapOf<String, Long>()
    val peaks = mutableMapOf<String, Long>()
    suspend fun sample(phase: String, run: ViewportRun? = null) {
      val runtime = Runtime.getRuntime()
      val values = mapOf(
        "javaBytes" to (runtime.totalMemory() - runtime.freeMemory()),
        "nativeBytes" to Debug.getNativeHeapAllocatedSize(),
        "photoBytes" to (run?.cache?.cachedBytes?.toLong() ?: 0L),
        "viewportBytes" to (run?.target?.allocationByteCount?.toLong() ?: 0L),
        "pssBytes" to withContext(Dispatchers.IO) { Debug.getPss() * 1024L },
      )
      for ((key, bytes) in values) {
        metric("$phase.$key", bytes)
        if (phase == "baseline") baseline[key] = bytes
        peaks[key] = maxOf(peaks[key] ?: 0L, bytes)
      }
    }
    // Massimi osservati ai confini delle fasi. Il campionamento PSS resta separato dalle prove di tempo.
    Runtime.getRuntime().gc()
    sample("baseline")
    open(onLoad = { sample("load") }) {
      metric("cacheBudgetBytes", cache.budgetBytes)
      draw()
      sample("firstDraw", this)
      ready()
      sample("photos", this)
      for (i in 1..5) {
        move(S07.HEIGHT.toDouble() * i / 5)
        draw()
        ready()
        sample("scroll$i", this)
      }
      move(S07.HEIGHT.toDouble(), 3.0)
      draw()
      ready(requirePhotos = false)
      sample("zoom", this)
    }
    sample("closed")
    open {
      draw()
      ready()
      sample("reopened", this)
    }
    for ((key, bytes) in peaks) {
      metric("peak.$key", bytes)
      metric("increase.$key", bytes - baseline.getValue(key))
    }
  }

  @Test fun g03FiveOffscreenTripsColdAndWarm() = probe("G03") {
    val steps = if (emulated) 2 else 16
    metric("stepsPerDirection", steps)
    metric("trips", 5)
    val moves = mutableListOf<Long>()
    val draws = mutableListOf<Long>()
    val totals = mutableListOf<Long>()
    val cold = mutableListOf<Long>()
    val warm = mutableListOf<Long>()
    open {
      suspend fun frame(y: Double, zoom: Double = 1.0) {
        val movement = measureNanoTime { move(y, zoom) }
        val before = sheet.inkGeometryBuilds
        val first = draw()
        moves += movement
        draws += first
        totals += movement + first
        val built = sheet.inkGeometryBuilds
        if (built > before) cold += first else warm += first
        val repeat = ready(requirePhotos = false)
        assertEquals(built, sheet.inkGeometryBuilds)
        warm += repeat
      }
      val bottom = S07.HEIGHT.toDouble()
      repeat(5) {
        for (i in 0..steps) frame(bottom * i / steps)
        frame(bottom, 3.0)
        for (i in steps downTo 0) frame(bottom * i / steps)
      }
      metric("geometryBuilds", sheet.inkGeometryBuilds)
      metric("indexRebuilds", sheet.inkIndex.rebuilds)
      assertEquals(1, sheet.inkIndex.rebuilds)
    }
    summary("move", moves)
    summary("draw", draws)
    summary("moveAndDraw", totals)
    summary("cold", cold)
    summary("warm", warm)
  }

  @Test fun g04PhotosFollowViewportAndReuseFirstBand() = probe("G04") {
    val release = CountDownLatch(1)
    // Le sei fasce visitano 23 originali da 800 × 504 (35,38 MiB ARGB). G02 usa il budget del dispositivo.
    open(beforeSave = { release.await() }, cacheBytes = 40 shl 20) {
      metric("cacheBudgetBytes", cache.budgetBytes)
      metric("load.decodes", media.photoDecodes)
      try {
        session.favorite(true)
        assertEquals(SaveState.SAVING, session.state.value.save)
        draw()
        assertEquals(0L, cache.photoRequests)
      } finally { release.countDown() }
      assertTrue(session.flush())
      draw()
      ready()
      val first = media.photoDecodes
      metric("first.decodes", first)
      assertTrue(first in 1L until S07.IMAGES.toLong())
      // Nessuna sospensione fra i passaggi: le vecchie letture non possono rientrare sul main prima dell'ultima zona.
      for (i in 1..4) {
        move(S07.HEIGHT.toDouble() * i / 5)
        draw()
      }
      val start = System.nanoTime()
      move(S07.HEIGHT.toDouble())
      draw()
      ready()
      metric("last.readyMs", (readyAtNs - start) / 1e6)
      // Una lettura già entrata in mediaLock termina anche se la fascia cambia nel frattempo.
      assertEquals(cache.photoRequests, cache.photoCancellations + media.photoDecodes)
      assertTrue(media.photoDecodes > first && media.photoDecodes < S07.IMAGES)
      val beforeReturn = cache.photoRequests
      val decodedBeforeReturn = media.photoDecodes
      move(0.0)
      draw()
      ready()
      metric("return.requests", cache.photoRequests - beforeReturn)
      metric("requests", cache.photoRequests)
      metric("decodes", media.photoDecodes)
      metric("cancelled", cache.photoCancellations)
      metric("cacheReadsIncludingFallback", cache.photoCacheReadsIncludingFallback)
      metric("cacheBytes", cache.cachedBytes)
      assertEquals(beforeReturn, cache.photoRequests)
      assertEquals(decodedBeforeReturn, media.photoDecodes)
    }
  }

  private fun sendPen(sheet: NotebookSheet, action: Int, at: SheetPoint, down: Long, step: Int): Long {
    val pen = MotionEvent.PointerProperties().apply {
      id = 1
      toolType = MotionEvent.TOOL_TYPE_STYLUS
    }
    val screen = sheet.pageToScreen(at)
    val coords = MotionEvent.PointerCoords().apply {
      x = screen.x.toFloat()
      y = screen.y.toFloat()
      pressure = .6f
    }
    val event = MotionEvent.obtain(down, down + step * 8L, action, 1, arrayOf(pen), arrayOf(coords), 0, 0,
      1f, 1f, 0, 0, InputDevice.SOURCE_STYLUS, 0)
    return try { measureNanoTime { sheet.dispatchTouchEvent(event) } } finally { event.recycle() }
  }

  @Test fun g05LassoAcrossBandsMatchesLinearAndMovesGroup() = probe("G05") {
    val rectangle = listOf(SheetPoint(80.0, 1600.0), SheetPoint(1520.0, 1600.0),
      SheetPoint(1520.0, 3200.0), SheetPoint(80.0, 3200.0))
    val freehand = listOf(SheetPoint(480.0, 2100.0), SheetPoint(960.0, 2000.0), SheetPoint(1150.0, 2420.0),
      SheetPoint(880.0, 2700.0), SheetPoint(460.0, 2500.0))
    open {
      val original = sheet.page
      move(S07.CROSSING_Y.toDouble())
      draw()
      ready()
      val nearby = sheet.strokesNear(460.0, 2000.0, 1150.0, 2700.0)
      metric("candidates", nearby.size)
      assertEquals(1, nearby.count { it.id == "cross-0" })
      assertTrue(nearby.size < S07.STROKES / 10)
      for (rect in listOf(true, false)) for (partial in listOf(true, false)) {
        sheet.clearSelection()
        val tools = NotebookTools(selected = EditorTool.LASSO, rectangle = rect, lassoPartial = partial)
        sheet.bind(original, tools, false, false)
        val polygon = if (rect) rectangle else freehand
        val expected = withContext(Dispatchers.Default) {
          InkEdits.select(original, polygon, true, true, true, partial, true)
        }
        val down = SystemClock.uptimeMillis()
        val path = if (rect) listOf(polygon[0], polygon[2]) else polygon
        sendPen(sheet, MotionEvent.ACTION_DOWN, path.first(), down, 0)
        for (i in 1 until path.lastIndex) sendPen(sheet, MotionEvent.ACTION_MOVE, path[i], down, i)
        val release = sendPen(sheet, MotionEvent.ACTION_UP, path.last(), down, path.lastIndex)
        val key = (if (rect) "rectangle" else "freehand") + (if (partial) "Partial" else "Whole")
        metric("$key.releaseMs", release / 1e6)
        metric("$key.selected", sheet.selection.ids.size)
        assertEquals(expected, sheet.selection.ids)
        assertEquals(partial, "cross-0" in expected)
      }

      val selected = sheet.lasso(rectangle, NotebookTools())
      val strokes = original.strokes.filter { it.id in selected }.take(200)
      val photos = original.images.filter { it.id in selected }
      assertEquals(200, strokes.size)
      assertTrue(photos.isNotEmpty())
      val ids = strokes.mapTo(hashSetOf()) { it.id } + photos.map { it.id }
      sheet.selection.select(ids)
      sheet.selection.begin(Grip.MOVE, SheetPoint(800.0, 2400.0))
      sheet.selection.drag(SheetPoint(810.0, 2420.0))
      sheet.selection.finish()
      val moved = sheet.page
      val byId = moved.strokes.associateBy { it.id }
      for (stroke in strokes) {
        assertEquals(stroke.points.translated(10f, 20f), byId.getValue(stroke.id).points)
      }
      for (photo in photos) {
        assertEquals(photo.copy(left = photo.left + 10f, top = photo.top + 20f), moved.images.single { it.id == photo.id })
      }
      session.undo()
      assertEquals(original, session.state.value.page)
      session.redo()
      assertEquals(moved, session.state.value.page)
      session.undo()
      assertEquals(original, session.state.value.page)
      assertTrue(session.flush())
    }
  }

  private fun counters(): Map<String, Long> = runCatching {
    File("/proc/self/io").readLines().filter { it.startsWith("rchar:") || it.startsWith("wchar:") }
      .associate { it.substringBefore(':') to it.substringAfter(':').trim().toLong() }
  }.getOrDefault(emptyMap())

  @Test fun g06IsolatedAndBurstSavesAfterLoad() = probe("G06") {
    val isolated = if (emulated) 3 else 100
    val burst = 100
    val count = isolated + burst
    metric("isolated.commands", isolated)
    metric("burst.commands", burst)
    val store = NotebookStore(library)
    val note = store.load(id)
    verify(note)
    val page = note.pages.single()
    val timings = mutableListOf<SaveTiming>()
    // Solo nel test conserviamo l'istante di ogni singolo comando per pesare correttamente la raffica.
    val owner = Thread.currentThread()
    val commands = ArrayList<Long>(count + 1)
    val session = NotebookSession(note, { p, _ -> p }, store::saveObserved, observeSave = { timings += it },
      nanoTime = { System.nanoTime().also { if (Thread.currentThread() === owner) commands += it } })
    val size = pn.length()
    val before = counters()
    withCleanup({ closeSession(session) }) {
      repeat(count) { i ->
        val old = session.state.value.page
        val stroke = page.strokes[i].copy(id = "new-$i", points = page.strokes[i].points.translated(2f, 3f))
        val next = old.copy(strokes = StrokeAppend(old.strokes, stroke))
        assertNotNull(session.editFrom(old, next))
        if (i < isolated) assertTrue(session.flush())
      }
      assertTrue(session.flush())
      val after = counters()
      for ((key, bytes) in before) after[key]?.let { metric("$key.bytes", it - bytes) }
      metric("pnGrowthBytes", pn.length() - size)
      metric("publications", timings.size)
      metric("first.commandToPreparedMs", (requireNotNull(timings.first().preparedNs) - commands.first()) / 1e6)
      metric("first.commandToSavedMs", (requireNotNull(timings.first().savedNs) - commands.first()) / 1e6)
      assertEquals(count, commands.size)
      assertEquals(count.toLong(), timings.last().sequence)
      val prepared = mutableListOf<Long>()
      val saved = mutableListOf<Long>()
      val queue = mutableListOf<Long>()
      for (attempt in timings) {
        val first = prepared.size
        val end = attempt.sequence.toInt()
        assertTrue(end > first)
        assertEquals(commands[first].toLong(), attempt.firstCommandNs)
        assertEquals(commands[end - 1].toLong(), attempt.lastCommandNs)
        val ready = requireNotNull(attempt.preparedNs)
        val done = requireNotNull(attempt.savedNs)
        assertTrue(attempt.lastCommandNs <= attempt.startedNs && attempt.startedNs <= ready && ready <= done)
        for (i in first until end) {
          queue += attempt.startedNs - commands[i]
          prepared += ready - commands[i]
          saved += done - commands[i]
        }
      }
      val isolatedP95 = summary("isolated.commandToPrepared", prepared.take(isolated))
      val burstP95 = summary("burst.commandToPrepared", prepared.drop(isolated))
      summary("isolated.commandToSaved", saved.take(isolated))
      summary("burst.commandToSaved", saved.drop(isolated))
      summary("queue", queue)
      summary("writeToPrepared", timings.map { requireNotNull(it.preparedNs) - it.startedNs })
      summary("install", timings.map { requireNotNull(it.savedNs) - requireNotNull(it.preparedNs) })
      val fresh = NotebookStore(library)
      val reopened = fresh.load(id)
      verify(reopened, added = count)
      assertEquals(session.state.value.document, reopened)
      val photos = reopened.pages.single().images.distinctBy { it.asset.sha256 }
      assertEquals(S07.IMAGES, photos.size)
      for (image in photos) fresh.verifyAsset(id, image.asset)
      metric("verifiedAssetDigests", photos.size)
      // Verifica anche il ritorno al campione S07 esatto, fuori dalle misure.
      session.edit(page)
      assertTrue(session.flush())
      verify(NotebookStore(library).load(id))
      if (enforceThresholds) {
        assertTrue("Isolati p95 $isolatedP95 ms", isolatedP95 <= N7Thresholds.SAVE_P95_TARGET_MS)
        assertTrue("Raffica p95 $burstP95 ms", burstP95 <= N7Thresholds.SAVE_P95_TARGET_MS)
      }
    }
  }
}
