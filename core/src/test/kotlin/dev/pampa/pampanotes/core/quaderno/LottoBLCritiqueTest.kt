package dev.pampa.pampanotes.core.quaderno

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.output.NotebookMarkdown
import org.junit.Assert.*
import org.junit.Test

/** Revisione del Lotto BL · una lista dentro una citazione resta una lista sola. */
class LottoBLCritiqueTest {
  private fun note(text: String, styles: Map<String, ParagraphStyle>) = NotebookDocument(pages = listOf(NotePage(
    text = PageText(text, paragraphs = styles.map { (line, style) -> ParagraphSpan(text.indexOf(line), style) }.sortedBy { it.start }))))
  private val quotedItem = ParagraphStyle(list = ParagraphList.BULLET, quote = true)

  @Test fun aQuotedListIsNotSplitByEmptyQuoteLines() {
    assertEquals("> - uno\n> - due\n", NotebookMarkdown.render(note("uno\ndue", mapOf("uno" to quotedItem, "due" to quotedItem))))
  }

  @Test fun aQuotedParagraphAfterAQuotedItemStillNeedsTheSeparator() {
    val quote = ParagraphStyle(quote = true)
    assertEquals("> - uno\n>\n> Testo\n", NotebookMarkdown.render(note("uno\nTesto", mapOf("uno" to quotedItem, "Testo" to quote))))
  }
}
