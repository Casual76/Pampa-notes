package dev.pampa.pampanotes.core.quaderno.editing

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PhotoPageGeometryTest {
  @get:Rule val folder: TemporaryFolder = TemporaryFolder.builder().assureDeletion().build()
  private val source by lazy { folder.newFile().apply { writeText("synthetic-original") } }
  private val asset by lazy { Asset(NotebookArchive.sha256(source), source.length(), "image/png") }
  private val image get() = PageImage("photo", asset, 40f, 60f, 160f, 100f)
  private val page = NotePage(width = 400f, height = 650f)

  private fun line(x: Float, y: Float, brush: Brush = Brush.MONOLINE) =
    PenStroke("ink", brush = brush, width = 8f, points = InkPoints.Builder().apply {
      add(x - 5, y, 0)
      add(x, y, 10)
      add(x + 5, y, 20)
    }.build())

  private fun turn(sourcePage: NotePage, accepted: Boolean) = runBlocking {
    val directory = folder.newFolder()
    val store = NotebookStore(directory)
    val raw = NotebookDocument(paginated = true, pages = listOf(sourcePage))
    val files = if (raw.assets().isEmpty()) emptyMap() else mapOf(asset.sha256 to source)
    val initial = store.save(raw, files)
    val session = NotebookSession(initial, store::save)
    val before = session.state.value
    assertEquals(accepted, session.rotatePage())
    if (accepted) {
      val turned = session.state.value.page
      assertEquals(sourcePage.height, turned.width, 0f)
      assertEquals(sourcePage.width, turned.height, 0f)
      assertEquals(sourcePage.strokes, turned.strokes)
      assertEquals(sourcePage.images, turned.images)
      session.undo()
      assertEquals(sourcePage, session.state.value.page)
      session.redo()
      assertEquals(turned, session.state.value.page)
    } else {
      assertSame(before, session.state.value)
      assertFalse(session.state.value.canUndo)
    }
    assertTrue(session.flush())
    assertTrue(session.finishIfSaved(session.state.value.document.revision))
    assertEquals(session.state.value.document, NotebookStore(directory).load(initial.info.id))
  }

  @Test fun changingOrientationCannotTurnAnImmutableBackgroundIntoAnUnlockablePicture() {
    val fixed = image.copy(locked = true, left = 0f, top = 0f, width = page.width, height = page.height)
    turn(page.copy(images = listOf(fixed)), false)
    turn(page.copy(images = listOf(fixed.copy(width = page.height, height = page.width))), false)
  }

  @Test fun theShorterEdgeCannotHideInkOrARotatedPhoto() {
    turn(page.copy(strokes = listOf(line(50f, 590f))), false)
    turn(page.copy(strokes = listOf(line(50f, 397f, Brush.HIGHLIGHTER))), false)
    turn(page.copy(width = 650f, height = 400f, strokes = listOf(line(510f, 40f))), false)
    turn(page.copy(images = listOf(image.copy(top = 270f, rotation = 45f))), false)
    turn(page.copy(images = listOf(image.copy(top = 500f, locked = true))), false)
  }

  @Test fun theNewTextLayoutCanMoveAnInlinePicturePastTheOppositeEdge() {
    val landscape = page.copy(width = 650f, height = 400f, images = listOf(image),
      text = PageText("a\n", figures = listOf(TextFigure(1, 120, image.id))))
    val store = NotebookStore(folder.newFolder())
    val initial = store.save(NotebookDocument(paginated = true, pages = listOf(landscape)), mapOf(asset.sha256 to source))
    val session = NotebookSession(initial, { next, _ -> next.copy(images = listOf(image.copy(top = 640f))) }, store::save)
    assertFalse(session.rotatePage())
    assertSame(initial, session.state.value.document)
    assertFalse(session.state.value.canUndo)
  }

  @Test fun aClearAreaCanChangeOrientationAndReopenInBothDirections() {
    turn(page, true)
    turn(page.copy(images = listOf(image.copy(rotation = 90f)), strokes = listOf(line(120f, 110f))), true)
    turn(page.copy(width = 650f, height = 400f, images = listOf(image), strokes = listOf(line(120f, 110f))), true)
  }

  @Test fun actualNibAndVisibleTapeOutlineDetermineTheLimit() {
    fun nib(brush: Brush, at: Float, width: Float, pressure: Float, tilt: Float) = PenStroke(
      id = "tip", brush = brush, width = width, points = InkPoints.Builder().apply {
        add(100f, at, 0, pressure, tilt, 0f)
        add(300f, at, 50, pressure, tilt, 0f)
      }.build())
    turn(page.copy(strokes = listOf(nib(Brush.PENCIL, 388f, 20f, 1f, 1.3f))), false)
    turn(page.copy(strokes = listOf(nib(Brush.FOUNTAIN, 394f, 20f, .1f, 0f))), true)
    turn(page.copy(strokes = listOf(nib(Brush.TAPE, 382f, 36f, .5f, 0f))), false)
    turn(page.copy(strokes = listOf(nib(Brush.TAPE, 351.8f, 80f, .5f, 0f))), false)
    turn(page.copy(strokes = listOf(nib(Brush.BRUSH, 394f, 20f, .1f, 0f))), true)
  }

  @Test fun aPhotoTouchingTheBoundaryInSheetCoordinatesFits() {
    turn(page.copy(images = listOf(image.copy(top = 300.1f, height = 99.9f))), true)
  }

  @Test fun aLateTextUpdateCannotBringBackTheOldPageHeight() = runBlocking {
    val store = NotebookStore(folder.newFolder())
    val before = page.copy(text = PageText("a"), images = listOf(image))
    val note = store.save(NotebookDocument(paginated = true, pages = listOf(before)), mapOf(asset.sha256 to source))
    val session = NotebookSession(note, store::save)
    assertTrue(session.rotatePage())
    val landscape = session.state.value.page
    assertNotNull(session.editFrom(before, before.copy(text = PageText("ab"))))
    session.undo()
    assertEquals(landscape, session.state.value.page)
    session.redo()
    assertTrue(session.flush())
    assertTrue(session.finishIfSaved(session.state.value.document.revision))
    assertEquals(landscape.copy(text = PageText("ab")), store.load(note.info.id).pages.single())
  }

  @Test fun anAsynchronousTurnChecksTheCurrentPageIdentity() = runBlocking {
    val store = NotebookStore(folder.newFolder())
    val note = store.save(NotebookDocument(paginated = true, pages = listOf(page)))
    val session = NotebookSession(note, store::save)
    session.edit(page.copy(strokes = listOf(line(50f, 550f))))
    val changed = session.state.value.page
    assertFalse(session.rotatePageAsync(0, page))
    assertFalse(session.rotatePageAsync(0, changed))
    assertSame(changed, session.state.value.page)
    session.undo()
    assertTrue(session.rotatePageAsync(0, session.state.value.page))
    assertEquals(400f, session.state.value.page.height, 0f)
    assertTrue(session.flush())
    assertTrue(session.finishIfSaved(session.state.value.document.revision))
  }
}
