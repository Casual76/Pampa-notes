package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.*
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class InkWindowTest {
  @get:Rule val folder: TemporaryFolder = TemporaryFolder.builder().assureDeletion().build()
  private val library get() = folder.root.resolve("notes")
  private val outside get() = folder.root.resolve("journal")
  private val store by lazy {
    NotebookStore(library).apply { assertEquals(InkRecoveryReport(), recoverInk(outside) { true }) }
  }
  private val page = NotePage(id = "p", strokes = List(387) { stroke(it) })
  private val source = NotebookDocument(info = NoteInfo(id = "note"), pages = listOf(page))
  private fun stroke(n: Int) = PenStroke(id = "s-$n", points = InkPoints.Builder(2).apply {
    add(n + 11f, 60f, 0)
    add(n + 19f, 70f, 13, .8f)
  }.buildOwned())
  private fun load() = store.loadForEditing("note", { true })
  private fun assertShared(before: NotebookDocument, after: NotebookDocument, count: Int) {
    val old = before.pages.single().strokes
    val current = after.pages.single().strokes
    assertEquals(count, old.indices.count { it < current.size && old[it] === current[it] })
  }

  @Test fun previousOpeningCanSupplyObjectsButTheWriterCannotSeedTheReadCache() {
    val saved = store.save(source)
    val a = load()
    assertEquals(saved, a)
    assertShared(saved, a, 0)
    val b = load()
    assertShared(a, b, 387)
    assertEquals(saved.inkIndex(), b.inkIndex())
    assertShared(a, store.load("note"), 0)
    store.clearInkMemory()
    assertShared(a, load(), 0)
  }

  @Test fun theFirstSaveUsesVerifiedGroupsAndTheNextReadOnlySharesUnchangedGroups() = runBlocking {
    store.save(source)
    val basis = load()
    val other = store.save(NotebookDocument(info = NoteInfo(id = "other")))
    assertEquals(other, store.load("other"))
    val editor = store.editSession(basis, { p, _ -> p }, {})
    val old = editor.state.value.page
    editor.edit(old.copy(strokes = StrokeAppend(old.strokes, stroke(387))))
    assertTrue(editor.flush())
    assertTrue(editor.finishIfSaved(2))
    assertEquals(3, store.inkMemory.retainedOnWrite)
    val after = load()
    assertEquals(388, after.pages.single().strokes.size)
    assertShared(basis, after, 384)
    assertEquals(after, NotebookStore(library).load("note"))
    assertShared(after, load(), 388)
  }

  @Test fun aChangedStrokeWithTheSameIdentifierCannotBorrowTheOldPayload() = runBlocking {
    store.save(source)
    val initial = load()
    val editor = store.editSession(initial, { p, _ -> p }, {})
    val old = editor.state.value.page
    editor.edit(old.copy(strokes = old.strokes.toMutableList().apply { set(130, get(130).copy(width = 27f)) }))
    assertTrue(editor.flush())
    assertEquals(3, store.inkMemory.retainedOnWrite)
    val after = load()
    assertShared(initial, after, 387 - 128)
    assertEquals(27f, after.pages.single().strokes[130].width, 0f)
    assertEquals(editor.state.value.document, NotebookStore(library).load("note"))
  }

  @Test fun recomputeHeldShaAndCrcOnEveryOpenIncludingSameLengthAndRevision() {
    store.save(source)
    val basis = load()
    val file = library.resolve("note.pn")
    val output = folder.newFile()
    val bad = NotebookArchive.blob(checkNotNull(store.inkMemory.firstDigest))
    ZipFile(file).use { old ->
      ZipOutputStream(output.outputStream()).use { zip ->
        old.entries().asSequence().forEach { entry ->
          val data = old.getInputStream(entry).use { it.readBytes() }
          if (entry.name == bad) data[data.lastIndex] = (data.last().toInt() xor 1).toByte()
          zip.putNextEntry(ZipEntry(entry.name))
          zip.write(data)
          zip.closeEntry()
        }
      }
    }
    output.copyTo(file, overwrite = true)
    assertThrows(IllegalArgumentException::class.java) { load() }
    assertEquals(0L, store.inkMemory.retainedBytes)
    assertEquals(387, basis.pages.single().strokes.size)
  }

  @Test fun aLockedOrRejectedReadCannotUseOrRetainStrokes() {
    val original = store.save(source)
    val before = load()
    assertThrows(SecurityException::class.java) { store.loadForEditing("note", { false }) }
    assertEquals(0L, store.inkMemory.retainedBytes)
    val locked = NotebookStore(library).save(original.copy(info = original.info.copy(locked = true)))
    val reopened = load()
    assertEquals(locked, reopened)
    assertShared(before, reopened, 0)
    assertShared(reopened, load(), 0)
    assertEquals(0L, store.inkMemory.retainedBytes)
  }

  @Test fun lateReadCannotRepopulateAfterRevocationAndRevocationNeverWaitsForTheStoreLock() {
    store.save(source)
    val original = load()
    val entered = CountDownLatch(1)
    val release = CountDownLatch(1)
    val pool = Executors.newFixedThreadPool(2)
    try {
      val reading = pool.submit<NotebookDocument> {
        var calls = 0
        store.loadForEditing("note", { true }) {
          if (++calls == 5) { entered.countDown(); check(release.await(10, TimeUnit.SECONDS)) }
        }
      }
      check(entered.await(5, TimeUnit.SECONDS))
      try { pool.submit { store.clearInkMemory() }.get(2, TimeUnit.SECONDS) }
      finally { release.countDown() }
      val completed = reading.get(5, TimeUnit.SECONDS)
      assertEquals(original, completed)
      assertEquals(0L, store.inkMemory.retainedBytes)
      assertShared(original, load(), 0)
    } finally { release.countDown(); pool.shutdownNow() }
  }

  @Test fun frameIsBoundedAndOnlyTheMostRecentEditorCanReuseIt() {
    store.save(source)
    val initial = load()
    assertTrue(store.inkMemory.retainedBytes in 1..InkMemory.MAX_BYTES)
    val other = NotebookStore(folder.newFolder())
    other.recoverInk(folder.newFolder()) { true }
    other.save(source)
    assertShared(initial, other.loadForEditing("note", { true }), 0)
    assertEquals(0L, store.inkMemory.retainedBytes)
    assertShared(initial, load(), 0)
    val tiny = store.inkMemory
    tiny.limit = 512
    store.clearInkMemory()
    val a = load()
    assertShared(a, load(), 0)
    assertTrue(tiny.retainedBytes <= 512L)
  }

  @Test fun anEditorThatIsNoLongerEligibleCanReadButCannotRetainOrBorrowObjects() {
    store.save(source)
    val first = load()
    store.clearInkMemory()
    val visiting = store.loadForEditing("note", { true }, retain = { false })
    assertEquals(first, visiting)
    assertShared(first, visiting, 0)
    assertEquals(0L, store.inkMemory.retainedBytes)
    var checks = 0
    store.loadForEditing("note", { true }, retain = { ++checks == 1 })
    assertEquals(2, checks)
    assertEquals(0L, store.inkMemory.retainedBytes)
    assertShared(visiting, load(), 0)
    var authorizations = 0
    assertThrows(SecurityException::class.java) {
      store.loadForEditing("note", { ++authorizations == 1 })
    }
    assertEquals(2, authorizations)
    assertEquals(0L, store.inkMemory.retainedBytes)
  }

  @Test fun discardingTheWindowDuringPublicationAlsoInvalidatesThePendingWriteHints() = runBlocking {
    store.save(source)
    val before = load()
    val editor = store.editSession(before, { p, _ -> p }, {})
    var cleared = false
    store.observeInkPublication = {
      if (it == PublicationStep.STAGED) {
        store.clearInkMemory()
        cleared = true
      }
    }
    editor.rename("Seconda")
    assertTrue(editor.flush())
    assertTrue(cleared)
    assertTrue(editor.finishIfSaved(2))
    assertEquals(0L, store.inkMemory.retainedBytes)
    val after = load()
    assertEquals("Seconda", after.info.title)
    assertShared(before, after, 0)
  }

  @Test fun storedAttributesAndUnknownStylesCannotEnterTheReusableGroups() {
    val first = page.strokes.first().copy(storedAttributes = listOf("future" to "Lama"))
    val modified = source.copy(pages = listOf(page.copy(strokes = listOf(first) + page.strokes.drop(1))))
    store.save(modified)
    val cold = load()
    val warm = load()
    assertEquals(cold, warm)
    assertEquals(first, warm.pages.single().strokes.first())
    assertShared(cold, warm, page.strokes.size - 128)
    assertEquals(0L, InkMemory().retainedBytes)
  }

  @Test fun anAppendThenAnEraseUndoAndRedoRemainIndependentOfTheReadHints() = runBlocking {
    store.save(source)
    val before = load()
    val editor = store.editSession(before, { p, _ -> p }, {})
    suspend fun compare(expected: List<PenStroke>) {
      assertTrue(editor.flush())
      val verified = NotebookStore(library).load("note")
      assertEquals(expected, verified.pages.single().strokes)
      assertEquals(editor.state.value.document, verified)
      assertNotNull(verified.inkIndex())
      assertEquals(verified.inkIndex(), load().inkIndex())
    }
    val start = before.pages.single()
    val added = start.copy(strokes = StrokeAppend(start.strokes, stroke(387)))
    editor.edit(added)
    compare(added.strokes)
    val removed = added.copy(strokes = added.strokes.filterIndexed { i, _ -> i !in 64..280 })
    editor.edit(removed)
    compare(removed.strokes)
    editor.undo()
    compare(added.strokes)
    editor.redo()
    compare(removed.strokes)
    editor.rename("Nuovo titolo")
    compare(removed.strokes)
    assertTrue(editor.finishIfSaved(editor.state.value.document.revision))
    assertEquals(editor.state.value.document, load())
  }

  @Test fun movingTheFirstStrokeCannotMergeTwoLargeOpaquePayloadsBeyondTheBlockLimit() = runBlocking {
    // Two attributes groups each occupy a little over half a block. Moving the first stroke
    // introduces an old boundary at index 1. Formerly it made strokes 255 and 256 neighbours.
    val attrs = List(32) { ("future-$it" + "k".repeat(42_000)) to "v".repeat(42_000) }
    val originals = List(257) { if (it >= 255) stroke(it).copy(storedAttributes = attrs) else stroke(it) }
    val original = store.save(source.copy(pages = listOf(page.copy(strokes = originals))))
    val before = load()
    assertTrue(before == original)
    val current = before.pages.single()
    val editor = store.editSession(before, { p, _ -> p }, {})
    val moved = current.copy(strokes = current.strokes.toMutableList().apply { java.util.Collections.swap(this, 0, 1) })
    editor.edit(moved)
    assertTrue(editor.flush())
    assertTrue(editor.finishIfSaved(2))
    val reopened = NotebookStore(library).load("note")
    assertTrue(moved == reopened.pages.single())
    assertTrue(reopened == load())
  }

  @Test fun aCallerOwnedEmptyAttributesListIsNotAReusableWriteHint() = runBlocking {
    store.save(source)
    val before = load()
    val editor = store.editSession(before, { p, _ -> p }, {})
    val current = before.pages.single()
    val owned = ArrayList<Pair<String, String>>(1_000)
    val appended = stroke(387).copy(storedAttributes = owned)
    editor.edit(current.copy(strokes = current.strokes + appended))
    assertTrue(editor.flush())
    owned.add("future" to "preserved")
    editor.rename("Modificata")
    assertTrue(editor.flush())
    assertTrue(editor.finishIfSaved(3))
    assertEquals(owned, NotebookStore(library).load("note").pages.single().strokes.last().storedAttributes)
  }

  @Test fun aSupersededReadDoesNotShareItsUnpublishedObjects() {
    store.save(source)
    load()
    val digest = checkNotNull(store.inkMemory.firstDigest)
    store.clearInkMemory()
    ZipFile(library.resolve("note.pn")).use { zip ->
      val previous = store.inkMemory.Read("note")
      val pending = previous.block(zip, digest, InkBlocks.Budget(128, 256)) {}
      val next = store.inkMemory.Read("note")
      previous.cancel()
      val verified = next.block(zip, digest, InkBlocks.Budget(128, 256)) {}
      next.cancel()
      assertNotSame(pending, verified)
      assertEquals(pending.strokes, verified.strokes)
    }
  }

  @Test fun aCancelledEditorSwitchKeepsThePreviousReferenceAndDoesNotPublishTheDestination() {
    store.save(source)
    store.save(source.copy(info = source.info.copy(id = "dest")))
    val previous = load()
    val pending = store.prepareForEditing("dest", { true })
    assertShared(previous, load(), 387)
    val next = store.loadForEditing("dest", { true })
    assertShared(pending.document, next, 0)
    val active = store.editSession(pending.document, { p, _ -> p }, {}, opening = pending)
    assertEquals("dest", active.noteId)
    assertShared(next, store.loadForEditing("dest", { true }), 387)
    assertTrue(active.finishIfSaved(1))
  }

  @Test fun aTrimBetweenTheLastReadAndActivationCannotReenableTheWindowOnSave() = runBlocking {
    store.save(source)
    val completed = store.prepareForEditing("note", { true })
    assertEquals(0L, store.inkMemory.retainedBytes)
    store.clearInkMemory()
    val editor = store.editSession(completed.document, { p, _ -> p }, {}, opening = completed)
    editor.rename("Modificata")
    assertTrue(editor.flush())
    assertTrue(editor.finishIfSaved(2))
    assertEquals(0L, store.inkMemory.retainedBytes)
    assertShared(completed.document, load(), 0)
  }

  @Test fun anotherStoreCanRevokeTheNoteAtAnyStageOfItsOpening() {
    store.save(source)
    val first = load()
    val pending = store.prepareForEditing("note", { true })
    assertShared(first, pending.document, 387)
    NotebookStore.revokeInkMemory("note")
    val active = store.editSession(pending.document, { p, _ -> p }, {}, opening = pending)
    assertTrue(active.finishIfSaved(1))
    assertEquals(0L, store.inkMemory.retainedBytes)
    assertShared(pending.document, load(), 0)
  }
}
