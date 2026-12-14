package dev.pampa.pampanotes.core.quaderno.aria

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import org.junit.Assert.*
import org.junit.Test

class AriaContextTest {
  private val ref = NoteRevision("a", 3)
  private val budget = ContextBudget(100, 4, 8_000_000L)
  private val picture = PageImage(asset = Asset("a".repeat(64), 100, "image/png"),
    left = 20f, top = 80f, width = 60f, height = 10f, crop = Crop(.1f, .2f, .7f, .8f), locked = true)
  private val pdf = PdfBackground(Asset("b".repeat(64), 400, "application/pdf"), 7)
  private val mixed = NotePage("sheet", 200f, 300f, text = PageText("a🧪b e\u0301c",
    anchors = listOf(TextAnchor(0, 1, AudioAnchor("part", 200)))),
    images = listOf(picture))
  private val typed = NotePage("body", text = PageText("è solo testo"))
  private val note = NotebookDocument(
    NoteInfo(ref.id, title = "privateTitle", tags = setOf("privateTag")), ref.revision,
    listOf(mixed, typed, NotePage("pdf", 300f, 200f, pdf = pdf)), paginated = true,
    recordings = unreadable(), originals = unreadable(),
  )

  private fun <T> unreadable() = object : AbstractList<T>() {
    override val size: Int get() = error("Unexpected access")
    override fun get(index: Int): T = error("Unexpected access")
  }

  private fun chat(vararg targets: NoteSelection, source: NotebookDocument = note, limit: ContextBudget = budget) =
    AriaContext.chat(mapOf(ref.id to source), targets.toList(), limit) { it == ref }

  private fun shortcut(target: NoteSelection, limit: Int = 100, source: NotebookDocument = note) =
    AriaContext.shortcut(source, target, limit) { it == ref }

  private fun rejected(block: () -> Unit) {
    assertThrows(IllegalArgumentException::class.java, block)
  }

  @Test fun shortcutsReadOnlyTheTypedBodyAndPreserveSelectionOffsets() {
    val safe = note.copy(pages = listOf(mixed.copy(images = unreadable(), strokes = unreadable()), typed))
    val all = shortcut(NoteSelection(ref), source = safe)
    assertEquals(listOf(mixed.text.value, typed.text.value), all.excerpts.map { it.text })
    assertFalse(all.truncated)
    val part = shortcut(NoteSelection(ref, "sheet", TextRange(1, 4)), source = safe).excerpts.single()
    assertEquals(ref, part.note)
    assertEquals("sheet", part.pageId)
    assertEquals("🧪b", part.text)
    assertEquals(1, part.start)
    assertEquals(4, part.end)
    assertTrue(shortcut(NoteSelection(ref, "pdf")).excerpts.isEmpty())
    rejected { shortcut(NoteSelection(ref, "sheet", area = SheetArea(0.0, 0.0, 5.0, 5.0))) }
  }

  @Test fun rangeChecksNeverWidenAShortcutOrSendHalfAGrapheme() {
    for ((start, end) in listOf(-1 to 1, 3 to 2, 1 to 1, 0 to 99, 2 to 4, 0 to 2, 5 to 6)) {
      rejected { shortcut(NoteSelection(ref, "sheet", TextRange(start, end))) }
    }
    rejected { shortcut(NoteSelection(ref, text = TextRange(0, 1))) }
    rejected { shortcut(NoteSelection(ref, "unknown")) }
    rejected { shortcut(NoteSelection(ref), source = note.copy(pages = listOf(typed.copy(text = PageText("x\uD800"))))) }
    for ((limit, expected) in listOf(2 to "a", 3 to "a🧪", 6 to "a🧪b ")) {
      val result = shortcut(NoteSelection(ref, "sheet"), limit)
      assertEquals(expected, result.excerpts.single().text)
      assertEquals(expected.length, result.utf16)
      assertTrue(result.truncated)
    }
    val none = shortcut(NoteSelection(ref), 0)
    assertTrue(none.excerpts.isEmpty() && none.truncated)
  }

