package dev.pampa.pampanotes.core.quaderno.editing

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.merge.NotebookMerge
import dev.pampa.pampanotes.core.quaderno.merge.MergeResult
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NotebookTagTest {
  @get:Rule val folder = TemporaryFolder()
  private val store by lazy { NotebookStore(folder.newFolder()) }
  private val session by lazy { NotebookSession(store.save(NotebookDocument()), store::save) }

  @Test fun addOrRemoveExactlyOnceAndKeepSpellingOfTheFirstTag() = runBlocking {
    val session = session
    assertTrue(session.addTag("  Elettricità  "))
    assertFalse(session.addTag("ELETTRICITA\u0300"))
    assertTrue(session.addTag("Analisi 1"))
    assertFalse(session.removeTag("ELETTRICITÀ"))
    assertFalse(session.addTag("Analisi 1\nAnalisi 2"))
    assertFalse(session.addTag("\uD802"))
    assertTrue(session.flush())
    val id = session.noteId
    val current = store.load(id)
    assertEquals(setOf("Elettricità", "Analisi 1"), current.info.tags)
    assertEquals(setOf(id), store.search("elettricita"))
    assertEquals(setOf(id), store.searchAccessible("ELETTRICITA", { true }))
    assertEquals(emptySet<String>(), store.searchAccessible("analisi", { false }))
    val exported = folder.newFile()
    store.export(listOf(id), exported)
    assertEquals(current.info.tags, NotebookArchive.readCurrent(exported).single().info.tags)
    assertTrue(session.removeTag("Analisi 1"))
    assertFalse(session.removeTag("Analisi 1"))
    assertTrue(session.flush())
    assertEquals(emptySet<String>(), store.search("analisi"))
    session.undo()
    assertTrue(session.flush())
    assertEquals(current.info.tags, store.load(id).info.tags)
    session.redo()
    assertTrue(session.flush())
    assertEquals(setOf("Elettricità"), store.load(id).info.tags)
  }

  @Test fun tagsDoNotCollapseTwoTypingGroupsOrMoveTheSheet() = runBlocking {
    val first = session.state.value.page
    session.edit(first.copy(text = PageText("A")), 1)
    assertTrue(session.addTag("A"))
    session.edit(first.copy(text = PageText("AB")), 2)
    session.undo()
    assertEquals("A", session.state.value.page.text.value)
    assertEquals(setOf("A"), session.state.value.document.info.tags)
    session.undo()
    assertEquals("A", session.state.value.page.text.value)
    assertTrue(session.state.value.document.info.tags.isEmpty())
    session.undo()
    assertEquals(first, session.state.value.page)
    assertTrue(session.flush())
    assertEquals(first, store.load(session.noteId).pages.single())
  }

  @Test fun rejectOversizedInputBeforeHistoryAndPermitRemovalOfUnusualImportedTags() = runBlocking {
    val tags = (1..255).map { "n-$it" }.toSet() + "  imported  "
    val stored = store.save(NotebookDocument(info = NoteInfo(tags = tags)))
    val active = NotebookSession(stored, store::save)
    assertFalse(active.addTag("   "))
    assertFalse(active.addTag("nuovo"))
    assertFalse(active.state.value.canUndo)
    assertTrue(active.removeTag("  imported  "))
    assertFalse(active.addTag("a".repeat(257)))
    assertTrue(active.addTag("a".repeat(256)))
    assertTrue(active.flush())
    val current = store.load(active.noteId)
    assertEquals(256, current.info.tags.size)
    assertTrue(active.finishIfSaved(current.revision))
    assertFalse(active.removeTag("n-1"))
    assertFalse(active.addTag("altro"))
  }

  @Test fun independentlyAddedTagsSurviveBothOrdersAndRemovingOneDoesNotBringItBack() {
    val base = NotebookDocument(info = NoteInfo(tags = linkedSetOf("A", "B")))
    val first = base.copy(info = base.info.copy(tags = linkedSetOf("A", "C")))
    val second = base.copy(info = base.info.copy(tags = linkedSetOf("A", "B", "D")))
    val merged = NotebookMerge.reconcile(base, first, second) as MergeResult.Merged
    assertEquals(setOf("A", "C", "D"), merged.note.info.tags)
    assertEquals(merged, NotebookMerge.reconcile(base, second, first))
  }

  @Test fun incompatibleSpellingsAndCombinedCapacityDoNotSilentlyChooseOneCopy() {
    val base = NotebookDocument()
    fun tags(labels: Set<String>) = base.copy(info = base.info.copy(tags = labels))
    assertTrue(NotebookMerge.reconcile(base, tags(setOf("Caffè")), tags(setOf("CAFFE\u0300"))) is MergeResult.Conflict)
    val a = tags((1..195).map { "U$it" }.toSet())
    val b = tags((196..300).map { "U$it" }.toSet())
    assertTrue(NotebookMerge.reconcile(base, a, b) is MergeResult.Conflict)
  }

  @Test fun changingOneSpellingKeepsIndependentTagsEvenInAnExplicitResolution() {
    val base = NotebookDocument(info = NoteInfo(tags = linkedSetOf("Roma")))
    val a = base.copy(info = base.info.copy(tags = linkedSetOf("ROMA")))
    val b = base.copy(info = base.info.copy(tags = linkedSetOf("Roma", "Treni")))
    val combined = NotebookMerge.reconcile(base, a, b) as MergeResult.Merged
    assertEquals(setOf("ROMA", "Treni"), combined.note.info.tags)
    val alternate = b.copy(info = b.info.copy(tags = setOf("roma", "Treni")))
    assertTrue(NotebookMerge.reconcile(base, a, alternate) is MergeResult.Conflict)
    val chosen = NotebookMerge.reconcile(base, a, alternate, true) as MergeResult.Merged
    assertEquals(setOf("ROMA", "Treni"), chosen.note.info.tags)
    val old = base.copy(info = base.info.copy(tags = setOf("Roma", "ROMA")))
    val first = old.copy(info = old.info.copy(tags = old.info.tags + "Treni"))
    val second = old.copy(info = old.info.copy(tags = old.info.tags + "Paesi"))
    val kept = NotebookMerge.reconcile(old, first, second) as MergeResult.Merged
    assertEquals(setOf("Roma", "ROMA", "Treni", "Paesi"), kept.note.info.tags)
  }

  @Test fun everyAcceptedCaseVariantCanFindTheSameNote() = runBlocking {
    for ((tag, query) in listOf("IŞIK" to "ışık", "ΚΟΣΜΟΣ" to "κοσμοσ", "MÜNCHEN" to "mu\u0308nchen")) {
      assertTrue(session.addTag(tag))
      assertFalse(session.addTag(query))
      assertTrue(session.flush())
      assertEquals(setOf(session.noteId), store.searchAccessible(query, { true }))
    }
  }
}
