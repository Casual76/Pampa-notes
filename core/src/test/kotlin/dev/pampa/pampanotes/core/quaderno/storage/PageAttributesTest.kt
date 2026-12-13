package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.merge.MergeResult
import dev.pampa.pampanotes.core.quaderno.merge.NotebookMerge
import dev.pampa.pampanotes.core.quaderno.model.*
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** N2a · PN v2: gli attributi di pagina non si scrivono quando non ci sono, e quelli sconosciuti restano. */
class PageAttributesTest {
  @get:Rule val folder = TemporaryFolder()
  private val store by lazy { NotebookStore(folder.newFolder()) }

  @Test fun aPageWithoutAttributesIsWrittenAsBefore() {
    val record = NotebookArchive.PageRecord("p", 1080f, 1528f, Paper.RULED, PageText(), emptyList(), emptyList(), null)
    val text = Json { encodeDefaults = true }.encodeToString(record)
    assertFalse("attributes" in text)
    assertTrue("attributes" in Json { encodeDefaults = true }.encodeToString(record.copy(attributes = mapOf("a" to "b"))))
  }

  @Test fun spacingAndUnknownAttributesSurviveSavingInTheirOrder() {
    val attributes = linkedMapOf("future.z" to "1", PaperSpacing.ATTRIBUTE to "150", "future.a" to "x")
    val note = store.save(NotebookDocument(pages = listOf(NotePage(paper = Paper.GRID, attributes = attributes))))
    val loaded = store.load(note.info.id)
    assertEquals(attributes.toList(), loaded.pages.single().attributes.toList())
    assertEquals(150, loaded.pages.single().paperSpacing)
    assertEquals(attributes, store.preview(store.catalog().notes.single()).attributes)
  }

  @Test fun attributesAreBounded() {
    fun invalid(attributes: Map<String, String>) = assertThrows(IllegalArgumentException::class.java) {
      NotebookDocument(pages = listOf(NotePage(attributes = attributes))).validate()
    }
    invalid((0..32).associate { "k$it" to "v" })
    invalid(mapOf("" to "v"))
    invalid(mapOf("k".repeat(129) to "v"))
    invalid(mapOf("k" to "v".repeat(1025)))
    NotebookDocument(pages = listOf(NotePage(attributes = (0..31).associate { "k$it" to "v" }))).validate()
  }

  @Test fun bothDevicesKeepTheSpacingTheOtherChose() {
    val base = NotebookDocument(paginated = true, pages = listOf(NotePage(id = "p", paper = Paper.RULED)))
    val wider = base.copy(pages = listOf(base.pages.single().withPaperSpacing(150)))
    val typed = base.copy(pages = listOf(base.pages.single().copy(text = PageText("Appunti"))))
    val merged = (NotebookMerge.reconcile(base, wider, typed) as MergeResult.Merged).note
    assertEquals(150, merged.pages.single().paperSpacing)
    assertEquals(PageText("Appunti"), merged.pages.single().text)
  }

  /** Recensione N2a · Una pagina orizzontale salvata prima di N2a si rilegge con le righe di sempre. */
  @Test fun aLandscapePageSavedBeforeN2aIsReadWithItsOldPitch() {
    val record = NotebookArchive.PageRecord("p", 1528f, 1080f, Paper.GRID, PageText(), emptyList(), emptyList(), null)
    val written = Json { encodeDefaults = true }.encodeToString(record)
    assertFalse("attributes" in written)
    val note = store.save(NotebookDocument(paginated = true,
      pages = listOf(NotePage(id = "p", width = 1528f, height = 1080f, paper = Paper.GRID))))
    val page = store.load(note.info.id).pages.single()
    assertTrue(page.attributes.isEmpty())
    assertEquals(1528f / 36f, page.rulingPitch, 0.001f)
  }
}
