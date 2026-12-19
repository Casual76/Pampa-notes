package dev.pampa.pampanotes.core.quaderno.editing

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.text.PageTextEditor
import dev.pampa.pampanotes.core.quaderno.text.PendingTextEdits
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PhotoRebaseTest {
  @get:Rule val folder = TemporaryFolder()
  private val old = AudioAnchor("part", 100)
  private val now = AudioAnchor("part", 800, 900)
  private val italic = TextStyle(italic = true)
  private val base = NotePage("page", text = PageText("alpha", listOf(TextSpan(1, 3, italic)),
    listOf(TextAnchor(1, 3, old))))
  private val photo = PageImage("photo", Asset("b".repeat(64), 100, "image/png"), 35f, 5f, 300f, 100f)
  private val voice = Asset("a".repeat(64), 100, "audio/wav")

  private fun book(page: NotePage, audio: Asset = voice) = NotebookDocument(pages = listOf(page),
    recordings = listOf(Recording("voice", parts = listOf(RecordingPart("part", audio, 1000)))))

  private fun NotePage.add(at: Int, id: String = photo.id) =
    requireNotNull(insertPhoto(PhotoCursor(text.value, at), photo.copy(id = id)))

  private class Change(val start: Int, val length: Int, val insert: String)
  private class Input(val before: NotePage, val edited: NotePage, val batch: PendingTextEdits.Batch)

  private fun NotePage.type(
    vararg changes: Change, at: AudioAnchor? = null, select: PageTextEditor.() -> Unit = {},
  ): Input {
    val editor = PageTextEditor(text).apply(select)
    val edits = PendingTextEdits()
    val buffer = StringBuilder(text.value)
    for (change in changes) {
      edits.record(change.start, change.length, change.insert.length)
      buffer.replace(change.start, change.start + change.length, change.insert)
    }
    val commands = requireNotNull(edits.batch(text.value))
    assertTrue(edits.commit(editor, buffer, at))
    return Input(this, copy(text = editor.page), commands)
  }

  private fun NotePage.merge(input: Input): NotePage {
    val note = book(this)
    note.validate()
    val result = note.applyPageChange(this, input.before, input.edited, input.batch)
    note.copy(pages = listOf(result)).validate()
    assertSame(images, result.images)
    return result
  }

  @Test fun correctionsAtBothEndsMatchTypingWithThePhotoAlreadyPresent() {
    val first = Change(0, 1, "A")
    val last = Change(4, 1, "A")
    for (recording in listOf(null, now)) {
      val input = base.type(first, last, at = recording)
      for (offset in 0..5) {
        val live = base.add(offset)
        val expected = live.type(Change(if (offset == 0) 1 else 0, 1, "A"),
          Change(if (offset == 5) 4 else 5, 1, "A"), at = recording)
        assertEquals("photo at $offset", expected.edited, live.merge(input))
      }
    }
  }

  @Test fun oneReplacementDoesNotKeepTheOldMiddleAsTwoCorrectionsWould() {
    val live = base.add(2)
    val input = base.type(Change(0, 5, "AlphA")) { select(5, 0) }
    val expected = live.type(Change(0, 2, "AlphA"), Change(6, 3, ""))
    assertEquals("AlphA\n", expected.edited.text.value)
    assertTrue(expected.edited.text.anchors.isEmpty())
    assertEquals(expected.edited, live.merge(input))
  }

  @Test fun compositionReplacesBothSidesOfThePhotoOnlyOnce() {
    val live = base.add(2)
    for (change in listOf(Change(1, 2, "xx"), Change(0, 5, "axxha"))) {
      val input = base.type(change, at = now) { select(3, 1) }
      val expected = live.type(Change(1, 1, "xx"), Change(4, 1, ""), at = now)
      assertEquals("axx\nha", expected.edited.text.value)
      assertEquals(expected.edited, live.merge(input))
    }
    assertEquals(live.type(Change(1, 1, ""), Change(2, 1, "")).edited,
      live.merge(base.type(Change(1, 2, ""))))
  }

  @Test fun identicalLettersKeepTheExactCaretAndChosenStyleOnEitherSide() {
    val page = base.copy(text = PageText("aaaa", anchors = listOf(TextAnchor(0, 4, old))))
    val live = page.add(2)
    for (caret in 0..4) {
      fun NotePage.insert(i: Int) = type(Change(i, 0, "a"), at = now) { select(i); toggleBold() }
      val toward = if (caret < 2) caret else caret + 1
      assertEquals("caret $caret", live.insert(toward).edited, live.merge(page.insert(caret)))
    }
    assertSame(live.text, live.merge(page.type(Change(0, 4, "aaaa"), at = now)).text)
  }

  @Test fun growingAndShrinkingInReverseOrderKeepBothPhotosAndExistingBlocks() {
    val page = base.copy(text = PageText("a\n\n\nbcd", listOf(TextSpan(4, 6, italic)), listOf(TextAnchor(4, 6, old)),
      paragraphs = listOf(ParagraphSpan(0, ParagraphStyle(quote = true)),
        ParagraphSpan(4, ParagraphStyle(list = ParagraphList.NUMBERED), numberStart = 7)),
      figures = listOf(TextFigure(1, 90, "old"), TextFigure(3, 60)),
      tables = listOf(TextTable("table", 2, listOf(listOf("cella"))))), images = listOf(photo.copy(id = "old")))
    val live = page.add(5, "right").add(2, "left")
    val input = page.type(Change(6, 1, ""), Change(0, 1, "📝A"), at = now) { select(7, 0) }
    val expected = live.type(Change(8, 1, ""), Change(0, 1, "📝A"), at = now)
    assertEquals(expected.edited, live.merge(input))
  }

  @Test fun adjacentChangesOnEitherSideRemainDistinctEvenWithEqualFinalLengths() {
    val live = base.add(2).add(2, "another")
    val input = base.type(Change(2, 2, "y"), Change(1, 1, "XX"), at = now)
    val expected = live.type(Change(4, 2, "y"), Change(1, 1, "XX"), at = now)
    assertEquals("aXX\n\nya", expected.edited.text.value)
    assertEquals(expected.edited, live.merge(input))
  }

  @Test fun anArtificialSuffixAtThePhotoDoesNotKeepAReplacedLetter() {
    // The final 'l' coincides with the left fragment "al", but not with the end of "alpha".
    val live = base.add(2)
    val actual = live.merge(base.type(Change(0, 5, "Xl"), at = now))
    assertEquals("Xl\n", actual.text.value)
    assertEquals(listOf(TextAnchor(0, 2, now)), actual.text.anchors)
    assertEquals(listOf(TextSpan(2, 3, italic)), actual.text.spans)
  }

  @Test fun unchangedStringCanStillMoveTheRecordedLetterAndThePhoto() {
    val page = base.copy(text = PageText("aaaa", listOf(TextSpan(1, 2, italic)), listOf(TextAnchor(1, 2, old))))
    val live = page.add(2)
    val input = page.type(Change(0, 1, ""), Change(3, 0, "a"), at = now)
    val expected = live.type(Change(0, 1, ""), Change(4, 0, "a"), at = now)
    assertEquals(page.text.value, input.edited.text.value)
    assertEquals(expected.edited, live.merge(input))
  }

  @Test fun restoredLinksAreNotReplacedByObsoleteOnesAndFreshTimesAreClipped() {
    val live = base.copy(text = PageText("alpha", listOf(TextSpan(2, 4, TextStyle(bold = true))),
      listOf(TextAnchor(2, 4, AudioAnchor("part", 300))))).add(3)
    val input = base.type(Change(0, 1, "A"), Change(4, 1, "A"), at = now.copy(endMs = 1100))
    val expected = live.type(Change(0, 1, "A"), Change(5, 1, "A"), at = now.copy(endMs = 1000))
    assertEquals(expected.edited, live.merge(input))
  }

  @Test fun anOrdinaryNewlineOrConcurrentTextChangeIsNotAPhotoOnlyRevision() {
    val input = base.type(Change(0, 1, "A"), Change(4, 1, "A"))
    val inserted = base.add(2)
    val changed = inserted.copy(text = inserted.text.copy(value = "zz\npha"))
    val plain = base.copy(text = PageText("al\npha"))
    for (live in listOf(plain, changed)) {
      val fallback = book(live).applyPageChange(live, base, input.edited)
      assertEquals(fallback, live.merge(input))
    }
  }

  @Test fun aReconfirmedPrefixEndsAtThePhotoBeforeNewTyping() {
    val live = base.add(5)
    val expected = live.type(Change(6, 0, "!"), at = now)
    assertEquals(expected.edited, live.merge(base.type(Change(0, 5, "alpha!"), at = now)))
  }

  @Test fun oneReplacementAcrossSeveralPhotosPreservesTheirOrderAndIdentity() {
    val live = base.add(1, "first").add(4, "second").add(5, "third")
    val expected = live.type(Change(0, 1, "📝"), Change(3, 2, ""), Change(5, 2, ""), at = now)
    val input = base.type(Change(0, 5, "📝"), at = now)
    assertEquals("📝\n\n\n", expected.edited.text.value)
    assertEquals(expected.edited, live.merge(input))
  }

  @Test fun aSingleReplacementWithoutBatchMetadataNeverDuplicatesTheSelection() {
    val live = base.add(2)
    val input = base.type(Change(0, 5, "AlphA"))
    val expected = live.type(Change(0, 2, "AlphA"), Change(6, 3, ""))
    assertEquals(expected.edited, book(live).applyPageChange(live, base, input.edited))
  }

  @Test fun anInterimKeyboardBoundaryCannotPutAPhotoInsideASurrogatePair() {
    val page = base.copy(text = PageText("ab", listOf(TextSpan(0, 1, italic))))
    val live = page.add(1)
    val split = page.type(Change(0, 1, "\uD83D"), Change(1, 1, "\uDE42"), at = now)
    val whole = page.type(Change(0, 2, "🙂"), at = now)
    assertEquals(whole.edited, split.edited)
    assertEquals("🙂\n", live.merge(split).text.value)
    assertEquals(live.merge(whole), live.merge(split))
  }

  @Test fun lateInputUndoAndRedoSurviveReopeningWithBothAssets() = runBlocking {
    val library = folder.newFolder()
    val store = NotebookStore(library)
    val sound = folder.newFile().apply { writeText("synthetic voice") }
    val audio = Asset(NotebookArchive.sha256(sound), sound.length(), "audio/wav")
    val file = folder.newFile().apply { writeText("synthetic image") }
    val image = photo.copy(asset = Asset(NotebookArchive.sha256(file), file.length(), "image/png"))
    val initial = store.save(book(base, audio), mapOf(audio.sha256 to sound))
    val session = NotebookSession(initial, store::save)
    suspend fun reopened(): NotePage {
      assertTrue(withTimeout(5000) { session.flush() })
      val disk = NotebookStore(library)
      val saved = disk.load(session.noteId)
      saved.validate()
      assertEquals(session.state.value.document, saved)
      for (asset in listOf(audio, image.asset)) disk.verifyAsset(session.noteId, asset)
      return saved.pages.single()
    }
    val input = base.type(Change(4, 1, "A"), Change(0, 1, "A"))
    assertTrue(session.addTextPhoto(base.id, image, file, PhotoCursor(base.text.value, 2)))
    val pasted = reopened()
    val expected = pasted.type(Change(5, 1, "A"), Change(0, 1, "A")).edited
    session.editFrom(input.before, input.edited, input.batch)
    assertEquals(expected, reopened())
    session.undo()
    assertEquals(pasted, reopened())
    session.redo()
    assertEquals(expected, reopened())
  }

  @Test fun replacingTheMiddleAndRetypingItsLastLetterCannotRestoreItsTime() {
    for (stamp in listOf(null, now)) {
      val input = base.type(Change(1, 2, "X"), Change(2, 0, "p"), at = stamp)
      assertFalse(input.edited.text.anchors.any { it.audio == old })
      for (at in 1..3) {
        val result = base.add(at).merge(input)
        val links = result.text.anchors
        assertEquals("aXpha", result.text.value.replace("\n", ""))
        assertTrue("photo=$at $links", links.all { it.audio == stamp })
        val covered = links.joinToString("") { result.text.value.substring(it.start, it.end) }
        assertEquals(if (stamp == null) "" else "Xp", covered)
      }
    }
  }

  @Test fun theSecondInsertedLetterInheritsTheTypedStyleEvenWhenThePhotoIsBetweenTheTwo() {
    val input = base.type(Change(0, 3, "X"), Change(1, 0, "Y"))
    assertTrue(input.edited.text.spans.isEmpty())
    for (at in 2..3) {
      val result = base.add(at).merge(input).text
      assertEquals("X\nYha", result.value)
      assertTrue("photo=$at " + result.spans, result.spans.none { 2 in it.start until it.end })
    }
  }

  @Test fun movingTextOfIdenticalLettersStillMovesTheImage() {
    val source = base.copy(text = PageText("aaaa"))
    val input = source.type(Change(0, 1, ""), Change(3, 0, "a"))
    assertEquals(source.text, input.edited.text)
    val result = source.add(2).merge(input).text
    assertEquals("a\naaa", result.value)
    assertEquals(1, result.figures.single().offset)
  }

  @Test fun clippingTheRecordingAtTheSameTimeCannotRestoreADeletedAnchor() {
    val provisional = AudioAnchor("part", 1100)
    val raw = base.copy(text = base.text.copy(anchors = listOf(TextAnchor(1, 3, provisional))))
    val input = raw.type(Change(1, 2, "X"), Change(2, 0, "p"))
    val inserted = raw.add(2)
    val live = inserted.copy(text = inserted.text.copy(anchors = inserted.text.anchors.map {
      it.copy(audio = AudioAnchor("part", 1000))
    }))
    val result = live.merge(input).text
    assertEquals("aX\npha", result.value)
    assertTrue(result.anchors.isEmpty())
  }
}
