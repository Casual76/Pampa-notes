package dev.pampa.pampanotes.core.quaderno

import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.model.ParagraphSpan
import dev.pampa.pampanotes.core.quaderno.model.ParagraphStyle
import dev.pampa.pampanotes.core.quaderno.model.TextSpan
import dev.pampa.pampanotes.core.quaderno.model.TextStyle
import dev.pampa.pampanotes.core.quaderno.model.TextTable
import dev.pampa.pampanotes.core.quaderno.text.PageTextEditor
import dev.pampa.pampanotes.core.quaderno.text.PendingTextEdits
import dev.pampa.pampanotes.core.quaderno.text.TableEdits
import dev.pampa.pampanotes.core.quaderno.text.TextPreset
import org.junit.Assert.*
import org.junit.Test

/** Lotto BS · What is typed under a title, and the rows and columns of a table in the middle and not only at the end. */
class LottoBSTextTest {
  private fun PageTextEditor.type(text: String) = text.forEach { c -> replace(selectionEnd, selectionEnd, c.toString()) }
  private fun PageTextEditor.presets() = page.value.split('\n').runningFold(0) { at, line -> at + line.length + 1 }
    .zip(page.value.split('\n')).filter { it.second.isNotEmpty() }.map { (at, _) -> select(at, at + 1); formatting.preset }

  @Test fun underATitleTheBodyBegins() {
    for (title in listOf(TextPreset.TITLE, TextPreset.SUBTITLE, TextPreset.HEADING_3)) {
      val editor = PageTextEditor(PageText())
      editor.applyPreset(title)
      editor.type("Ottica\n")
      assertEquals("the bar says it before the first letter", TextPreset.BODY, editor.formatting.preset)
      editor.type("La luce\nva dritta")
      assertEquals(listOf(title, TextPreset.BODY, TextPreset.BODY), editor.presets())
    }
  }

  @Test fun aTitleOnTwoLinesAndOneCutInTwoStayTitles() {
    val editor = PageTextEditor(PageText())
    editor.applyPreset(TextPreset.TITLE)
    editor.type("Ottica\n")
    // Chosen again it is a choice, and it lasts.
    editor.applyPreset(TextPreset.TITLE)
    editor.type("geometrica")
    assertEquals(listOf(TextPreset.TITLE, TextPreset.TITLE), editor.presets())
    // An Enter in the middle of the words leaves them as they were.
    editor.select(3, 3)
    editor.type("\n")
    assertEquals(TextPreset.TITLE, editor.presets()[1])
    assertEquals("Ott\nica\ngeometrica", editor.page.value)
  }

  private val large = TextStyle(bold = true, fontSize = 48f)
  /** A title and what is under it. In the notes of before, the break between them is of the title too. */
  private fun under(words: String, old: Boolean) = PageText("Ottica\n$words", spans = listOf(TextSpan(0, if (old) 7 else 6, large)))
  private fun PageTextEditor.large() = page.spans.filter { it.style.fontSize == 48f }
    .joinToString("|") { page.value.substring(it.start, it.end) }.replace("\n", "/")

  @Test fun beforeTheFirstWordOfTheBodyItIsBody() {
    for (old in listOf(false, true)) {
      val first = PageTextEditor(under("luce", old))
      val title = first.large()
      first.select(7, 7)
      assertEquals(TextPreset.BODY, first.formatting.preset)
      first.type("La ")
      assertEquals("Ottica\nLa luce", first.page.value)
      assertEquals(title, first.large())

      val pasted = PageTextEditor(under("luce", old))
      pasted.select(7, 7)
      assertTrue(pasted.paste(PageText("La ")))
      assertEquals(title, pasted.large())

      // The keyboard replaces the whole word, and only its beginning changes.
      val corrected = PageTextEditor(under("amico", old))
      corrected.select(12, 12)
      val edits = PendingTextEdits().apply { record(7, 5, 7) }
      assertTrue(edits.commit(corrected, "Ottica\nl’amico"))
      assertEquals(title, corrected.large())
    }
    // As the first word of the body is, whatever the break above it is: also slanted, or of another colour.
    for (old in listOf(false, true)) {
      val slanted = under("luce", old).let { it.copy(spans = it.spans + TextSpan(7, 11, TextStyle(italic = true))) }
      val before = PageTextEditor(slanted)
      before.select(7, 7)
      assertEquals(TextStyle(italic = true), before.formatting.style)
    }
    // Under a title there can be another one, and before it one still writes that one.
    val second = PageTextEditor(PageText("Ottica\nLuce", spans = listOf(TextSpan(0, 6, large), TextSpan(7, 11, TextStyle(fontSize = 36f)))))
    second.select(7, 7)
    assertEquals(TextPreset.SUBTITLE, second.formatting.preset)
  }

