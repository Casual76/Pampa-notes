package dev.pampa.pampanotes.core.quaderno.editing

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class BulkReplacementTest {
  @get:Rule val folder: TemporaryFolder = TemporaryFolder.builder().assureDeletion().build()
  private val table = TextTable("t", 4, listOf(listOf("570", "nm")))
  private val page = NotePage(text = PageText("sole\nluce", tables = listOf(table)))
  private val figure = page.copy(id = "f", text = PageText(page.text.value, figures = listOf(TextFigure(4, 125))))

  @Test fun replacingAWordCannotRemoveATableHiddenBySpaceFolding() = runBlocking {
    val directory = folder.newFolder()
    val store = NotebookStore(directory)
    val note = store.save(NotebookDocument(pages = listOf(page)))
    val session = NotebookSession(note, store::save)
    val hits = note.findTyped("sole luce").matches
    assertEquals(1, hits.size)
    val changed = session.replaceTyped(hits, "stella")
    assertTrue(session.flush())
    assertTrue(session.finishIfSaved(session.state.value.document.revision))
    assertEquals(page, NotebookStore(directory).load(note.info.id).pages.single())
    assertFalse(changed)
  }

  @Test fun aPhraseAcrossABlockRemainsVisibleButCannotBeReplacedInBulk() = runBlocking {
    val plain = NotePage(text = PageText("Sole  luce"))
    val note = NotebookDocument(pages = listOf(plain, page, figure), paginated = true)
    val hits = note.findTyped("sole luce").matches
    assertEquals(listOf(plain.id, page.id, figure.id), hits.map { it.pageId })
    assertEquals(2, note.findTyped("sole\nluce").matches.size)
    val session = NotebookSession(note) { item, _ -> item }
    assertFalse(session.replaceTyped(hits, "stella"))
    assertEquals(note.pages, session.state.value.document.pages)
    assertFalse(session.state.value.canUndo)
    assertTrue(session.replaceTyped(listOf(hits.first()), "stella"))
    assertEquals("stella", session.state.value.document.pages.first().text.value)
    assertTrue(session.flush())
    assertTrue(session.finishIfSaved(session.state.value.document.revision))
  }

  @Test fun replacingTheWordsBesideABlockPreservesItsCellsAndPosition() = runBlocking {
    val original = page.copy(text = PageText("sole\nsole\nsole", figures = listOf(TextFigure(9, 125)), tables = listOf(table)))
    val note = NotebookDocument(pages = listOf(original))
    val session = NotebookSession(note) { item, _ -> item }
    assertTrue(session.replaceTyped(note.findTyped("sole").matches, "stella"))
    val changed = session.state.value.page.text
    assertEquals("stella\nstella\nstella", changed.value)
    assertEquals(listOf(table.copy(offset = 6)), changed.tables)
    assertEquals(listOf(TextFigure(13, 125)), changed.figures)
    session.undo()
    assertEquals(original, session.state.value.page)
    assertFalse(session.state.value.canUndo)
    assertTrue(session.flush())
    assertTrue(session.finishIfSaved(session.state.value.document.revision))
  }

  @Test fun aStaleOrPartialCharacterRangeCannotChangeOtherPages() = runBlocking {
    for (before in listOf(page, figure, NotePage(text = PageText("a🙂\uFE0Fb")))) {
      val first = NotePage(text = PageText("luce"))
      val note = NotebookDocument(paginated = true, pages = listOf(first, before))
      val session = NotebookSession(note) { item, _ -> item }
      val hits = listOf(first.textMatchAt(0, 0, 4)!!, before.textMatchAt(1, 1, before.text.value.lastIndex - 1)!!)
      assertFalse(session.replaceTyped(hits, "stella"))
      assertEquals(note.pages, session.state.value.document.pages)
      assertFalse(session.state.value.canUndo)
      assertTrue(session.finishIfSaved(session.state.value.document.revision))
    }
  }

  @Test fun anIndicConjunctCannotBeCutByALiteralOrAStaleHit() = runBlocking {
    for ((word, term) in listOf(
      "क्ष" to "ष", "शक्ति" to "ति", "ক্ক" to "ক", "ક્ય" to "ય", "ക്ക" to "ക",
      "क्\u200Dष" to "ष", "क\u093c्\u093cष" to "ष",
    )) {
      val source = NotePage(text = PageText("$word $word"))
      val note = NotebookDocument(pages = listOf(source))
      assertTrue(word, note.findTyped(term).matches.isEmpty())
      assertEquals(word, 2, note.findTyped(word).matches.size)
      val session = NotebookSession(note) { item, _ -> item }
      val at = word.lastIndexOf(term)
      assertFalse(word, session.replaceTyped(listOf(source.textMatchAt(0, at, at + term.length)!!), "X"))
      assertFalse(session.state.value.canUndo)
      assertTrue(session.finishIfSaved(session.state.value.document.revision))
    }
    val separate = NotebookDocument(pages = listOf(NotePage(text = PageText("क्\u200Cष ष"))))
    assertEquals(2, separate.findTyped("ष").matches.size)
  }

  @Test fun oldPlatformMatchesStillKeepEmojiTogetherAndRespectTheNextWord() {
    // Feed the individual matches returned by the regular expression on Android 8 and 11.
    fun joined(text: String, start: Int, at: Int) =
      dev.pampa.pampanotes.core.quaderno.search.EmojiSequence.continues(text, start, at)
    for (emoji in listOf("👩‍🔬", "👩🏿‍🔬", "👨‍❤️‍💋‍👨", "👩‍👩‍👧‍👦", "🇮🇹", "👍🏻")) {
      val source = "a " + emoji + " b"
      var i = 2
      while (i < 2 + emoji.length) {
        i += Character.charCount(source.codePointAt(i))
        if (source.codePointAt(i) == 0xFE0F) i++ // variation selector already grouped
        assertEquals(emoji + " @" + i, i < emoji.length + 2, joined(source, 2, i))
      }
    }
    assertFalse(joined("🇮🇹🇫🇷", 0, 4))
    assertTrue(joined("🇮🇹🇫🇷", 4, 6))
    assertFalse(joined("x‍casa", 0, 2))
    assertFalse(joined("x‍🚀", 0, 2))
    assertFalse(joined("👍‍y", 0, 3))
    assertFalse(joined("\n‍casa", 0, 1))
  }

  @Test fun expansionOfOneLigatureNeverCreatesOverlappingReplacements() {
    val note = NotebookDocument(pages = listOf(NotePage(text = PageText("fﬀf"))))
    val hit = note.findTyped("ff").matches.single()
    assertEquals(0, hit.start)
    assertEquals(2, hit.end)
  }

  @Test fun aWordChangeThatWouldOverflowTheArchiveLeavesAllPagesIntact() = runBlocking {
    val root = folder.newFolder()
    val store = NotebookStore(root)
    val file = folder.newFile().apply { writeBytes(ByteArray(120)) }
    val asset = Asset(dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive.sha256(file), file.length(), "audio/wav")
    val part = RecordingPart("part", asset, durationMs = 3_000)
    val other = NotePage(text = PageText("luce"))
    val value = " luce".repeat(499)
    val times = List(500) { TextAnchor(0, value.length, AudioAnchor("part", it.toLong())) }
    val crowded = NotePage(text = PageText(value, anchors = times))
    val note = store.save(NotebookDocument(paginated = true, pages = listOf(other, crowded),
      recordings = listOf(Recording("recording", parts = listOf(part)))), mapOf(asset.sha256 to file))
    val session = NotebookSession(note, store::save)
    val hits = note.findTyped("luce").matches
    assertEquals(500, hits.size)
    assertEquals(NotebookSession.Replacement.TOO_LARGE, session.replaceTypedResult(hits, "stella"))
    assertFalse(session.state.value.canUndo)
    assertEquals(note.pages, session.state.value.document.pages)
    assertTrue(session.finishIfSaved(note.revision))
    assertEquals(note, NotebookStore(root).load(note.info.id))
  }

  @Test fun changingTheNoteOrClosingThePanelCannotApplyALateReplacement() = runBlocking {
    for (cancel in listOf(false, true)) {
      val reading = java.util.concurrent.CountDownLatch(1)
      val resume = java.util.concurrent.CountDownLatch(1)
      val pause = java.util.concurrent.atomic.AtomicBoolean()
      val owner = Thread.currentThread()
      val styles = object : AbstractList<TextSpan>() {
        override val size = 1
        override fun get(index: Int): TextSpan {
          require(index == 0)
          if (Thread.currentThread() !== owner && pause.compareAndSet(true, false)) {
            reading.countDown()
            check(resume.await(15, java.util.concurrent.TimeUnit.SECONDS))
          }
          return TextSpan(0, 4, TextStyle(bold = true))
        }
      }
      val page = NotePage(text = PageText("luce luce", spans = styles))
      val note = NotebookDocument(pages = listOf(page))
      val session = NotebookSession(note) { item, _ -> item }
      val hits = note.findTyped("luce").matches
      pause.set(true)
      val result = async(start = CoroutineStart.UNDISPATCHED) { session.replaceTypedResult(hits, "stella") }
      try {
        assertTrue("No background preparation", reading.await(10, java.util.concurrent.TimeUnit.SECONDS))
        if (cancel) result.cancel() else session.edit(page.copy(text = PageText("edited")))
      } finally { resume.countDown() }
      if (cancel) {
        result.join()
        assertTrue(result.isCancelled)
        assertFalse(session.state.value.canUndo)
        assertEquals(page, session.state.value.page)
      } else {
        assertEquals(NotebookSession.Replacement.STALE, result.await())
        assertEquals("edited", session.state.value.page.text.value)
        session.undo()
        assertEquals(page, session.state.value.page)
        assertFalse(session.state.value.canUndo)
      }
      assertTrue(session.flush())
      assertTrue(session.finishIfSaved(session.state.value.document.revision))
    }
  }

  @Test fun manyParagraphsCanExceedTheSameLimitWithoutAudio() = runBlocking {
    val store = NotebookStore(folder.newFolder())
    val paragraph = ParagraphSpan(0, ParagraphStyle(ParagraphAlignment.CENTER, indent = 3,
      list = ParagraphList.BULLET, lineSpacing = 150, quote = true))
    val words = PageText("luce ".repeat(500), paragraphs = listOf(paragraph))
    val note = store.save(NotebookDocument(pages = listOf(NotePage(text = words))))
    val session = NotebookSession(note, store::save)
    val hits = note.findTyped("luce").matches
    assertEquals(NotebookSession.Replacement.TOO_LARGE, session.replaceTypedResult(hits, "\n".repeat(512)))
    assertFalse(session.state.value.canUndo)
    assertTrue(session.finishIfSaved(note.revision))
    assertEquals(note, store.load(note.info.id))
  }

  @Test fun accountForTheActualIdentifierAndTimeLengthsOfEachFragment() = runBlocking {
    for (count in listOf(100, 130, 132)) {
      val root = folder.newFolder()
      val store = NotebookStore(root)
      val file = folder.newFile().apply { writeBytes(ByteArray(120)) }
      val asset = Asset(dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive.sha256(file), file.length(), "audio/wav")
      val part = RecordingPart("x".repeat(128), asset, durationMs = Long.MAX_VALUE)
      val value = " luce".repeat(500)
      val times = List(count) { TextAnchor(0, value.length, AudioAnchor(part.id, Long.MAX_VALUE - it)) }
      val crowded = NotePage(text = PageText(value, anchors = times))
      // Even the page with no matches shares the same metadata budget.
      val other = NotePage(text = PageText("a".repeat(1_800_000)))
      val note = store.save(NotebookDocument(paginated = true, pages = listOf(crowded, other),
        recordings = listOf(Recording("recording", parts = listOf(part)))), mapOf(asset.sha256 to file))
      val session = NotebookSession(note, store::save)
      val hits = note.findTyped("luce").matches
      val result = session.replaceTypedResult(hits, "stella")
      try {
        if (count == 100) {
          assertEquals(NotebookSession.Replacement.APPLIED, result)
          assertTrue(session.flush())
          val saved = NotebookStore(root).load(note.info.id)
          assertEquals(50_000, saved.pages.first().text.anchors.size)
          assertEquals(other, saved.pages.last())
        } else {
          assertEquals("anchors=" + count, NotebookSession.Replacement.TOO_LARGE, result)
          assertFalse(session.state.value.canUndo)
          assertEquals(note, NotebookStore(root).load(note.info.id))
        }
        assertTrue(session.finishIfSaved(session.state.value.document.revision))
      } finally { session.releaseInk() }
    }
  }
}
