package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.editing.*
import dev.pampa.pampanotes.core.quaderno.model.*
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class InkRecorderTest {
  @get:Rule val folder: TemporaryFolder = TemporaryFolder.builder().assureDeletion().build()
  private val library get() = folder.root.resolve("library")
  private val noBackup get() = folder.root.resolve("outside")
  private fun open() = NotebookStore(library).apply {
    assertEquals(InkRecoveryReport(), recoverInk(noBackup) { true })
  }
  private val origin = NotebookDocument(info = NoteInfo(id = "note"))
  private fun NotebookStore.session(note: NotebookDocument = save(origin)) = editSession(note, { page, _ -> page }, {})
  private fun NotebookSession.add(i: Int) {
    val page = state.value.page
    val stroke = PenStroke(id = "s$i", points = InkPoints.Builder().apply { add(i.toFloat(), 20f, 1) }.buildOwned())
    edit(page.copy(strokes = StrokeAppend(page.strokes, stroke)))
  }


  @Test fun drawingContinuesWhenPnIsStagedAndSavedWaitsForPublication() = runBlocking {
    val store = open()
    val staged = CountDownLatch(1)
    val resume = CountDownLatch(1)
    val synced = CountDownLatch(1)
    store.observeInkCommit = { if (it == 100L) synced.countDown() }
    store.observeInkPublication = { if (it == PublicationStep.STAGED) {
      staged.countDown()
      check(resume.await(10, TimeUnit.SECONDS))
    } }
    val session = store.session()
    try {
      session.add(1)
      assertTrue(staged.await(5, TimeUnit.SECONDS))
      for (n in 2..100) session.add(n)
      assertTrue(synced.await(5, TimeUnit.SECONDS))
      assertEquals(SaveState.SAVING, session.state.value.save)
      assertNull(withTimeoutOrNull(20) { session.flush() })
      assertFalse(session.finishIfSaved(1))
      assertTrue(noBackup.walk().any { it.name.endsWith(".head") })
      val other = InkRecovery.open(library, noBackup)
      assertNull(other.claim("note"))
    } finally { resume.countDown() }
    assertTrue(withTimeout(5000) { session.flush() })
    assertTrue(noBackup.walk().none { it.isFile })
    val document = session.state.value.document
    assertEquals(100, document.pages.single().strokes.size)
    assertEquals(document, open().load("note"))
    assertTrue(session.finishIfSaved(document.revision))
  }

  @Test fun mixedCommandsAndCompleteSavesDoNotChangeTheNumbersOfLaterPenLifts() = runBlocking {
    val store = open()
    val session = store.session()
    val synced = mutableListOf<Long>()
    store.observeInkCommit = { synced += it }
    session.add(1)
    assertTrue(session.flush())
    session.undo()
    assertTrue(session.flush())
    assertTrue(session.state.value.page.strokes.isEmpty())
    session.redo()
    assertTrue(session.flush())
    session.rename("Dopo")
    assertTrue(session.flush())
    session.add(2)
    assertTrue(session.flush())
    assertEquals(listOf(1L, 5L), synced)
    assertEquals(session.state.value.document, open().load("note"))
  }

  // Previously a clean return to the saved page counted as an interrupted recovery.
  @Test fun undoOfTheOnlyPendingStrokeLeavesNothingToRecover() = runBlocking {
    val store = open()
    val session = store.session()
    store.observeInkPublication = { if (it == PublicationStep.STAGED) throw IOException("Storage unavailable") }
    session.add(1)
    assertFalse(session.flush())
    session.undo()
    assertFalse(session.flush())
    session.releaseInk()
    val reopened = NotebookStore(library)
    val report = reopened.recoverInk(noBackup) { true }
    assertEquals(0, report.restoredStrokes)
    assertEquals(0, report.interrupted)
    assertTrue(reopened.load("note").pages.single().strokes.isEmpty())
    assertTrue(noBackup.walk().none { it.isFile })
  }

  private fun NotebookStore.noRoomForNote() {
    observeInkPublication = { if (it == PublicationStep.STAGED) throw IOException("No space left on device") }
  }

  // The old barrier discarded s2 and disabled every later addition until a successful save.
  @Test fun repeatedFullDiskFailuresKeepTheSurvivorsAndAllSubsequentStrokes() = runBlocking {
    val store = open()
    val session = store.session()
    session.add(1)
    assertTrue(session.flush())
    store.noRoomForNote()
    for (n in 2..3) { session.add(n); assertFalse(session.flush()) }
    session.undo()
    assertFalse(session.flush())
    for (n in 4..12) { session.add(n); assertFalse(session.flush()) }
    session.releaseInk()
    val next = NotebookStore(library)
    assertEquals(InkRecoveryReport(restoredStrokes = 10), next.recoverInk(noBackup) { true })
    val restored = next.load("note")
    assertEquals(listOf("s1", "s2") + (4..12).map { "s$it" }, restored.pages.single().strokes.map { it.id })
    assertEquals(restored, open().load("note"))
  }

  // The eraser used to prevent s3 from ever reaching the journal.
  @Test fun erasingAnOldStrokeThenWritingKeepsTheExactRemainingPage() = runBlocking {
    val store = open()
    val session = store.session()
    session.add(1); session.add(2)
    assertTrue(session.flush())
    store.noRoomForNote()
    val page = session.state.value.page
    session.edit(page.copy(strokes = page.strokes.drop(1)))
    assertFalse(session.flush())
    session.add(3)
    assertFalse(session.flush())
    val expected = session.state.value.page
    session.releaseInk()
    val next = NotebookStore(library)
    assertEquals(InkRecoveryReport(restoredStrokes = 1), next.recoverInk(noBackup) { true })
    assertEquals(listOf("s2", "s3"), expected.strokes.map { it.id })
    assertEquals(expected, next.load("note").pages.single())
    assertEquals(expected, open().load("note").pages.single())
  }

  // Typing used to lose the run on both sides of the text change. Neither stroke belongs on the old words.
  @Test fun textLeavesBothUnsavedStrokesInOneOfferAcrossTwoOpenings() = runBlocking {
    val store = open()
    val session = store.session()
    session.add(1)
    assertTrue(session.flush())
    store.noRoomForNote()
    session.add(2)
    assertFalse(session.flush())
    session.edit(session.state.value.page.copy(text = PageText("Appunti")))
    assertFalse(session.flush())
    session.add(3)
    assertFalse(session.flush())
    session.releaseInk()
    val before = library.resolve("note.pn").readBytes()
    assertEquals(InkRecoveryReport(interrupted = 1, aside = 1), NotebookStore(library).recoverInk(noBackup) { true })
    val next = open()
    val note = next.load("note")
    assertEquals(listOf("s1"), note.pages.single().strokes.map { it.id })
    val copy = next.keepInk(checkNotNull(next.separateInk(note)), "Recuperata") { true }
    assertEquals(listOf(2f, 3f), copy.pages.single().strokes.map { it.points.x(0) })
    assertArrayEquals(before, library.resolve("note.pn").readBytes())
    assertNull(open().separateInk(note))
  }

  // With the old barrier even a device unable to rewrite the note could not offer the surviving ink.
  @Test fun aSmallRewriteBudgetOffersOnlyTheSurvivorWithoutTheSavedOrUndoneStroke() = runBlocking {
    val store = open()
    val session = store.session()
    session.add(1)
    assertTrue(session.flush())
    store.noRoomForNote()
    session.add(2)
    assertFalse(session.flush())
    session.add(3)
    assertFalse(session.flush())
    session.undo()
    assertFalse(session.flush())
    session.releaseInk()
    val next = NotebookStore(library).apply { inkRewriteBudget = 0 }
    assertEquals(1, next.recoverInk(noBackup) { true }.aside)
    val note = next.load("note")
    assertEquals(listOf("s1"), note.pages.single().strokes.map { it.id })
    val copy = next.keepInk(checkNotNull(next.separateInk(note)), "Recuperata") { true }
    assertEquals(2f, copy.pages.single().strokes.single().points.x(0), 0f)
    assertEquals(note, open().load("note"))
  }

  // The protected half is a control. Previously the same sequence after confirmed unlock had no offer either.
  @Test fun mixedCommandsRespectProtectionUntilUnlockIsPublished() = runBlocking {
    val store = open()
    val session = store.session()
    assertTrue(session.changeLock(true) { error("No reread") }.commandSaved)
    store.noRoomForNote()
    assertTrue(session.insertPage())
    assertFalse(session.flush())
    session.add(1)
    assertFalse(session.flush())
    session.undo()
    assertFalse(session.flush())
    session.add(2)
    assertFalse(session.flush())
    assertTrue(noBackup.walk().none { it.isFile })
    store.observeInkPublication = null
    assertTrue(session.changeLock(false) { error("No reread") }.commandSaved)
    store.noRoomForNote()
    assertTrue(session.insertPage())
    assertFalse(session.flush())
    session.add(3)
    assertFalse(session.flush())
    session.releaseInk()
    val next = NotebookStore(library)
    assertEquals(1, next.recoverInk(noBackup) { true }.aside)
    val note = next.load("note")
    assertEquals(listOf("s2"), note.pages.flatMap { it.strokes }.map { it.id })
    assertEquals(1, next.keepInk(checkNotNull(next.separateInk(note)), "Nuova") { true }.pages.single().strokes.size)
  }

  @Test fun aFailedSaveMayBeRetriedOrRecoveredEvenWhenTheCandidateChanges() = runBlocking {
    val store = open()
    val session = store.session()
    store.observeInkPublication = { if (it == PublicationStep.STAGED) throw IOException("Full") }
    session.add(1)
    assertFalse(session.flush())
    session.add(2)
    assertFalse(session.flush())
    val expected = session.state.value.document
    session.releaseInk()
    val other = NotebookStore(library)
    assertEquals(2, other.recoverInk(noBackup) { true }.restoredStrokes)
    assertEquals(expected.copy(revision = 2), other.load("note"))
    assertEquals(expected.copy(revision = 2), open().load("note"))
  }

  @Test fun revokedSourceAndOrdinarySaveConflictsAreDistinctFromLogFailure() = runBlocking {
    val store = open()
    val note = store.save(origin)
    val session = store.session(note)
    val foreign = folder.newFolder()
    val other = NotebookStore(foreign)
    val changed = other.save(origin.copy(info = origin.info.copy(title = "Other")))
    foreign.resolve("note.pn").copyTo(library.resolve("note.pn"), overwrite = true)
    session.add(1)
    assertFalse(session.flush())
    assertEquals(SaveState.CONFLICT, session.state.value.save)
    session.releaseInk()
    val later = NotebookStore(library)
    assertEquals(0, later.recoverInk(noBackup) { true }.restoredStrokes)
    assertEquals(changed, later.load("note"))
  }

  @Test fun aBlockedJournalCannotOverwriteOldBytesOrStopTheNormalSave() = runBlocking {
    val store = open()
    val session = store.session()
    val blocker = noBackup.listFiles()!!.single().resolve("note").apply { writeText("old") }
    val reported = CountDownLatch(1)
    store.onInkUnavailable = { reported.countDown() }
    session.add(1)
    assertTrue(session.flush())
    assertTrue(reported.await(2, TimeUnit.SECONDS))
    assertEquals("old", blocker.readText())
    assertEquals(1, store.load("note").pages.single().strokes.size)
    assertTrue(blocker.delete())
    var latest = 0L
    store.observeInkCommit = { latest = it }
    session.add(2)
    assertTrue(session.flush())
    assertEquals(2L, latest)
  }

  @Test fun lockAndUnlockRequireConfirmedPnAndNeverWriteProtectedInk() = runBlocking {
    val store = open()
    val session = store.session()
    val recorded = mutableListOf<Long>()
    store.observeInkCommit = { recorded += it }
    session.add(1)
    assertTrue(session.flush())
    assertTrue(session.changeLock(true) { error("No reread") }.commandSaved)
    session.add(2)
    assertTrue(session.flush())
    assertTrue(store.load("note").info.locked)
    assertTrue(noBackup.walk().none { it.isFile })
    assertTrue(session.changeLock(false) { error("No reread") }.commandSaved)
    session.add(3)
    assertTrue(session.flush())
    assertEquals(listOf(1L, 5L), recorded)
    assertEquals(session.state.value.document, open().load("note"))
  }
}
