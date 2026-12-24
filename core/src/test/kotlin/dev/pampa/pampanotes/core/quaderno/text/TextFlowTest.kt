package dev.pampa.pampanotes.core.quaderno.text

import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import java.nio.file.Files
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

/** D78 · A page of these has three lines of ten letters. */
class TextFlowTest {
  private val letters = 10
  private val lines = 3
  private fun end(page: NotePage, caret: Int?): Int? {
    val text = page.text.value
    var at = 0
    var line = 0
    while (true) {
      // A table or a photo takes one line more.
      val close = text.indexOf('\n', at).let { if (it < 0) text.length else it }
      val stop = minOf(at + letters, close)
      val tall = if (stop == close && close < text.length && page.text.blockAt(close)) 2 else 1
      if (line + tall > (page.height / 100).toInt()) {
        val item = page.text.paragraphsForLayout().lastOrNull()?.takeIf { it.start == text.length }
        return at.takeIf { at < text.length || caret == at || item != null && item.marker.isNotEmpty() }
      }
      line += tall
      if (stop == text.length) return null
      at = if (stop == close) stop + 1 else stop
      if (at == text.length && stop != close) return null
    }
  }

  private fun page(id: String, text: String = "", strokes: List<PenStroke> = emptyList()) =
    NotePage(id = id, height = lines * 100f, text = PageText(text), strokes = strokes)
  private fun session(vararg pages: NotePage, info: NoteInfo = NoteInfo()) =
    NotebookSession(NotebookDocument(info = info, pages = pages.toList(), paginated = true)) { note, _ -> note.copy(revision = note.revision + 1) }
  private val NotebookSession.texts get() = state.value.document.pages.map { it.text.value }
  private fun NotebookSession.type(text: String, at: Int = state.value.page.text.value.length): FlowedText? {
    val page = state.value.page
    edit(page.copy(text = PageTextEditor(page.text).apply { replace(at, at, text) }.page))
    return flowText(page.id, TextCaret(page.id, at + text.length, at + text.length), ::end)
  }

  @Test fun whatHasNoMoreRoomGoesOnTheNextPageWithTheOneWhoWrites() {
    val session = session(page("a", "uno\ndue\ntre"), page("z", "altro"))
    assertNull(session.type("!"))
    session.endTypingGroup()
    val flowed = session.type("\nq")!!
    assertEquals(listOf("uno\ndue\ntre!", "q", "altro"), session.texts)
    assertEquals(1, session.state.value.index)
    assertEquals(TextCaret(flowed.pages[1].id, 1, 1), flowed.caret)
    // One Undo gives back the page as it was before the line was written, in the place where it was.
    session.undo()
    assertEquals(listOf("uno\ndue\ntre!", "altro"), session.texts)
    assertEquals(0, session.state.value.index)
    session.redo()
    assertEquals(listOf("uno\ndue\ntre!", "q", "altro"), session.texts)
  }

  @Test fun aReturnAtTheBottomBeginsTheNextPage() {
    val session = session(page("a", "uno\ndue\ntre"))
    val flowed = session.type("\n")!!
    assertEquals(listOf("uno\ndue\ntre", ""), session.texts)
    assertEquals(0, flowed.caret?.start)
    assertNull(session.type("q"))
    assertEquals(listOf("uno\ndue\ntre", "q"), session.texts)
    // Nothing was written on it, and who writes has gone back up: the page goes away.
    val other = session(page("a", "uno\ndue\ntre"))
    other.type("\n")
    other.showPage(0)
    other.flowText("a", TextCaret("a", 0, 0), ::end)
    assertEquals(listOf("uno\ndue\ntre\n"), other.texts)
  }

