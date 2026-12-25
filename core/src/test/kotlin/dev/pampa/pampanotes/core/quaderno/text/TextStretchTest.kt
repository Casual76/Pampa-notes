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

  @Test fun theLinesAroundThemAreAsOnOnePage() {
    val number = ParagraphStyle(list = ParagraphList.NUMBERED)
    val list = session(note(PageText("uno\ndue\n", paragraphs = listOf(ParagraphSpan(0, number), ParagraphSpan(4, number))),
      PageText("tre\n", paragraphs = listOf(ParagraphSpan(0, number, numberStart = 3))),
      PageText("quattro\ncinque", paragraphs = listOf(ParagraphSpan(0, number, numberStart = 4), ParagraphSpan(8, number)))))
    requireNotNull(list.changeStretch(TextStretch("p0", 4, 12)) { replace(selectionStart, selectionEnd, "") })
    assertEquals(listOf(2, 3), list.state.value.document.pages[2].text.paragraphsForLayout().map { it.number })
    // Also when a whole page of it goes away, below another one: with words over more pages, and on one.
    val pages = (1..4).map { PageText("v$it\n", paragraphs = listOf(ParagraphSpan(0, number, numberStart = it))) }.toTypedArray()
    val long = session(note(*pages))
    requireNotNull(long.changeStretch(TextStretch("p0", 3, 9)) { replace(selectionStart, selectionEnd, "") })
    assertEquals(2, long.state.value.document.pages[3].text.paragraphsForLayout().single().number)
    val one = session(note(*pages))
    one.editFrom(one.state.value.document.pages[1], one.state.value.document.pages[1].copy(text = PageText()))
    assertEquals(listOf(2, 3), one.state.value.document.pages.drop(2).map { it.text.paragraphsForLayout().single().number })
    // A line which began on the page before is all as it is asked.
    val line = session(note(PageText("Prima parte "), PageText("seconda parte\nAltro"), PageText(" fine")))
    requireNotNull(line.changeStretch(TextStretch("p0", 14, 34)) { toggleQuote() })
    val now = line.state.value.document.pages.map { it.text }
    assertEquals(true, now[0].paragraphAt(0)?.style?.quote)
    assertEquals(listOf(0, 26), now.joined().paragraphs.map { it.start })
  }

  @Test fun whatIsTypedInTheirPlaceIsTheSameStep() {
    val note = note(PageText("uno due "), PageText("tre"))
    val session = session(note)
    requireNotNull(session.changeStretch(TextStretch("p0", 4, 11)) { replace(selectionStart, selectionEnd, "") })
    val page = session.state.value.document.pages[0]
    assertNotNull(session.editFrom(page, page.copy(text = PageText("uno X"))))
    session.undo()
    assertEquals(note.pages, session.state.value.document.pages)
    // What is pasted is a step of its own.
    requireNotNull(session.changeStretch(TextStretch("p0", 4, 11)) { pasteClipboard(PageText("incollato")) })
    val pasted = session.state.value.document.pages[0]
    assertNotNull(session.editFrom(pasted, pasted.copy(text = PageText("uno incollato!"))))
    session.undo()
    assertEquals("uno incollato", session.state.value.document.pages.joinToString("") { it.text.value })
    assertEquals("uno incollato", note.textAfter(TextStretch("p0", 4, 11)) { pasteClipboard(PageText("incollato")) }!!.value)
  }

  /** In one pass it is the same as page after page from the end, and a text of three hundred pages is changed at once. */
  @Test fun manyCutsInOnePass() {
    val random = Random(2512)
    val styles = listOf(ParagraphStyle(), ParagraphStyle(list = ParagraphList.BULLET), ParagraphStyle(list = ParagraphList.NUMBERED), ParagraphStyle(list = ParagraphList.NUMBERED, indent = 1), ParagraphStyle(quote = true))
    repeat(20_000) { round ->
      val value = buildString { repeat(random.nextInt(0, 30)) { append(if (random.nextInt(5) == 0) '\n' else listOf('a', 'b', 'א').random(random)) } }
      val starts = listOf(0) + value.indices.filter { value[it] == '\n' }.map { it + 1 }
      fun ranges(count: Int) = List(count) { random.nextInt(value.length + 1) to random.nextInt(value.length + 1) }.filter { it.first < it.second }
      var end = 0
      val spans = ranges(4).sortedBy { it.first }.filter { (from, to) -> (from >= end).also { if (it) end = to } }.map { TextSpan(it.first, it.second, TextStyle(bold = true)) }
      val text = PageText(value, spans, ranges(3).sortedBy { it.first }.map { TextAnchor(it.first, it.second, AudioAnchor("v", 0L, 1L)) },
        starts.filter { random.nextInt(3) > 0 }.map { it to styles.random(random) }
          .map { (at, style) -> ParagraphSpan(at, style, numberStart = if (style.list == ParagraphList.NUMBERED && random.nextInt(4) == 0) 5 else 1, rtl = listOf(null, null, true, false).random(random)) },
        tables = value.indices.filter { value[it] == '\n' && random.nextInt(4) == 0 }.map { TextTable("t$it", it, listOf(listOf("x", "y"))) })
      val cuts = List(random.nextInt(0, 5)) { random.nextInt(value.length + 1) }.sorted()
      val expected = ArrayList<PageText>()
      var rest = text
      for (at in cuts.asReversed()) rest.cutAt(at).let { expected += it.tail; rest = if (at == 0) PageText() else it.head }
      expected += rest
      assertEquals("$round: ${text.value} $cuts", expected.asReversed(), text.cutIn(cuts))
    }
    val page = PageText("parola ".repeat(280) + "\n", listOf(TextSpan(0, 6, TextStyle(italic = true))), paragraphs = listOf(ParagraphSpan(0, ParagraphStyle(list = ParagraphList.NUMBERED))))
    val session = session(note(*Array(300) { page }))
    val began = System.nanoTime()
    requireNotNull(session.changeStretch(TextStretch("p0", 3, 300 * page.value.length - 3)) { toggleBold() })
    assertTrue("${(System.nanoTime() - began) / 1_000_000} ms", System.nanoTime() - began < 3_000_000_000L)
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
