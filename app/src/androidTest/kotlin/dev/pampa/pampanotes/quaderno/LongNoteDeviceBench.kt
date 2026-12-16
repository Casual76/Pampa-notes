package dev.pampa.pampanotes.quaderno

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.View.MeasureSpec
import androidx.test.platform.app.InstrumentationRegistry
import dev.pampa.pampanotes.core.quaderno.S07
import dev.pampa.pampanotes.core.quaderno.diagnostics.N7Thresholds
import dev.pampa.pampanotes.core.quaderno.diagnostics.PerfSeries
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.editing.SaveState
import dev.pampa.pampanotes.core.quaderno.ink.InkEdits
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import dev.pampa.pampanotes.quaderno.editor.SheetBitmaps
import dev.pampa.pampanotes.quaderno.ink.ColdDrawStats
import dev.pampa.pampanotes.quaderno.ink.ColdTapeCases
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import java.io.File
import java.util.UUID
import kotlin.random.Random
import kotlin.system.measureNanoTime
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue

/** S07 sintetico. Ogni metodo possiede una sola directory privata e un foglio software senza finestra. */
abstract class LongNoteDeviceBench {
  internal val emulated = Build.HARDWARE == "ranchu" || Build.HARDWARE == "goldfish" ||
    Build.FINGERPRINT.startsWith("generic")
  internal val enforceThresholds = !emulated &&
    !InstrumentationRegistry.getArguments().getString("quadernoNoThresholds").toBoolean()
  private val viewportWidth = if (emulated) 400 else 1600
  private val viewportHeight = if (emulated) 600 else 2400

  /** Come use, ma con chiusura sospendibile anche se la prova è stata annullata. */
  internal suspend fun withCleanup(cleanup: suspend () -> Unit, body: suspend () -> Unit) {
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

  internal fun probe(name: String, generate: Boolean = true, test: suspend Lab.() -> Unit) = runBlocking {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    assumeTrue(context.packageName == "dev.pampa.pampanotes.quaderno")
    val root = File(context.cacheDir, "lotto-${name.first().lowercaseChar()}-${UUID.randomUUID()}")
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
      if (generate) lab.generate()
      lab.test()
      if (!generate) return@withCleanup
      val reopened = NotebookStore(lab.library).load(lab.id)
      lab.verify(reopened)
      val page = reopened.pages.single()
      lab.metric("strokes", page.strokes.size)
      lab.metric("samples", page.strokes.sumOf { it.points.size })
      lab.metric("images", page.images.size)
    }
  }

  internal inner class Lab(val name: String, base: Context, root: File) {
    val library = File(root, "library").apply { check(mkdir()) }
    private val sources = File(root, "sources").apply { check(mkdir()) }
    private val scratch = File(root, "scratch").apply { check(mkdir()) }
    val context = object : ContextWrapper(base) {
      override fun getApplicationContext(): Context = this
      override fun getCacheDir(): File = scratch
    }
    val id = "s07"
    val pn = File(library, "$id.pn")

    var variantLabel: String? = null

    /** Un Bundle per chiamata, una riga stream per misura. G01/G03 e H usano lo stesso
     * prefisso. Il runner trasmette le righe con sendStatus, fuori dai tempi dei disegni. */
    fun report(vararg rows: String) {
      val variant = variantLabel?.let { " variant=$it" }.orEmpty()
      val lines = rows.joinToString("\n", prefix = "\n", postfix = "\n") { "QUADERNO_H test=$name$variant $it" }
      InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply { putString("stream", lines) })
    }

    fun gain(metric: String, fullMs: Double, optimizedMs: Double) {
      report("phase=gain variant=hand baseline=handFull metric=$metric fullMs=$fullMs optimizedMs=$optimizedMs " +
        "speedup=${fullMs / optimizedMs}")
    }

