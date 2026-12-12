package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import java.util.zip.ZipFile
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReplicaReceiptTest {
  @get:Rule val folder = TemporaryFolder()
  private val root by lazy { folder.newFolder() }
  private val store by lazy { NotebookStore(root) }
  private val note = NotebookDocument(info = NoteInfo(title = "Riflessione"))
  private val marker = "ac".repeat(32)

  @Test fun localEditsAndRestartsPreserveTheReceiptButCopiesDoNot() {
    val id = note.info.id
    assertNull(store.replicaState(id) { true })
    val first = store.receiveRevision(note, marker) { it.id == id }
    val local = store.save(first.copy(info = first.info.copy(title = "Modifica locale")))
    val reopened = NotebookStore(root)
    val state = requireNotNull(reopened.replicaState(id) { true })
    assertEquals(local, state.note)
    assertEquals(marker, state.receipt)
    val outgoing = folder.newFile()
    reopened.export(listOf(id), outgoing)
    ZipFile(outgoing).use { zip ->
      for (entry in zip.entries()) assertFalse(zip.getInputStream(entry).readBytes().decodeToString().contains(marker))
    }
    val imported = reopened.importCurrent(outgoing).single()
    val duplicate = reopened.duplicate(id, "Altra copia")
    for (copy in listOf(imported, duplicate)) {
      val other = requireNotNull(reopened.replicaState(copy.info.id) { true })
      assertNull(other.receipt)
      assertEquals(local.pages.single().text, other.note.pages.single().text)
    }
  }

  @Test fun differentDeliveryWithAnIdenticalPayloadDoesNotMasqueradeAsARetry() {
    val first = store.receiveRevision(note, marker) { true }
    assertEquals(first, store.receiveRevision(note, marker) { true })
    assertThrows(StaleRevision::class.java) { store.receiveRevision(note, "ab".repeat(32)) { true } }
    val current = store.save(first.copy(info = first.info.copy(title = "Locale")))
    assertThrows(StaleRevision::class.java) {
      store.receiveRevision(first.copy(info = first.info.copy(title = "Remoto")), "4c".repeat(32)) { true }
    }
    assertEquals(current, store.load(note.info.id))
    assertEquals(marker, store.replicaState(note.info.id) { true }?.receipt)
  }

  @Test fun invalidMarkerDraftAndRevokedClassificationDoNotAdvanceTheCursor() {
    assertThrows(IllegalArgumentException::class.java) { store.receiveRevision(note, "invalid") { true } }
    assertThrows(SecurityException::class.java) { store.receiveRevision(note, marker) { false } }
    assertNull(store.replicaState(note.info.id) { true })
    val first = store.save(note)
    assertThrows(SecurityException::class.java) { store.replicaState(first.info.id) { false } }
    val other = first.copy(info = first.info.copy(folderId = "pending"))
    assertThrows(SecurityException::class.java) {
      store.receiveRevision(other, marker) { it.folderId == "pending" }
    }
    var checks = 0
    assertThrows(SecurityException::class.java) {
      store.receiveRevision(other, marker) { ++checks <= 2 }
    }
    assertEquals(first, store.load(first.info.id))
    val draft = first.copy(draft = CaptureDraft(title = "Lezione"))
    assertThrows(IllegalArgumentException::class.java) { store.receiveRevision(draft, marker) { true } }
    val recording = store.save(draft)
    assertThrows(StaleRevision::class.java) {
      store.receiveRevision(recording.copy(draft = null), marker) { true }
    }
    assertEquals(recording, store.load(first.info.id))
    assertNull(store.replicaState(first.info.id) { true }?.receipt)
  }
}