  @Test fun longBodyKeepsUtf16OffsetsAndNeverFillsGapsBetweenSelections() {
    val prefix = "🧪 ".repeat(50_000)
    val body = prefix + "عرب privato e\u0301🧪"
    val source = note.copy(pages = listOf(typed.copy(text = PageText(body))))
    val start = NoteSelection(ref, typed.id, TextRange(prefix.length, prefix.length + 3))
    val end = NoteSelection(ref, typed.id, TextRange(body.length - 4, body.length))
    val result = chat(end, start, source = source, limit = budget.copy(maxUtf16 = 6)).typed
    assertEquals(listOf("عرب", "e\u0301"), result.excerpts.map { it.text })
    assertEquals(listOf(prefix.length, body.length - 4), result.excerpts.map { it.start })
    assertTrue(result.truncated)
    assertEquals(5, result.utf16)
  }

  @Test fun deniedMissingAmbiguousStaleAndUnfinishedSourcesFailClosed() {
    val target = NoteSelection(ref)
    val blocked = note.copy(pages = unreadable())
    rejected { AriaContext.shortcut(blocked, target, 50) { false } }
    rejected { AriaContext.chat(mapOf("a" to blocked), listOf(target), budget) { false } }
    rejected { AriaContext.chat(emptyMap(), listOf(target), budget) { true } }
    rejected { chat() }
    rejected { chat(NoteSelection(ref, "absent")) }
    rejected { chat(target, source = note.copy(pages = listOf(mixed, mixed))) }
    for (invalid in listOf(blocked.copy(revision = 4), blocked.copy(info = NoteInfo("b")),
      blocked.copy(draft = CaptureDraft()), blocked.copy(info = blocked.info.copy(trashedAt = 1)))) {
      rejected { shortcut(target, source = invalid) }
      rejected { chat(target, source = invalid) }
    }
    rejected { AriaContext.shortcut(blocked.copy(revision = 0), NoteSelection(NoteRevision("a", 0)), 1) { true } }
  }

  @Test fun chatUsesTheNarrowSelectionAndDoesNotInspectUnselectedPagesOrSessions() {
    val full = NoteSelection(ref)
    val page = NoteSelection(ref, "sheet")
    val text = page.copy(text = TextRange(1, 4))
    val result = chat(full, page, text, text, page.copy(text = TextRange(3, 5)))
    assertEquals("🧪b ", result.typed.excerpts.single().text)
    assertTrue(result.images.isEmpty())
    val area = SheetArea(20.0, 80.0, 50.0, 90.0)
    val crop = page.copy(area = area)
    val view = chat(full, crop, crop)
    assertTrue(view.typed.excerpts.isEmpty())
    assertEquals(listOf(LightRegion(ref, "sheet", area)), view.images)
    assertEquals(300L, view.pixels)
    val both = chat(crop.copy(text = text.text))
    assertEquals("🧪b", both.typed.excerpts.single().text)
    assertEquals(view.images, both.images)
    assertTrue(chat(NoteSelection(ref, "body")).images.isEmpty())
    val complete = chat(full, full)
    assertEquals(listOf("sheet", "body"), complete.typed.excerpts.map { it.pageId })
    assertEquals(listOf("sheet", "pdf"), complete.images.map { it.pageId })
    assertEquals(SheetArea(0.0, 0.0, 300.0, 200.0), complete.images.last().area)
    assertEquals(120_000L, complete.pixels)
  }

  @Test fun budgetsAndDeduplicationCoverAllAndOnlyTheChosenNotes() {
    val other = NoteRevision("b", 3)
    val docs = mapOf("a" to note, "b" to note.copy(info = NoteInfo("b")), "c" to note.copy(pages = unreadable()))
    val selected = listOf(NoteSelection(other, "sheet"), NoteSelection(ref, "sheet"), NoteSelection(ref, "sheet"))
    fun build(limit: ContextBudget) = AriaContext.chat(docs, selected, limit) { it in setOf(ref, other) }
    val both = build(budget)
    assertEquals(listOf(other, ref), both.images.map { it.note })
    assertEquals(listOf(other, ref), both.typed.excerpts.map { it.note })
    assertEquals(0, both.omittedImages)
    for (limit in listOf(ContextBudget(10, 1, Long.MAX_VALUE), ContextBudget(10, 3, 119_999L))) {
      val result = build(limit)
      assertEquals(listOf(mixed.text.value, "a"), result.typed.excerpts.map { it.text })
      assertTrue(result.typed.truncated)
      assertEquals(9, result.typed.utf16)
      assertEquals(other, result.images.single().note)
      assertEquals(60_000L, result.pixels)
      assertEquals(1, result.omittedImages)
    }
    val zero = build(ContextBudget(0, 0, 0L))
    assertTrue(zero.typed.truncated && zero.images.isEmpty())
    assertEquals(2, zero.omittedImages)
    rejected { AriaContext.chat(docs, selected, budget) { it == other } }
    rejected { build(ContextBudget(1, -1, 1L)) }
    rejected { build(ContextBudget(1, 1, -1L)) }
    rejected { build(ContextBudget(-1, 1, 1L)) }
  }

