package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.InkJournal.*
import java.io.IOException
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SeparateInkTest {
  @get:Rule val folder: TemporaryFolder = TemporaryFolder.builder().assureDeletion().build()
  private val library get() = folder.root.resolve("library")
  private val privateDir get() = folder.root.resolve("recovery")
  private val store by lazy { NotebookStore(library) }
  private val base by lazy {
    store.save(NotebookDocument(info = NoteInfo(id = "note", title = "Prima", folderId = "f"),
      paginated = true, pages = listOf(NotePage(id = "a", width = 1260f), NotePage(id = "b", width = 500f))))
  }
  private val pn get() = library.resolve("note.pn")
  private fun stroke(id: String) = PenStroke(id = id, points = InkPoints.Builder(2).apply {
    add(45f, 60f, 0)
    add(58f, 67f, 11, .8f)
  }.buildOwned())

  private fun prepare() {
    val index = checkNotNull(base.inkIndex())
    val recovery = InkRecovery.open(library, privateDir)
    checkNotNull(recovery.claim("note")).use { lease ->
      val writer = lease.create().start(Base(lease.scope, UUID.randomUUID(), index))
      writer.append(listOf(
        Addition(1, "a", 1528f, 25, stroke("s1"), 1260f),
        Addition(2, "b", 1528f, 50, stroke("s2"), 500f),
        Addition(3, "a", 1528f, 75, stroke("s3"), 1260f),
      ))
    }
  }

  private fun divergent(): NotebookDocument {
    prepare()
    val other = store.save(base.copy(info = base.info.copy(title = "Diversa")))
    val before = pn.readBytes()
    assertEquals(1, store.recoverInk(privateDir) { true }.interrupted)
    assertArrayEquals(before, pn.readBytes())
    return other
  }

  @Test fun onlyAnExplicitChoiceSavesAnIndependentNoteWithSeparateBlankSheets() {
    val current = divergent()
    val before = pn.readBytes()
    assertEquals(1, store.list().size)
    val offer = checkNotNull(store.separateInk(current))
    val new = store.keepInk(offer, "Tratti recuperati") { it.folderId == "f" }
    assertArrayEquals(before, pn.readBytes())
    assertEquals(2, store.list().size)
    assertEquals(new, NotebookStore(library).load(new.info.id))
    assertEquals("Tratti recuperati", new.info.title)
    assertEquals("f", new.info.folderId)
    assertTrue(new.paginated)
    assertTrue(new.assets().isEmpty())
    assertTrue(new.recordings.isEmpty())
    assertTrue(new.pages.all { it.text.value.isEmpty() && it.pdf == null && it.paper == Paper.PLAIN })
    assertEquals(listOf(1260f, 500f), new.pages.map { it.width })
    assertEquals(listOf(2, 1), new.pages.map { it.strokes.size })
    assertTrue(new.pages.none { it.id in setOf("a", "b") })
    assertTrue(new.pages.flatMap { it.strokes }.none { it.id in setOf("s1", "s2", "s3") })
    assertNull(store.separateInk(current))
    assertTrue(privateDir.walk().none { it.isFile })
    assertThrows(StaleRevision::class.java) { store.keepInk(offer, "Bis") { true } }
  }

  @Test fun deferringLeavesTheNewSessionFreeToSaveAndKeepsTheOldRunAcrossReopenings() = runBlocking {
    val current = divergent()
    val active = store.editSession(current, { page, _ -> page }, {})
    var last = 0L
    store.observeInkCommit = { last = it }
    val page = current.pages[0]
    active.edit(page.copy(strokes = StrokeAppend(page.strokes, stroke("new"))))
    assertTrue(active.flush())
    assertEquals(1L, last)
    assertTrue(active.finishIfSaved(active.state.value.document.revision))
    val reopened = NotebookStore(library)
    reopened.recoverInk(privateDir) { true }
    val visible = reopened.load("note")
    assertEquals("new", visible.pages.first().strokes.single().id)
    assertNotNull(reopened.separateInk(visible))
    assertThrows(StaleRevision::class.java) { store.keepInk(checkNotNull(store.separateInk(current)), "Old") { true } }
    val copy = reopened.keepInk(checkNotNull(reopened.separateInk(visible)), "Tratti") { true }
    assertEquals(3, copy.pages.sumOf { it.strokes.size })
    assertEquals(visible, store.load("note"))
  }

  @Test fun neitherAProtectedSourceNorAnUnclassifiedFolderCanSupplyACopy() {
    val note = divergent()
    val offer = checkNotNull(store.separateInk(note))
    assertThrows(SecurityException::class.java) { store.keepInk(offer, "Fallita") { false } }
    val locked = store.save(note.copy(info = note.info.copy(locked = true)))
    assertNull(store.separateInk(locked))
    assertThrows(Exception::class.java) { store.keepInk(offer, "Fallita") { true } }
    assertEquals(1, store.list().size)
    assertTrue(privateDir.walk().any { it.name.endsWith(".head") })
    val trash = store.save(locked.copy(info = locked.info.copy(trashedAt = 123)))
    store.purge(trash.info.id, trash.revision)
    assertTrue(privateDir.walk().none { it.isFile })
  }

  @Test fun failureBeforePublicationKeepsTheOptionAndASecondAttemptIsSafe() {
    val current = divergent()
    val offer = checkNotNull(store.separateInk(current))
    store.observeInkPublication = { if (it == PublicationStep.STAGED) throw IOException("Interrupted") }
    assertThrows(IOException::class.java) { store.keepInk(offer, "Tratti") { true } }
    assertEquals(1, store.list().size)
    store.observeInkPublication = null
    val copy = store.keepInk(offer, "Tratti") { true }
    assertEquals(copy, store.load(copy.info.id))
    assertEquals(2, store.list().size)
    assertNull(store.separateInk(current))
  }

  @Test fun transientFailureLeavesTheOriginalGenerationAvailableForARealRetry() {
    prepare()
    store.observeInkPublication = { if (it == PublicationStep.STAGED) throw IOException("Temporary") }
    assertEquals(1, store.recoverInk(privateDir) { true }.interrupted)
    assertTrue(store.waitingForInk("note"))
    assertNull(store.separateInk(base))
    val before = pn.readBytes()
    assertThrows(InkRecoveryPending::class.java) { store.save(base.copy(info = base.info.copy(pinned = true))) }
    assertArrayEquals(before, pn.readBytes())
    store.observeInkPublication = null
    assertEquals(3, store.retryInk("note") { true }.restoredStrokes)
    assertFalse(store.waitingForInk("note"))
    assertEquals(3, store.load("note").pages.sumOf { it.strokes.size })
  }

  @Test fun constructorNeverWaitsForAnotherWriterInsideStaging() {
    val staged = CountDownLatch(1)
    val resume = CountDownLatch(1)
    val pool = Executors.newFixedThreadPool(2)
    try {
      val old = base
      val write = pool.submit<NotebookDocument> {
        store.saveTracking(old.copy(info = old.info.copy(pinned = true)), emptyMap()) {
          if (it == PublicationStep.STAGED) {
            staged.countDown()
            check(resume.await(10, TimeUnit.SECONDS))
          }
        }
      }
      check(staged.await(5, TimeUnit.SECONDS))
      val other = try { pool.submit<NotebookStore> { NotebookStore(library) }.get(2, TimeUnit.SECONDS) }
      finally { resume.countDown() }
      assertEquals(write.get(5, TimeUnit.SECONDS), other.load("note"))
    } finally {
      resume.countDown()
      pool.shutdownNow()
      assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS))
    }
  }

  @Test fun damagedCommittedFileCannotPreventConsultingOrModifyingTheIntactNote() {
    prepare()
    val records = privateDir.walk().single { it.extension == "records" }
    val raw = records.readBytes().dropLast(1).toByteArray()
    records.writeBytes(raw)
    val before = pn.readBytes()
    assertEquals(1, store.recoverInk(privateDir) { true }.interrupted)
    assertFalse(store.waitingForInk("note"))
    assertNull(store.separateInk(store.load("note")))
    assertArrayEquals(before, pn.readBytes())
    val updated = store.save(base.copy(info = base.info.copy(pinned = true)))
    assertTrue(updated.info.pinned)
    assertArrayEquals(raw, privateDir.walk().single { it.extension == "records" }.readBytes())
    val trash = store.save(updated.copy(info = updated.info.copy(trashedAt = 123)))
    store.purge(trash.info.id, trash.revision)
    assertTrue(privateDir.walk().none { it.isFile })
  }

  @Test fun aTemporarilyAbsentFileIsRetriedWithoutDiscardingTheOriginal() {
    prepare()
    val records = privateDir.walk().single { it.extension == "records" }
    val hidden = records.resolveSibling("hidden")
    check(records.renameTo(hidden))
    assertEquals(1, store.recoverInk(privateDir) { true }.interrupted)
    assertTrue(store.waitingForInk("note"))
    check(hidden.renameTo(records))
    assertEquals(3, store.retryInk("note") { true }.restoredStrokes)
    assertFalse(store.waitingForInk("note"))
  }

  @Test fun aBusyJournalIsNotReportedAsASuccessfulRecovery() {
    prepare()
    checkNotNull(InkRecovery.open(library, privateDir).claim("note")).use {
      assertEquals(1, store.recoverInk(privateDir) { true }.interrupted)
      assertEquals(1, store.retryInk("note") { true }.interrupted)
    }
    assertEquals(3, store.retryInk("note") { true }.restoredStrokes)
  }

  @Test fun theSizeLimitKeepsOnlyTheNotYetInstalledTail() {
    for (count in 0..2) {
      val source = folder.newFolder()
      val backup = folder.newFolder()
      val local = NotebookStore(source)
      val first = local.save(NotebookDocument(info = NoteInfo(id = "s")))
      val page = first.pages.single()
      val strokes = listOf(stroke("x"), stroke("y"))
      val additions = strokes.mapIndexed { i, stroke -> Addition(i + 1L, page.id, page.height, 55L, stroke, page.width) }
      checkNotNull(InkRecovery.open(source, backup).claim("s")).use { lease ->
        val writer = lease.create().start(Base(lease.scope, UUID.randomUUID(), checkNotNull(first.inkIndex())))
        writer.append(additions)
        if (count > 0) {
          val installed = local.save(first.copy(pages = listOf(page.copy(strokes = strokes.take(count)))))
          writer.receipt(count.toLong(), checkNotNull(installed.inkIndex()))
        }
      }
      local.inkRewriteBudget = 0
      val report = local.recoverInk(backup) { true }
      val visible = local.load("s")
      assertEquals(count, visible.pages.single().strokes.size)
      val reopened = NotebookStore(source)
      reopened.recoverInk(backup) { true }
      val choice = reopened.separateInk(visible)
      if (count == 2) {
        assertEquals(0, report.interrupted)
        assertNull(choice)
      } else {
        val copy = reopened.keepInk(checkNotNull(choice), "Recuperata") { true }
        assertEquals(2 - count, copy.pages.single().strokes.size)
      }
    }
  }

  @Test fun anInstalledCopyCanBeReconciledInAnotherLanguage() {
    val current = divergent()
    val offer = checkNotNull(store.separateInk(current))
    store.observeInkPublication = { if (it == PublicationStep.INSTALLED) throw IllegalStateException("Stopped") }
    assertThrows(IllegalStateException::class.java) { store.keepInk(offer, "Tratti") { true } }
    val reopened = NotebookStore(library)
    reopened.recoverInk(privateDir) { true }
    val retry = checkNotNull(reopened.separateInk(reopened.load("note")))
    val copy = reopened.keepInk(retry, "Recovered strokes") { true }
    assertEquals("Tratti", copy.info.title)
    assertEquals(2, reopened.list().size)
    assertNull(reopened.separateInk(current))
  }

  @Test fun theCopyCanBePinnedAndItsSourceMovedWhileTheInstallationIsUnconfirmed() {
    val current = divergent()
    val offer = checkNotNull(store.separateInk(current))
    store.observeInkPublication = { if (it == PublicationStep.INSTALLED) throw IllegalStateException("Stopped") }
    assertThrows(IllegalStateException::class.java) { store.keepInk(offer, "Tratti") { true } }
    val reopened = NotebookStore(library)
    reopened.recoverInk(privateDir) { true }
    val installed = reopened.load(offer.destination)
    val pinned = reopened.save(installed.copy(info = installed.info.copy(title = "Analisi", pinned = true)))
    val moved = reopened.save(current.copy(info = current.info.copy(folderId = "second")))
    val retry = checkNotNull(reopened.separateInk(moved))
    assertThrows(SecurityException::class.java) { reopened.keepInk(retry, "Copy") { it.folderId == "second" } }
    assertEquals(pinned, reopened.keepInk(retry, "Copy") { true })
    assertEquals(pinned, reopened.load(offer.destination))
    assertEquals(moved, reopened.load("note"))
    assertNull(reopened.separateInk(moved))
    assertEquals(2, reopened.list().size)
  }

  @Test fun anUnrelatedDocumentAtTheCopyDestinationCannotAcknowledgeARecovery() {
    val current = divergent()
    val offer = checkNotNull(store.separateInk(current))
    val other = store.save(NotebookDocument(info = NoteInfo(id = offer.destination, folderId = "f", createdAt = 25)))
    assertThrows(StaleRevision::class.java) { store.keepInk(offer, "Copy") { true } }
    assertEquals(other, store.load(offer.destination))
    assertNotNull(store.separateInk(current))
    assertEquals(current, store.load("note"))
  }

  @Test fun postponingAnOfferLetsTheNextIndependentSessionBeRecoveredFirst() {
    val current = divergent()
    val first = checkNotNull(store.separateInk(current))
    prepare()
    val reopened = NotebookStore(library)
    reopened.recoverInk(privateDir) { true }
    val offered = checkNotNull(reopened.separateInk(current))
    assertEquals(first.destination, offered.destination)
    offered.postpone()
    val other = checkNotNull(reopened.separateInk(current))
    assertNotEquals(first.destination, other.destination)
    reopened.keepInk(other, "Seconda") { true }
    val pending = checkNotNull(reopened.separateInk(current))
    assertEquals(first.destination, pending.destination)
    reopened.keepInk(pending, "Prima") { true }
    assertNull(reopened.separateInk(current))
    assertEquals(3, reopened.list().size)
  }

  @Test fun oldRunsWithoutAWidthIncludeStrokesBeyondTheStandardPaper() {
    val source = base
    val recovery = InkRecovery.open(library, privateDir)
    checkNotNull(recovery.claim("note")).use { lease ->
      val writer = lease.create().start(Base(lease.scope, UUID.randomUUID(), checkNotNull(source.inkIndex())))
      val pen = stroke("s1").copy(points = InkPoints.Builder(1).apply { add(1280f, 60f, 0) }.buildOwned())
      writer.append(listOf(Addition(1, "a", 1528f, 25, pen)))
    }
    val other = store.save(source.copy(info = source.info.copy(title = "Dopo")))
    store.recoverInk(privateDir) { true }
    val saved = store.keepInk(checkNotNull(store.separateInk(other)), "Titolo") { true }
    assertTrue(saved.pages.single().width > 1280f)
  }

  @Test fun anUnrelatedFileDoesNotChangeTheOutcomeOfCreatingTheCopy() {
    val current = divergent()
    val offer = checkNotNull(store.separateInk(current))
    val directory = privateDir.walk().single { it.isDirectory && it.name.startsWith(".separate.") }
    directory.resolve("keep").writeText("extra")
    val copy = store.keepInk(offer, "Recovered") { true }
    assertEquals(copy, store.load(copy.info.id))
    assertNull(store.separateInk(current))
    assertEquals("extra", privateDir.walk().single { it.name == "keep" }.readText())
    assertEquals(2, store.list().size)
  }
}
