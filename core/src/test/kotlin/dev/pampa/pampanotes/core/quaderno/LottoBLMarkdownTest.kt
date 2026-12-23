package dev.pampa.pampanotes.core.quaderno

import dev.pampa.pampanotes.core.quaderno.legacy.MarkdownImportWarning
import dev.pampa.pampanotes.core.quaderno.legacy.NotebookMarkdownImport
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.output.NotebookMarkdown
import org.junit.Assert.*
import org.junit.Test

/** Lotto BL · Markdown which says the same thing to whoever reads it, and tables which come in whole. */
class LottoBLMarkdownTest {
  private fun note(text: String, styles: Map<String, ParagraphStyle>, vararg tables: TextTable) = NotebookDocument(pages = listOf(NotePage(
    text = PageText(text, paragraphs = styles.map { (line, style) -> ParagraphSpan(text.indexOf(line), style) }.sortedBy { it.start },
      tables = tables.toList()))))
  private val item = ParagraphStyle(list = ParagraphList.BULLET)
  private val quote = ParagraphStyle(quote = true)

  @Test fun aParagraphAfterAListOrAQuotationIsNotPartOfIt() {
    assertEquals("- uno\n- due\n\nFine\n", NotebookMarkdown.render(note("uno\ndue\nFine", mapOf("uno" to item, "due" to item))))
    assertEquals("> Detto\n\nFine\n", NotebookMarkdown.render(note("Detto\nFine", mapOf("Detto" to quote))))
    assertEquals("> Detto\n\n- uno\n\n> Altro\n", NotebookMarkdown.render(note("Detto\nuno\nAltro",
      mapOf("Detto" to quote, "uno" to item, "Altro" to quote))))
  }

  @Test fun twoQuotedParagraphsStayTwo() {
    assertEquals("> Primo\n>\n> Secondo\n", NotebookMarkdown.render(note("Primo\nSecondo", mapOf("Primo" to quote, "Secondo" to quote))))
  }

  @Test fun theOrdinaryPiecesAreAsBefore() {
    assertEquals("Uno\n\nDue\n\nTre\n", NotebookMarkdown.render(note("Uno\nDue\n\nTre", emptyMap())))
    val table = TextTable(offset = 3, rows = listOf(listOf("a", "b"), listOf("1", "2")))
    assertEquals("- uno\n\n| a | b |\n| --- | --- |\n| 1 | 2 |\n\nFine\n",
      NotebookMarkdown.render(note("uno\n\nFine", mapOf("uno" to item), table.copy(offset = 4))))
  }

  @Test fun theWordsOfTheAppFollowItsLanguage() {
    val asset = Asset("a".repeat(64), 10, "image/png")
    val note = NotebookDocument(pages = listOf(NotePage(images = listOf(PageImage(asset = asset, left = 0f, top = 0f, width = 5f, height = 5f)),
      strokes = listOf(PenStroke(points = InkPoints.Builder().apply { add(1f, 1f, 0) }.build())))),
      recordings = listOf(Recording(parts = listOf(RecordingPart(asset = asset.copy(mime = "audio/mp4"), durationMs = 1_000L)))),
      missingMedia = setOf(asset.sha256))
    val english = NotebookMarkdown.render(note, labels = NotebookMarkdown.Labels("Recordings", { "Recording $it" }, "audio not available",
      { "PDF $it" }, "Image", { "$it images" }, "not available", { "$it gone" }, { "Handwriting $it" }, { "Tape $it" }))
    assertTrue(english, "## Recordings\n\n- Recording 1 (00:01) — _audio not available_" in english)
    assertTrue(english, "> [1 images (1 gone)]" in english && "> [Handwriting 1]" in english)
    assertFalse(english, Regex("Registraz|Immagin|Appunti|disponibil").containsMatchIn(english))
  }

  @Test fun aLongTableComesInWholeInMorePieces() {
    val rows = (1..120).map { "| r$it | v$it |" }
    val prepared = NotebookMarkdownImport.parse((listOf("| Nome | Valore |", "| --- | --- |") + rows + listOf("", "Fine")).joinToString("\n"))
    prepared.document.validate()
    val tables = prepared.document.pages.single().text.tables
    assertEquals(3, tables.size)
    assertTrue(tables.all { it.headerRow && it.rows.first() == listOf("Nome", "Valore") })
    assertEquals((1..120).map { listOf("r$it", "v$it") }, tables.flatMap { it.rows.drop(1) })
    assertTrue(prepared.document.pages.single().text.value.trimEnd().endsWith("Fine"))
    assertTrue(MarkdownImportWarning.TABLE_CLAMPED in prepared.warnings)
  }

  @Test fun aTableWhichIsTooWideOrTooFullStaysAsText() {
    val wide = (1..14).toList()
    val md = "| ${wide.joinToString(" | ") { "c$it" }} |\n| ${wide.joinToString(" | ") { "---" }} |\n| ${wide.joinToString(" | ") { "v$it" }} |\n"
    val text = NotebookMarkdownImport.parse(md).document.also { it.validate() }.pages.single().text
    assertTrue(text.tables.isEmpty())
    for (i in wide) assertTrue("c$i and v$i", "c$i" in text.value && "v$i" in text.value)
    val long = "x".repeat(2_500)
    val full = NotebookMarkdownImport.parse("| a |\n| --- |\n| $long |\n").document.also { it.validate() }.pages.single().text
    assertTrue("nothing is cut", long in full.value)
  }
}
