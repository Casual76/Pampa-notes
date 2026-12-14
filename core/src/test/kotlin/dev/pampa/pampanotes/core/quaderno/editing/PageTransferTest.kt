package dev.pampa.pampanotes.core.quaderno.editing

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.ink.InkEdits
import dev.pampa.pampanotes.core.quaderno.storage.*
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PageTransferTest {
  @get:Rule val folder = TemporaryFolder()

  private val timing = AudioAnchor("part", 400, 900)
  private val voice = RecordingPart("part", Asset("c".repeat(64), 100, "audio/wav"), 1000)
  private val ink = PenStroke("ink", Brush.PENCIL, 42, 4f, InkPoints.Builder().apply {
    add(12f, 20f, 3, .7f, .4f, -.3f)
    add(32f, 26f, 42, 1f)
  }.build(), timing)
  private val other = ink.copy(id = "other", audio = null)
  private val photo = PageImage("photo", Asset("a".repeat(64), 24, "image/png"),
    10f, 10f, 24f, 8f, Crop(.1f, 0f, .9f, .5f), rotation = 90f)
  private val locked = photo.copy(id = "locked", locked = true, left = 250f)
  private val source = NotePage(width = 600f, height = 750f, paper = Paper.GRID,
    text = PageText("A🖊", listOf(TextSpan(0, 3, TextStyle(italic = true, fontSize = 21f))),
      listOf(TextAnchor(0, 1, timing)), listOf(ParagraphSpan(0, ParagraphStyle(list = ParagraphList.BULLET)))),
    strokes = listOf(other, ink), images = listOf(locked, photo),
    pdf = PdfBackground(Asset("b".repeat(64), 72, "application/pdf"), 4))
  private val target = NotePage(paper = Paper.RULED, text = PageText("B"),
    strokes = listOf(other.copy(id = "existing")))
  private val book = NotebookDocument(paginated = true, pages = listOf(source, target),
    recordings = listOf(Recording(parts = listOf(voice))))
  private val mixed = setOf(photo.id, ink.id)

  private fun session(note: NotebookDocument = book) = NotebookSession(note) { next, _ ->
    next.validate()
    next.copy(revision = next.revision + 1)
  }

  private suspend fun NotebookSession.saved(): EditingState {
    assertTrue(withTimeout(10_000) { flush() })
    return state.value
  }

  @Test fun duplicateInsertsAfterCurrentPageAndSharesImmutableContentWithoutTiming() = runBlocking {
    val session = session()
    assertTrue(session.duplicatePage(source))
    val result = session.saved()
    val page = result.page
    assertEquals(1, result.index)
    assertSame(source, result.document.pages.first())
    assertSame(target, result.document.pages.last())
    assertEquals(source.copy(id = page.id, text = source.text.copy(anchors = emptyList()),
      strokes = source.strokes.mapIndexed { i, stroke -> stroke.copy(id = page.strokes[i].id, audio = null) },
      images = source.images.mapIndexed { i, image -> image.copy(id = page.images[i].id) }), page)
    assertSame(ink.points, page.strokes.last().points)
    assertSame(photo.asset, page.images.last().asset)
    assertSame(source.pdf, page.pdf)
    assertSame(book.recordings, result.document.recordings)
    session.undo()
    val undone = session.saved()
    assertFalse(undone.canUndo)
    assertSame(source, undone.page)
    assertEquals(book.pages, undone.document.pages)
    session.redo()
    assertSame(page, session.saved().page)
  }

  @Test fun moveUsesTargetIdAfterReorderingAndChangesBothPagesInOneStep() = runBlocking {
    val third = NotePage()
    val session = session(book.copy(pages = listOf(source, target, third)))
    session.movePage(2)
    val before = session.saved()
    assertTrue(session.transferSelection(source, mixed, target.id, copy = false))
    val after = session.saved()
    assertEquals(0, after.index)
    assertEquals(target.copy(strokes = target.strokes + ink, images = listOf(photo)), after.page)
    assertSame(ink, after.page.strokes.last())
    assertSame(photo, after.page.images.single())
    assertSame(third, after.document.pages[1])
    assertEquals(source.copy(strokes = listOf(other), images = listOf(locked)), after.document.pages.last())
    session.undo()
    assertEquals(before.document.pages, session.saved().document.pages)
    assertSame(source, session.state.value.page)
    session.redo()
    assertEquals(after.document.pages, session.saved().document.pages)
    assertSame(after.page, session.state.value.page)
  }

  @Test fun copyAppendsInPageOrderWithNewIdsButKeepsSamplesAndTheOriginalPage() = runBlocking {
    val session = session()
    assertTrue(session.transferSelectionAsync(source, mixed + other.id, target.id, copy = true))
    val state = session.saved()
    assertSame(source, state.document.pages.first())
    val page = state.page
    assertEquals(target.strokes + source.strokes.mapIndexed { i, stroke ->
      stroke.copy(id = page.strokes[i + 1].id, audio = null)
    }, page.strokes)
    assertSame(ink.points, page.strokes.last().points)
    assertEquals(photo.copy(id = page.images.single().id), page.images.single())
    assertSame(target.text, page.text)
    session.undo()
    assertEquals(book.pages, session.saved().document.pages)
    assertFalse(session.state.value.canUndo)
  }

  @Test fun onlyTheSmallestCommonTranslationFitsTheWholeRotatedFrameAndInkRadius() = runBlocking {
    // The rotated photo starts at y=2. The pressure tip extends to (34.5, 28.5).
    val small = target.copy(width = 27.5f, height = 26.5f)
    val session = session(book.copy(pages = listOf(source, small)))
    assertTrue(session.transferSelection(source, mixed, small.id, copy = false))
    val result = session.saved().page
    assertEquals(ink.copy(points = ink.points.translated(-7f, -2f)), result.strokes.last())
    assertEquals(photo.copy(left = 3f, top = 8f), result.images.single())
    val diagonal = photo.copy(left = -15f, top = -6f, rotation = -45f)
    val original = source.copy(images = listOf(diagonal))
    val copy = session(book.copy(pages = listOf(original, small)))
    assertTrue(copy.transferSelection(original, setOf(photo.id), small.id, copy = true))
    val image = copy.saved().page.images.single()
    val radius = 8 * sqrt(2.0)
    assertEquals(radius - 12, image.left.toDouble(), .00001)
    assertEquals(radius - 4, image.top.toDouble(), .00001)
    assertEquals(diagonal.copy(id = image.id, left = image.left, top = image.top), image)
  }

  @Test fun fittingPreservesSubUnitMarginsEvenWhenTheOriginalIsMillionsOfUnitsAway() = runBlocking {
    val dot = ink.copy(width = 1f, points = InkPoints.Builder().apply {
      add(10_000_000f, -10_000_000f, 290, .5f)
    }.build())
    val original = source.copy(strokes = listOf(dot))
    val small = target.copy(width = 1f, height = 1f, strokes = emptyList())
    val session = session(book.copy(pages = listOf(original, small)))
    assertTrue(session.transferSelection(original, setOf(dot.id), small.id, copy = false))
    val expected = InkPoints.Builder().apply { add(.5f, .5f, 290, .5f) }.build()
    assertEquals(dot.copy(points = expected), session.saved().page.strokes.single())
  }

  @Test fun invalidObjectsCannotBeSilentlyRepairedByFittingThem() {
    val invalid = source.copy(images = listOf(photo.copy(left = 100_001f)))
    val session = session(book.copy(pages = listOf(invalid, target)))
    val before = session.state.value
    assertFalse(session.transferSelection(invalid, setOf(photo.id), target.id, copy = false))
    assertSame(before, session.state.value)
  }

  @Test fun rejectsStalePagesUnknownOrLockedItemsAndInvalidDestinationsWithoutLosingRedo() = runBlocking {
    val session = session()
    session.insertPage()
    session.undo()
    val before = session.saved()
    assertTrue(before.canRedo)
    for (ids in listOf(emptySet(), mixed + "absent", mixed + locked.id, setOf(locked.id), setOf(target.id))) {
      assertFalse(session.transferSelection(source, ids, target.id, copy = true))
    }
    for (id in listOf(source.id, "absent")) {
      assertFalse(session.transferSelection(source, mixed, id, copy = false))
    }
    for (stale in listOf(source.copy(), target)) {
      assertFalse(session.duplicatePage(stale))
      assertFalse(session.transferSelection(stale, mixed, target.id, copy = false))
    }
    assertSame(before, session.state.value)
    assertTrue(session.finishIfSaved(before.document.revision))
    assertFalse(session.duplicatePage(source))
    assertFalse(session.transferSelection(source, mixed, target.id, copy = false))
    assertSame(before, session.state.value)
  }

  @Test fun rejectsContinuousNotesAndImpossibleOrAmbiguousSelectionsAtomically() {
    val continuous = session(book.copy(paginated = false, pages = listOf(source)))
    assertFalse(continuous.duplicatePage(source))
    assertFalse(continuous.transferSelection(source, mixed, target.id, copy = false))
    for (destination in listOf(target.copy(width = 23.99f), target.copy(height = 25.99f),
      target.copy(width = Float.NaN), target.copy(strokes = listOf(ink)))) {
      val session = session(book.copy(pages = listOf(source, destination)))
      val before = session.state.value
      for (copy in listOf(false, true)) {
        assertFalse(session.transferSelection(source, mixed, destination.id, copy))
      }
      assertSame(before, session.state.value)
    }
  }

  @Test fun respectsPageAndWholeNotebookBudgetsIncludingAvailableHeap() {
    val full = session(book.copy(pages = List(NotebookDocument.MAX_PAGES) { NotePage(id = "p$it") }))
    assertFalse(full.duplicatePage(full.state.value.page))
    val max = NotebookDocument.editablePoints
    val batch = InkPoints.Builder(10_000).apply { repeat(10_000) { add(2f, 2f, it) } }.build()
    val extra = NotePage(strokes = List((max - 5) / batch.size) { other.copy(id = "s$it", points = batch) })
    val left = max - extra.strokes.size * batch.size - 4
    val rest = InkPoints.Builder(left).apply { repeat(left) { add(2f, 2f, it) } }.build()
    val filled = target.copy(strokes = listOf(other.copy(id = "last", points = rest)))
    val strokes = object : AbstractList<PenStroke>() {
      override val size = NotebookDocument.editableStrokes - 3
      override fun get(index: Int) = other.copy(id = "f$index")
    }
    for (pages in listOf(listOf(source, filled, extra), listOf(source, target, NotePage(strokes = strokes)))) {
      val session = session(book.copy(pages = pages))
      val before = session.state.value
      assertFalse(session.duplicatePage(source))
      assertFalse(session.transferSelection(source, mixed, target.id, copy = true))
      assertSame(before, session.state.value)
    }
  }

  @Test fun duplicationCannotPublishAnOversizedTextPayload() {
    for (character in listOf("a", "書")) {
      val count = NotebookArchive.MAX_METADATA / (2 * character.encodeToByteArray().size)
      val huge = source.copy(text = PageText(character.repeat(count)))
      val session = session(book.copy(pages = listOf(huge, target)))
      val before = session.state.value
      assertFalse(session.duplicatePage(huge))
      assertSame(before, session.state.value)
    }
  }

  @Test fun finishingOrDiscardingCaptureDoesNotResurrectLinksOnUndoOrRedo() = runBlocking {
    for (discard in listOf(false, true)) {
      val draft = CaptureDraft(partId = timing.partId)
      val session = session(book.copy(recordings = emptyList(), draft = draft))
      assertTrue(session.transferSelection(source, mixed, target.id, copy = false))
      val part = if (discard) null else voice.copy(durationMs = 700)
      assertTrue(session.finishRecording(draft.partId, part, if (discard) null else folder.newFile()))
      val end = part?.durationMs
      assertEquals(end, session.saved().page.strokes.last().audio?.endMs)
      session.undo()
      val restored = session.saved()
      assertNull(restored.document.draft)
      assertEquals(end, restored.page.strokes.last().audio?.endMs)
      assertEquals(end, restored.page.text.anchors.firstOrNull()?.audio?.endMs)
      session.redo()
      assertEquals(end, session.saved().page.strokes.last().audio?.endMs)
    }
  }

  @Test fun aDelayedGestureOnTheSourceCannotBringMovedObjectsBack() = runBlocking {
    val session = session()
    assertTrue(session.transferSelection(source, mixed, target.id, copy = false))
    val lateStroke = other.copy(id = "late")
    val stale = source.copy(strokes = listOf(other, ink.copy(color = 17), lateStroke),
      images = listOf(locked, photo.copy(rotation = 45f)))
    session.editFrom(source, stale)
    val state = session.saved()
    assertEquals(source.copy(strokes = listOf(other, lateStroke), images = listOf(locked)),
      state.document.pages.first())
    assertEquals(target.copy(strokes = target.strokes + ink, images = listOf(photo)), state.page)
  }

  private val segment = PenStroke(id = "s", brush = Brush.MONOLINE, width = 2f, points = InkPoints.Builder().apply {
    add(10f, 60f, 0)
    add(110f, 60f, 100)
  }.build())

  private fun cut(page: NotePage, x: Double) = InkEdits.erase(
    page, listOf(SheetPoint(x, 60.0)), 9f, highlighterOnly = false, wholeStroke = false,
  )

  @Test fun cuttingAnOldFragmentAgainAfterMovingItsSiblingKeepsGlobalIdentity() = runBlocking {
    val target = NotePage()
    val library = folder.newFolder()
    val store = NotebookStore(library)
    val start = NotePage(strokes = listOf(segment))
    val note = store.save(NotebookDocument(pages = listOf(start, target), paginated = true))
    val session = NotebookSession(note, store::save)
    val split = cut(start, 60.0)
    session.edit(split)
    assertTrue(session.transferSelection(split, setOf(split.strokes.last().id), target.id, false))
    session.showPage(0)
    session.edit(cut(session.state.value.page, 24.0))
    val ids = session.state.value.document.pages.flatMap { it.strokes.map { stroke -> stroke.id } }
    assertEquals(3, ids.size)
    assertEquals(3, ids.toSet().size)
    val saved = session.saved()
    assertEquals(saved.document, NotebookStore(library).load(note.info.id))
    session.undo()
    assertEquals(1, session.saved().page.strokes.size)
    session.redo()
    assertEquals(saved.document.pages, session.saved().document.pages)
  }

  @Test fun delayedEraserMustNotRecreateTheSecondHalfOfTheMovedStroke() = runBlocking {
    val original = NotePage(strokes = listOf(segment.copy(audio = timing)))
    val target = NotePage()
    val session = session(book.copy(pages = listOf(original, target)))
    assertTrue(session.transferSelection(original, setOf(segment.id), target.id, false))
    session.editFrom(original, cut(original, 60.0))
    val saved = session.saved().document
    assertTrue(saved.pages.first().strokes.isEmpty())
    assertEquals(original.strokes, saved.pages.last().strokes)
  }

  @Test fun aPressureTipOrUprightSquareMustFitInFullOnTheTarget() {
    val dot = InkPoints.Builder().apply { add(100f, 100f, 0, 1f, 1.57f) }.build()
    // Upright square width = 10 => half-extent 5: (10,10)->(19,19) spans 19 <= 20 (fits), (10,10)->(21,21) spans 21 > 20 (rejected).
    val fitsLine = InkPoints.Builder().apply { add(10f, 10f, 0); add(19f, 19f, 4) }.build()
    val wideLine = InkPoints.Builder().apply { add(10f, 10f, 0); add(21f, 21f, 4) }.build()
    for (brush in listOf(Brush.PENCIL, Brush.BRUSH, Brush.HIGHLIGHTER, Brush.TAPE)) {
      val mark = segment.copy(brush = brush, width = 10f,
        points = if (brush == Brush.PENCIL || brush == Brush.BRUSH) dot else wideLine)
      val first = NotePage(strokes = listOf(mark))
      val target = NotePage(width = 20f, height = 20f)
      val note = NotebookDocument(pages = listOf(first, target), paginated = true)
      val session = session(note)
      for (copy in listOf(false, true)) {
        assertFalse(brush.name, session.transferSelection(first, setOf(mark.id), target.id, copy))
        assertSame(note, session.state.value.document)
      }
    }
    for (brush in listOf(Brush.HIGHLIGHTER, Brush.TAPE)) {
      val mark = segment.copy(brush = brush, width = 10f, points = fitsLine)
      val first = NotePage(strokes = listOf(mark))
      val target = NotePage(width = 20f, height = 20f)
      val note = NotebookDocument(pages = listOf(first, target), paginated = true)
      val session = session(note)
      assertTrue(brush.name, session.transferSelection(first, setOf(mark.id), target.id, copy = true))
    }
  }

  @Test fun aTransferDuringAnEarlierWriteIsSavedAgainstTheLatestRevision() = runBlocking {
    val library = folder.newFolder()
    val store = NotebookStore(library)
    val first = NotePage(strokes = listOf(other))
    val note = store.save(NotebookDocument(paginated = true, pages = listOf(first, target)))
    val writing = CountDownLatch(1)
    val resume = CountDownLatch(1)
    val session = NotebookSession(note) { value, files ->
      writing.countDown()
      check(resume.await(5, TimeUnit.SECONDS))
      store.save(value, files)
    }
    session.rename("latest")
    try {
      assertTrue(writing.await(5, TimeUnit.SECONDS))
      assertTrue(session.transferSelectionAsync(first, setOf(other.id), target.id, copy = false))
    } finally {
      resume.countDown()
    }
    val result = session.saved()
    assertEquals(3L, result.document.revision)
    assertEquals(result.document, NotebookStore(library).load(note.info.id))
    session.undo()
    assertEquals("latest", session.saved().document.info.title)
    assertSame(first, session.state.value.page)
  }

  @Test fun lateRevisionConflictKeepsBothTheLocalTransferAndTheOtherStoredVersion() = runBlocking {
    val store = NotebookStore(folder.newFolder())
    val first = NotePage(strokes = listOf(other))
    val note = store.save(NotebookDocument(paginated = true, pages = listOf(first, target)))
    val session = NotebookSession(note, store::save)
    val remote = store.save(note.copy(info = note.info.copy(title = "Other editor")))
    assertTrue(session.transferSelectionAsync(first, setOf(other.id), target.id, copy = false))
    assertFalse(withTimeout(10_000) { session.flush() })
    assertEquals(SaveState.CONFLICT, session.state.value.save)
    val local = requireNotNull(session.localChanges())
    assertEquals(target.strokes + other, local.document.pages.last().strokes)
    assertTrue(local.document.pages.first().strokes.isEmpty())
    session.undo()
    assertFalse(session.finishAfterCopy(local))
    assertSame(first, session.state.value.page)
    assertEquals(remote, store.load(note.info.id))
  }

  @Test fun delayedPreparationDoesNotBlockTheSessionOrOverwriteANewerDestination() = runBlocking {
    val calculating = CountDownLatch(1)
    val resume = CountDownLatch(1)
    lateinit var session: NotebookSession
    val strokes = object : AbstractList<PenStroke>() {
      override val size = 1
      override fun get(index: Int): PenStroke {
        if (calculating.count > 0) {
          check(!Thread.holdsLock(session))
          calculating.countDown()
          check(resume.await(5, TimeUnit.SECONDS))
        }
        return ink
      }
    }
    val original = source.copy(strokes = strokes)
    session = session(book.copy(pages = listOf(original, target)))
    val pending = async(start = CoroutineStart.UNDISPATCHED) {
      session.transferSelectionAsync(original, mixed, target.id, copy = false)
    }
    try {
      assertTrue(calculating.await(5, TimeUnit.SECONDS))
      session.editFrom(target, target.copy(text = PageText("new")))
    } finally {
      resume.countDown()
    }
    assertFalse(pending.await())
    val state = session.saved()
    assertSame(original, state.page)
    assertEquals("new", state.document.pages.last().text.value)
    session.undo()
    assertFalse(session.saved().canUndo)
  }

  @Test fun privateReopenAndCurrentPnRetainMediaStylesLockedObjectsAndOnlyOriginalLinks() = runBlocking {
    val files = mutableMapOf<String, java.io.File>()
    fun media(type: String): Asset {
      val file = folder.newFile().apply { writeText("synthetic $type") }
      val asset = Asset(NotebookArchive.sha256(file), file.length(), type)
      files[asset.sha256] = file
      return asset
    }
    val picture = media("image/png")
    val page = source.copy(images = source.images.map { it.copy(asset = picture) },
      pdf = PdfBackground(media("application/pdf"), 4))
    val audio = voice.copy(asset = media("audio/wav"))
    val library = folder.newFolder()
    val store = NotebookStore(library)
    val saved = store.save(book.copy(pages = listOf(page, target),
      recordings = listOf(Recording(parts = listOf(audio)))), files)
    val session = NotebookSession(saved, store::save)
    assertTrue(session.duplicatePageAsync(page))
    val duplicate = session.saved().page
    session.showPage(0)
    assertTrue(session.transferSelectionAsync(page, mixed, target.id, copy = false))
    val moved = session.saved().document
    val reopened = NotebookStore(library)
    assertEquals(moved, reopened.load(saved.info.id))
    session.undo()
    assertEquals(listOf(page, duplicate, target), session.saved().document.pages)
    assertEquals(session.state.value.document, reopened.load(saved.info.id))
    session.redo()
    assertEquals(moved.pages, session.saved().document.pages)
    assertEquals(session.state.value.document, reopened.load(saved.info.id))
    val pn = folder.newFile("export.pn")
    reopened.export(listOf(saved.info.id), pn,
      audio = AudioProjection { part, input, output -> input.copyTo(output, overwrite = true); part.asset.mime },
      pdf = PdfProjection { _, indices, writer ->
        assertEquals(listOf(4), indices)
        writer.page(10, 10, 1, 1) { _, pixels -> pixels[0] = 0xff000000.toInt() }
      },
      images = ImageProjection { _, _, output -> output.write(byteArrayOf(-119, 80, 78, 71, 13, 10, 26, 10)) })
    val exported = NotebookArchive.readCurrent(pn).single()
    val imported = NotebookStore(folder.newFolder()).importCurrent(pn).single()
    assertEquals(exported.pages, imported.pages)
    assertEquals(duplicate.text, exported.pages[1].text)
    assertEquals(duplicate.strokes, exported.pages[1].strokes)
    assertEquals(duplicate.images.map { it.locked }, exported.pages[1].images.map { it.locked })
    assertEquals(duplicate.images.map { it.rotation }, exported.pages[1].images.map { it.rotation })
    assertNotNull(exported.pages.first().pdf)
    assertEquals(exported.pages.first().pdf, exported.pages[1].pdf)
    assertEquals(listOf(timing), exported.pages.flatMap { it.strokes }.mapNotNull { it.audio })
    assertEquals(listOf(timing), exported.pages.flatMap { it.text.anchors }.map { it.audio })
  }
}
