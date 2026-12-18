package dev.pampa.pampanotes.quaderno

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.pampa.pampanotes.core.quaderno.S07
import dev.pampa.pampanotes.core.quaderno.diagnostics.PerfSeries
import dev.pampa.pampanotes.core.quaderno.editing.SaveTiming
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.PageImage
import dev.pampa.pampanotes.core.quaderno.model.StrokeAppend
import dev.pampa.pampanotes.core.quaderno.storage.InkRecoveryReport
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Eseguire il metodo da solo in un processo di strumentazione nuovo. La generazione di S07
 * precede la prima lettura. Si svuota solo la finestra dell'editor, mai la cache del sistema.
 */
@RunWith(AndroidJUnit4::class)
class LottoMInkDeviceTest : LongNoteDeviceBench() {
  @Test fun m01S07OpenAndFirstSave() = probe("M01") {
    val rounds = if (emulated) 2 else 20
    val store = NotebookStore(library)
    val journal = File(context.cacheDir, "journal")
    report("phase=setup rounds=$rounds emulated=$emulated pnBytes=${pn.length()}")
    withCleanup({ store.clearInkMemory() }) {
      assertEquals(InkRecoveryReport(), store.recoverInk(journal) { true })
      val photos = measureLoads(store, rounds)

      // Isola il primo comando nell'editor. Poi alterna l'ordine dei due casi.
      val first = Saves(clearBeforeEdit = false)
      firstSave(store, first)
      publish("save.first", first, 1)
      val kept = Saves(clearBeforeEdit = false)
      val cleared = Saves(clearBeforeEdit = true)
      repeat(rounds) { i ->
        val order = if (i % 2 == 0) listOf(cleared, kept) else listOf(kept, cleared)
        for (samples in order) firstSave(store, samples)
      }
      publish("save.cleared", cleared, rounds)
      publish("save.kept", kept, rounds)

      store.clearInkMemory()
      assertTrue(journal.walk().none { it.isFile })
      val reader = NotebookStore(library)
      val restored = reader.load(id)
      verify(restored)
      val page = restored.pages.single()
      assertTrue("La pagina finale differisce da S07", page == S07.page(photos))
      for (image in photos) reader.verifyAsset(id, image.asset)
      report("phase=verify strokes=${page.strokes.size} samples=${page.strokes.sumOf { it.points.size }} images=${photos.size}")
      emit("verifiedAssetDigests", photos.size)
    }
  }

  private fun Lab.measureLoads(store: NotebookStore, rounds: Int): List<PageImage> {
    fun load(times: PerfSeries): NotebookDocument {
      val start = System.nanoTime()
      val note = store.loadForEditing(id, { true })
      times.record(System.nanoTime() - start)
      return note
    }

    val first = PerfSeries()
    val empty = PerfSeries()
    val cached = PerfSeries()
    store.clearInkMemory()
    var previous = load(first)
    verify(previous)
    repeat(rounds) { i ->
      // Alternate the order. The preceding completed read has already populated the window.
      val cachedFirst = i % 2 != 0
      val initial = previous
      val firstOfPair = if (cachedFirst) load(cached) else {
        store.clearInkMemory()
        load(empty)
      }
      val lastOfPair = if (!cachedFirst) load(cached) else {
        store.clearInkMemory()
        load(empty)
      }
      assertTrue("Contenuto S07 cambiato durante le letture", initial == firstOfPair && firstOfPair == lastOfPair)
      val firstShared = sharedStrokes(initial, firstOfPair)
      val secondShared = sharedStrokes(firstOfPair, lastOfPair)
      assertEquals(0, if (cachedFirst) secondShared else firstShared)
      val shared = if (cachedFirst) firstShared else secondShared
      assertTrue("Nessun tratto riusato alla riapertura", shared > 0)
      report("run=${i + 1} phase=load cachedFirst=$cachedFirst sharedStrokes=$shared")
      previous = lastOfPair
    }
    checkReader(previous, added = 0)
    publish("load.first", first, 1)
    publish("load.empty", empty, rounds)
    publish("load.cached", cached, rounds)
    return previous.pages.single().images
  }

