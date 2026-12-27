package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.InkJournal.*
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.zip.ZipFile
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class InkRecoveryTest {
  @get:Rule val folder: TemporaryFolder = TemporaryFolder.builder().assureDeletion().build()
  private val library get() = File(folder.root, "notes")
  private val privateDir get() = File(folder.root, "recovery")
  private val page = NotePage(id = "page", text = PageText("Quaderno"))
  private val seed = NotebookDocument(info = NoteInfo(id = "note"), pages = listOf(page))
  private val file get() = library.resolve("note.pn")
  private val first = Addition(1, page.id, 1800f, 550L, stroke("first"))
  private val second = Addition(2, page.id, 2100f, 560L, stroke("second"))
  private fun stroke(id: String) = PenStroke(id = id, points = InkPoints.Builder().apply { add(45f, 70f, 0) }.buildOwned())

  private fun identity(): Index = ZipFile(file).use { zip ->
    var hash = ""
    val entry = NotebookArchive.privateIndexEntry(zip, onIdentity = { hash = it })
    Index(entry.revision, hash)
  }

  private fun start(base: Index = identity(), block: InkJournal.Writer.() -> Unit = {}) {
    val recovery = InkRecovery.open(library, privateDir)
    checkNotNull(recovery.claim("note")).use { lease ->
      val journal = lease.create()
      journal.start(Base(lease.scope, UUID.randomUUID(), base)).apply {
        append(listOf(first, second))
        block()
      }
    }
  }

  private fun recover(allowed: (NoteInfo) -> Boolean = { true }) = NotebookStore(library).recoverInk(privateDir, allowed)

  @Test fun exactPrivateIndexIsTakenFromTheActualReadOrWriteAndNotInheritedByACopy() {
    val store = NotebookStore(library)
    val note = store.receiveRevision(seed, "b".repeat(64)) { true }
    val id = identity()
    assertEquals(id, note.inkIndex())
    assertEquals(id, store.load("note").inkIndex())
    assertNull(note.copy().inkIndex())
    val saved = store.save(note.copy(info = note.info.copy(pinned = true)))
    assertNotEquals(id, saved.inkIndex())
    assertEquals(identity(), saved.inkIndex())
  }

  @Test fun recoversTheWholeGroupOnceAndPreservesThePrivateReceipt() {
    val store = NotebookStore(library)
    val note = store.receiveRevision(seed, "e".repeat(64)) { true }
    start()
    val changes = mutableListOf<NotebookDocument>()
    store.onNoteChanged = { changes += it }
    val result = store.recoverInk(privateDir) { true }
    assertEquals(2, result.restoredStrokes)
    assertEquals(0, result.interrupted)
    val expected = note.copy(revision = 2, info = note.info.copy(updatedAt = 560),
      pages = listOf(page.copy(height = 2100f, strokes = listOf(first.stroke, second.stroke))))
    assertEquals(listOf(expected), changes)
    assertEquals(expected, store.load("note"))
    ZipFile(file).use { assertEquals("e".repeat(64), NotebookArchive.privateIndexEntry(it).indexRecord?.received) }
    val size = file.length()
    assertEquals(0, recover().restoredStrokes)
    assertEquals(size, file.length())
    assertEquals(expected, NotebookStore(library).load("note"))
    assertTrue(privateDir.walk().none { it.isFile })
  }

  @Test fun receiptsBelongToPrefixesAndAlreadyInstalledGroupsDoNotWriteAgain() {
    val store = NotebookStore(library)
    val original = store.save(seed)
    val before = identity()
    val part = store.save(original.copy(pages = listOf(page.copy(strokes = listOf(first.stroke), height = first.height))))
    start(before) { receipt(1, identity()) }
    assertEquals(1, recover().restoredStrokes)
    val complete = store.load("note")
    assertEquals(part.revision + 1, complete.revision)
    assertEquals(listOf(first.stroke, second.stroke), complete.pages.single().strokes)
    start(before) { receipt(2, identity()) }
    val data = file.readBytes()
    assertEquals(0, recover().restoredStrokes)
    assertArrayEquals(data, file.readBytes())
    assertTrue(privateDir.walk().none { it.isFile })
  }

  // Previously a surviving directory between the two renames was never considered at startup.
  @Test fun aReplacementWinsOnlyAfterThePreviousDirectoryHasGone() {
    NotebookStore(library).save(seed)
    start()
    val active = privateDir.walk().single { it.name == "note" }
    val next = active.resolveSibling(".writing.note")
    val scope = InkJournalCodec.readHead(active.resolve(".ink-note.head").readBytes()).base.scope
    fun stage() {
      check(next.mkdir())
      InkJournal(next, scope) { true }.start(Base(scope, UUID.randomUUID(), identity())).append(listOf(first))
    }
    stage()
    assertEquals(2, recover().restoredStrokes)
    assertFalse(next.exists())
    val store = NotebookStore(library)
    store.save(store.load("note").copy(pages = listOf(page)))
    start()
    stage()
    check(active.renameTo(active.resolveSibling(".retired.note.${UUID.randomUUID()}")))
    assertEquals(1, recover().restoredStrokes)
    assertEquals(listOf(first.stroke), store.load("note").pages.single().strokes)
    assertEquals(InkRecoveryReport(), recover())
    assertTrue(privateDir.walk().none { it.isFile })
  }

  @Test fun sameRevisionDifferentTitleAndLaterDivergenceDoNotReceiveAnything() {
    val store = NotebookStore(library)
    val saved = store.save(seed)
    start()
    val backup = file.readBytes()
    val other = folder.newFolder()
    NotebookStore(other).save(seed.copy(info = seed.info.copy(title = "Other")))
    other.resolve("note.pn").copyTo(file, overwrite = true)
    val data = file.readBytes()
    assertEquals(1, recover().interrupted)
    assertArrayEquals(data, file.readBytes())
    file.writeBytes(backup)
    val newer = store.save(saved.copy(info = seed.info.copy(title = "Newer")))
    val reopened = NotebookStore(library)
    assertEquals(0, reopened.recoverInk(privateDir) { true }.interrupted)
    assertNotNull(reopened.separateInk(reopened.load("note")))
    assertEquals(newer, store.load("note"))
    assertTrue(privateDir.walk().any { it.name.endsWith(".head") })
  }

  @Test fun aBarrierOrDamagedTailCannotApplyTheFirstPartOrOverwriteTheOriginal() {
    NotebookStore(library).save(seed)
    val before = file.readBytes()
    start { barrier(3) }
    assertEquals(1, recover().interrupted)
    assertArrayEquals(before, file.readBytes())
    assertTrue(privateDir.walk().none { it.isFile })
    start()
    val log = privateDir.walk().single { it.extension == "records" }
    log.writeBytes(log.readBytes().dropLast(1).toByteArray())
    assertEquals(1, recover().interrupted)
    assertArrayEquals(before, file.readBytes())
    assertTrue(privateDir.walk().any { it.name == log.name })
  }

  @Test fun permissionsAreCheckedBeforeReadingAndAgainBeforePublishing() {
    val store = NotebookStore(library)
    store.save(seed)
    start()
    val before = file.readBytes()
    assertEquals(0, recover { false }.restoredStrokes)
    var checks = 0
    assertEquals(0, recover { ++checks <= 2 }.restoredStrokes)
    assertTrue(checks >= 3)
    assertArrayEquals(before, file.readBytes())
    assertEquals(2, recover().restoredStrokes)
  }

  @Test fun lockedOrTrashedEvenAtTheExactGenerationNeverReceivesStrokes() {
    val store = NotebookStore(library)
    val locked = store.save(seed.copy(info = seed.info.copy(locked = true)))
    start()
    val data = file.readBytes()
    assertEquals(0, recover().restoredStrokes)
    assertArrayEquals(data, file.readBytes())
    val trash = store.save(locked.copy(info = locked.info.copy(locked = false, trashedAt = 22)))
    assertEquals(0, store.recoverInk(privateDir) { true }.restoredStrokes)
    assertEquals(trash, store.load("note"))
    store.purge(trash.info.id, trash.revision)
    assertTrue(privateDir.walk().none { it.isFile })
    assertEquals(0, recover().restoredStrokes)
    assertFalse(file.exists())
  }

  @Test fun realGenerationChangeAndAnotherLibraryWithTheSamePnAreIndependent() {
    NotebookStore(library).save(seed)
    start()
    val other = folder.newFolder()
    file.copyTo(other.resolve("note.pn"))
    assertEquals(0, NotebookStore(other).recoverInk(privateDir) { true }.restoredStrokes)
    val bytes = file.readBytes()
    assertTrue(library.deleteRecursively())
    assertTrue(library.mkdir())
    file.writeBytes(bytes)
    assertEquals(0, recover().restoredStrokes)
    assertArrayEquals(bytes, file.readBytes())
  }

  /** D54 · Also what is only set apart to be offered: at every step the note can have been protected a moment before. */
  @Test fun strokesAreSetApartOnlyOfANoteWhichMayStillBeRead() {
    NotebookStore(library).save(seed)
    start()
    NotebookStore(library).run { save(load("note").let { it.copy(info = it.info.copy(title = "Altrove")) }) }
    var grants = 0
    while (true) {
      var checks = 0
      val report = recover { ++checks <= grants }
      if (checks <= grants) {
        assertEquals("nobody said no", 1, report.aside)
        break
      }
      assertEquals("after $grants yes", 0, report.aside)
      grants++
      assertTrue(grants < 50)
    }
    assertTrue("$grants", grants > 1)
  }

  @Test fun failedRecoveryCanBeRetriedWithoutLosingTheFirstIntent() {
    val store = NotebookStore(library)
    store.save(seed)
    start()
    store.observeInkPublication = { if (it == PublicationStep.STAGED) throw IOException("Storage unavailable") }
    assertEquals(1, store.recoverInk(privateDir) { true }.interrupted)
    assertEquals(1, store.load("note").revision)
    assertEquals(2, recover().restoredStrokes)
    assertEquals(2, store.load("note").revision)
  }

  @Test fun androidParentAliasUsesTheSameLibraryWhileAnAliasedJournalIsRefused() {
    val real = folder.newFolder()
    val parent = folder.root.resolve("alias")
    java.nio.file.Files.createSymbolicLink(parent.toPath(), real.toPath())
    val actual = real.resolve("private")
    val store = NotebookStore(library)
    assertEquals(InkRecoveryReport(), store.recoverInk(parent.resolve("private")) { true })
    assertTrue(actual.isDirectory)
    val redirected = real.resolve("other")
    java.nio.file.Files.createSymbolicLink(redirected.toPath(), actual.toPath())
    assertTrue(store.recoverInk(redirected) { true }.unavailable)
    assertEquals(InkRecoveryReport(), store.recoverInk(actual) { true })
  }

  @Test fun purgeWhileTheOldWriterDetachesRetiresTheLogWhenItReleases() {
    val store = NotebookStore(library)
    store.recoverInk(privateDir) { true }
    val saved = store.save(seed)
    val owner = InkRecovery.open(library, privateDir)
    checkNotNull(owner.claim("note")).use { lease ->
      val journal = lease.create()
      val writer = journal.start(Base(lease.scope, UUID.randomUUID(), identity()))
      writer.append(listOf(first))
      val trashed = store.save(saved.copy(info = saved.info.copy(trashedAt = 101)))
      store.purge("note", trashed.revision)
      assertFalse(file.exists())
      assertThrows(SecurityException::class.java) { writer.append(listOf(second)) }
    }
    assertTrue(privateDir.walk().none { it.isFile })
    assertEquals(InkRecoveryReport(), recover())
    assertFalse(file.exists())
  }

  @Test fun strokesBehindABarrierDoNotWaitInTheClearForAProtectedNote() = kotlinx.coroutines.runBlocking {
    val store = NotebookStore(library)
    val note = store.save(seed)
    start { barrier(3) }
    val locked = store.save(note.copy(info = seed.info.copy(locked = true)))
    assertEquals(InkRecoveryReport(interrupted = 1), store.recoverInk(privateDir) { true })
    assertFalse(store.waitingForInk("note"))
    assertTrue(privateDir.walk().none { it.isFile })
    val editor = store.editSession(locked, { page, _ -> page }, {})
    assertTrue(editor.changeLock(false) { error("No reread") }.commandSaved)
    var durable = 0L
    store.observeInkCommit = { durable = it }
    val before = editor.state.value.page
    editor.edit(before.copy(strokes = StrokeAppend(before.strokes, first.stroke)))
    assertTrue(editor.flush())
    assertEquals(2L, durable)
    assertEquals(listOf(first.stroke), store.load("note").pages.single().strokes)
  }
}
