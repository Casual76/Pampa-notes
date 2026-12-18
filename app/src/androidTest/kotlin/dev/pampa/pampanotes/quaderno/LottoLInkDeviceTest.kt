package dev.pampa.pampanotes.quaderno

import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.pampa.pampanotes.core.quaderno.diagnostics.N7Thresholds
import dev.pampa.pampanotes.core.quaderno.diagnostics.PerfSeries
import dev.pampa.pampanotes.core.quaderno.editing.SaveTiming
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.InkRecoveryReport
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** Synthetic private libraries. Exercises libcore directory sync, file locks and atomic moves on Android. */
@RunWith(AndroidJUnit4::class)
class LottoLInkDeviceTest : LongNoteDeviceBench() {
  @Test fun l01ResumeAPureRunAfterAFailedPnSave() = probe("L01", generate = false) {
    val outside = File(context.cacheDir, "journal")
    val store = NotebookStore(library)
    val journal = PerfSeries()
    assertEquals(InkRecoveryReport(), store.recoverInk(outside) { true })
    val base = store.save(NotebookDocument(info = NoteInfo(id = id)))
    val session = store.editSession(base, { page, _ -> page }, {}, journal)
    // The test owns this whole synthetic library. Leave the journal writable and block only PN publication.
    val obstruction = File(library, "$id.pn.next")
    check(obstruction.mkdir())
    val busy = File(obstruction, "busy")
    check(busy.createNewFile())
    try {
      repeat(100) { i ->
        val old = session.state.value.page
        val stroke = PenStroke(id = "s-$i", points = InkPoints.Builder(2).apply {
          add(50f, 60f + i, 0)
          add(54f, 73f + i, 12, .5f)
        }.buildOwned())
        session.edit(old.copy(strokes = StrokeAppend(old.strokes, stroke)))
      }
      assertFalse(session.flush())
    } finally {
      session.releaseInk()
      check(busy.delete())
      check(obstruction.delete())
    }
    assertEquals(100L, journal.summary().count)
    val expected = session.state.value.document.copy(revision = base.revision + 1)
    repeat(2) { opening ->
      val reopened = NotebookStore(library)
      assertEquals(InkRecoveryReport(if (opening == 0) 100 else 0), reopened.recoverInk(outside) { true })
      val actual = reopened.load(id)
      assertEquals(expected, actual)
      assertEquals(100, actual.pages.single().strokes.distinctBy { it.id }.size)
      assertTrue(outside.walk().none { it.isFile })
    }
    metric("recovered.strokes", 100)
    metric("openings", 2)
  }

  @Test fun l02S07DurabilityAndConsolidation() = probe("L02") {
    val outside = File(context.cacheDir, "journal")
    val store = NotebookStore(library)
    assertEquals(InkRecoveryReport(), store.recoverInk(outside) { true })
    val initial = store.load(id)
    verify(initial)
    val sheet = initial.pages.single()
    val journal = PerfSeries(100)
    val publications = mutableListOf<SaveTiming>()
    val session = store.editSession(initial, { p, _ -> p }, { publications += it }, journal)
    withCleanup({ closeSession(session) }) {
      var index = 0
      for ((mode, count) in listOf("isolated" to (if (emulated) 3 else 100), "burst" to 100)) {
        journal.reset()
        publications.clear()
        val commands = mutableListOf<Long>()
        val start = pn.length()
        repeat(count) {
          val page = session.state.value.page
          val stroke = sheet.strokes[index].copy(id = "extra-$index", audio = null)
          index++
          val update = page.copy(strokes = StrokeAppend(page.strokes, stroke))
          commands += System.nanoTime()
          assertNotNull(session.editFrom(page, update))
          if (mode == "isolated") assertTrue(session.flush())
        }
        assertTrue(session.flush())
        val stats = journal.summary()
        assertEquals(count.toLong(), stats.count)
        assertEquals(index.toLong(), publications.last().sequence)
        val prepared = mutableListOf<Long>()
        val saved = mutableListOf<Long>()
        for (report in publications) {
          val through = report.sequence.toInt() - (index - count)
          for (i in saved.size until through) {
            prepared += checkNotNull(report.preparedNs) - commands[i]
            saved += checkNotNull(report.savedNs) - commands[i]
          }
        }
        metric("$mode.journal.count", stats.count)
        metric("$mode.journal.p50Ms", stats.p50Ms)
        metric("$mode.journal.p95Ms", stats.p95Ms)
        metric("$mode.journal.maxMs", stats.maxMs)
        metric("$mode.growthBytes", pn.length() - start)
        summary("$mode.prepared", prepared)
        summary("$mode.saved", saved)
        assertTrue(outside.walk().none { it.isFile })
        val reopened = NotebookStore(library).load(id)
        assertEquals(session.state.value.document, reopened)
        verify(reopened, added = index)
        if (enforceThresholds) assertTrue("$mode p95 ${stats.p95Ms} ms", stats.p95Ms <= N7Thresholds.SAVE_P95_TARGET_MS)
      }
      session.edit(sheet)
      assertTrue(session.flush())
    }
  }
}