  @Test fun theKeyboardWritesTheSameInOnePieceOrInMany() {
    fun written(from: PageText, next: String, vararg edits: Triple<Int, Int, Int>): PageTextEditor {
      val editor = PageTextEditor(from)
      editor.select(from.value.length, from.value.length)
      val pending = PendingTextEdits()
      for ((start, before, count) in edits) pending.record(start, before, count)
      assertTrue(pending.commit(editor, next))
      assertEquals(next, editor.page.value)
      return editor
    }
    for (old in listOf(false, true)) {
      val title = under("", old)
      val all = if (old) "Ottica/" else "Ottica"
      assertEquals(all, written(title, "Ottica\nluce ", Triple(7, 0, 5)).large())
      assertEquals(all, written(title, "Ottica\nluce ", Triple(7, 0, 4), Triple(11, 0, 1)).large())
      // The break goes away after the word was written: the lines join and the word stays as it was.
      assertEquals("Ottica", written(title, "Otticaluce", Triple(7, 0, 4), Triple(6, 1, 0)).large())
    }
    val open = PageText("Ottica", spans = listOf(TextSpan(0, 6, large)))
    assertEquals("Ottica", written(open, "Ottica\nluce", Triple(6, 0, 5)).large())
    assertEquals("Ottica", written(open, "Ottica\nluce", Triple(6, 0, 1), Triple(7, 0, 4)).large())
    assertEquals("Ottica geo", written(open, "Ottica geo\nluce\nva", Triple(6, 0, 12)).large())
    // A choice which was just made is of the title that is being written, and it ends with its line.
    val chosen = PageTextEditor(PageText("abc\n"))
    chosen.select(4, 4)
    chosen.applyPreset(TextPreset.TITLE)
    val dictated = PendingTextEdits().apply { record(4, 0, 11) }
    assertTrue(dictated.commit(chosen, "abc\nOttica\nluce"))
    assertEquals("Ottica", chosen.large())
    val inTwo = PageTextEditor(PageText("abc\n"))
    inTwo.select(4, 4)
    inTwo.applyPreset(TextPreset.SUBTITLE)
    val twice = PendingTextEdits().apply { record(4, 0, 7); record(11, 0, 4) }
    assertTrue(twice.commit(inTwo, "abc\nOttica\nluce"))
    assertEquals(listOf(TextSpan(4, 10, TextStyle(fontSize = 36f))), inTwo.page.spans)
    // The two lines had been joined: the break and the new words go between a title and what is not one.
    val joined = PageText("Otticaluce", spans = listOf(TextSpan(0, 6, large)))
    assertEquals("Ottica", PageTextEditor(joined).apply { replace(6, 6, "\nLa ") }.large())
    assertEquals("Ottica", PageTextEditor(joined).apply { select(6, 6); paste(PageText("\nLa ")) }.large())
    // Written together with the break or after it, they are as the word which they come before.
    val slanted = PageText("Otticaluce", spans = listOf(TextSpan(0, 6, large), TextSpan(6, 10, TextStyle(italic = true))))
    val once = PageTextEditor(slanted).apply { replace(6, 6, "\nLa ") }
    val then = PageTextEditor(slanted).apply { replace(6, 6, "\n"); replace(7, 7, "La ") }
    assertEquals(listOf(TextSpan(0, 6, large), TextSpan(7, 14, TextStyle(italic = true))), once.page.spans)
    assertEquals(once.page, then.page)
    val go = PendingTextEdits().apply { record(6, 0, 4) }
    val between = PageTextEditor(joined).apply { select(6, 6) }
    assertTrue(go.commit(between, "Ottica\nLa luce"))
    assertEquals("Ottica", between.large())
    // Pasted without its formatting, the first line is the title and the others are what comes under it.
    val pasted = PageTextEditor(PageText())
    pasted.applyPreset(TextPreset.TITLE)
    assertTrue(pasted.paste(PageText("Ottica\nluce\nva")))
    assertEquals("Ottica", pasted.large())
    // Chosen at the end of ordinary words, it is for the next line.
    val next = PageTextEditor(PageText("abc"))
    next.select(3, 3)
    next.applyPreset(TextPreset.TITLE)
    next.type("\nOttica")
    assertEquals("/Ottica", next.large())
  }

