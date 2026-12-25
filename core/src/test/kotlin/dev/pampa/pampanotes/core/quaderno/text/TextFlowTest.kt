package dev.pampa.pampanotes.core.quaderno.text

import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.editing.duplicated
import dev.pampa.pampanotes.core.quaderno.editing.findTyped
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
    fun shows(from: Int) = text.substring(from).isNotBlank() || page.text.figures.any { it.offset >= from } || page.text.tables.any { it.offset >= from } ||
      page.text.paragraphs.any { it.start >= from && it.style.list != ParagraphList.NONE && !it.continuation }
    var at = 0
    var line = 0
    while (true) {
      // A table or a photo takes one line more.
      val close = text.indexOf('\n', at).let { if (it < 0) text.length else it }
      val stop = minOf(at + letters, close)
      val tall = if (stop == close && close < text.length && page.text.blockAt(close)) 2 else 1
      if (line + tall > (page.height / 100).toInt()) return at.takeIf { caret != null && caret >= at || shows(at) }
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
  /** As they are seen: the return which begins the next page has nothing under it. */
  private val List<NotePage>.seen get() = mapIndexed { i, page ->
    if (getOrNull(i + 1)?.continuesText(page) == true) page.text.value.removeSuffix("\n") else page.text.value
  }
  private val NotebookSession.texts get() = state.value.document.pages.seen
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
    val flowed = session.eraseBetweenPages(below, forward = false, end = ::end)!!
    assertEquals(listOf("uno\ndue\ntrequattro"), session.texts)
    assertEquals(TextCaret("a", 11, 11), flowed.caret)
    session.undo()
    assertEquals(listOf("uno\ndue\ntre", "quattro"), session.texts)
    // Inside a word it takes the letter away.
    val word = session(page("a", "uno\ndue"))
    word.type("\nabcdefghijkl")
    assertEquals(listOf("uno\ndue\nabcdefghij", "kl"), word.texts)
    val other = word.eraseBetweenPages(word.state.value.page.id, forward = false, end = ::end)!!
    assertEquals(listOf("uno\ndue\nabcdefghik", "l"), word.texts)
    assertEquals("the line has room for one more letter", TextCaret("a", 17, 17), other.caret)
    // Delete, at the end of the page above, takes the letter which is below.
    word.eraseBetweenPages("a", forward = true, end = ::end)
    assertEquals(listOf("uno\ndue\nabcdefghik"), word.texts)
    // Two pages which have nothing to do with each other stay as they are.
    val apart = session(page("a", "uno"), page("b", "due"))
    assertNull(apart.eraseBetweenPages("b", forward = false, end = ::end))
  }

  @Test fun aPageWithSomethingElseOnItStays() {
    val ink = PenStroke(points = InkPoints.Builder(1).apply { add(1f, 1f, 0) }.build())
    val session = session(page("a", "uno\ndue\ntre"))
    session.type("\nquattro")
    session.edit(session.state.value.page.copy(strokes = listOf(ink)))
    session.showPage(0)
    val page = session.state.value.page
    session.edit(page.copy(text = PageText("uno\n")))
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
    session.edit(session.state.value.page.copy(text = PageText("uno\n")))
    session.flowText("a", null, ::end)
    session.edit(session.state.value.page.copy(text = PageText()))
    session.flowText("a", null, ::end)
    assertEquals("who takes everything away takes the last return too", listOf("6\n7", "", ""), session.texts)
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
      flowed.pages.seen)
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
    val flowed = session.flowText(null as String?, null, ::end)!!
    assertEquals(listOf("uno\ndue\ntre", "quattro\n", "sei"), session.texts)
    assertEquals(4, flowed.pages[1].text.paragraphsForLayout().single().number)
    assertEquals(listOf("fissa"), flowed.pages[0].images.map { it.id })
    assertEquals(listOf("foto"), flowed.pages[1].images.map { it.id })
    // One more item above, and the ones below count again.
    session.showPage(0)
    session.type("zero\n", 0)
    val pages = session.state.value.document.pages
    assertEquals(listOf("zero\nuno\ndue", "tre\nquattro", "\nsei"), pages.seen)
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
    session.flowText(null as String?, null, ::end)
    assertEquals(listOf("uno", "due"), session.texts)
    assertNull(session.flowText(null as String?, null, ::end))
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
      fun range() = random.nextInt(value.length).let { from -> from to random.nextInt(from, value.length) + 1 }
      val spans = listOf(range()).map { TextSpan(it.first, it.second, TextStyle(bold = true)) }
      // Some of them about the same minute, one inside the other.
      val anchors = List(random.nextInt(4)) { range() }.map { TextAnchor(it.first, it.second, AudioAnchor("p", random.nextLong(2))) }.sortedBy { it.start }
      val text = PageText(value, spans, anchors, paragraphs, blocks.map { TextFigure(it, 5) })
      val at = random.nextInt(1, value.length + 1)
      val cut = text.cutAt(at)
      assertEquals(value.length, cut.head.value.length + cut.tail.value.length)
      val back = cut.head.joined(cut.tail)
      assertEquals("at $at", text.copy(anchors = emptyList()), back.copy(anchors = emptyList()))
      fun PageText.minutes() = value.indices.map { i -> anchors.filter { i in it.start until it.end }.map { it.audio.startMs }.sorted() }
      assertEquals("at $at of $text", text.minutes(), back.minutes())
    }
  }

  @Test fun theReturnBetweenTwoPagesKeepsItsLookAndItsMinute() {
    val bold = TextStyle(bold = true)
    val text = PageText("a\nb\nc\nd", listOf(TextSpan(5, 6, bold)), listOf(TextAnchor(5, 6, AudioAnchor("p", 5))))
    val session = session(page("a").copy(text = text))
    session.flowText(null as String?, null, ::end)
    assertEquals(listOf("a\nb\nc", "d"), session.texts)
    assertEquals(text, session.state.value.document.pages.unflowed().single().text)
  }

  @Test fun theLookOfAParagraphIsTheSameOnAllItsPages() {
    val session = session(page("a", "a".repeat(30) + "b".repeat(30) + "c".repeat(5) + "\nfine"))
    session.flowText(null as String?, null, ::end)
    val pages = session.state.value.document.pages
    assertEquals(listOf("a".repeat(30), "b".repeat(30), "ccccc\nfine"), session.texts)
    val centre = ParagraphStyle(alignment = ParagraphAlignment.CENTER)
    session.showPage(2)
    session.edit(pages[2].copy(text = pages[2].text.formatParagraphs(0, 0) { centre }))
    session.flowText(pages[2].id, null, ::end)
    assertEquals(List(3) { listOf(ParagraphSpan(0, centre)) }, session.state.value.document.pages.map { it.text.paragraphs })
    assertEquals(listOf(ParagraphSpan(0, centre)), session.state.value.document.pages.unflowed().single().text.paragraphs)
    session.undo()
    assertEquals(pages, session.state.value.document.pages)
  }

  /** What cannot be saved, or could not be found again, does not happen. */
  @Test fun aNoteWhichWouldBeTooLongStaysAsItIs() {
    val body = List(600) { "a" }.joinToString("\n")
    val parts = listOf(Recording("voce", parts = listOf(RecordingPart("p", Asset("a".repeat(64), 10, "audio/wav"), 5_000))))
    val anchors = List(2_000) { TextAnchor(0, body.length, AudioAnchor("p", it.toLong())) }
    val note = NotebookDocument(paginated = true, recordings = parts, pages = listOf(page("a").copy(text = PageText(body, anchors = anchors))))
    note.validate()
    val session = NotebookSession(note) { saved, _ -> saved }
    assertNull(session.flowText(null as String?, null, ::end))
    assertSame(note, note.withFlowingText({ it }) { end(it, null) })
    // A page which has no place for the link is not used for the rest of the text.
    val full = page("b").copy(attributes = (1..32).associate { "x$it" to "1" })
    val other = session(page("a", "uno\ndue\ntre"), full)
    other.type("\nquattro")
    assertEquals(listOf("uno\ndue\ntre", "quattro", ""), other.texts)
    assertEquals(full, other.state.value.document.pages[2])
    // Nor one with a link of a later version, which stays as it was written, also in a copy.
    val later = page("b").copy(attributes = mapOf("text.flow" to "v3 pausa a"))
    val third = session(page("a", "uno\ndue\ntre"), later)
    third.type("\nquattro")
    assertEquals(listOf("uno\ndue\ntre", "quattro", ""), third.texts)
    assertEquals(later, third.state.value.document.pages[2])
    assertEquals(later.attributes, listOf(later).linkedAs(listOf(later)).single().attributes)
    // Nor a narrower one, where a photo of the text could have no room.
    val narrow = page("b").copy(width = 764f)
    val fourth = session(page("a", "uno\ndue\ntre"), narrow)
    fourth.type("\nquattro")
    assertEquals(narrow, fourth.state.value.document.pages[2])
  }

  /** What was still to be moved when something else was written is a step of its own, and does not go into that one. */
  @Test fun theLinesOfAnEarlierChangeAreNotPutIntoTheNextOne() {
    val session = session(page("a", "a\nb\nc"))
    session.type("\nd")
    session.endTypingGroup()
    val first = session.state.value.document.pages[0]
    session.edit(session.state.value.page.copy(text = PageText("d")))
    session.showPage(0)
    session.edit(first.copy(text = PageText("a\nc\n")))
    session.showPage(1)
    session.edit(session.state.value.page.copy(text = PageText("dx")))
    session.flowText("a", null, ::end)
    assertEquals(listOf("a\nc\ndx"), session.texts)
    session.undo()
    assertEquals(listOf("a\nc", "dx"), session.texts)
    session.undo()
    assertEquals(listOf("a\nc", "d"), session.texts)
  }

  /** A command which has changed many pages is followed on all of them. */
  @Test fun allThePagesOfAChangeAreLaidOut() {
    val session = session(page("a", "a\nb\nx"), page("b", "a\nb\nx"))
    val pages = session.state.value.document.pages
    val hits = pages.mapIndexed { i, page -> dev.pampa.pampanotes.core.quaderno.editing.TextMatch(page.id, i, 4, 5, page.text) }
    kotlinx.coroutines.runBlocking { session.replaceTypedResult(hits, "m".repeat(15)) }
    session.flowText("a", null, ::end)
    assertEquals(listOf("a\nb\n" + "m".repeat(10), "mmmmm", "a\nb\n" + "m".repeat(10), "mmmmm"), session.texts)
    session.undo()
    assertEquals(pages, session.state.value.document.pages)
  }

  @Test fun aHundredTablesAreNotTooManyForOneTextOnItsPages() {
    val pages = (0..100).map { i ->
      page("p$i").copy(text = PageText("Totale\n", tables = listOf(TextTable(id = "t$i", offset = 6, rows = listOf(listOf("1"))))))
    }.let { all -> all.mapIndexed { i, page -> if (i == 0) page else page.withTextJoint(TextJoint("p${i - 1}", own = false))!! } }
    val whole = pages.unflowed()
    assertEquals(101, whole.sumOf { it.text.tables.size })
    assertEquals(100, whole[0].text.tables.size)
    assertTrue(dev.pampa.pampanotes.core.quaderno.output.NotebookMarkdown.render(NotebookDocument(paginated = true, pages = pages)).isNotEmpty())
  }

  /** Two pages which were not one after the other are not one text in the copy either. */
  @Test fun aCopyDoesNotJoinWhatWasApart() {
    val pages = listOf(page("a", "Alfa"), page("x"), page("b", "Beta").withTextJoint(TextJoint("a", own = true))!!)
    val copy = pages.filter { it.id != "x" }.let { chosen -> chosen.map { it.copy(id = "n" + it.id) }.linkedAs(chosen, among = pages) }
    assertFalse(copy[1].continuesText(copy[0]))
    val near = listOf(pages[0], pages[2])
    assertTrue(near.map { it.copy(id = "n" + it.id) }.linkedAs(near)[1].continuesText(near[0].copy(id = "na")))
  }

  private fun word(note: NotebookDocument): String {
    val out = java.io.ByteArrayOutputStream()
    dev.pampa.pampanotes.core.quaderno.word.NotebookWord.write(note, out) { _, _, _, png ->
      png.write(java.util.Base64.getDecoder().decode("iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAAC0lEQVR4nGNgAAIAAAUAAXpeqz8AAAAASUVORK5CYII="))
    }
    val zip = java.util.zip.ZipInputStream(out.toByteArray().inputStream())
    while (true) if (checkNotNull(zip.nextEntry).name == "word/document.xml") break
    return zip.readBytes().decodeToString()
  }
  private fun String.paragraphs() = Regex("<w:p>").findAll(this).count()

  /** In Word each page has its lines, and none more which could make another page by itself. */
  @Test fun aWordDocumentHasNoLineForTheReturnBetweenTwoPages() {
    val pages = listOf(page("a", "uno\ndue\n"), page("b", "tre").withTextJoint(TextJoint("a", own = true))!!)
    val joined = word(NotebookDocument(paginated = true, pages = pages))
    assertEquals(3, joined.paragraphs())
    assertEquals("the page changes with its paragraph", 1, Regex("<w:pageBreakBefore/>").findAll(joined).count())
    assertEquals("one paper for both", 1, Regex("<w:sectPr>").findAll(joined).count())
    // On another paper it is another section, and the return is not a line there either.
    val turned = word(NotebookDocument(paginated = true, pages = listOf(pages[0], pages[1].copy(width = 1528f))))
    assertEquals(3, turned.paragraphs())
    assertEquals(2, Regex("<w:sectPr>").findAll(turned).count())
    // An item which is still empty keeps its box.
    val box = ParagraphStyle(list = ParagraphList.CHECKLIST)
    assertEquals(listOf(ParagraphSpan(4, box)), PageText("uno\n\n", paragraphs = listOf(ParagraphSpan(4, box))).withoutPageReturn().paragraphs)
    // On its own, the empty line at the end of a page is somebody's.
    assertEquals(4, word(NotebookDocument(paginated = true, pages = listOf(pages[0], page("b", "tre")))).paragraphs())
  }

  /** A sentence cut by the end of the page is one sentence for who corrects it in Word, and one list has its numbers. */
  @Test fun aSentenceOnTwoPagesIsOneParagraphInWord() {
    val item = ParagraphStyle(list = ParagraphList.NUMBERED)
    val ink = PenStroke(points = InkPoints.Builder(2).apply { add(10f, 10f, 0); add(90f, 10f, 5) }.build())
    val text = PageText("uno\ndue\nabcdefghijkl\nfine", paragraphs = listOf(0, 4, 8, 21).map { ParagraphSpan(it, item) })
    val laid = NotebookDocument(paginated = true, pages = listOf(page("a").copy(text = text), page("b"), page("c", strokes = listOf(ink))))
      .withFlowingText({ it }) { end(it, null) }
    assertEquals(listOf("uno\ndue\nabcdefghij", "kl\nfine", ""), laid.pages.seen)
    val xml = word(laid)
    assertEquals("the page with a drawing is still there", 5, xml.paragraphs())
    assertEquals(1, Regex("<w:br w:type=\"page\"/>").findAll(xml).count())
    for (sign in listOf("1.", "2.", "3.", "4.")) assertTrue(sign, sign in xml)
    val halves = xml.substringAfter("abcdefghij").substringBefore("kl</w:t>")
    assertFalse("nothing between the two parts but the page", "</w:p>" in halves)
  }

  /** The words which are cut by the end of a page are found, seen and replaced as the others. */
  @Test fun findSeesTheWordsWhichGoOverTwoPages() {
    val session = session(page("a", "uno\ndue"))
    session.type("\nla luce del sole e la luce")
    assertEquals(listOf("uno\ndue\nla luce de", "l sole e la luce"), session.texts)
    val note = session.state.value.document
    val found = note.findTyped("del sole").matches.single()
    assertEquals(listOf(0, 16, 18, 1, 6), listOf(found.index, found.start, found.end, found.rests.single().index, found.rests.single().end))
    assertTrue(found.snippet, "del sole" in found.snippet)
    assertEquals("each one once", 2, note.findTyped("la luce").matches.size)
    // The space of a line is also the return between two pages.
    val lines = session(page("a", "uno\ndue\ntre"))
    lines.type("\nquattro")
    assertEquals(1, lines.state.value.document.findTyped("tre quattro").matches.size)
    assertEquals(0, session(page("a", "tre"), page("b", "quattro")).state.value.document.findTyped("tre quattro").matches.size)
    assertTrue(session.replaceTyped(listOf(found), "delle stelle"))
    assertEquals("uno\ndue\nla luce delle stelle e la luce", session.state.value.document.pages.joinToString("") { it.text.value })
    session.undo()
    assertEquals(note.pages, session.state.value.document.pages)
    // All of them together, also when the last one of a page is the one which is cut.
    val many = session(page("a", "a sole sole"))
    many.type(" sole sole sole sole sole sole")
    val all = many.state.value.document.findTyped("sole")
    assertEquals(8, all.matches.size)
    assertEquals(1, all.matches.count { it.rests.isNotEmpty() })
    assertTrue(many.replaceTyped(all.matches, "x"))
    assertEquals("a " + List(8) { "x" }.joinToString(" "), many.state.value.document.pages.joinToString("") { it.text.value })
  }

  /** A text on as many pages as its pieces. */
  private fun pages(vararg texts: PageText) = NotebookDocument(paginated = true, pages = texts.mapIndexed { i, text ->
    page("p$i").copy(text = text).let { if (i == 0) it else it.withTextJoint(TextJoint("p${i - 1}", own = true))!! }
  })
  private fun NotebookDocument.replaced(query: String, with: String): NotebookDocument {
    val session = NotebookSession(this) { note, _ -> note }
    assertTrue(session.replaceTyped(findTyped(query).matches, with))
    return session.state.value.document
  }

  /** Where the pages are cut changes nothing for who looks for some words, or replaces them. */
  @Test fun findAndReplaceSeeOneText() {
    val random = Random(1224)
    val styles = listOf(ParagraphStyle(), ParagraphStyle(list = ParagraphList.BULLET), ParagraphStyle(list = ParagraphList.NUMBERED), ParagraphStyle(quote = true))
    var across = 0
    var three = 0
    repeat(20_000) { round ->
      val value = buildString { repeat(random.nextInt(2, 30)) { append(if (random.nextInt(6) == 0) '\n' else if (random.nextInt(6) == 0) ' ' else 'a' + random.nextInt(2)) } }
      val starts = listOf(0) + value.indices.filter { value[it] == '\n' }.map { it + 1 }
      val bold = random.nextInt(value.length).let { from -> TextSpan(from, random.nextInt(from, value.length) + 1, TextStyle(bold = true)) }
      val one = PageText(value, listOf(bold), paragraphs = starts.filter { random.nextInt(3) > 0 }.map { ParagraphSpan(it, styles.random(random)) })
      val pieces = mutableListOf(one)
      repeat(random.nextInt(1, 4)) {
        val last = pieces.removeAt(pieces.lastIndex)
        if (last.value.length < 2) pieces += last
        else last.cutAt(random.nextInt(1, last.value.length)).let { pieces += it.head; pieces += it.tail }
      }
      assertEquals("in one go", pieces.reduce(PageText::joined).copy(paragraphs = emptyList()), pieces.joined().copy(paragraphs = emptyList()))
      assertEquals(one.paragraphsForLayout().map { it.marker to it.style }, pieces.joined().paragraphsForLayout().map { it.marker to it.style })
      val whole = pages(one)
      val cut = pages(*pieces.toTypedArray())
      val begins = pieces.runningFold(0) { at, text -> at + text.value.length }
      val query = listOf("a", "ab", "aab", "a b", "ba ab", "bab", "aaaa", " a", "\nb").random(random)
      val asked = whole.findTyped(query).matches
      val found = cut.findTyped(query).matches
      val label = "$round: «$query» in ${pieces.map { it.value }}"
      assertEquals(label, asked.map { listOf(it.start, it.end, it.exact) }, found.map { hit ->
        listOf(begins[hit.index] + hit.start, hit.rests.lastOrNull()?.let { begins[it.index] + it.end } ?: (begins[hit.index] + hit.end), hit.exact)
      })
      assertEquals(label, asked.map { it.snippet }.size, found.map { it.snippet }.size)
      if (found.isEmpty()) return@repeat
      across += found.count { it.rests.isNotEmpty() }
      three += found.count { it.rests.size > 1 }
      val with = listOf("", "x", "xyz", "a").random(random)
      val single = whole.replaced(query, with).pages.single().text
      val joined = cut.replaced(query, with).pages.map { it.text }.joined()
      assertEquals("$label → «$with»", single.value, joined.value)
      fun PageText.lines() = paragraphsForLayout().map { Triple(it.start, it.marker, it.style) }
      assertEquals("$label → «$with»", single.lines(), joined.lines())
      fun PageText.bold() = value.indices.filter { i -> spans.any { i in it.start until it.end } }
      assertEquals("$label → «$with»", single.bold(), joined.bold())
    }
    assertTrue("$across on two pages, $three on three", across > 1_500 && three > 80)
  }

  /** An item whose first half is taken away, from the page where it began, is still an item. */
  @Test fun theRestOfAnItemKeepsItsSignWhenItsBeginningGoes() {
    val session = session(page("a", "uno\n" + "b".repeat(26)))
    val numbered = ParagraphStyle(list = ParagraphList.NUMBERED)
    session.edit(session.state.value.page.let { it.copy(text = it.text.formatParagraphs(0, it.text.value.length) { numbered }) })
    session.flowText(null as String?, null, ::end)
    assertEquals(listOf("uno\n" + "b".repeat(20), "b".repeat(6)), session.texts)
    val page = session.state.value.document.pages[0]
    session.showPage(0)
    session.edit(page.copy(text = PageTextEditor(page.text).apply { replace(4, 24, "") }.page))
    session.flowText("a", TextCaret("a", 4, 4), ::end)
    val text = session.state.value.document.pages.map { it.text }.joined()
    assertEquals("uno\nbbbbbb", text.value)
    assertEquals(listOf("1.", "2."), text.paragraphsForLayout().map { it.marker })
  }

  /** Without the first item of a list, the second one, which is on the next page, is the first. A number which was asked for stays. */
  @Test fun theItemsOfTheNextPageCountFromWhatIsAbove() {
    val number = ParagraphStyle(list = ParagraphList.NUMBERED)
    val session = session(page("a", "alfa\nbeta\ngamma\ndelta\nepsilon"))
    session.edit(session.state.value.page.let { it.copy(text = it.text.formatParagraphs(5, it.text.value.length) { number }) })
    session.flowText(null as String?, null, ::end)
    fun markers() = session.state.value.document.pages.map { page -> page.text.paragraphsForLayout().map { it.marker } }
    assertEquals(listOf(listOf("1.", "2."), listOf("3.", "4.")), markers())
    session.showPage(0)
    val page = session.state.value.page
    session.edit(page.copy(text = PageTextEditor(page.text).apply { replace(4, 15, "") }.page))
    assertEquals("both of them have gone", listOf(listOf(), listOf("1.", "2.")), markers())
    session.flowText("a", TextCaret("a", 4, 4), ::end)
    assertEquals(listOf(listOf("1.", "2.")), markers())
    val asked = pages(PageText("uno"), PageText("due", paragraphs = listOf(ParagraphSpan(0, number, numberStart = 5))))
    assertEquals(5, asked.replaced("uno", "x\ny").pages[1].text.paragraphs.single().numberStart)
  }

  /** Lotto CL · What was said about the second page of the file is about that page, also with others before it. */
  @Test fun thePagesOfTheFileAreFoundWhereTheyAreNow() {
    val from = listOf(page("a"), page("b"), page("c")).mapIndexed { i, page -> page.withSourcePage(i) }
    fun note(vararg pages: NotePage) = NotebookDocument(paginated = true, pages = pages.toList())
    val (a, b, c) = from
    assertEquals(listOf(0, 2, 3), note(a, page("bianca"), b, c).run { (0..2).map(::placeOfSourcePage) })
    assertEquals(listOf(2, null, 0), note(c, page("bianca"), a).run { (0..2).map(::placeOfSourcePage) })
    assertEquals("a note from before counts them", 1, note(page("a"), page("b")).placeOfSourcePage(1))
    assertNull("and does not say another one for a page which is not there", note(page("a"), page("b")).placeOfSourcePage(4))
    // A copy of a page, here or from another note, is not the one of the file.
    val copy = listOf(b).duplicated().single()
    assertEquals(listOf(1, 2), note(copy, a, b).run { listOf(0, 1).map(::placeOfSourcePage) })
    assertNull(note(copy, a).placeOfSourcePage(1))
  }

  /** From the review: a list which begins above, goes on for three pages, changes place, or is between many tables. */
  @Test fun everyPageOfAListSaysTheRightNumbers() {
    val number = ParagraphStyle(list = ParagraphList.NUMBERED)
    fun list(value: String, first: Int = 1) = PageText(value, paragraphs = (listOf(0) + value.indices.filter { value[it] == '\n' && it < value.lastIndex }.map { it + 1 })
      .mapIndexed { i, at -> ParagraphSpan(at, number, numberStart = if (i == 0) first else 1) })
    fun NotebookDocument.after(text: PageText): List<List<String>> {
      val session = NotebookSession(this) { note, _ -> note }
      session.edit(session.state.value.page.copy(text = text))
      return session.state.value.document.pages.map { page -> page.text.paragraphsForLayout().map { it.marker } }
    }
    val three = pages(list("uno\ndue\n"), list("tre\nquattro\n", 3), list("cinque", 5))
    assertEquals(listOf(listOf("1."), listOf("2.", "3."), listOf("4.")), three.after(list("due\n")))
    assertEquals(listOf(listOf(), listOf("1.", "2."), listOf("3.")), three.after(PageText("alfa\n")))
    assertEquals(listOf(listOf(), listOf("1."), listOf("2.")), pages(list("uno\ndue\n"), list("tre\n", 3), list("quattro", 4)).after(PageText("alfa\n")))
    assertEquals("a list which begins above", listOf(listOf("1."), listOf("2.", "3.")), pages(PageText("alfa\n"), list("beta\ngamma")).after(list("alfa\n")))
    fun lines(vararg at: Int) = PageText("a\nb\nc\n", paragraphs = at.map { ParagraphSpan(it, number) })
    assertEquals("the same items on other lines", listOf(listOf("1.", "2."), listOf("1.")), pages(lines(0, 4), list("d", 2)).after(lines(0, 2)))
    // Under the first item there are two others for a whole page: the list of before goes on after them.
    val below = ParagraphStyle(list = ParagraphList.BULLET, indent = 1)
    val deep = PageText("x\ny\n", paragraphs = listOf(ParagraphSpan(0, below), ParagraphSpan(2, below)))
    assertEquals(listOf(listOf("1."), listOf("•", "•"), listOf("2.")), pages(list("uno\ndue\n"), deep, list("tre", 3)).after(list("due\n")).map { page -> page.map { if (it.endsWith(".")) it else "•" } })
    fun tables(text: PageText, count: Int) = PageText(text.value + "\n".repeat(count), paragraphs = text.paragraphs, tables = List(count) { TextTable("t$it${text.value.length}", text.value.length + it, listOf(listOf("x"))) })
    val many = pages(tables(list("uno\ndue"), 60), tables(list("tre", 3), 60))
    assertEquals(2, many.after(tables(list("uno"), 60)).size)
  }

  /** From the review: overlaps after a cut, an accent far from it, a page with one word, and the sign of an item which has gone. */
  @Test fun wordsOnMorePagesAreCountedAndReplacedOnce() {
    fun NotebookDocument.places(query: String) = findTyped(query).matches.map { it.index to it.start }
    assertEquals(listOf(0 to 0, 1 to 2), pages(PageText("pa"), PageText("papapa")).places("papa"))
    val many = pages(PageText("a"), PageText("aaa"))
    assertEquals(listOf(0 to 0, 1 to 1), many.places("aa"))
    assertEquals("XX", many.replaced("aa", "X").pages.joinToString("") { it.text.value })
    // «é» as two characters, after more spaces than one looks at.
    val accent = pages(PageText("x"), PageText(" ".repeat(75) + "e\u0301 z"))
    assertEquals(75 + 2, accent.findTyped("x e").matches.single().rests.single().end)
    assertEquals("Y z", accent.replaced("x e", "Y").pages.joinToString("") { it.text.value })
    val three = pages(PageText("e la luce "), PageText("del "), PageText("sole va"))
    val hit = three.findTyped("luce del sole").matches.single()
    assertEquals(listOf(1 to 4, 2 to 4), hit.rests.map { it.index to it.end })
    assertTrue(hit.snippet, "luce del sole" in hit.snippet)
    assertEquals(listOf("e la X", "", " va"), three.replaced("luce del sole", "X").pages.map { it.text.value })
    // A page which has only a drawing now is still in the way of the text.
    val empty = pages(PageText("e la lu"), PageText(), PageText("ce va"))
    assertEquals(listOf(2), empty.findTyped("luce").matches.single().rests.map { it.index })
    val bullet = ParagraphStyle(list = ParagraphList.BULLET)
    val items = pages(PageText("uno\n", paragraphs = listOf(ParagraphSpan(0, ParagraphStyle()))), PageText("due", paragraphs = listOf(ParagraphSpan(0, bullet))))
    assertTrue("nothing is left of the item", items.replaced("uno due", "").pages.all { page -> page.text.paragraphs.none { it.style.list != ParagraphList.NONE } })
    // The second look: what is taken away before the cut, once the words on it have gone, and an empty page in the middle.
    val number = ParagraphStyle(list = ParagraphList.NUMBERED)
    val both = pages(PageText("a\nba", paragraphs = listOf(ParagraphSpan(0, bullet), ParagraphSpan(2, number))),
      PageText(" bc", paragraphs = listOf(ParagraphSpan(0, number, continuation = true)))).replaced("a b", "").pages.map { it.text }.joined()
    assertEquals(listOf("c", "•"), listOf(both.value, both.paragraphsForLayout().single().marker))
    val far = pages(PageText("aaa", paragraphs = listOf(ParagraphSpan(0, bullet))), PageText(), PageText("bbb", paragraphs = listOf(ParagraphSpan(0, bullet, continuation = true))))
    assertEquals("•", far.replaced("aaa", "").pages[2].text.paragraphsForLayout().single().marker)
    // The ones which do not fit are said, also when some of the first ones were on the cut.
    assertTrue(pages(PageText("a"), PageText("a".repeat(2_000))).findTyped("aa").truncated)
  }

  /** The change of the page is where it is on the sheet, also when the next one begins with the end of a line. */
  @Test fun wordChangesPageAtTheEndOfALineAndBeforeATable() {
    val ink = PenStroke(points = InkPoints.Builder(2).apply { add(10f, 10f, 0); add(90f, 10f, 5) }.build())
    val change = "<w:br w:type=\"page\"/>"
    fun clean(xml: String) = assertFalse(xml, Regex("<w:t [^>]*>[^<]*[\n\r]").containsMatchIn(xml))
    val item = ParagraphStyle(list = ParagraphList.NUMBERED)
    val list = word(pages(PageText("uno", paragraphs = listOf(ParagraphSpan(0, item))),
      PageText("\ndue", paragraphs = listOf(ParagraphSpan(0, item, continuation = true), ParagraphSpan(1, item, numberStart = 2)))))
    clean(list)
    assertEquals(1, list.split(change).size - 1)
    assertTrue(list.indexOf(">uno<") < list.indexOf(change) && list.indexOf(change) < list.indexOf(">2.<") && list.indexOf(">2.<") < list.indexOf(">due<"))
    val table = word(pages(PageText("uno"), PageText("\n", tables = listOf(TextTable("t", 0, listOf(listOf("Fase", "nm")))))))
    clean(table)
    assertTrue(table.indexOf(">uno<") < table.indexOf(change) && table.indexOf(change) < table.indexOf("<w:tbl>"))
    // The last page of a paper has only the return which begins the next one, and a drawing.
    val laid = pages(PageText("uno"), PageText("\n"), PageText("due"))
    val turned = word(laid.copy(pages = laid.pages.mapIndexed { i, page -> when (i) { 1 -> page.copy(strokes = listOf(ink)); 2 -> page.copy(width = 1528f); else -> page } }))
    clean(turned)
    assertEquals(2, Regex("<w:sectPr>").findAll(turned).count())
    assertEquals("one line, which ends on the page of the drawing, and the next paper", 2, turned.substringBefore(">due<").paragraphs())
    assertTrue(turned.indexOf("<w:drawing>") in 0 until turned.indexOf(">due<"))
    assertEquals("nothing between the end of a paper and the next", 1, Regex("</w:sectPr></w:pPr>.*?</w:p>").find(turned)!!.value.split("</w:p>").size - 1)
    // Each page may have its five hundred links.
    val links = List(300) { "https://esempio.it/$it" }
    val long = word(pages(PageText(links.joinToString("\n") + "\n"), PageText(links.joinToString("\n") { "$it/b" })))
    assertEquals(600, Regex("<w:hyperlink ").findAll(long).count())
  }

  /** Taking away the end of an item does not change the item. What was asked for its line, instead, is for all of it. */
  @Test fun theWordsWhichGoAwayDoNotTakeTheSignOfTheLineWithThem() {
    val item = ParagraphStyle(list = ParagraphList.NUMBERED)
    val text = "uno\ndue\nabcdefghijkl\nfine"
    val session = session(page("a").copy(text = PageText(text, paragraphs = listOf(ParagraphSpan(8, item)))))
    session.flowText(null as String?, null, ::end)
    assertEquals(listOf("uno\ndue\nabcdefghij", "kl\nfine"), session.texts)
    session.showPage(1)
    val below = session.state.value.page
    session.edit(below.copy(text = PageTextEditor(below.text).apply { replace(0, 3, "") }.page))
    session.flowText(below.id, TextCaret(below.id, 0, 0), ::end)
    assertEquals(item, session.state.value.document.pages[0].text.paragraphs.last().style)
  }

  /** Up to the cut is above, and from the cut on is below. */
  @Test fun whatWasChosenUpToTheCutStaysChosen() {
    val session = session(page("a", "a".repeat(35)))
    val flowed = session.flowText(null as String?, TextCaret("a", 30, 25), ::end)!!
    assertEquals(TextCaret("a", 30, 25), flowed.caret)
    val other = session(page("a", "a".repeat(35)))
    assertEquals(0, other.flowText(null as String?, TextCaret("a", 30, 30), ::end)!!.caret!!.start)
    val across = session(page("a", "a".repeat(35))).flowText(null as String?, TextCaret("a", 20, 33), ::end)!!.caret!!
    assertEquals(across.start, across.end)
  }

  /** Turned on its side a page has other lines, and its text goes on after it. */
  @Test fun aPageWithAnotherWidthIsLaidOutByItself() {
    val session = session(page("a", "1\n2\n3\n4\n5\n6"))
    session.flowText(null as String?, null, ::end)
    val low = session.state.value.document.pages[1].let { it.copy(width = 1528f, height = 200f) }
    session.showPage(1)
    session.edit(low)
    session.flowText(low.id, null, ::end)
    assertEquals(listOf("1\n2\n3", "4\n5", "6"), session.texts)
    val printed = NotebookDocument(paginated = true, pages = listOf(session.state.value.document.pages[0], low)).withFlowingText({ it }) { end(it, null) }
    assertEquals(listOf("1\n2\n3", "4\n5", "6"), printed.pages.seen)
    // A lower page is not used for a text whose photos could have no room there.
    val square = page("b").copy(height = 200f)
    val other = session(page("a", "uno\ndue\ntre"), square)
    other.type("\nquattro")
    assertEquals(square, other.state.value.document.pages[2])
  }

  /** From another app, a page can be born with more words than it has room for. */
  @Test fun aPageBornWithItsWordsIsLaidOut() {
    val session = session(page("a", "uno"))
    session.insertPage { it.copy(id = "nuova", text = PageText("1\n2\n3\n4")) }
    session.flowText("nuova", null, ::end)
    assertEquals(listOf("uno", "1\n2\n3", "4"), session.texts)
    session.undo()
    assertEquals(listOf("uno"), session.texts)
    assertEquals(listOf(0, 2), NotebookDocument(paginated = true, pages = listOf(page("a"), page("n").withTextJoint(TextJoint("a", own = true))!!, page("b"))).run { listOf(0, 1).map(::placeOfSourcePage) })
  }

  /** A photo which had room on a high page does not go back, or on, to a lower one where it has not. */
  @Test fun aPhotoIsNotPutWhereItIsTallerThanThePage() {
    // The line of the photo takes two lines, and on the low page there is one.
    val low = page("a", "").copy(height = 100f)
    val photo = PageImage(id = "foto", asset = Asset("a".repeat(64), 100, "image/png"), left = 0f, top = 0f, width = 10f, height = 10f)
    val high = page("b").copy(text = PageText("Foto\nsotto", figures = listOf(TextFigure(4, 40, "foto"))), images = listOf(photo))
      .withTextJoint(TextJoint("a", own = false))!!
    val session = session(low, high)
    session.edit(low.copy(text = PageText("x")))
    session.edit(low.copy(text = PageText()))
    session.flowText("a", null, ::end)
    assertEquals(listOf("", "Foto\nsotto"), session.texts)
    assertEquals(listOf("foto"), session.state.value.document.pages[1].images.map { it.id })
    val note = NotebookDocument(paginated = true, pages = listOf(
      page("a").copy(text = PageText("1\n2\n3\nFoto\nsotto", figures = listOf(TextFigure(10, 40, "foto"))), images = listOf(photo)),
      page("c").copy(height = 100f).withTextJoint(TextJoint("a", own = false))!!))
    val laid = note.withFlowingText({ it }) { end(it, null) }
    assertEquals(listOf("1\n2\n3", "Foto\nsotto", ""), laid.pages.seen)
    assertEquals(listOf(emptyList(), listOf("foto"), emptyList()), laid.pages.map { page -> page.images.map { it.id } })
  }
}