  private fun ink(x: Float, y: Float, toX: Float = x, toY: Float = y) =
    PenStroke(points = InkPoints.Builder().apply { add(x, y, 0); add(toX, toY, 1) }.build())

  @Test fun areaUsesSheetCoordinatesRotatedImagesAndSegmentsThatCrossIt() {
    val page = mixed.copy(images = listOf(picture.copy(rotation = 90f)),
      strokes = listOf(ink(100f, 100f, 200f, 200f), ink(5f, 5f).copy(color = 0)))
    fun regions(area: SheetArea) = chat(NoteSelection(ref, "sheet", area = area),
      source = note.copy(pages = listOf(page))).images
    val rotated = SheetArea(49.0, 60.0, 51.0, 62.0)
    assertEquals(rotated, regions(rotated).single().area)
    assertTrue(regions(SheetArea(20.0, 80.0, 30.0, 85.0)).isEmpty())
    assertTrue(regions(SheetArea(0.0, 0.0, 10.0, 10.0)).isEmpty())
    assertTrue(regions(SheetArea(100.0, 160.0, 110.0, 180.0)).isEmpty())
    val crossing = SheetArea(150.0, 150.0, 151.1, 154.1)
    assertEquals(crossing, regions(crossing).single().area)
    assertEquals(10L, chat(NoteSelection(ref, "sheet", area = crossing),
      source = note.copy(pages = listOf(page))).pixels)
    for (x in listOf(-1.0, 200.0, Double.NaN, Double.POSITIVE_INFINITY)) {
      rejected { regions(SheetArea(x, 0.0, 200.0, 300.0)) }
    }
    rejected { regions(SheetArea(0.0, 0.0, 200.0, 301.0)) }
    rejected { regions(SheetArea(0.0, 12.0, 20.0, 12.0)) }
    rejected { chat(NoteSelection(ref, area = rotated)) }
  }

  @Test fun sparseContinuousPaperSplitsOnlyVisibleGraphicsWithMarginsAndAClippedTail() {
    val page = NotePage("long", 420f, 9_999_999f, strokes = listOf(
      ink(100f, 590f, 100f, 600f), ink(-50f, 2000f), ink(20f, 9_999_998f)))
    val source = note.copy(paginated = false, pages = listOf(page))
    val target = NoteSelection(ref, "long")
    val areas = chat(target, source = source).images.map { it.area }
    assertEquals(3, areas.size)
    assertEquals(0.0, areas.first().top, 0.0)
    assertTrue(areas.first().bottom > 600 && areas[1].top < 590)
    assertTrue(areas.all { it.right == 420.0 && it.bottom - it.top < 700.0 })
    assertEquals(9_999_999.0, areas.last().bottom, 0.0)
    val limited = chat(target, source = source, limit = budget.copy(maxImages = 1))
    assertEquals(1, limited.images.size)
    assertEquals(2, limited.omittedImages)
    val tail = SheetArea(5.0, 9_999_995.0, 25.0, 9_999_999.0)
    assertEquals(tail, chat(target.copy(area = tail), source = source).images.single().area)
    val large = note.copy(pages = listOf(NotePage("huge", 100_000f, 10_000_000f, pdf = pdf)))
    assertEquals(1, chat(NoteSelection(ref), source = large, limit = budget.copy(maxPixels = Int.MAX_VALUE.toLong())).omittedImages)
  }

  @Test fun aDiagonalImageOnlySelectsStripsWhereItActuallyCrossesTheChosenArea() {
    val diagonal = picture.copy(left = -450f, top = 995f, width = 1000f, rotation = 45f)
    val page = NotePage("long", 100f, 2000f, images = listOf(diagonal))
    val source = note.copy(paginated = false, pages = listOf(page))
    val crop = NoteSelection(ref, page.id, area = SheetArea(45.0, 0.0, 55.0, 2000.0))
    val result = chat(crop, source = source)
    assertEquals(2, result.images.size)
    assertEquals(0, result.omittedImages)
    assertTrue(result.images.all { it.area.left == 45.0 && it.area.right == 55.0 })
  }