  // La finestra può coprire solo parte della pagina sugli heap piccoli.
  private fun sharedStrokes(before: NotebookDocument, after: NotebookDocument): Int {
    val a = before.pages.single().strokes
    val b = after.pages.single().strokes
    assertNotSame(before, after)
    assertEquals(a.size, b.size)
    return a.indices.count { i ->
      val same = a[i] === b[i]
      assertEquals(same, a[i].points === b[i].points)
      same
    }
  }

  private class Saves(val clearBeforeEdit: Boolean) {
    val journal = PerfSeries()
    val prepared = PerfSeries()
    val saved = PerfSeries()
    val shared = mutableListOf<Int>()
  }

  private suspend fun Lab.firstSave(store: NotebookStore, samples: Saves) {
    store.clearInkMemory()
    val initial = store.loadForEditing(id, { true })
    verify(initial)
    val page = initial.pages.single()
    val template = page.strokes[1]
    val extra = template.copy(id = "m-extra", points = template.points.translated(2f, 3f))
    val edited = page.copy(strokes = StrokeAppend(page.strokes, extra))
    val publications = mutableListOf<SaveTiming>()
    val session = store.editSession(initial, { p, _ -> p }, { publications += it }, samples.journal)
    withCleanup({
      withCleanup({ session.releaseInk() }) { closeSession(session) }
    }) {
      // Stessa apertura e stesso comando. Solo il controllo perde la finestra a sessione avviata.
      if (samples.clearBeforeEdit) store.clearInkMemory()
      assertNotNull(session.editFrom(page, edited))
      assertTrue(session.flush())
      val timing = publications.single()
      assertEquals(1L, timing.sequence)
      assertEquals(timing.firstCommandNs, timing.lastCommandNs)
      val prepared = checkNotNull(timing.preparedNs)
      val saved = checkNotNull(timing.savedNs)
      assertTrue(timing.firstCommandNs <= timing.startedNs && timing.startedNs <= prepared && prepared <= saved)
      samples.prepared.record(prepared - timing.firstCommandNs)
      samples.saved.record(saved - timing.firstCommandNs)
      assertEquals(samples.saved.summary().count, samples.journal.summary().count)

      val actual = session.state.value.document
      assertEquals(initial.revision + 1, actual.revision)
      assertTrue("Aggiunta diversa dal comando", edited == actual.pages.single())
      checkReader(actual, added = 1)
      val reopened = store.loadForEditing(id, { true })
      assertTrue("Riapertura dopo il salvataggio", actual == reopened)
      assertNotSame(extra, reopened.pages.single().strokes.last())
      val shared = sharedStrokes(actual, reopened)
      if (samples.clearBeforeEdit) assertEquals(0, shared)
      else assertTrue("Riuso perso al salvataggio", shared > 0)
      samples.shared += shared

      // Ripristino fuori dai tempi. Ogni sessione parte dalla stessa pagina e aggiunge 122 punti.
      session.edit(page)
      assertTrue(session.flush())
      val restored = session.state.value.document
      assertEquals(initial.revision + 2, restored.revision)
      assertTrue("Pagina S07 non ripristinata", page == restored.pages.single())
    }
  }

  private fun Lab.checkReader(expected: NotebookDocument, added: Int) {
    val fromDisk = NotebookStore(library).load(id)
    verify(fromDisk, added)
    assertTrue("Il PN riletto non corrisponde alla sessione", expected == fromDisk)
    assertEquals(0, sharedStrokes(expected, fromDisk))
  }

  private fun Lab.publish(key: String, saves: Saves, count: Int) {
    publish("$key.journal", saves.journal, count)
    publish("$key.commandToPrepared", saves.prepared, count)
    publish("$key.commandToSaved", saves.saved, count)
    emit("$key.sharedStrokesMin", saves.shared.min())
    emit("$key.sharedStrokesMax", saves.shared.max())
  }

  private fun Lab.publish(key: String, times: PerfSeries, count: Int) {
    val stats = times.summary()
    assertEquals(count.toLong(), stats.count)
    assertEquals(count, stats.sampleSize)
    emit("$key.count", stats.count)
    emit("$key.p50Ms", stats.p50Ms)
    emit("$key.p95Ms", stats.p95Ms)
    emit("$key.maxMs", stats.maxMs)
  }

  // Il banco scrive già su logcat, per M occorre anche l'invio esplicito al runner.
  private fun Lab.emit(key: String, value: Number) {
    metric(key, value)
    report("phase=summary $key=$value")
  }
}