  @Test fun whatBecomesOfTheTitleDoesNotChangeTheLineBelow() {
    for (old in listOf(false, true)) {
      val editor = PageTextEditor(under("", old))
      editor.select(5, 6)
      editor.format { it.copy(color = 0xffcc0000.toInt(), underline = true) }
      editor.select(7, 7)
      assertEquals(TextPreset.BODY, editor.formatting.preset)
    }
    val erased = PageTextEditor(PageText())
    erased.applyPreset(TextPreset.TITLE)
    erased.type("Ottica\n")
    erased.replace(0, 6, "")
    erased.select(1, 1)
    assertEquals(TextPreset.BODY, erased.formatting.preset)
  }

  @Test fun aTitleErasedToWriteItAgainIsStillATitle() {
    for (old in listOf(false, true)) {
      val editor = PageTextEditor(under("luce", old))
      // With the keyboard, a letter at a time.
      for (left in 5 downTo 0) {
        editor.select(left + 1, left + 1)
        val edits = PendingTextEdits().apply { record(left, 1, 0) }
        assertTrue(edits.commit(editor, "Ottica".take(left) + "\nluce"))
      }
      assertEquals(TextPreset.TITLE, editor.formatting.preset)
      val again = PendingTextEdits().apply { record(0, 0, 4) }
      assertTrue(again.commit(editor, "Onde\nluce"))
      assertEquals("Onde", editor.large())
      // Erased and left there, the line below is not large, and neither is the empty one.
      editor.replace(0, 4, "")
      editor.select(1, 1)
      assertEquals(TextPreset.BODY, editor.formatting.preset)
      editor.select(0, 0)
      assertEquals(TextPreset.BODY, editor.formatting.preset)
      assertEquals("", editor.large())
    }
    // An Enter there leaves the line empty, and what comes under it is body: a key at a time, together, or pasted.
    fun emptied() = PageTextEditor(under("", false)).apply { replace(0, 6, ""); assertEquals(TextPreset.TITLE, formatting.preset) }
    assertEquals("", emptied().apply { type("\nluce") }.large())
    assertEquals("", emptied().apply { assertTrue(paste(PageText("\nluce"))) }.large())
    for (split in listOf(listOf(5), listOf(1, 4))) {
      val editor = emptied()
      val edits = PendingTextEdits()
      var at = 0
      for (count in split) { edits.record(at, 0, count); at += count }
      assertTrue(edits.commit(editor, "\nluce\n"))
      assertEquals("$split", "", editor.large())
    }
    // Another page with the same words is not the one where it was erased.
    assertEquals(TextPreset.BODY, emptied().apply { forgetErasedTitle() }.formatting.preset)
    assertEquals("chosen, it is kept", TextPreset.SUBTITLE,
      emptied().apply { applyPreset(TextPreset.SUBTITLE); forgetErasedTitle() }.formatting.preset)
    // A large initial does not make a title of a line.
    val initial = PageTextEditor(PageText("Ottica e luce", spans = listOf(TextSpan(0, 1, large))))
    initial.replace(0, 13, "")
    assertEquals(TextPreset.BODY, initial.formatting.preset)
    // A space at the end is not a letter of the body, erased together or before the others.
    val spaced = PageText("Ottica ", spans = listOf(TextSpan(0, 6, large)))
    assertEquals(TextPreset.TITLE, PageTextEditor(spaced).apply { replace(0, 7, "") }.formatting.preset)
    assertEquals(TextPreset.TITLE, PageTextEditor(spaced).apply { replace(6, 7, ""); replace(0, 6, "") }.formatting.preset)
    // Erasing more than the title is starting again.
    val all = PageTextEditor(under("luce", false))
    all.replace(0, 11, "")
    assertEquals(TextPreset.BODY, all.formatting.preset)
  }