  private val window = TranscriptWindow(ref, "session", "current", AudioAnchor("part", 100, 400))
  private val active = RecordingVersion("current", "NO qui RISERVATO ora MAI", "privateModel", listOf(
    TextAnchor(0, 2, AudioAnchor("part", 50, 150)),
    TextAnchor(3, 6, AudioAnchor("part", 100, 200)),
    TextAnchor(7, 16, AudioAnchor("other", 200, 300)),
    TextAnchor(17, 20, AudioAnchor("part", 300, 400)),
    TextAnchor(21, 24, AudioAnchor("part", 400, 500)),
  ))
  private val audio = Asset("c".repeat(64), 100, "audio/wav")
  private val session = Recording("session", "privateTitle", listOf(
    RecordingPart("part", audio, 120_000L), RecordingPart("other", audio, 500L)),
    listOf(RecordingVersion("old", "solo nella storia", "privateModel"), active), active.id)
  private val recorded = note.copy(recordings = listOf(session),
    originals = listOf(Asset("d".repeat(64), 100, "application/sdocx")))

  @Test fun twoZonesThenAnotherRevisionThenAnExplicitVoiceQuestion() {
    recorded.validate()
    val first = chat(NoteSelection(ref, "sheet"), NoteSelection(ref, "pdf"), source = recorded)
    assertEquals(2, first.images.size)
    assertEquals(mixed.text.value, first.typed.excerpts.single().text)
    assertEquals(mixed.text.value, shortcut(NoteSelection(ref, "sheet"), source = recorded).excerpts.single().text)
    val edited = mixed.copy(text = PageText("Aggiornato"), strokes = listOf(ink(10f, 20f)))
    val changed = recorded.copy(revision = 4, pages = listOf(edited) + recorded.pages.drop(1))
    changed.validate()
    val latest = NoteRevision("a", 4)
    rejected { chat(NoteSelection(ref, "sheet"), source = changed) }
    val next = AriaContext.chat(mapOf("a" to changed), listOf(NoteSelection(latest, "sheet")), budget) { it == latest }
    assertEquals(latest, next.images.single().note)
    assertNotEquals(first.images.first(), next.images.single())
    assertEquals("Aggiornato", next.typed.excerpts.single().text)
    val request = window.copy(note = latest)
    val spoken = AriaContext.transcript(changed, request, 20) { it == request }
    assertEquals(request, spoken.window)
    assertEquals(listOf("qui", "ora"), spoken.excerpts.map { it.text })
    assertEquals(listOf(3, 17), spoken.excerpts.map { it.anchor.start })
    assertEquals(6, spoken.utf16)
    assertFalse(spoken.truncated)
  }

  @Test fun voiceRequiresSpecificPermissionAndOnlyAnchoredCurrentWordsInsideAShortWindow() {
    rejected { AriaContext.transcript(note, window, 10) { false } }
    fun read(request: TranscriptWindow = window, source: NotebookDocument = recorded, max: Int = 20) =
      AriaContext.transcript(source, request, max) { it == request }
    rejected { read(window.copy(versionId = "old")) }
    rejected { read(window.copy(recordingId = "otherSession")) }
    rejected { read(source = note.copy(revision = 4)) }
    rejected { read(source = note.copy(draft = CaptureDraft())) }
    rejected { read(source = note.copy(info = note.info.copy(trashedAt = 1))) }
    rejected { read(max = -1) }
    for (invalid in listOf(AudioAnchor("absent", 1, 2), AudioAnchor("part", -1, 1), AudioAnchor("part", 2, 1),
      AudioAnchor("part", 1, 1), AudioAnchor("part", 0, 60_000), AudioAnchor("part", 120_000, 120_001))) {
      rejected { read(window.copy(interval = invalid)) }
    }
    val limited = read(max = 5)
    assertTrue(limited.truncated)
    assertEquals("qui", limited.excerpts.single().text)
    assertTrue(read(window.copy(interval = AudioAnchor("part", 210, 250))).excerpts.isEmpty())
    val untimed = session.copy(versions = listOf(active.copy(anchors = emptyList())))
    assertTrue(read(source = recorded.copy(recordings = listOf(untimed))).excerpts.isEmpty())
    val overlap = TextAnchor(2, 5, AudioAnchor("other", 100, 200))
    val ambiguous = session.copy(versions = listOf(active.copy(anchors = active.anchors + overlap)))
    rejected { read(source = recorded.copy(recordings = listOf(ambiguous))) }
  }

