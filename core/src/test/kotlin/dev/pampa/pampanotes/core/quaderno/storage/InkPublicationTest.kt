package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.diagnostics.PerfSeries
import dev.pampa.pampanotes.core.quaderno.editing.SaveState
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.InkJournal.*
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class InkPublicationTest {
  @get:Rule val folder: TemporaryFolder = TemporaryFolder.builder().assureDeletion().build()
  private val library get() = folder.root.resolve("library")
  private val outside get() = folder.root.resolve("journal")
  private val root get() = outside.listFiles()!!.single()
  private val file get() = library.resolve("n.pn")
  private val nextHead get() = root.resolve("n/.ink-n.next")
  private val store by lazy {
    NotebookStore(library).apply { assertEquals(InkRecoveryReport(), recoverInk(outside) { true }) }
  }
  private val initial = NotePage(id = "p")
  private val base by lazy { store.save(NotebookDocument(info = NoteInfo(id = "n"), pages = listOf(initial))) }
  private val series = PerfSeries()
  private val editor by lazy { store.editSession(base, { p, _ -> p }, {}, series) }
  private fun stroke(i: Int) = PenStroke(id = "s$i", points = InkPoints.Builder(1).apply {
    add(45f, 60f, 0)
  }.buildOwned())
  private fun NotePage.add(i: Int) = copy(strokes = StrokeAppend(strokes, stroke(i)))
  private fun draw(i: Int, page: NotePage = editor.state.value.page) {
    assertNotNull(editor.editFrom(page, page.add(i)))
  }
  private fun refusePn() {
    store.observeInkPublication = { if (it == PublicationStep.STAGED) throw IOException("Storage unavailable") }
  }
  private fun recover() = NotebookStore(library).recoverInk(outside) { true }
  private fun published() = store.load("n").pages.single().strokes.map { it.id }

  private fun prepare(count: Int = 1) {
    val index = checkNotNull(base.inkIndex())
    checkNotNull(InkRecovery.open(library, outside).claim("n")).use { lease ->
      val writer = lease.create().start(Base(lease.scope, UUID.randomUUID(), index))
      for (group in (1..count).chunked(128)) {
        writer.append(group.map { Addition(it.toLong(), initial.id, initial.height, 123, stroke(it)) })
      }
    }
  }

  @Test fun fullRecordBudgetStillAllowsTheRecoveryReceiptAndARetry() {
    prepare(8192)
    store.observeInkPublication = { if (it == PublicationStep.STAGED) throw IOException("Interrupted") }
    assertEquals(1, store.recoverInk(outside) { true }.interrupted)
    assertTrue(published().isEmpty())
    assertEquals(8192, recover().restoredStrokes)
    assertEquals((1..8192).map { "s$it" }, published())
    assertEquals(InkRecoveryReport(), recover())
  }

  @Test fun anOverflowAfterAPureAdditionPreservesEveryConfirmedStroke() = runBlocking {
    refusePn()
    val disk = CountDownLatch(1)
    val resume = CountDownLatch(1)
    store.observeInkCommit = {
      if (it == 1L) {
        disk.countDown()
        check(resume.await(15, TimeUnit.SECONDS))
      }
    }
    try {
      draw(1)
      assertTrue(disk.await(5, TimeUnit.SECONDS))
      for (i in 2..1026) draw(i)
    } finally { resume.countDown() }
    assertFalse(editor.flush())
    editor.releaseInk()
    assertEquals(1025L, series.summary().count)
    assertEquals(1025, recover().restoredStrokes)
    assertEquals((1..1025).map { "s$it" }, published())
  }

  @Test fun delayedGestureRebasedOnANewerPageIsStillAnAddition() = runBlocking {
    refusePn()
    val stale = editor.state.value.page
    draw(1)
    assertFalse(editor.flush())
    draw(2, stale)
    assertFalse(editor.flush())
    editor.releaseInk()
    assertEquals(2, recover().restoredStrokes)
    assertEquals(listOf("s1", "s2"), published())
  }

  @Test fun libraryReplacedDuringRecoveryRejectsEvenAnIdenticalPn() {
    prepare()
    val bytes = file.readBytes()
    var checks = 0
    val report = NotebookStore(library).recoverInk(outside) {
      if (++checks == 3) {
        check(library.renameTo(folder.root.resolve("old")))
        check(library.mkdir())
        file.writeBytes(bytes)
        InkRecovery.open(library, outside)
      }
      true
    }
    assertTrue(checks >= 3)
    assertEquals(0, report.restoredStrokes)
    assertArrayEquals(bytes, file.readBytes())
  }

  @Test fun accessRevokedBeforeIntentPreventsReplacement() {
    prepare()
    var authorized = true
    store.observeInkPublication = { if (it == PublicationStep.STAGED) authorized = false }
    val before = file.readBytes()
    assertEquals(0, store.recoverInk(outside) { authorized }.restoredStrokes)
    assertFalse(authorized)
    assertArrayEquals(before, file.readBytes())
    assertEquals(1, recover().restoredStrokes)
  }

  @Test fun unexpectedRetiredFilesDoNotBlockOtherNotesOrDisappear() {
    prepare()
    val keep = root.resolve(".retired.old.${UUID.randomUUID()}").apply { check(mkdir()) }.resolve("other")
    keep.writeText("keep")
    assertEquals(1, recover().restoredStrokes)
    assertEquals("keep", keep.readText())
  }

  @Test fun purgeNotificationSurvivesAConflictingAuxiliaryFile() {
    val trash = store.save(base.copy(info = base.info.copy(trashedAt = 123)))
    val blocker = root.resolve("n").apply { writeText("keep") }
    val notified = mutableListOf<String>()
    store.onNotePurged = { notified += it }
    store.purge("n", trash.revision)
    assertFalse(file.exists())
    assertEquals(listOf("n"), notified)
    assertEquals("keep", blocker.readText())
  }

  @Test fun undoAfterJournalErrorCanInvalidateTheEarlierPrefix() = runBlocking {
    refusePn()
    draw(1)
    assertFalse(editor.flush())
    check(nextHead.mkdir())
    draw(2)
    assertFalse(editor.flush())
    check(nextHead.delete())
    repeat(2) { editor.undo(); assertFalse(editor.flush()) }
    editor.releaseInk()
    assertEquals(0, recover().restoredStrokes)
    assertTrue(published().isEmpty())
  }

  @Test fun blockedBarrierRetiresTheLogBeforeTheNextRecovery() = runBlocking {
    refusePn()
    draw(1)
    assertFalse(editor.flush())
    check(nextHead.mkdir())
    editor.undo()
    assertFalse(editor.flush())
    editor.releaseInk()
    assertEquals(0, recover().restoredStrokes)
    assertTrue(published().isEmpty())
  }

  // The old barrier discarded even the verified s1. A failed replacement must never replay s2 automatically.
  @Test fun aFailedReplacementStillOffersThePreviousInkApart() = runBlocking {
    refusePn()
    draw(1)
    assertFalse(editor.flush())
    draw(2)
    assertFalse(editor.flush())
    // Refuse the next staging cleanup. The old run itself is still intact.
    check(root.resolve(".writing.n/.ink-n.next").mkdirs())
    val warning = CountDownLatch(1)
    store.onInkUnavailable = { warning.countDown() }
    editor.undo()
    assertFalse(editor.flush())
    editor.releaseInk()
    assertTrue(warning.await(2, TimeUnit.SECONDS))
    val next = NotebookStore(library)
    next.recoverInk(outside) { true }
    val note = next.load("n")
    assertTrue(note.pages.single().strokes.isEmpty())
    val copy = next.keepInk(checkNotNull(next.separateInk(note)), "Recuperata") { true }
    assertEquals(2, copy.pages.single().strokes.size)
    assertTrue(published().isEmpty())
  }

  // After such a failure nothing was recorded any more, and the old run was still offered with the undone stroke in it.
  @Test fun whenTheDiskAnswersAgainThePenIsRecordedAndNothingIsOfferedTwice() = runBlocking {
    refusePn()
    draw(1)
    assertFalse(editor.flush())
    draw(2)
    assertFalse(editor.flush())
    check(root.resolve(".writing.n/.ink-n.next").mkdirs())
    editor.undo()
    assertFalse(editor.flush())
    // One save goes through, with the pen still writing. The next one is refused, and the process ends.
    var installed = false
    store.observeInkPublication = {
      if (it == PublicationStep.STAGED && installed) throw IOException("Storage unavailable")
      if (it == PublicationStep.INSTALLED) { installed = true; draw(3) }
    }
    editor.retry()
    assertFalse(editor.flush())
    editor.releaseInk()
    assertEquals(InkRecoveryReport(restoredStrokes = 1), recover())
    assertEquals(listOf("s1", "s3"), published())
    val next = NotebookStore(library).apply { recoverInk(outside) { true } }
    assertNull(next.separateInk(next.load("n")))
  }

  // Every letter used to write all the waiting strokes again while the note was being saved.
  @Test fun lettersDoNotWriteTheWaitingStrokesAgain() = runBlocking {
    val recorder = InkRecorder(store, InkRecovery.open(library, outside), base, series)
    val drawn = initial.add(1)
    var command = 0L
    suspend fun accept(page: NotePage, append: NotePage? = null) {
      recorder.accepted(this, ++command, base.copy(pages = listOf(page)), append, System.nanoTime())
      yield()
    }
    fun run() = InkJournalCodec.readHead(root.resolve("n/.ink-n.head").readBytes()).base.session
    accept(drawn, drawn)
    accept(drawn.copy(text = PageText("A")))
    val first = run()
    for (text in listOf("Ap", "App", "Appu")) accept(drawn.copy(text = PageText(text)))
    assertEquals(first, run())
    // Without the words the stroke belongs to the note again, and the run has to say so.
    accept(drawn)
    assertNotEquals(first, run())
    recorder.release()
    assertEquals(InkRecoveryReport(restoredStrokes = 1), recover())
    assertEquals(listOf("s1"), published())
  }

  // Erased, and undone before the writer looked: the candidate gets a run, and the note on the disk needs none.
  @Test fun aRunOverACandidateWhichWasNeverInstalledOffersNothing() = runBlocking {
    val whole = store.save(base.copy(pages = listOf(initial.add(1).add(2))))
    val recorder = InkRecorder(store, InkRecovery.open(library, outside), whole, series)
    val page = whole.pages.single()
    val erased = whole.copy(pages = listOf(page.copy(strokes = page.strokes.dropLast(1))))
    recorder.accepted(this, 1, erased, null, System.nanoTime())
    recorder.accepted(this, 2, whole, null, System.nanoTime())
    refusePn()
    assertThrows(IOException::class.java) { recorder.save(1, erased, emptyMap()) {} }
    recorder.release()
    assertEquals(InkRecoveryReport(), recover())
    assertEquals(listOf("s1", "s2"), published())
    val next = NotebookStore(library).apply { recoverInk(outside) { true } }
    assertNull(next.separateInk(next.load("n")))
  }

  // After overflow Undo used to seal the entire queue, including the first 1,024 strokes.
  @Test fun undoAfterQueueOverflowCanKeepEveryRemainingStroke() = runBlocking {
    val recorder = InkRecorder(store, InkRecovery.open(library, outside), base, series)
    var page = initial
    for (number in 1..1025) {
      page = page.add(number)
      recorder.accepted(this, number.toLong(), base.copy(pages = listOf(page)), page, System.nanoTime())
    }
    recorder.accepted(this, 1026, base.copy(pages = listOf(page.copy(strokes = page.strokes.dropLast(1)))),
      null, System.nanoTime())
    yield()
    recorder.release()
    assertEquals(1024, recover().restoredStrokes)
    assertEquals((1..1024).map { "s$it" }, published())
  }

  @Test fun failedReceiptCannotStrandANewerDurableSuffix() = runBlocking {
    val recorder = InkRecorder(store, InkRecovery.open(library, outside), base, series)
    val a = initial.add(1)
    val b = a.add(2)
    val first = base.copy(pages = listOf(a))
    recorder.accepted(this, 1, first, a, System.nanoTime())
    recorder.accepted(this, 2, base.copy(pages = listOf(b)), b, System.nanoTime())
    yield()
    assertEquals(2L, series.summary().count)
    check(nextHead.mkdir())
    try {
      assertThrows(SupersededInkSnapshot::class.java) { recorder.save(1, first, emptyMap()) {} }
      assertEquals(1L, store.load("n").revision)
    } finally {
      check(nextHead.delete())
      recorder.release()
    }
    assertEquals(2, recover().restoredStrokes)
    assertEquals(listOf("s1", "s2"), published())
  }

  private suspend fun loseConfirmation() {
    val pending = library.resolve("n.pn.pending")
    val moved = folder.root.resolve("pending")
    store.observeInkPublication = {
      if (it == PublicationStep.INSTALLED) {
        check(pending.renameTo(moved))
        check(pending.mkdir())
        pending.resolve("obstacle").writeText("synthetic")
        throw IOException("Confirmation interrupted")
      }
    }
    draw(1)
    assertFalse(editor.flush())
    check(pending.resolve("obstacle").delete())
    check(pending.delete())
    check(moved.renameTo(pending))
    store.observeInkPublication = null
  }

  @Test fun exactUnconfirmedCandidateCanBeReconciledBeforeTheNewerTail() = runBlocking {
    loseConfirmation()
    refusePn()
    draw(2)
    assertFalse(editor.flush())
    assertEquals(2L, editor.state.value.document.revision)
    editor.releaseInk()
    assertEquals(1, recover().restoredStrokes)
    assertEquals(listOf("s1", "s2"), published())
    assertEquals(InkRecoveryReport(), recover())
  }

  @Test fun missingLockConfirmationUsesTheExactPlanWhenTheDiskRecovers() = lostLockReadback(replace = false)

  @Test fun sameContentsWithAnotherReceiptRemainAConflictAfterMissingLockReadback() = lostLockReadback(replace = true)

  private fun lostLockReadback(replace: Boolean) = runBlocking {
    val locked = store.save(base.copy(info = base.info.copy(locked = true)))
    val active = store.editSession(locked, { p, _ -> p }, {})
    val other = folder.newFolder()
    file.copyTo(other.resolve("n.pn"))
    val pending = library.resolve("n.pn.pending")
    val moved = folder.root.resolve("pending")
    store.observeInkPublication = {
      if (it == PublicationStep.INSTALLED) {
        check(pending.renameTo(moved))
        check(pending.mkdir())
        pending.resolve("obstacle").writeText("synthetic")
        throw IOException("Confirmation interrupted")
      }
    }
    val result = active.changeLock(false, matches = { store.load("n") == it }) { throw IOException() }
    assertNull(result.published)
    assertTrue(active.state.value.document.info.locked)
    check(pending.resolve("obstacle").delete())
    check(pending.delete())
    check(moved.renameTo(pending))
    store.observeInkPublication = null
    val installed = store.load("n")
    assertFalse(installed.info.locked)
    if (replace) {
      val foreign = NotebookStore(other).receiveRevision(installed.copy(revision = locked.revision),
        "a".repeat(64)) { true }
      assertEquals(installed, foreign)
      assertNotEquals(installed.inkIndex(), foreign.inkIndex())
      other.resolve("n.pn").copyTo(file, overwrite = true)
    }
    val before = file.readBytes()
    active.retry()
    val saved = active.flush()
    active.releaseInk()
    if (replace) {
      assertFalse(saved)
      assertEquals(SaveState.CONFLICT, active.state.value.save)
      assertArrayEquals(before, file.readBytes())
    } else {
      assertTrue(saved)
      assertEquals(installed.revision + 1, store.inspect("n").revision)
      assertTrue(store.inspect("n").info.locked)
    }
    assertTrue(active.state.value.document.info.locked)
  }

  @Test fun uncertainConfirmationRejectsSameDocumentWithAnotherPrivateReceipt() = runBlocking {
    val other = folder.newFolder()
    check(base.revision == 1L)
    file.copyTo(other.resolve("n.pn"))
    loseConfirmation()
    val foreign = NotebookStore(other).receiveRevision(editor.state.value.document, "e".repeat(64)) { true }
    val installed = store.load("n")
    assertEquals(installed, foreign)
    assertNotEquals(installed.inkIndex(), foreign.inkIndex())
    other.resolve("n.pn").copyTo(file, overwrite = true)
    draw(2)
    assertFalse(editor.flush())
    assertEquals(SaveState.CONFLICT, editor.state.value.save)
    editor.releaseInk()
    assertEquals(0, recover().restoredStrokes)
    assertEquals(foreign, store.load("n"))
  }
}