  @Test fun writingInTheMiddlePushesTheLinesAndTakingAwayBringsThemBack() {
    val session = session(page("a", "uno\ndue\ntre"))
    session.type("\nquattro\ncinque\nsei\nsette")
    assertEquals(listOf("uno\ndue\ntre", "quattro\ncinque\nsei", "sette"), session.texts)
    session.showPage(0)
    val flowed = session.type("X\n", 4)!!
    assertEquals(listOf("uno\nX\ndue", "tre\nquattro\ncinque", "sei\nsette"), session.texts)
    // Who writes stays where they are.
    assertEquals(TextCaret("a", 6, 6), flowed.caret)
    assertEquals(0, session.state.value.index)
    val page = session.state.value.page
    session.edit(page.copy(text = PageTextEditor(page.text).apply { replace(3, 9, "") }.page))
    session.flowText("a", TextCaret("a", 3, 3), ::end)
    assertEquals(listOf("uno\ntre\nquattro", "cinque\nsei\nsette"), session.texts)
  }

  @Test fun aWordCutInTwoIsOneWordAgain() {
    val session = session(page("a", "uno\ndue"))
    val flowed = session.type("\nabcdefghijklmnopqrstuvwxyz")!!
    assertEquals(listOf("uno\ndue\nabcdefghij", "klmnopqrstuvwxyz"), session.texts)
    assertEquals(16, flowed.caret?.end)
    session.showPage(0)
    val page = session.state.value.page
    session.edit(page.copy(text = PageTextEditor(page.text).apply { replace(0, 8, "") }.page))
    session.flowText("a", TextCaret("a", 0, 0), ::end)
    assertEquals(listOf("abcdefghijklmnopqrstuvwxyz"), session.texts)
  }

  @Test fun backspaceAtTheTopJoinsTheTwoPages() {
    val session = session(page("a", "uno\ndue\ntre"))
    session.type("\nquattro")
    val below = session.state.value.page.id
    val flowed = session.eraseBetweenPages(below, forward = false, ::end)!!
    assertEquals(listOf("uno\ndue\ntrequattro"), session.texts)
    assertEquals(TextCaret("a", 11, 11), flowed.caret)
    session.undo()
    assertEquals(listOf("uno\ndue\ntre", "quattro"), session.texts)
    // Delete, at the end of the page above, does the same.
    session.eraseBetweenPages("a", forward = true, ::end)
    assertEquals(listOf("uno\ndue\ntrequattro"), session.texts)
    // Inside a word it takes the letter away.
    val word = session(page("a", "uno\ndue"))
    word.type("\nabcdefghijkl")
    assertEquals(listOf("uno\ndue\nabcdefghij", "kl"), word.texts)
    val other = word.eraseBetweenPages(word.state.value.page.id, forward = false, ::end)!!
    assertEquals(listOf("uno\ndue\nabcdefghik", "l"), word.texts)
    assertEquals("the line has room for one more letter", TextCaret("a", 17, 17), other.caret)
    // Two pages which have nothing to do with each other stay as they are.
    val apart = session(page("a", "uno"), page("b", "due"))
    assertNull(apart.eraseBetweenPages("b", forward = false, ::end))
  }

  @Test fun aPageWithSomethingElseOnItStays() {
    val ink = PenStroke(points = InkPoints.Builder(1).apply { add(1f, 1f, 0) }.build())
    val session = session(page("a", "uno\ndue\ntre"))
    session.type("\nquattro")
    session.edit(session.state.value.page.copy(strokes = listOf(ink)))
    session.showPage(0)
    val page = session.state.value.page
    session.edit(page.copy(text = PageText("uno")))
    session.flowText("a", null, ::end)
    assertEquals(listOf("uno\nquattro", ""), session.texts)
    assertEquals(listOf(ink), session.state.value.document.pages[1].strokes)
    // And takes the text again when there is some.
    session.showPage(0)
    session.type("\nx\ny")
    assertEquals(listOf("uno\nquattro\nx", "y"), session.texts)
  }

