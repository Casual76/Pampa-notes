package dev.pampa.pampanotes.core.quaderno

import dev.pampa.pampanotes.core.quaderno.aria.GrammarEdit
import dev.pampa.pampanotes.core.quaderno.aria.GrammarReason
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.editing.SaveState
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Lotto BH · Prove core per il rilevamento dei file `.pn` danneggiati su disco e la validazione
 * preventiva di `NotebookSession.applyGrammarEdits` contro overflow di caratteri/metadati.
 */
class LottoBHReliabilityCoreTest {
  @get:Rule val temp = TemporaryFolder()

  @Test fun hasStoredFileDetectsValidZeroByteAndCorruptPnFiles() {
    val dir = temp.newFolder("store")
    val store = NotebookStore(dir)
    val saved = store.save(
      NotebookDocument(
        info = NoteInfo(title = "Valida"),
        pages = listOf(NotePage(text = PageText("Contenuto"))),
      ),
    )
    assertTrue(store.hasStoredFile(saved.info.id))
    assertFalse(store.hasStoredFile("missing-note-id"))

    val zeroId = "zero-byte-note"
    File(dir, "$zeroId.pn").writeBytes(ByteArray(0))
    val corruptId = "corrupt-note"
    File(dir, "$corruptId.pn").writeText("not-a-valid-zip-archive")

    val catalog = store.catalog()
    assertEquals(listOf(saved.info.id), catalog.notes.map { it.id })
    assertEquals(2, catalog.unreadable)
    assertTrue("File 0 byte deve risultare presente su disco", store.hasStoredFile(zeroId))
    assertTrue("File corrotto deve risultare presente su disco", store.hasStoredFile(corruptId))
  }

  @Test fun applyGrammarEditsRejectsEditsExceedingMetadataCapacityWithoutMutatingSession() {
    val page = NotePage(text = PageText("Ciao  mondo"))
    val doc = NotebookDocument(
      info = NoteInfo(title = "Al limite metadati"),
      pages = listOf(page),
      revision = Long.MAX_VALUE,
    )
    var saveAttempts = 0
    val session = NotebookSession(doc) { next, _ ->
      saveAttempts++
      next.copy(revision = next.revision + 1)
    }

    val edit = GrammarEdit(
      id = "g1",
      start = 4,
      end = 6,
      original = "  ",
      replacement = " ",
      reason = GrammarReason.DOUBLE_SPACE,
    )

    val applied = session.applyGrammarEdits(
      expectedRevision = doc.revision,
      pageId = page.id,
      expectedText = page.text,
      edits = listOf(edit),
    )

    assertFalse("Modifica che fallirebbe checkTextReplacement/MetadataCapacity deve essere rifiutata prima di mutare", applied)
    assertEquals("Ciao  mondo", session.state.value.page.text.value)
    assertFalse("Nessun passo Undo sporco deve essere registrato", session.state.value.canUndo)
    assertEquals(SaveState.SAVED, session.state.value.save)
    assertEquals(0, saveAttempts)
  }

  @Test fun applyGrammarEditsStillAppliesValidEditsAsSingleUndoStep() {
    val page = NotePage(text = PageText("Ciao  mondo,come va?"))
    val doc = NotebookDocument(info = NoteInfo(title = "Breve"), pages = listOf(page), revision = 1L)
    val session = NotebookSession(doc) { next, _ -> next.copy(revision = next.revision + 1) }

    val edits = listOf(
      GrammarEdit("g1", 4, 6, "  ", " ", GrammarReason.DOUBLE_SPACE),
      GrammarEdit("g2", 11, 12, ",", ", ", GrammarReason.MISSING_SPACE_AFTER_PUNCTUATION),
    )

    val applied = session.applyGrammarEdits(
      expectedRevision = doc.revision,
      pageId = page.id,
      expectedText = page.text,
      edits = edits,
    )

    assertTrue(applied)
    assertEquals("Ciao mondo, come va?", session.state.value.page.text.value)
    assertTrue(session.state.value.canUndo)
    session.undo()
    assertEquals("Ciao  mondo,come va?", session.state.value.page.text.value)
  }
}