  @Test fun onlyAvailablePicturesUseTheSharedBudgetAndRepeatedAreasCountOnce() {
    val pen = PenStroke(points = InkPoints.Builder().apply { add(100f, 100f, 0) }.build())
    val ink = NotePage(width = 420f, height = 900f, strokes = listOf(pen))
    val absent = note.copy(pages = listOf(note.pages.last(), ink), missingMedia = setOf(pdf.asset.sha256))
    val result = chat(NoteSelection(ref), source = absent, limit = budget.copy(maxImages = 1))
    assertEquals(ink.id, result.images.single().pageId)
    assertEquals(1, result.unavailableImages)
    val strip = note.copy(pages = listOf(ink), paginated = false)
    val overlap = chat(NoteSelection(ref, ink.id, area = SheetArea(0.0, 0.0, 420.0, 700.0)),
      NoteSelection(ref, ink.id, area = SheetArea(0.0, 0.0, 420.0, 900.0)),
      source = strip, limit = budget.copy(maxImages = 1))
    assertEquals(1, overlap.images.size)
    assertEquals(0, overlap.omittedImages)
  }

  @Test fun anObjectSelectionExcludesEverythingElseEvenWhenBoundsOverlap() {
    val first = ink(30f, 35f, 180f, 120f)
    val neighbor = ink(62f, 60f, 115f, 95f)
    val page = NotePage(text = PageText("Not selected"), strokes = listOf(first, neighbor),
      pdf = PdfBackground(Asset("a".repeat(64), 100L, "application/pdf"), 1))
    val source = NotebookDocument(revision = 1, pages = listOf(page))
    val address = NoteRevision(source.info.id, 1)
    val selection = NoteSelection(address, page.id, area = SheetArea(10.0, 10.0, 190.0, 145.0),
      objects = setOf(first.id))
    val selected = AriaContext.chat(mapOf(address.id to source), listOf(selection), budget) { true }
    assertTrue(selected.typed.excerpts.isEmpty())
    val image = selected.images.single()
    assertEquals(setOf(first.id), image.objects)
    val display = page.onlyObjects(image.objects)
    assertEquals(listOf(first), display.strokes)
    assertEquals("", display.text.value)
    assertNull(display.pdf)
    assertThrows(IllegalArgumentException::class.java) {
      AriaContext.chat(mapOf(address.id to source), listOf(selection.copy(objects = setOf("missing"))), budget) { true }
    }
  }

  @Test fun tapeIsVisibleEvenIfTheImportedAlphaWasZero() {
    val page = mixed.copy(images = emptyList(),
      strokes = listOf(ink(5f, 5f).copy(brush = dev.pampa.pampanotes.core.quaderno.model.Brush.TAPE, color = 0)))
    val area = SheetArea(0.0, 0.0, 10.0, 10.0)
    val context = chat(NoteSelection(ref, "sheet", area = area), source = note.copy(pages = listOf(page)))
    assertEquals(area, context.images.single().area)
  }

  @Test fun anAreaContainingOnlyAnUprightSquareCornerStillShowsTheAnswerCover() {
    val tape = ink(100f, 100f, 200f, 200f).copy(width = 80f,
      brush = dev.pampa.pampanotes.core.quaderno.model.Brush.TAPE)
    val page = mixed.copy(strokes = listOf(tape), images = emptyList())
    // Corner inside the upright square [60..140]^2 yet strictly outside the radial disk r=40 (dist ~45.25 > 40).
    val cornerArea = SheetArea(61.0, 61.0, 68.0, 68.0)
    val context = chat(NoteSelection(ref, "sheet", area = cornerArea), source = note.copy(pages = listOf(page)))
    assertEquals(cornerArea, context.images.single().area)
    // The old rotated 45° cap tip (x <= 58) is outside the upright square and produces no cover image.
    val rotatedTip = SheetArea(44.0, 92.0, 58.0, 108.0)
    val outside = chat(NoteSelection(ref, "sheet", area = rotatedTip), source = note.copy(pages = listOf(page)))
    assertTrue(outside.images.isEmpty())
  }
}