    fun phases(run: Int, stats: ColdDrawStats, details: String) = with(stats) {
      val prefix = "run=$run"
      val brushes = Brush.entries.joinToString(" ") { "${it.name}=${builds[it.ordinal]} ${it.name}Ms=${geometryNs[it.ordinal] / 1e6}" }
      report(
        "$prefix phase=index strokes=$indexed blocks=$blocks samples=$samples ms=${indexNs / 1e6}",
        "$prefix phase=query candidates=$candidates visible=$visible newWindows=$newWindows points=$points ms=${queryNs / 1e6}",
        "$prefix phase=cache hits=$hits misses=$misses evictions=$evictions ms=${cacheNs / 1e6}",
        "$prefix phase=geometry $brushes ordinary=$ordinaryBuilds long=$longBuilds",
        "$prefix phase=tape builds=${builds[Brush.TAPE.ordinal]} inputSegments=$inputSegments emittedSegments=$emittedSegments " +
          "unions=$unions unionMs=${unionNs / 1e6} roughenMs=${roughenNs / 1e6} rasterMs=${tapeRasterNs / 1e6}",
        "$prefix phase=paper ms=${paperNs / 1e6}",
        "$prefix phase=photos examined=$photosExamined visible=$photosVisible ms=${photoNs / 1e6} waitMs=${photoWaitNs / 1e6}",
        "$prefix phase=total drawMs=${totalNs / 1e6} $details",
      )
    }

