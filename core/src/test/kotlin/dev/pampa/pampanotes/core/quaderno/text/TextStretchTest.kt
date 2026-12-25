package dev.pampa.pampanotes.core.quaderno.text

import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.model.*
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

/** Lotto CK · Words which are on more pages are chosen, copied, taken away and changed as if they were on one. */
class TextStretchTest {
  private fun note(vararg texts: PageText, linked: Boolean = true) = NotebookDocument(paginated = true, pages = texts.mapIndexed { i, text ->
    NotePage(id = "p$i", text = text).let { if (i == 0 || !linked) it else it.withTextJoint(TextJoint("p${i - 1}", own = true))!! }
  })
  private fun session(note: NotebookDocument) = NotebookSession(note) { saved, _ -> saved }
  private val NotebookDocument.values get() = pages.map { it.text.value }

  @Test fun theSameWordsAreFoundWhereverThePagesAreCut() {
    val note = note(PageText("uno due "), PageText("tre "), PageText("quattro"))
    val stretch = TextStretch("p0", 4, 15)
    assertEquals(listOf(StretchPart(0, 4, 8), StretchPart(1, 0, 4), StretchPart(2, 0, 3)), note.partsOf(stretch))
    assertEquals("due tre qua", note.wordsOf(stretch)!!.value)
    assertEquals(listOf(12, 19), listOf(note.offsetInText(2, 0), note.lengthOfText(1)))
    assertEquals(0..2, note.pagesOfText(1))
    assertEquals(listOf(1 to 0, 2 to 7, 0 to 7), listOf(note.placeInText("p0", 8), note.placeInText("p0", 19), note.placeInText("p0", 7)))
    val other = note(PageText("uno due tre "), PageText("quattro"))
    assertEquals("due tre qua", other.wordsOf(stretch)!!.value)
    // Up to the end of a page there is nothing of the next one.
    assertEquals(listOf(StretchPart(0, 0, 8)), note.partsOf(TextStretch("p0", 0, 8)))
    for (gone in listOf(TextStretch("p0", 4, 20), TextStretch("p1", 0, 2), TextStretch("x", 0, 1))) assertTrue(note.partsOf(gone).isEmpty())
    assertTrue(note(PageText("uno due "), PageText("tre"), linked = false).partsOf(stretch).isEmpty())
  }

  @Test fun theyGoAwayAndChangeInOneStep() {
    val number = ParagraphStyle(list = ParagraphList.NUMBERED)
    val note = note(PageText("uno\ndue"), PageText("a\ntre\n"), PageText("quattro\ncinque", paragraphs = listOf(ParagraphSpan(0, number), ParagraphSpan(8, number))))
    val session = session(note)
    // «due a tre qua» as one text: what is left of the last page goes on from the first one.
    val from = note.pages[0].text.value.indexOf("due")
    val stretch = TextStretch("p0", from, note.pages[0].text.value.length + note.pages[1].text.value.length + 3)
    val left = requireNotNull(session.changeStretch(stretch) { replace(selectionStart, selectionEnd, "") })
    assertEquals(TextStretch("p0", from, from), left)
    val now = session.state.value.document
    assertEquals("uno\nttro\ncinque", now.pages.joinToString("") { it.text.value })
    assertEquals(listOf("uno\n", "", "ttro\ncinque"), now.values)
    assertEquals(0, session.state.value.index)
    session.undo()
    assertEquals(note.pages, session.state.value.document.pages)
    val bold = requireNotNull(session.changeStretch(stretch) { toggleBold() })
    assertEquals("the same words", stretch, bold)
    val painted = session.state.value.document
    assertEquals(note.values, painted.values)
    val flags = painted.pages.map { it.text }.joined().let { text -> text.value.indices.filter { i -> text.spans.any { it.style.bold && i in it.start until it.end } } }
    assertEquals((stretch.start until stretch.end).toList(), flags)
    session.undo()
    assertEquals("one step", note.pages, session.state.value.document.pages)
    assertNull(session.changeStretch(TextStretch("p1", 0, 1)) { replace(0, 1, "") })
  }

  /** Against the same text on one page, for any words, any cut and any change. */
  @Test fun itIsAsOnOnePage() {
    val random = Random(1225)
    val styles = listOf(ParagraphStyle(), ParagraphStyle(list = ParagraphList.BULLET), ParagraphStyle(list = ParagraphList.NUMBERED), ParagraphStyle(quote = true))
    val changes = listOf<PageTextEditor.() -> Unit>(
      { replace(selectionStart, selectionEnd, "") }, { replace(selectionStart, selectionEnd, "x") }, { toggleBold() },
      { pasteClipboard(PageText("alfa beta")) },
    )
    repeat(8_000) { round ->
      val value = buildString { repeat(random.nextInt(3, 30)) { append(if (random.nextInt(6) == 0) '\n' else 'a' + random.nextInt(3)) } }
      val starts = listOf(0) + value.indices.filter { value[it] == '\n' }.map { it + 1 }
      val one = PageText(value, listOf(TextSpan(0, 2, TextStyle(italic = true))), paragraphs = starts.filter { random.nextInt(3) > 0 }.map { ParagraphSpan(it, styles.random(random)) })
      val pieces = mutableListOf(one)
      repeat(random.nextInt(1, 4)) {
        val last = pieces.removeAt(pieces.lastIndex)
        if (last.value.length < 2) pieces += last else last.cutAt(random.nextInt(1, last.value.length)).let { pieces += it.head; pieces += it.tail }
      }
      val start = random.nextInt(value.length)
      val stretch = TextStretch("p0", start, random.nextInt(start, value.length) + 1)
      val change = changes.random(random)
      val single = PageTextEditor(one).apply { select(stretch.start, stretch.end); change() }
      val session = session(note(*pieces.toTypedArray()))
      val after = session.changeStretch(stretch, change)
      val label = "$round: ${pieces.map { it.value }} $stretch"
      val text = session.state.value.document.pages.map { it.text }.joined()
      assertEquals(label, single.page.value, text.value)
      fun PageText.lines() = paragraphsForLayout().map { Triple(it.start, it.marker, it.style) }
      assertEquals(label, single.page.lines(), text.lines())
      assertEquals(label, stretch.end + single.page.value.length - value.length, after!!.end)
      assertEquals(label, single.page.value.length, session.state.value.document.lengthOfText(0))
    }
  }
}
