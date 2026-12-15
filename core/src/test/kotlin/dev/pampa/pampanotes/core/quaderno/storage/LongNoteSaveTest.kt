package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.editing.SaveState
import dev.pampa.pampanotes.core.quaderno.editing.SaveTiming
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import dev.pampa.pampanotes.core.quaderno.model.StrokeAppend
import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LongNoteSaveTest {
  @get:Rule val folder = TemporaryFolder()

  private fun NotebookSession.add(id: String) {
    val page = state.value.page
    val points = InkPoints.Builder(1).apply { add(100f, 50f, 0, .6f) }.buildOwned()
    edit(page.copy(strokes = StrokeAppend(page.strokes, PenStroke(id = id, points = points))))
  }

  private fun CountDownLatch.waitForWriter() = check(await(15, TimeUnit.SECONDS))

  @Test fun preparedObserverCanReloadOnlyAfterPublicationAndCannotFailTheSave() {
    val directory = folder.newFolder()
    val store = NotebookStore(directory)
    val base = store.save(NotebookDocument())
    var loaded: NotebookDocument? = null
    var pending = true
    val times = mutableListOf<Long>()
    val start = System.nanoTime()
    val reader = Executors.newSingleThreadExecutor()
    val saved = try {
      store.saveObserved(base, emptyMap()) { time ->
        times += time
        pending = requireNotNull(directory.list()).any { it.endsWith(".pending") || it.endsWith(".next") }
        // load prende il monitor dello store. hold verifica anche il lock rientrante del documento.
        loaded = reader.submit<NotebookDocument> {
          DocumentLocks.hold(directory, listOf(base.info.id)) { store.load(base.info.id) }
        }.get(5, TimeUnit.SECONDS)
        error("observer")
      }
    } finally {
      reader.shutdownNow()
      check(reader.awaitTermination(5, TimeUnit.SECONDS))
    }
    assertTrue(times.single() in start..System.nanoTime())
    assertFalse(pending)
    assertEquals(saved, loaded)
    assertEquals(saved, store.saveObserved(base, emptyMap()) { times += it })
    assertEquals(1, times.size)
  }

  @Test fun timingIncludesQueueAndBothEndsOfCoalescedCommands() = runBlocking {
    val entered = CountDownLatch(1)
    val resume = CountDownLatch(1)
    val clock = AtomicLong(10L)
    val timings = mutableListOf<SaveTiming>()
    val session = NotebookSession(NotebookDocument(), { p, _ -> p }, save = { doc, _, prepared ->
      if (doc.revision == 0L) {
        entered.countDown()
        resume.waitForWriter()
        clock.set(40)
        prepared(clock.get())
        clock.set(50)
      } else {
        clock.set(75)
        prepared(clock.get())
        clock.set(80)
      }
      doc.copy(revision = doc.revision + 1)
    }, observeSave = { timings += it }, nanoTime = clock::get)
    try {
      session.add("A")
      entered.waitForWriter()
      clock.set(20)
      session.add("B")
      clock.set(30)
      session.add("C")
    } finally { resume.countDown() }
    assertTrue(withTimeout(15_000) { session.flush() })
    assertEquals(listOf(SaveTiming(1, 10, 10, 10, 40, 50), SaveTiming(3, 20, 30, 50, 75, 80)), timings)
    assertTrue(session.finishIfSaved(2))
  }

  @Test fun failedAttemptPreservesFirstCommandAndObserverCannotBreakRetry() = runBlocking {
    val clock = AtomicLong(10)
    val timings = mutableListOf<SaveTiming>()
    val session = NotebookSession(NotebookDocument(), { p, _ -> p }, save = { doc, _, prepared ->
      if (timings.isEmpty()) throw IOException("offline")
      prepared(clock.get())
      doc.copy(revision = 1)
    }, observeSave = { sample -> timings += sample; error("observer") }, nanoTime = clock::get)
    session.add("A")
    assertFalse(withTimeout(15_000) { session.flush() })
    clock.set(60)
    session.add("B")
    assertTrue(withTimeout(15_000) { session.flush() })
    assertEquals(listOf(SaveTiming(1, 10, 10, 10, null, null), SaveTiming(2, 10, 60, 60, 60, 60)), timings)
    assertTrue(session.finishIfSaved(1))
  }

  @Test fun reconciliationKeepsNewCommandsOutOfTheUnconfirmedAttempt() = runBlocking {
    val directory = folder.newFolder()
    val store = NotebookStore(directory)
    val base = store.save(NotebookDocument())
    val clock = AtomicLong(10)
    val timings = mutableListOf<SaveTiming>()
    val session = NotebookSession(base, { p, _ -> p }, save = { doc, files, prepared ->
      val result = store.saveObserved(doc, files) {
        prepared(clock.addAndGet(5))
      }
      if (timings.isEmpty()) throw UnconfirmedPublication(IOException("ack"))
      result
    }, observeSave = { timings += it }, nanoTime = clock::get)
    session.add("A")
    assertFalse(withTimeout(15_000) { session.flush() })
    clock.set(40)
    session.add("B")
    assertTrue(withTimeout(15_000) { session.flush() })
    assertEquals(listOf(
      SaveTiming(1, 10, 10, 10, 15, null),
      SaveTiming(1, 10, 10, 40, 15, 40),
      SaveTiming(2, 40, 40, 40, 45, 45),
    ), timings)
    assertEquals(session.state.value.document, NotebookStore(directory).load(base.info.id))
    assertTrue(session.finishIfSaved(3))
  }

  @Test fun threeAcceptedStrokesRecoverZeroThenOneThenThreeAndFlushWaitsForPublication() = runBlocking {
    val directory = folder.newFolder()
    val store = NotebookStore(directory)
    val base = store.save(NotebookDocument())
    val entered = CountDownLatch(1)
    val releaseFirst = CountDownLatch(1)
    val preparedSecond = CountDownLatch(1)
    val releaseSecond = CountDownLatch(1)
    val cuts = mutableMapOf<Pair<Int, PublicationStep>, File>()
    val session = NotebookSession(base) { doc, assets ->
      val count = doc.pages.single().strokes.size
      if (count == 1) {
        entered.countDown()
        releaseFirst.waitForWriter()
      }
      store.saveTracking(doc, assets) { step ->
        // Copia a scrittore fermo. Aprire lo store qui altererebbe i temporanei della vera pubblicazione.
        val copy = folder.newFolder()
        requireNotNull(directory.listFiles()).forEach { it.copyTo(File(copy, it.name)) }
        cuts[count to step] = copy
        if (count == 3 && step == PublicationStep.PREPARED) {
          preparedSecond.countDown()
          releaseSecond.waitForWriter()
        }
      }
    }
    fun verify(root: File, revision: Long, expected: List<String>) {
      repeat(2) {
        val recovered = NotebookStore(root).load(base.info.id)
        assertEquals(revision, recovered.revision)
        assertEquals(expected, recovered.pages.single().strokes.map { it.id })
      }
    }
    try {
      session.add("A")
      entered.waitForWriter()
      session.add("B")
      session.add("C")
      assertEquals(3, session.state.value.page.strokes.size)
      val flushed = async(Dispatchers.Unconfined, start = CoroutineStart.UNDISPATCHED) { session.flush() }
      verify(directory, 1, emptyList())
      assertFalse(flushed.isCompleted)
      releaseFirst.countDown()
      preparedSecond.waitForWriter()
      assertEquals(SaveState.SAVING, session.state.value.save)
      assertFalse(flushed.isCompleted)
      releaseSecond.countDown()
      assertTrue(withTimeout(15_000) { flushed.await() })
      val all = listOf("A", "B", "C")
      verify(directory, 3, all)
      verify(cuts.getValue(1 to PublicationStep.STAGED), 1, emptyList())
      verify(cuts.getValue(1 to PublicationStep.PREPARED), 2, listOf("A"))
      verify(cuts.getValue(1 to PublicationStep.INSTALLED), 2, listOf("A"))
      verify(cuts.getValue(3 to PublicationStep.STAGED), 2, listOf("A"))
      verify(cuts.getValue(3 to PublicationStep.PREPARED), 3, all)
      verify(cuts.getValue(3 to PublicationStep.INSTALLED), 3, all)
      assertTrue(session.finishIfSaved(3))
    } finally {
      releaseFirst.countDown()
      releaseSecond.countDown()
      withTimeout(15_000) { session.flush() }
    }
  }
}
