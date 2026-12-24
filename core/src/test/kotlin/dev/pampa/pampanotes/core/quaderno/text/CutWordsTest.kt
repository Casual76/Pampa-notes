package dev.pampa.pampanotes.core.quaderno.text

import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.editing.findTyped
import dev.pampa.pampanotes.core.quaderno.model.*
import org.junit.Assert.*
import org.junit.Test

/** Lotto CJ · What is cut and pasted in its own note keeps its minute, and what cannot be pasted any more goes back. */
class CutWordsTest {
  private val minute = AudioAnchor("parte", 720_000L, 725_000L)
  private val voice = Recording(id = "voce", parts = listOf(RecordingPart("parte", Asset("a".repeat(64), 10L, "audio/mp4"), 3_000_000L)))
  private fun cut(text: PageText, start: Int, end: Int) = PageTextEditor(text).run {
    select(start, end)
    cutSelection()
    CutWords(start, end, text, page) to this
  }
  private fun session(vararg pages: NotePage) =
    NotebookSession(NotebookDocument(info = NoteInfo(title = "Lezione"), pages = pages.toList(), paginated = true, recordings = listOf(voice))) { note, _ -> note }

  @Test fun wordsWhichChangePlaceKeepTheirMinute() {
    val text = PageText("titolo\nuno\nprincipio di inerzia", anchors = listOf(TextAnchor(0, 6, AudioAnchor("parte", 5L)), TextAnchor(11, 31, minute)))
    val (cut, editor) = cut(text, 21, 31)
    assertEquals(listOf(TextAnchor(0, 10, minute)), cut.words.anchors)
    editor.select(7, 7)
    assertTrue(editor.pasteMoved(cut.words))
    assertEquals("titolo\ndi inerziauno\nprincipio ", editor.page.value)
    assertEquals(listOf(TextAnchor(0, 6, AudioAnchor("parte", 5L)), TextAnchor(7, 17, minute), TextAnchor(21, 31, minute)), editor.page.anchors)
    // Without a minute they do not take the one of now, and what comes from elsewhere does.
    val now = AudioAnchor("parte", 2_900_000L)
    val plain = PageTextEditor(PageText("a")).apply { select(1, 1); assertTrue(pasteMoved(PageText("b"))) }
    assertTrue(plain.page.anchors.isEmpty())
    val foreign = PageTextEditor(PageText("a")).apply { select(1, 1); assertTrue(pasteClipboard(PageText("b", anchors = listOf(TextAnchor(0, 1, minute))), now)) }
    assertEquals(listOf(TextAnchor(1, 2, now)), foreign.page.anchors)
    // A voice which has been taken away, or cut, in the meantime.
    val lengths = mapOf("corta" to 100L)
    fun link(part: String, from: Long, to: Long) = TextAnchor(0, 1, AudioAnchor(part, from, to))
    assertEquals(listOf(link("corta", 50L, 100L)), listOf(link("parte", 1, 2), link("corta", 50, 200), link("corta", 400, 500)).within(lengths))
  }

  @Test fun wordsWhichWereNeverPastedGoBackWhereTheyWere() {
    val before = PageText("primo\nsecondo paragrafo\nterzo", anchors = listOf(TextAnchor(6, 23, minute)))
    val (cut, editor) = cut(before, 6, 24)
    fun open(text: PageText) = session(NotePage(id = "a", text = text), NotePage(id = "b", text = PageText("altro")))
    // Nothing has changed: exactly as it was.
    val still = open(editor.page)
    val held = still.state.value.document.held(cut)
    assertEquals(Held(0, 0), held)
    assertTrue(still.putBack("a", cut, held))
    assertEquals(before, still.state.value.document.pages[0].text)
    assertFalse("only once", still.putBack("a", cut, held))
    still.undo()
    assertEquals(editor.page, still.state.value.document.pages[0].text)
    // Something was written above, and the line is still there.
    val moved = open(PageText("zero\n" + editor.page.value))
    assertTrue(moved.putBack("a", cut, held))
    assertEquals("zero\nprimo\nsecondo paragrafo\nterzo", moved.state.value.document.pages[0].text.value)
    assertEquals(minute, moved.state.value.document.pages[0].text.anchors.single().audio)
    // The page has gone, or has other words: at the end of a page.
    val other = open(PageText("tutt'altro"))
    assertTrue(other.putBack("a", cut, held))
    assertEquals("tutt'altro\nsecondo paragrafo\n", other.state.value.document.pages[0].text.value)
    val gone = session(NotePage(id = "z", text = PageText()))
    assertTrue(gone.putBack("a", cut, held))
    assertEquals("secondo paragrafo\n", gone.state.value.document.pages[0].text.value)
    // They have been pasted elsewhere: on another page, in a table, or between two pages of one text.
    val table = TextTable("t", 0, listOf(listOf("secondo paragrafo", "")))
    for (there in listOf(PageText("ecco secondo paragrafo"), PageText("\n", tables = listOf(table)))) {
      assertFalse(session(NotePage(id = "a", text = editor.page), NotePage(id = "b", text = there)).putBack("a", cut, held))
    }
    val rest = NotePage(id = "b", text = PageText("paragrafo"))
    assertFalse(session(NotePage(id = "a", text = PageText("ecco secondo ")), rest.withTextJoint(TextJoint("a", own = true))!!).putBack("a", cut, held))
    assertTrue("two pages which are not one text", session(NotePage(id = "a", text = PageText("ecco secondo ")), rest).putBack("a", cut, held))
  }

