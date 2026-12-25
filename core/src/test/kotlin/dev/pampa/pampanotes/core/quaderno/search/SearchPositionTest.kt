package dev.pampa.pampanotes.core.quaderno.search

import dev.pampa.pampanotes.core.quaderno.editing.textMatchAt
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.text.TextJoint
import dev.pampa.pampanotes.core.quaderno.text.withTextJoint
import dev.pampa.pampanotes.core.quaderno.text.wordsOfPage
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SearchPositionTest {
  @get:Rule val folder: TemporaryFolder = TemporaryFolder.builder().assureDeletion().build()
  private val base = NotebookDocument(info = NoteInfo(id = "n", createdAt = 1), revision = 1)
  private fun hit(doc: NotebookDocument, query: String): SearchHit {
    doc.validate()
    val dir = folder.newFolder()
    fun NotebookSearchIndex.first(): SearchHit {
      val response = search(query)
      assertFalse(response.incomplete)
      return (response.noteHits + response.transcriptHits).single()
    }
    val hot = NotebookSearchIndex(dir).use { it.upsert(doc); it.first() }
    val cold = NotebookSearchIndex(dir).use { it.first() }
    val archived = NotebookSearchIndex(dir, maxResidentBytes = 0).use { it.first() }
    assertEquals(hot, cold)
    assertEquals(hot, archived)
    return cold
  }
  private fun table(body: String, vararg cells: List<String>): NotebookDocument {
    val t = TextTable("table", body.length, cells.toList())
    return base.copy(pages = listOf(NotePage(id = "p", text = PageText(body + "\n", tables = listOf(t)))))
  }
  private fun voice(title: String, body: String, version: String = "v") = base.copy(recordings = listOf(
    Recording("r", title, emptyList(), listOf(RecordingVersion(version, body, "synth")), version)))

  @Test fun keepsTheOriginalVoiceOffsetsOnTheTwoHundredAndFirstSection() {
    val voice = voice("", "riga\n".repeat(16_000) + "caffe\u0300 lunare")
    val match = hit(voice, "caffe lunare")
    assertEquals(80_000, match.matchStart)
    assertEquals(80_013, match.matchEnd)
  }

  /** Lotto CK · «ING-INF/05» can go to a new line after its hyphen, and the next line can be on the next page. */
  @Test fun aWordCutByTheEndOfAPageIsFoundWhole() {
    fun note(rest: String) = base.copy(paginated = true, pages = listOf(NotePage(id = "a", text = PageText("Corso ING-")),
      NotePage(id = "b", text = PageText(rest)).withTextJoint(TextJoint("a", own = true))!!, NotePage(id = "c", text = PageText("altro"))))
    val doc = note("INF/05 lunedì")
    val match = hit(doc, "ing-inf/05")
    assertEquals(listOf("a", 6, 16), listOf(match.pageId, match.matchStart, match.matchEnd))
    val target = requireNotNull(match.position)
    assertTrue(target.appliesTo(doc))
    assertFalse("the other half has changed", target.appliesTo(note("MAT/05 lunedì")))
    val seen = requireNotNull(doc.textMatchAt(0, target.start, target.end))
    assertEquals(listOf(6, 10, listOf(1 to 6)), listOf(seen.start, seen.end, seen.rests.map { it.index to it.end }))
    // Its second half alone is on the page where it is written.
    for (half in listOf("inf/05", "05", "lunedi")) {
      val there = hit(doc, half)
      assertEquals(half, "b", there.pageId)
      val place = requireNotNull(there.position)
      assertTrue(place.appliesTo(doc))
      assertNotNull(doc.textMatchAt(1, place.start, place.end))
    }
    assertEquals(listOf("a", 6), hit(doc, "ing").let { listOf(it.pageId, it.matchStart) })
    // A space which does not break is still one.
    assertEquals("Corso\u00A0", doc.copy(pages = listOf(doc.pages[0].copy(text = PageText("Corso\u00A0")), doc.pages[1])).wordsOfPage(0))
    // Too long a note is cut short: the letters of the next page go first, and what is written down can be read again.
    val cut = IndexedSegment(SearchFieldKind.TEXT, "Corso ING-INF/05", pageIndex = 0, pageId = "a", part = IndexedPart.Words(10))
    assertEquals(listOf(IndexedPart.Words(10), null, null), listOf(12, 10, 4).map { cut.prefix(it).part })
    // Two pages which are not one text do not make a word.
    val apart = doc.copy(pages = doc.pages.map { it.withTextJoint(null)!! })
    NotebookSearchIndex(folder.newFolder()).use { index -> index.upsert(apart); assertTrue(index.search("ing-inf/05").isEmpty) }
    assertNull(apart.textMatchAt(0, 6, 16))
    // A word as long as pages is cut too: nobody looks for all of it.
    val long = doc.copy(pages = listOf(doc.pages[0], doc.pages[1].copy(text = PageText("x".repeat(5_000)))))
    assertEquals(10 + 256, long.wordsOfPage(0).length)
  }

  @Test fun emptyCellsDoNotMakeTwoDistinctTargetsInterchangeable() {
    val left = hit(table("", listOf("quarzo", "")), "quarzo")
    val right = hit(table("", listOf("", "quarzo")), "quarzo")
    assertNotEquals(left, right)
  }

  @Test fun distinguishesTheTitleOfTheRecordingFromItsCurrentVersion() {
    assertNotEquals(hit(voice("prisma", "altro"), "prisma"), hit(voice("altro", "prisma"), "prisma"))
    assertNotEquals(hit(voice("", "prisma"), "prisma"), hit(voice("", "prisma", "v2"), "prisma"))
  }

  @Test fun resolvesTheActualWordInTheThirdColumnAfterTheFormerQueryLimit() {
    val doc = table("ambra verde", listOf("x".repeat(600), " ", "idea ambra viola"))
    val match = hit(doc, "ambra viola")
    val target = requireNotNull(match.position)
    assertTrue(requireNotNull(match.matchStart) > 512)
    assertEquals(SearchSource.Cell("p", "table", 0, 2), target.source)
    assertEquals(5, target.start)
    assertEquals(16, target.end)
    assertTrue(target.appliesTo(doc))
    assertTrue(target.appliesTo(doc.copy(revision = 2, info = doc.info.copy(pinned = true))))
    assertFalse(target.appliesTo(table("ambra viola", listOf("x".repeat(600), "idea ambra viola", ""))))
    assertFalse(target.appliesTo(table("ambra viola", listOf("x".repeat(600), " ", "idea ambra verde"))))
    assertFalse(target.appliesTo(doc.copy(pages = listOf(doc.pages.single().copy(id = "new")))))
    assertFalse(target.appliesTo(doc.copy(info = doc.info.copy(locked = true))))
    assertFalse(target.appliesTo(doc.copy(info = doc.info.copy(trashedAt = 3))))
  }

  @Test fun exactTablePhraseOutranksReorderedWordsAndAndSearchKeepsItsFirstRealWord() {
    val doc = base.copy(pages = listOf(NotePage(id = "p", text = PageText("\n\n", tables = listOf(
      TextTable("a", 0, listOf(listOf("viola", "ambra"))),
      TextTable("b", 1, listOf(listOf("altro", "ambra viola"))),
    )))))
    val phrase = requireNotNull(hit(doc, "ambra viola").position)
    assertEquals(SearchSource.Cell("p", "b", 0, 1), phrase.source)
    assertTrue(phrase.appliesTo(doc))
    val all = requireNotNull(hit(doc, "ambra altro viola").position)
    assertEquals(SearchSource.Cell("p", "b", 0, 0), all.source)
    assertEquals(5, all.end)
    assertTrue(all.appliesTo(doc))

    val split = requireNotNull(hit(table("", listOf("", "viola"), listOf("ambra", "")), "viola ambra").position)
    assertEquals(SearchSource.Cell("p", "table", 0, 1), split.source)
    assertEquals(5, split.end)
    assertTrue(split.appliesTo(table("", listOf("", "viola"), listOf("ambra", ""))))
  }

  @Test fun keepsTheWinningAndTermWhenItComesFromAnEarlierTable() {
    val doc = base.copy(pages = listOf(NotePage(id = "p", text = PageText("\n\n", tables = listOf(
      TextTable("a", 0, listOf(listOf("viola"))), TextTable("b", 1, listOf(listOf("ambra"))),
    )))))
    val match = hit(doc, "ambra viola")
    assertEquals("viola", match.snippet.text)
    val target = requireNotNull(match.position)
    assertEquals(SearchSource.Cell("p", "a", 0, 0), target.source)
    assertEquals(5, target.end)
    assertTrue(target.appliesTo(doc))
  }

  @Test fun bodyValidationUsesTheSourceRangeIncludingDecompositionAndLongWhitespace() {
    val doc = table("prima caffe\u0300" + " ".repeat(120_000) + "ﬁnale", listOf("caffe finale"))
    val position = requireNotNull(hit(doc, "caffè finale").position)
    assertEquals(SearchSource.Body("p"), position.source)
    assertEquals(6, position.start)
    assertEquals(120_017, position.end)
    assertTrue(position.appliesTo(doc))
    val moved = doc.copy(paginated = true, pages = listOf(NotePage(id = "new")) + doc.pages)
    assertTrue(position.appliesTo(moved))
    assertFalse(position.appliesTo(moved.copy(pages = moved.pages.take(1))))
    assertFalse(position.appliesTo(doc.copy(info = doc.info.copy(id = "other"))))
    val ligature = requireNotNull(hit(doc, "fina").position)
    assertTrue(ligature.appliesTo(doc))
  }

  @Test fun sameTimeInTwoAudioPartsHasTwoDistinctBookmarkIdentities() {
    val parts = listOf("a", "b").map { RecordingPart(it, Asset("a".repeat(64), 1, "audio/mp4"), 5000) }
    val marks = listOf(Bookmark("m1", "inizio", AudioAnchor("a", 1000)), Bookmark("m2", "esempio", AudioAnchor("b", 1000)))
    val rec = Recording(id = "r", parts = parts, bookmarks = marks)
    val doc = base.copy(recordings = listOf(rec))
    val position = requireNotNull(hit(doc, "esempio").position)
    assertEquals(SearchSource.Voice("r", bookmarkId = "m2", partId = "b"), position.source)
    assertTrue(position.appliesTo(doc))
    assertFalse(position.appliesTo(doc.copy(recordings = listOf(rec.copy(bookmarks = marks.take(1))))))
    assertFalse(position.appliesTo(doc.copy(recordings = listOf(rec.copy(bookmarks = listOf(
      marks.last().copy(audio = AudioAnchor("a", 1000)),
    ))))))
  }

  @Test fun voiceTitleReconfirmationAndReplacementOfTheActiveVersionAreDistinct() {
    val doc = voice("ottica", "prisma")
    val title = requireNotNull(hit(doc, "ottica").position)
    assertEquals(SearchSource.Voice("r"), title.source)
    assertTrue(title.appliesTo(doc))
    assertFalse(title.appliesTo(voice("prisma", "ottica")))
    val text = requireNotNull(hit(doc, "prisma").position)
    assertEquals(SearchSource.Voice("r", versionId = "v"), text.source)
    assertTrue(text.appliesTo(doc))
    assertFalse(text.appliesTo(voice("ottica", "prisma", "v2")))
    assertFalse(text.appliesTo(voice("ottica", "plasma")))
  }

  @Test fun changingTheSecondWordInvalidatesBothAPhraseAndAnAllWordsResult() {
    val lines = table("", listOf("ambra"), listOf("viola"))
    val columns = table("", listOf("ambra", "viola"))
    for ((doc, changed) in listOf(
      lines to table("", listOf("ambra"), listOf("verde")),
      columns to table("", listOf("ambra", "verde")),
    )) {
      val position = requireNotNull(hit(doc, "ambra viola").position)
      assertTrue(position.appliesTo(doc))
      assertFalse(position.appliesTo(changed.copy(revision = 2)))
    }
  }

  @Test fun theSeparatorBetweenCellsCannotWinOverTheLiteralText() {
    val doc = table("", listOf("uno", "due · reale"))
    val position = requireNotNull(hit(doc, "·").position)
    assertEquals(SearchSource.Cell("p", "table", 0, 1), position.source)
    assertEquals(4, position.start)
    NotebookSearchIndex(folder.newFolder()).use { index ->
      index.upsert(table("", listOf("uno", "due")))
      assertTrue(index.search("·").isEmpty)
    }
  }
}