  @Test fun anEmptyPageWhichWasThereIsUsedAndIsNotTakenAway() {
    val ink = PenStroke(points = InkPoints.Builder(1).apply { add(1f, 1f, 0) }.build())
    val session = session(page("a", "uno\ndue\ntre"), page("b"), page("c", strokes = listOf(ink)))
    session.type("\n4\n5\n6\n7")
    // The one with handwriting is somebody's: a new one goes before it.
    assertEquals(listOf("uno\ndue\ntre", "4\n5\n6", "7", ""), session.texts)
    assertEquals("b", session.state.value.document.pages[1].id)
    assertEquals("c", session.state.value.document.pages[3].id)
    session.showPage(0)
    session.edit(session.state.value.page.copy(text = PageText("uno")))
    session.flowText("a", null, ::end)
    session.edit(session.state.value.page.copy(text = PageText()))
    session.flowText("a", null, ::end)
    assertEquals(listOf("\n6\n7", "", ""), session.texts)
    session.edit(session.state.value.page.copy(text = PageText("4")))
    session.flowText("a", null, ::end)
    assertEquals(listOf("4", "", ""), session.texts)
    assertEquals("b", session.state.value.document.pages[1].id)
  }

  @Test fun theTextOfASamsungNoteGoesThroughItsPages() {
    val ink = PenStroke(points = InkPoints.Builder(1).apply { add(1f, 1f, 0) }.build())
    val text = (1..12).joinToString("\n") { "riga $it" }
    val note = NotebookDocument(info = NoteInfo(conversion = ConversionNotice()), paginated = true,
      pages = listOf(page("a", text), page("b", strokes = listOf(ink)), page("c")))
    val flowed = note.withFlowingText({ it }) { end(it, null) }
    flowed.validate()
    assertEquals(listOf("riga 1\nriga 2\nriga 3", "riga 4\nriga 5\nriga 6", "riga 7\nriga 8\nriga 9", "riga 10\nriga 11\nriga 12"),
      flowed.pages.map { it.text.value })
    assertEquals(listOf("a", "b", "c"), flowed.pages.take(3).map { it.id })
    assertEquals(listOf(ink), flowed.pages[1].strokes)
    // Laid out by another device or not, it is the same text.
    assertEquals(note.pages.map { it.text }, flowed.pages.unflowed().map { it.text })
    assertSame(flowed, flowed.withFlowingText({ it }) { end(it, null) })
    // It is still one text after it has been closed and opened.
    val library = Files.createTempDirectory("flusso").toFile()
    NotebookStore(library).save(flowed)
    val read = NotebookStore(library).load(flowed.info.id)
    library.deleteRecursively()
    assertEquals(flowed.pages, read.pages)
    assertTrue(read.pages[3].continuesText(read.pages[2]))
    assertFalse(read.pages[3].continuesText(read.pages[1]))
  }

  @Test fun aListKeepsItsNumbersAndAPhotoFollowsItsLine() {
    val item = ParagraphStyle(list = ParagraphList.NUMBERED)
    val photo = PageImage(id = "foto", asset = Asset("a".repeat(64), 100, "image/png"), left = 0f, top = 0f, width = 10f, height = 10f)
    val pinned = photo.copy(id = "fissa")
    val body = PageText("uno\ndue\ntre\nquattro\n\nsei", paragraphs = listOf(0, 4, 8, 12).map { ParagraphSpan(it, item) },
      figures = listOf(TextFigure(20, 40, "foto")))
    val first = page("a").copy(text = body, images = listOf(photo, pinned))
    val session = session(first)
    val flowed = session.flowText(null, null, ::end)!!
    assertEquals(listOf("uno\ndue\ntre", "quattro\n\n", "sei"), session.texts)
    assertEquals(4, flowed.pages[1].text.paragraphsForLayout().single().number)
    assertEquals(listOf("fissa"), flowed.pages[0].images.map { it.id })
    assertEquals(listOf("foto"), flowed.pages[1].images.map { it.id })
    // One more item above, and the ones below count again.
    session.showPage(0)
    session.type("zero\n", 0)
    val pages = session.state.value.document.pages
    assertEquals(listOf("zero\nuno\ndue", "tre\nquattro", "\nsei"), pages.map { it.text.value })
    assertEquals(listOf(null, null, "foto"), pages.map { it.text.figures.singleOrNull()?.imageId })
    assertEquals(listOf(4, 5), pages[1].text.paragraphsForLayout().map { it.number })
  }

