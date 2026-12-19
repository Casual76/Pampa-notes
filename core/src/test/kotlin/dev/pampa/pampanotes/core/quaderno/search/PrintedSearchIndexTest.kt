package dev.pampa.pampanotes.core.quaderno.search

import dev.pampa.pampanotes.core.quaderno.model.*
import java.io.RandomAccessFile
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PrintedSearchIndexTest {
  @get:Rule val folder: TemporaryFolder = TemporaryFolder.builder().assureDeletion().build()

  @Test fun theIndexReplacesFragmentedTextEvenIfTheDocumentRevisionDidNotChange() {
    val cache = folder.newFolder()
    val asset = Asset("a".repeat(64), 100, "application/pdf")
    val page = NotePage(id = "sheet", pdf = PdfBackground(asset, 0))
    val note = NotebookDocument(info = NoteInfo(id = "note"), pages = listOf(page), revision = 5)
    val key = pdfCacheKey(asset.sha256, 0)
    val other = NotebookDocument(info = NoteInfo(id = "plain"), pages = listOf(NotePage(text = PageText("biologia"))))
    NotebookSearchIndex(cache).use { it.upsert(other) }
    NotebookSearchIndex(cache).use { it.upsert(note, mapOf(key to "Rig\r\na\r\n1\r\n7\r\n5")) }
    // Same on-disk structure, different page offsets under the previous reader.
    for ((name, schema) in listOf("index-v2.bin" to 8, "pdf-text-v2.bin" to 4)) {
      RandomAccessFile(cache.resolve(name), "rw").use { file ->
        file.seek(4)
        file.writeInt(schema)
      }
    }
    NotebookSearchIndex(cache).use { index ->
      assertEquals("plain", index.search("biologia").noteHits.single().noteId)
      assertTrue(index.search("rig").isEmpty)
      assertNull(index.cachedPdfText(asset.sha256, 0))
      index.upsert(note)
      val job = index.pendingPdfPages(note).single()
      assertFalse(index.attachCachedPdf(job))
      assertTrue(index.populatePdfText(note.info.id, note.revision, 0, page.id, asset, 0, "Riga 175"))
    }
    NotebookSearchIndex(cache).use { index ->
      val hit = index.search("175").noteHits.single()
      assertEquals(5, hit.matchStart)
      assertTrue(requireNotNull(hit.position).appliesTo(note, "Riga 175"))
      assertEquals("Riga 175", index.cachedPdfText(asset.sha256, 0))
    }
  }
}