    fun metric(key: String, value: Number) {
      Log.i("QuadernoLongNote", "$name.$key=$value")
      if (name.startsWith("H") || name == "G01" || name == "G03") report("phase=summary $key=$value")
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
    suspend fun openNote(
      times: MutableMap<String, Long> = mutableMapOf(),
      onLoad: suspend () -> Unit = {},
      beforeSave: () -> Unit = {},
      cacheBytes: Int? = null,
      stats: ColdDrawStats? = null,
      variant: ((NotePage) -> NotePage)? = null,
      optimizeTapes: Boolean = true,
      body: suspend ViewportRun.() -> Unit,
    ) {
      val start = System.nanoTime()
      val store = NotebookStore(library)
      val media = NotebookMedia(context, store)
      val loading = System.nanoTime()
      val note = store.load(id)
      times["load"] = System.nanoTime() - loading
      onLoad()
      val input = if (variant == null) note else note.copy(pages = listOf(variant(note.pages.single())))
      val sessionStart = System.nanoTime()
      val session = NotebookSession(input) { doc, files ->
        beforeSave()
        store.save(doc, files)
      }
      times["session"] = System.nanoTime() - sessionStart
      withCleanup({ closeSession(session) }) {
        withContext(Dispatchers.Main.immediate) {
          val run = ViewportRun(this@Lab, media, session, start, cacheBytes, stats, optimizeTapes)
          withCleanup({
            run.close()
            Log.i("QuadernoLongNote", "$name.viewportClosed=true")
          }) {
            run.initialize()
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

  internal inner class ViewportRun(
    lab: Lab, val media: NotebookMedia, val session: NotebookSession, val startNs: Long, cacheBytes: Int?,
    stats: ColdDrawStats?, optimizeTapes: Boolean,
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
    val sheet = NotebookSheet(lab.context, optimizeTapes).apply {
      drawStats = stats
      cache.onFailure = { failed = true }
      onVisiblePages = { pages, prefetch -> cache.bindVisible(pages, prefetch, sheet = this) }
      bitmap = { asset, index ->
        val load = session.state.value.save == SaveState.SAVED
        cache.get(this, asset, index, load).also { if (it != null) drawn.add(asset) }
      }
      commitPage = { before, after -> session.editFrom(before, after) }
    }

    fun initialize() = with(sheet) {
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
      if (page.images.isNotEmpty() && targetZoom == 1.0 && targetY == 0.0) assertEquals((0..3).map { "photo-$it" }.toSet(), expected)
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
      val elapsed = measureNanoTime { sheet.draw(canvas) }
      sheet.drawStats?.let { it.totalNs += elapsed }
      return elapsed
    }

    private suspend fun awaitPhotos() {
      val stats = sheet.drawStats
      val start = if (stats == null) 0L else System.nanoTime()
      jobs.children.toList().joinAll()
      stats?.let { it.photoWaitNs += System.nanoTime() - start }
    }

    suspend fun ready(requirePhotos: Boolean = true): Long {
      awaitPhotos()
      val elapsed = draw()
      // Un ripiego già disegnabile può aver richiesto una risoluzione superiore in questo stesso draw.
      awaitPhotos()
      readyAtNs = System.nanoTime()
      assertFalse(failed)
      checkDrawnPhotos(requirePhotos)
      assertTrue(cache.cachedBytes <= cache.budgetBytes)
      return elapsed
    }

    suspend fun close() {
      sheet.drawStats = null
      withCleanup({ target.recycle() }) {
        withCleanup({ cache.pdf.dispose() }) {
          withCleanup({ jobs.cancelAndJoin() }) { cache.dispose() }
        }
      }
    }
  }

  internal fun openings(name: String, observe: Boolean) = probe(name) {
    val count = if (emulated) 2 else 20
    metric("openings", count)
    val samples = List(count) { mutableMapOf<String, Long>() }
    for ((i, sample) in samples.withIndex()) {
      val stats = if (observe) ColdDrawStats() else null
      val preparation = if (observe) ColdDrawStats() else null
      openNote(sample) {
        var checked = 0
        sample["index"] = measureNanoTime {
          checked = sheet.inkIndex.prepareSnapshot(sheet.page.strokes, Rect(0, 0, 1600, 2400), preparation)
        }
        assertTrue(checked in 1 until S07.STROKES)
        assertEquals(1, sheet.inkIndex.rebuilds)
        if (stats != null) sheet.drawStats = stats
        sample["firstDraw"] = draw()
        val firstCandidates = stats?.candidates
        sample["readyDraw"] = ready()
        sample["usable"] = readyAtNs - startNs
        if (stats != null && preparation != null) {
          assertEquals(S07.STROKES, preparation.indexed)
          assertEquals(680_489L, preparation.samples)
          assertEquals(checked, preparation.candidates)
          assertEquals(0, stats.indexed)
          assertEquals(2 * requireNotNull(firstCandidates), stats.candidates)
        }
        assertTrue(media.photoDecodes in 1L until S07.IMAGES.toLong())
      }
      val times = sample.entries.joinToString(" ") { "${it.key}Ms=${it.value / 1e6}" }
      if (preparation != null) with(preparation) {
        report("run=${i + 1} phase=prepare strokes=$indexed blocks=$blocks samples=${preparation.samples} indexMs=${indexNs / 1e6} " +
          "candidates=$candidates visible=$visible newWindows=$newWindows points=$points queryMs=${queryNs / 1e6}")
      }
      if (stats != null) phases(i + 1, stats, times) else report("run=${i + 1} phase=total $times")
    }
    for (key in samples.first().keys) {
      metric("$key.firstMs", samples.first().getValue(key) / 1e6)
      summary("$key.repeat", samples.drop(1).map { it.getValue(key) })
    }
    val p95 = summary("usable", samples.map { it.getValue("usable") })
    if (enforceThresholds) assertTrue("Prima zona p95 $p95 ms", p95 <= N7Thresholds.OPEN_P95_TARGET_MS)
  }

  private class TripTimes(val cold: Double, val warm: Double, val newTapes: Double?)

  internal fun trips(name: String, observe: Boolean) = probe(name) {
    val regular = measureTrips(observe, if (observe) "full" else null)
    val hand = if (observe) {
      val optimized = measureTrips(true, "hand")
      val reference = measureTrips(true, "handFull")
      variantLabel = null
      gain("cold.p95", reference.cold, optimized.cold)
      gain("newTapes.p95", requireNotNull(reference.newTapes), requireNotNull(optimized.newTapes))
      optimized
    } else null
    if (enforceThresholds) for (times in listOfNotNull(regular, hand)) {
      val kind = if (times === regular) "S07" else "hand"
      assertTrue("$kind disegno a freddo p95 ${times.cold} ms", times.cold <= 500.0)
      assertTrue("$kind disegno a caldo p95 ${times.warm} ms", times.warm <= 100.0)
    }
  }

  private suspend fun Lab.measureTrips(observe: Boolean, variant: String?): TripTimes {
    variantLabel = variant
    val steps = if (emulated) 2 else 16
    metric("stepsPerDirection", steps)
    metric("trips", 5)
    val moves = mutableListOf<Long>()
    val draws = mutableListOf<Long>()
    val totals = mutableListOf<Long>()
    val cold = mutableListOf<Long>()
    val warm = mutableListOf<Long>()
    val frames = mutableListOf<ColdDrawStats>()
    val pageVariant: ((NotePage) -> NotePage)? = if (variant == "hand" || variant == "handFull") {
      ColdTapeCases::handPage
    } else null
    openNote(variant = pageVariant, optimizeTapes = variant != "handFull") {
      suspend fun frame(y: Double, zoom: Double = 1.0) {
        fun observeDraw() {
          if (observe) sheet.drawStats = ColdDrawStats().also { frames.add(it) }
        }
        observeDraw()
        val movement = measureNanoTime { move(y, zoom) }
        val before = sheet.inkGeometryBuilds
        val beforeTape = sheet.inkTapeBuilds
        val first = draw()
        moves += movement
        draws += first
        totals += movement + first
        val built = sheet.inkGeometryBuilds
        val tapeBuilt = sheet.inkTapeBuilds
        if (built > before || tapeBuilt > beforeTape) cold += first else warm += first
        observeDraw()
        val repeat = ready(requirePhotos = false)
        assertEquals(built, sheet.inkGeometryBuilds)
        assertEquals(tapeBuilt, sheet.inkTapeBuilds)
        warm += repeat
      }
      val bottom = S07.HEIGHT.toDouble()
      repeat(5) {
        for (i in 0..steps) frame(bottom * i / steps)
        frame(bottom, 3.0)
        for (i in steps downTo 0) frame(bottom * i / steps)
      }
      metric("geometryBuilds", sheet.inkGeometryBuilds)
      metric("tapeBuilds", sheet.inkTapeBuilds)
      metric("indexRebuilds", sheet.inkIndex.rebuilds)
      assertEquals(1, sheet.inkIndex.rebuilds)
    }
    summary("move", moves)
    summary("draw", draws)
    summary("moveAndDraw", totals)
    var newTapeP95: Double? = null
    if (observe) {
      val newTapes = mutableListOf<Long>()
      val onlyLong = mutableListOf<Long>()
      val ordinary = mutableListOf<Long>()
      for ((i, stats) in frames.withIndex()) {
        val tapes = stats.builds[Brush.TAPE.ordinal] > 0
        if (tapes) newTapes += stats.totalNs
        if (stats.ordinaryBuilds > 0) ordinary += stats.totalNs
        if (!tapes && stats.ordinaryBuilds == 0 && stats.longBuilds > 0) onlyLong += stats.totalNs
        val kind = when {
          tapes && stats.ordinaryBuilds > 0 -> "tape+ordinary"
          tapes -> "tape"
          stats.ordinaryBuilds > 0 -> "ordinary"
          stats.longBuilds > 0 -> "longOnly"
          else -> "warm"
        }
        val step = i / 2
        val move = if (i % 2 == 0) moves[step] else 0L
        phases(i + 1, stats, "step=${step + 1} pass=${i % 2 + 1} kind=$kind moveMs=${move / 1e6}")
      }
      for ((key, times) in listOf("newTapes" to newTapes, "onlyLongWindows" to onlyLong, "newOrdinary" to ordinary)) {
        if (times.isEmpty()) metric("$key.count", 0) else {
          val p95 = summary(key, times)
          if (key == "newTapes") newTapeP95 = p95
        }
      }
    }
    val coldP95 = summary("cold", cold)
    val warmP95 = summary("warm", warm)
    return TripTimes(coldP95, warmP95, newTapeP95)
  }
}