  @Test fun whoWritesTheSecondHalfOfAParagraphDecidesHowItIs() {
    val session = session(page("a", "uno\ndue"))
    session.type("\nabcdefghijkl")
    val centre = ParagraphStyle(alignment = ParagraphAlignment.CENTER)
    val below = session.state.value.page
    session.edit(below.copy(text = below.text.formatParagraphs(0, 0) { centre }))
    session.flowText(below.id, TextCaret(below.id, 0, 0), ::end)
    assertEquals(listOf(ParagraphSpan(8, centre)), session.state.value.document.pages[0].text.paragraphs)
    assertEquals(listOf(ParagraphSpan(0, centre)), session.state.value.document.pages[1].text.paragraphs)
    session.showPage(0)
    val above = session.state.value.page
    session.edit(above.copy(text = above.text.formatParagraphs(8, 8) { ParagraphStyle() }))
    session.flowText("a", TextCaret("a", 8, 8), ::end)
    assertEquals(emptyList<ParagraphSpan>(), session.state.value.document.pages[1].text.paragraphs)
  }

  @Test fun aLineTallerThanThePageStaysAndTheOthersGoOn() {
    val low = page("a", "uno\ndue").copy(height = 50f)
    val session = session(low)
    session.flowText(null, null, ::end)
    assertEquals(listOf("uno", "due"), session.texts)
    assertNull(session.flowText(null, null, ::end))
  }

  /** Whatever is cut, put back together is what it was. */
  @Test fun cuttingAndJoiningLosesNothing() {
    val random = Random(78)
    val styles = listOf(ParagraphStyle(), ParagraphStyle(list = ParagraphList.BULLET), ParagraphStyle(list = ParagraphList.NUMBERED),
      ParagraphStyle(list = ParagraphList.CHECKLIST, checked = true), ParagraphStyle(quote = true, indent = 1),
      ParagraphStyle(list = ParagraphList.NUMBERED, indent = 1))
    repeat(4_000) {
      val value = buildString { repeat(random.nextInt(1, 60)) { append(if (random.nextInt(5) == 0) '\n' else 'a' + random.nextInt(4)) } }
      val starts = listOf(0) + value.indices.filter { value[it] == '\n' }.map { it + 1 }
      val paragraphs = starts.filter { random.nextInt(3) > 0 }.map { ParagraphSpan(it, styles.random(random)) }
      val blocks = value.indices.filter { value[it] == '\n' && random.nextInt(4) == 0 }
      val bold = TextStyle(bold = true)
      val from = random.nextInt(value.length)
      val spans = listOf(TextSpan(from, random.nextInt(from, value.length) + 1, bold))
      val text = PageText(value, spans, spans.map { TextAnchor(it.start, it.end, AudioAnchor("p", 5)) }, paragraphs, blocks.map { TextFigure(it, 5) })
      val at = random.nextInt(1, value.length + 1)
      val cut = text.cutAt(at)
      val back = cut.head.joined(cut.tail, cut.paragraph)
      fun PageText.looks() = value.indices.map { i -> spans.any { i in it.start until it.end } to anchors.any { i in it.start until it.end } }
        // The return which is on neither of the two has no look of its own.
        .filterIndexed { i, _ -> !cut.paragraph || i != at - 1 }
      val plain = { it: PageText -> it.copy(spans = emptyList(), anchors = emptyList()) }
      assertEquals("at $at", plain(text), plain(back))
      assertEquals("at $at of $text", text.looks(), back.looks())
    }
  }
}
