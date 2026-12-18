package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.importing.PampaNoteContainer
import dev.pampa.pampanotes.core.quaderno.model.*
import java.security.MessageDigest
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PrivateIndexIdentityTest {
  @get:Rule val folder = TemporaryFolder()

  @Test fun plannedAndPublishedBytesHaveTheSameIdentityIncludingPrivateReceipts() {
    val note = NotebookDocument(revision = 42, pages = listOf(NotePage(text = PageText("Prova"))))
    val digests = mutableSetOf<String>()
    for ((value, receipt) in listOf(
      note to null,
      note to "a".repeat(64),
      note.copy(info = note.info.copy(locked = true)) to null,
      note.copy(info = note.info.copy(title = "Variante")) to null,
      note.copy(pages = listOf(note.pages.single().copy(text = PageText("Altro")))) to null,
      note.copy(revision = 43) to null,
    )) {
      val plan = NotebookArchive.Plan(listOf(value), NotebookArchive.Profile.PRIVATE, received = receipt)
      val file = folder.newFile()
      val digest = plan.privateIndexIdentity()
      assertTrue(digests.add(digest))
      ZipOutputStream(file.outputStream()).use { plan.write(it, emptySet()) { error("Nessun allegato") } }
      ZipFile(file).use { zip ->
        val raw = zip.getInputStream(zip.getEntry(PampaNoteContainer.chunk(0))).use { it.readBytes() }
        val expected = MessageDigest.getInstance("SHA-256").digest(raw).toHexString()
        assertEquals(expected, digest)
        var read: String? = null
        val meta = NotebookArchive.privateIndexEntry(zip, onIdentity = { read = it })
        assertTrue(meta.supported)
        assertEquals(value.info, meta.info)
        assertEquals(expected, read)
      }
    }
  }

  @Test fun aReplicaOrAnExportCannotSupplyThePrivateIdentity() {
    val note = NotebookDocument()
    val replica = NotebookArchive.Plan(listOf(note), NotebookArchive.Profile.PRIVATE, replica = true)
    val export = NotebookArchive.Plan(listOf(note), NotebookArchive.Profile.CURRENT)
    assertThrows(IllegalArgumentException::class.java) { replica.privateIndexIdentity() }
    assertThrows(IllegalArgumentException::class.java) { export.privateIndexIdentity() }
  }
}
