package dev.pampa.pampanotes.core.quaderno.text

import dev.pampa.pampanotes.core.quaderno.model.*
import org.junit.Assert.*
import org.junit.Test

class ClipboardEditingTest {
  private val blue = TextStyle(color = 0xff2244cc.toInt())
  private val bold = TextStyle(bold = true)
  private val oldTime = AudioAnchor("old", 40)
  private val old = PageText("alpha", listOf(TextSpan(0, 5, blue)), listOf(TextAnchor(0, 5, oldTime)))

  @Test fun styledPasteUsesItsOwnRunsAndDoesNotCarryReferencesIntoTheNewNote() {
    val editor = PageTextEditor(old)
    editor.select(4, 1)
    val recording = AudioAnchor("new", 940)
    val clip = PageText("B😀", listOf(TextSpan(0, 1, bold)), listOf(TextAnchor(0, 3, AudioAnchor("elsewhere", 510))))
    assertTrue(editor.paste(clip, recording))
    assertEquals("aB😀a", editor.page.value)
    assertEquals(listOf(TextSpan(0, 1, blue), TextSpan(1, 2, bold), TextSpan(4, 5, blue)), editor.page.spans)
    assertEquals(listOf(TextAnchor(0, 1, oldTime), TextAnchor(1, 4, recording), TextAnchor(4, 5, oldTime)), editor.page.anchors)
    assertEquals(4, editor.selectionStart)
    assertEquals(4, editor.selectionEnd)
  }

  @Test fun sameLettersStillReplaceTheStyleAndTheOldTime() {
    val editor = PageTextEditor(old)
    editor.select(0, 5)
    assertTrue(editor.paste(PageText("alpha", listOf(TextSpan(1, 4, bold)))))
    assertEquals(listOf(TextSpan(1, 4, bold)), editor.page.spans)
    assertTrue(editor.page.anchors.isEmpty())
    assertEquals(5, editor.selectionStart)
  }

  @Test fun emptyOrInvalidClipboardDoesNotDeleteTheSelection() {
    val editor = PageTextEditor(old)
    editor.select(1, 2)
    for (clip in listOf(PageText(), PageText("\ud800"), PageText("😀", listOf(TextSpan(0, 1, blue))),
      PageText("text", listOf(TextSpan(0, 10, bold))), PageText("a", listOf(TextSpan(0, 1, blue.copy(fontSize = Float.NaN)))))) {
      assertFalse(editor.paste(clip))
      assertEquals(old, editor.page)
      assertEquals(1, editor.selectionStart)
      assertEquals(2, editor.selectionEnd)
    }
  }

  @Test fun plainPasteHonoursTypingStyleAndListAtTheDestination() {
    val editor = PageTextEditor(old)
    editor.select(5)
    editor.toggleList(ParagraphList.NUMBERED)
    editor.toggleBold()
    assertTrue(editor.paste(PageText(" xyz\nabc")))
    assertEquals("alpha xyz\nabc", editor.page.value)
    assertEquals(TextSpan(5, 13, blue.copy(bold = true)), editor.page.spans.last())
    assertEquals(listOf(0, 10), editor.page.paragraphs.map { it.start })
    assertEquals(listOf("1.", "2."), editor.page.paragraphsForLayout().map { it.marker })
    assertEquals(old.anchors, editor.page.anchors)
  }

  @Test fun pasteWithOverlappingStylesAndSeveralParagraphsNormalizesBeforeInsertion() {
    val editor = PageTextEditor(PageText("1\n2"))
    editor.select(1, 2)
    val clip = PageText("abc\ndef", listOf(TextSpan(0, 3, bold), TextSpan(2, 7, blue)))
    assertTrue(editor.paste(clip))
    assertEquals("1abc\ndef2", editor.page.value)
    assertEquals(listOf(TextSpan(1, 3, bold), TextSpan(3, 4, blue.copy(bold = true)), TextSpan(4, 8, blue)),
      editor.page.spans)
    NotebookDocument(pages = listOf(NotePage(text = editor.page))).validate()
  }
}
