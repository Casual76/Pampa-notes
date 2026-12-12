package dev.pampa.pampanotes.core.quaderno.model

import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TextFigureTest {
  @get:Rule val folder = TemporaryFolder()
  private val picture = PageImage(id = "fig", asset = Asset("a".repeat(64), 100, "image/png"),
    left = 20f, top = 60f, width = 270f, height = 180f)
  private val body = "Prisma\nOnda\n"
  private val compatibilityJson = Json { encodeDefaults = true }
  private val note = NotebookDocument()
  private fun example(vararg entries: TextFigure) = note.copy(pages = listOf(
    NotePage(images = listOf(picture), text = PageText(body, figures = entries.toList()))
  ))

  @Test fun everyAttachmentBelongsToOneRealImageAndOneLineBreakInTheSameSheet() {
    val first = TextFigure(6, 212, "fig")
    val spacer = TextFigure(11, 212)
    example(first, spacer).validate()
    example(first.copy(imageId = null), spacer).validate()
    fun invalid(vararg figures: TextFigure) {
      assertThrows(IllegalArgumentException::class.java) { example(*figures).validate() }
    }
    invalid(first.copy(offset = 5))
    invalid(first.copy(imageId = "ghost"))
    invalid(first, first.copy(offset = 11))
    invalid(first, first.copy(imageId = null))
    invalid(spacer, first)
    invalid(first.copy(height = 0))
    invalid(first.copy(height = Int.MAX_VALUE))
  }

  @Test fun olderDocumentsKeepTheirSchemaAndLinkedAndFixedCopiesRoundTripInThePrivateStore() {
    val encoded = compatibilityJson.encodeToString(PageText("Anteprima"))
    assertFalse(encoded.contains("figures"))
    val file = folder.newFile().apply { writeText("synthetic image payload") }
    val asset = Asset(NotebookArchive.sha256(file), file.length(), "image/png")
    val page = example(TextFigure(6, 212, "fig"), TextFigure(11, 32)).pages.single()
      .copy(images = listOf(picture.copy(asset = asset)))
    val root = folder.newFolder()
    val store = NotebookStore(root)
    val saved = store.save(note.copy(pages = listOf(page)), mapOf(asset.sha256 to file))
    assertEquals(page, NotebookStore(root).load(saved.info.id).pages.single())
    val copy = store.duplicate(saved.info.id, "Copia").pages.single()
    assertNotEquals("fig", copy.images.single().id)
    assertEquals(copy.images.single().id, copy.text.figures.first().imageId)
    assertNull(copy.text.figures.last().imageId)
  }
}