  /** From the review: the voice has gone, the note was changed under the cut, and a short word is not a part of a longer one. */
  @Test fun theWordsGoBackAlsoWhenSomethingElseHasChanged() {
    val before = PageText("primo\nsecondo paragrafo\nterzo", anchors = listOf(TextAnchor(6, 23, minute)))
    val (cut, editor) = cut(before, 6, 24)
    val session = session(NotePage(id = "a", text = editor.page))
    session.removeRecording(voice.id)
    assertTrue(session.putBack("a", cut, Held(0, 0)))
    session.state.value.document.validate()
    assertEquals(before.copy(anchors = emptyList()), session.state.value.document.pages.single().text)
    // What was left is longer than what there was, because something else arrived in the same moment.
    assertEquals("b", CutWords(1, 2, PageText("abc"), PageText("a\nxyz e altro ancora")).words.value)
    val (small, left) = cut(PageText("a per b"), 2, 5)
    fun note(text: String) = session(NotePage(id = "a", text = PageText(text)))
    assertEquals(0, note("a  b").state.value.document.held(small).words)
    val longer = note(left.page.value + "\noperazione")
    assertTrue("«operazione» is not «per»", longer.putBack("a", small, Held(0, 0)))
    assertEquals("a per b\noperazione", longer.state.value.document.pages.single().text.value)
    // A piece of a word, given back by Undo, is there already.
    val (piece, _) = cut(PageText("operazione lunga"), 1, 4)
    assertFalse(note("operazione lunga").putBack("a", piece, Held(0, 0)))
    assertFalse("also with other words after it", note("operazione lunga e altro").putBack("a", piece, Held(0, 0)))
  }

  /** Two pages which say the same, and the same line twice: what was cut from one of them is missing there. */
  @Test fun theSameWordsElsewhereDoNotHideTheOnesWhichAreMissing() {
    val before = PageText("primo\nsecondo paragrafo\nterzo")
    val (cut, editor) = cut(before, 6, 24)
    val session = session(NotePage(id = "a", text = editor.page), NotePage(id = "b", text = before))
    val held = session.state.value.document.held(cut)
    assertEquals(Held(1, 2), held)
    assertTrue(session.putBack("a", cut, held))
    assertEquals(listOf(before, before), session.state.value.document.pages.map { it.text })
    assertFalse(session.putBack("a", cut, held))
  }

  /** The ways which do not go through the pen: a photo between the words, and a word which is replaced. */
  @Test fun aPhotoOrAReplacedWordDoNotStretchThePdfEither() {
    val pdf = PdfBackground(Asset("b".repeat(64), 10L, "application/pdf"), 0)
    val sheet = NotePage(id = "a", width = 1080f, height = 1528f, pdf = pdf, text = PageText("testo"))
    fun roll() = NotebookSession(NotebookDocument(pages = listOf(sheet), paginated = false),
      { page, paginated -> if (paginated) page else page.copy(height = maxOf(page.height, 2260f)) }) { note, _ -> note }
    val image = PageImage(asset = Asset("c".repeat(64), 10L, "image/png"), left = 10f, top = 10f, width = 400f, height = 900f)
    val photo = roll()
    assertTrue(photo.addTextPhoto("a", image, java.io.File("x"), dev.pampa.pampanotes.core.quaderno.editing.PhotoCursor("testo", 5)))
    assertEquals(1528f, photo.state.value.page.height)
    val word = roll()
    assertTrue(word.replaceTyped(word.state.value.document.findTyped("testo").matches, "parole"))
    assertEquals(1528f, word.state.value.page.height)
  }

  @Test fun aTableGoesBackToo() {
    val before = PageText("orario\nfine", tables = listOf(TextTable("t", 6, listOf(listOf("Lun", "Mar")))))
    val (cut, editor) = cut(before, 6, 7)
    assertTrue(editor.page.tables.isEmpty())
    val session = session(NotePage(id = "a", text = editor.page))
    val held = session.state.value.document.held(cut)
    assertTrue(session.putBack("a", cut, held))
    assertEquals(before, session.state.value.document.pages.single().text)
    assertFalse(session.putBack("a", cut, held))
  }

  /** A handout of one page which came as a roll: writing at its bottom must not pull the PDF away from what is written on it. */
  @Test fun aPageWithAPdfDoesNotGrow() {
    val pdf = PdfBackground(Asset("b".repeat(64), 10L, "application/pdf"), 0)
    fun ink(y: Float) = PenStroke(points = InkPoints.Builder(2).apply { add(10f, y, 0); add(90f, y, 5) }.build())
    fun roll(page: NotePage) = NotebookSession(NotebookDocument(pages = listOf(page), paginated = false)) { note, _ -> note }
    val sheet = NotePage(id = "a", width = 1080f, height = 1528f, pdf = pdf, strokes = listOf(ink(764f)))
    val session = roll(sheet)
    val stroke = ink(1450f)
    session.edit(sheet.copy(height = 2260f, strokes = sheet.strokes + stroke))
    assertEquals(1528f, session.state.value.page.height)
    assertEquals(stroke, session.state.value.page.strokes.last())
    val plain = roll(sheet.copy(pdf = null))
    plain.edit(sheet.copy(pdf = null, height = 2260f, strokes = sheet.strokes + stroke))
    assertEquals(2260f, plain.state.value.page.height)
  }
}