  @Test fun aTrialIsTheSameChangeAndLeavesThePageAlone() {
    val editor = PageTextEditor(PageText("A\n", paragraphs = listOf(ParagraphSpan(2, ParagraphStyle(quote = true)))))
    editor.select(1, 2)
    editor.cutSelection()
    val before = editor.page
    val clip = PageText("\n", tables = listOf(TextTable(offset = 0, rows = listOf(listOf("a")))))
    val trial = editor.trial()
    assertTrue(trial.pasteClipboard(clip))
    assertSame(before, editor.page)
    assertTrue(editor.pasteClipboard(clip))
    assertEquals(editor.page.paragraphs, trial.page.paragraphs)
    assertEquals(listOf(ParagraphSpan(2, ParagraphStyle(quote = true))), trial.page.paragraphs)
    assertEquals(editor.page.tables.map { it.offset }, trial.page.tables.map { it.offset })
  }

  @Test fun anEmptyQuoteAtTheBottomGoesOnToTheNextPage() {
    val quote = ParagraphStyle(quote = true)
    val page = NotePage(text = PageText("A\n", paragraphs = listOf(ParagraphSpan(0, quote), ParagraphSpan(2, quote)),
      tables = listOf(TextTable(offset = 1, rows = listOf(listOf("a"))))))
    val session = NotebookSession(NotebookDocument(paginated = true, pages = listOf(page))) { value, _ -> value }
    session.continueText(2)
    val (first, second) = session.state.value.document.pages.map { it.text }
    assertEquals(listOf(ParagraphSpan(0, quote)), first.paragraphs)
    assertEquals(1, first.tables.size)
    assertEquals(PageText(paragraphs = listOf(ParagraphSpan(0, quote))), second)
  }

  @Test fun aTitlePushedDownLeavesAnOrdinaryLineAbove() {
    val editor = PageTextEditor(PageText("abc\nOttica", spans = listOf(TextSpan(4, 10, large))))
    editor.select(4, 4)
    editor.type("\n\n")
    assertEquals("abc\n\n\nOttica", editor.page.value)
    assertEquals("Ottica", editor.large())
    assertEquals(TextPreset.TITLE, editor.formatting.preset)
    editor.select(4, 4)
    assertEquals(TextPreset.BODY, editor.formatting.preset)
  }

  @Test fun wordsMadeLargeOnPurposeGoOnLarge() {
    val editor = PageTextEditor(PageText())
    editor.format { it.copy(fontSize = 60f) }
    editor.type("Grande\nancora")
    editor.select(8, 9)
    assertEquals(60f, editor.formatting.style.fontSize)
  }

  private val rows = listOf(listOf("a", "b"), listOf("c", "d"), listOf("e", "f"))

  @Test fun rowsAndColumnsChangeWhereTheyAre() {
    assertEquals(listOf("a", "", "c", "e"), TableEdits.insertRow(rows, 1).map { it[0] })
    assertEquals(listOf("", "a", "c", "e"), TableEdits.insertRow(rows, 0).map { it[0] })
    assertEquals(listOf("a", "e"), TableEdits.removeRow(rows, 1).map { it[0] })
    assertEquals(listOf("c", "e", "a"), TableEdits.moveRow(rows, 0, 2).map { it[0] })
    assertEquals(listOf("e", "a", "c"), TableEdits.moveRow(rows, 2, 0).map { it[0] })
    assertEquals(listOf(listOf("a", "", "b"), listOf("c", "", "d"), listOf("e", "", "f")), TableEdits.insertColumn(rows, 1))
    assertEquals(listOf(listOf("b"), listOf("d"), listOf("f")), TableEdits.removeColumn(rows, 0))
    assertEquals(listOf(listOf("b", "a"), listOf("d", "c"), listOf("f", "e")), TableEdits.moveColumn(rows, 1, 0))
  }

  @Test fun aTableNeverEndsUpOutOfItsLimits() {
    val one = listOf(listOf("sola"))
    assertSame(one, TableEdits.removeRow(one, 0))
    assertSame(one, TableEdits.removeColumn(one, 0))
    val tall = List(TextTable.MAX_ROWS) { listOf("$it") }
    assertSame(tall, TableEdits.insertRow(tall, 3))
    val wide = listOf(List(TextTable.MAX_COLS) { "$it" })
    assertSame(wide, TableEdits.insertColumn(wide, 3))
    for (changed in listOf(TableEdits.moveRow(rows, 0, 9), TableEdits.moveColumn(rows, 5, 0), TableEdits.insertRow(rows, 7))) assertSame(rows, changed)
  }
}
