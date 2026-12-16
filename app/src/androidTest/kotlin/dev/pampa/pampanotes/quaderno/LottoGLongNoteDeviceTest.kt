package dev.pampa.pampanotes.quaderno

import android.os.Debug
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.pampa.pampanotes.core.quaderno.S07
import dev.pampa.pampanotes.core.quaderno.diagnostics.N7Thresholds
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.editing.SaveState
import dev.pampa.pampanotes.core.quaderno.editing.SaveTiming
import dev.pampa.pampanotes.core.quaderno.ink.InkEdits
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.editor.Grip
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import java.io.File
import java.util.concurrent.CountDownLatch
import kotlin.system.measureNanoTime
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** S07 sintetico. Ogni metodo possiede una sola directory privata e un foglio software senza finestra. */
@RunWith(AndroidJUnit4::class)
class LottoGLongNoteDeviceTest : LongNoteDeviceBench() {
  @Test fun g01OpenToFirstUsableBand() = openings("G01", observe = false)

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
    openNote(onLoad = { sample("load") }) {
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
    openNote {
      draw()
      ready()
      sample("reopened", this)
    }
    for ((key, bytes) in peaks) {
      metric("peak.$key", bytes)
      metric("increase.$key", bytes - baseline.getValue(key))
    }
  }

  @Test fun g03FiveOffscreenTripsColdAndWarm() = trips("G03", observe = false)

  @Test fun g04PhotosFollowViewportAndReuseFirstBand() = probe("G04") {
    val release = CountDownLatch(1)
    // Le sei fasce visitano 23 originali da 800 × 504 (35,38 MiB ARGB). G02 usa il budget del dispositivo.
    openNote(beforeSave = { release.await() }, cacheBytes = 40 shl 20) {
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
    openNote {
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
