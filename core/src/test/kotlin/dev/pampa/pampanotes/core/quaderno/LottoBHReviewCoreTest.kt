package dev.pampa.pampanotes.core.quaderno

import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.storage.PublicationStep
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Revisione del Lotto BH · Un salvataggio interrotto lascia accanto alla nota anche `.pending` o `.rollback`. */
class LottoBHReviewCoreTest {
  @get:Rule val temp = TemporaryFolder()

  @Test fun aNoteBrokenInTheMiddleOfASaveIsStillFoundOnDisk() {
    val dir = temp.newFolder("store")
    val store = NotebookStore(dir)
    val note = store.save(NotebookDocument(info = NoteInfo(title = "Lezione"), pages = listOf(NotePage(text = PageText("Prima")))))
    val file = File(dir, "${note.info.id}.pn")
    val pending = File(file.path + ".pending")
    // Quello che resta sul disco se il telefono si spegne con la modifica preparata e non ancora installata.
    var prepared = ByteArray(0)
    store.saveTracking(note.copy(pages = listOf(note.pages.single().copy(text = PageText("Dopo")))), emptyMap()) { step ->
      if (step == PublicationStep.PREPARED) prepared = pending.readBytes()
    }
    assertTrue(prepared.isNotEmpty())
    file.writeBytes(ByteArray(0))
    pending.writeBytes(prepared)

    val catalog = store.catalog()
    assertEquals(1, catalog.unreadable)
    assertTrue(catalog.notes.isEmpty())
    assertTrue(store.hasStoredFile(note.info.id))
    assertArrayEquals(prepared, pending.readBytes())

    // Anche il solo resto di un salvataggio occupa il nome: `save` con questo id non riuscirebbe.
    for (left in listOf(".pending", ".rollback")) {
      val id = "solo${left.replace('.', '-')}"
      File(dir, "$id.pn$left").writeText("rovinato")
      assertTrue(left, store.hasStoredFile(id))
    }
    assertFalse(store.hasStoredFile("mai-esistita"))
  }
}
