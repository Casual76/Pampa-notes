package dev.pampa.pampanotes.core.quaderno.text

import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ParagraphStyleCommandsTest {
  @get:Rule val folder = TemporaryFolder()
  private val compatibilityJson = Json { encodeDefaults = true }

  @Test fun oldStylesHaveSingleSpacingAndNoQuoteWithoutNewDefaultFields() {
    val old = """{"alignment":"CENTER","indent":2}"""
    val style = Json.decodeFromString<ParagraphStyle>(old)
    assertFalse(style.quote)
    assertEquals(100, style.lineSpacing)
    assertEquals(old, compatibilityJson.encodeToString(style))
    for (spacing in listOf(-1, 0, 98, 116, 225, Int.MAX_VALUE)) {
      assertThrows(IllegalArgumentException::class.java) { ParagraphStyle(lineSpacing = spacing) }
    }
  }

  @Test fun expandASelectionToParagraphsWithoutIncludingTheNextLineOrMovingMedia() {
    val source = PageText("Prima\nDopo\n",
      anchors = listOf(TextAnchor(0, 2, AudioAnchor("p", 8))), figures = listOf(TextFigure(5, 96, "photo")))
    val editor = PageTextEditor(source)
    editor.select(6, 1)
    editor.setLineSpacing(150)
    editor.toggleQuote()
    assertEquals(6, editor.selectionStart)
    assertEquals(1, editor.selectionEnd)
    assertEquals(source.copy(paragraphs = listOf(ParagraphSpan(0, ParagraphStyle(lineSpacing = 150,
      quote = true)))), editor.page)
    editor.select(0, 9)
    assertEquals(setOf(ParagraphAttribute.SPACING, ParagraphAttribute.QUOTE), editor.formatting.mixedParagraph)
    editor.toggleQuote()
    assertTrue(editor.page.paragraphs.all { it.style.quote })
    assertEquals(listOf(150, 100), editor.page.paragraphs.map { it.style.lineSpacing })
    editor.setLineSpacing(115)
    assertTrue(editor.formatting.mixedParagraph.isEmpty())
    editor.toggleQuote()
    assertTrue(editor.page.paragraphs.none { it.style.quote })
    editor.clearFormatting()
    assertEquals(source, editor.page)
  }

  @Test fun listNumbersAndRtlCarryThroughAQuoteAcrossAnExplicitPageBreak() {
    val text = "אבג abc\nDelta"
    val editor = PageTextEditor(PageText(text))
    editor.select(0, text.length)
    editor.toggleList(ParagraphList.NUMBERED)
    editor.changeIndent(1)
    editor.toggleQuote()
    editor.setLineSpacing(200)
    val part = editor.page.slice(4, text.length)
    val lines = part.paragraphsForLayout()
    assertTrue(lines.first().span.continuation)
    assertEquals(true, lines.first().span.rtl)
    assertEquals("", lines.first().marker)
    assertEquals("2.", lines.last().marker)
    assertEquals(42 + 32 + 42, lines.last().leadingMargin(800))
    assertEquals(40, lines.last().leadingMargin(100))
    assertTrue(lines.all { it.style.quote && it.style.lineSpacing == 200 })
    editor.select(text.length)
    editor.replace(text.length, text.length, "\n")
    assertTrue(editor.formatting.paragraph.quote)
    assertEquals(200, editor.formatting.paragraph.lineSpacing)
    assertEquals("3.", editor.page.paragraphsForLayout().last().marker)
  }

  @Test fun unsupportedSpacingIsAtomicAndRevertingBothOptionsLeavesPlainText() {
    val editor = PageTextEditor(PageText("Inizio\n"))
    editor.select(editor.page.value.length)
    editor.toggleQuote()
    editor.setLineSpacing(115)
    val before = editor.page
    assertThrows(IllegalArgumentException::class.java) { editor.setLineSpacing(0) }
    assertSame(before, editor.page)
    editor.toggleQuote()
    editor.setLineSpacing(100)
    assertEquals(PageText("Inizio\n"), editor.page)
  }

  @Test fun anEditIsOneUndoStepAndSurvivesPrivateAndCleanCopies() = runBlocking {
    val store = NotebookStore(folder.newFolder())
    val original = store.save(NotebookDocument(pages = listOf(NotePage(text = PageText("Una frase")))))
    val session = NotebookSession(original, store::save)
    val page = session.state.value.page
    val editor = PageTextEditor(page.text)
    editor.toggleQuote()
    session.edit(page.copy(text = editor.page))
    val quoted = session.state.value.page
    editor.setLineSpacing(150)
    session.edit(quoted.copy(text = editor.page))
    session.undo()
    assertEquals(quoted, session.state.value.page)
    session.redo()
    assertTrue(session.flush())
    val id = original.info.id
    assertEquals(editor.page, store.load(id).pages.single().text)
    val clean = folder.newFile()
    store.export(listOf(id), clean)
    assertEquals(editor.page, NotebookArchive.readCurrent(clean).single().pages.single().text)
  }

  @Test fun neighbouringImeEditsCannotOverwriteTheStyleAfterThePreservedLf() {
    val quote = ParagraphSpan(2, ParagraphStyle(quote = true, lineSpacing = 200, list = ParagraphList.CHECKLIST))
    val source = PageText("a\nb\n", paragraphs = listOf(quote),
      figures = listOf(TextFigure(1, 200, "photo")))
    val editor = PageTextEditor(source)
    val batch = PendingTextEdits()
    batch.record(0, 2, 2)
    batch.record(2, 2, 2)
    assertTrue(batch.commit(editor, "A\nB\n"))
    assertEquals(source.copy(value = "A\nB\n"), editor.page)
  }

  @Test fun typingMoreCharactersOnBothSidesOfALineBreakKeepsTheNextParagraph() {
    val second = ParagraphSpan(2, ParagraphStyle(quote = true, lineSpacing = 115))
    val editor = PageTextEditor(PageText("a\nb\n", paragraphs = listOf(second)))
    val edits = PendingTextEdits()
    edits.record(0, 2, 4)
    edits.record(4, 2, 3)
    assertTrue(edits.commit(editor, "Uno\nBu\n"))
    assertEquals(listOf(second.copy(start = 4)), editor.page.paragraphs)
  }
}
