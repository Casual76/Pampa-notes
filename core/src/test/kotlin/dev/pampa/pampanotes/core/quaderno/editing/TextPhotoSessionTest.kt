package dev.pampa.pampanotes.core.quaderno.editing

import dev.pampa.pampanotes.core.quaderno.ink.InkEdits
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.text.PageTextEditor
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TextPhotoSessionTest {
  @get:Rule val folder = TemporaryFolder()
  private val ink = PenStroke(points = InkPoints.Builder().apply { add(130f, 410f, 0) }.build())
  private val plain = NotePage(text = PageText("Onde e luce"), strokes = listOf(ink))
  private val imageFile by lazy { folder.newFile().apply { writeText("Photo A") } }
  private val image by lazy { PageImage(asset = Asset(NotebookArchive.sha256(imageFile), imageFile.length(), "image/png"),
    left = 35f, top = 5f, width = 300f, height = 190f) }
  private val target = NotePage()
  private val book = NotebookDocument(pages = listOf(plain, target), paginated = true)
  private val library by lazy { folder.newFolder() }
  private val store by lazy { NotebookStore(library) }

  // This fake uses 40 logical units per paragraph, independent of the Android layout system.
  private fun position(page: NotePage, paginated: Boolean): NotePage {
    var extra = 0f
    val tops = mutableMapOf<String, Float>()
    for (item in page.text.figures) {
      val start = page.text.value.substring(0, item.offset).count { it == '\n' } * 40 + 80f
      item.imageId?.let { tops[it] = start + extra }
      extra += item.height
    }
    return page.copy(images = page.images.map { photo ->
      tops[photo.id]?.let { photo.copy(top = it) } ?: photo
    })
  }
  private fun session(initial: NotebookDocument = book) = NotebookSession(initial, ::position, store::save)
  private suspend fun NotebookSession.persisted(): NotebookDocument {
    assertTrue(withTimeout(5_000) { flush() })
    val document = NotebookStore(library).load(noteId)
    assertEquals(state.value.document, document)
    return document
  }
  private fun NotebookSession.writeAtStart(value: String) {
    val page = state.value.page
    val editor = PageTextEditor(page.text)
    editor.replace(0, 0, value)
    edit(page.copy(text = editor.page))
  }

  @Test fun followsNewLinesThenStaysExactlyWherePinnedWithoutMovingThePen() = runBlocking {
    val session = session()
    assertTrue(session.addTextPhoto(plain.id, image, imageFile, PhotoCursor(plain.text.value, 4)))
    val pasted = session.persisted().pages.first()
    assertEquals("Onde\n e luce", pasted.text.value)
    assertEquals(4, pasted.text.figures.single().offset)
    assertEquals(image.id, pasted.text.figures.single().imageId)
    assertTrue(pasted.text.figures.single().height >= image.height)
    assertEquals(80f, pasted.images.single().top)
    session.writeAtStart("Una\nDue\n")
    val moved = session.persisted().pages.first()
    assertEquals(160f, moved.images.single().top)
    assertEquals(ink, moved.strokes.single())
    val placed = moved.images.single()
    assertTrue(session.reframePicture(moved.id, placed, placed, pin = true))
    val fixed = session.persisted().pages.first()
    assertNull(fixed.text.figures.single().imageId)
    assertEquals(moved.text.value, fixed.text.value)
    assertEquals(moved.text.figures.single().height, fixed.text.figures.single().height)
    assertEquals(placed, fixed.images.single())
    session.writeAtStart("Tre\n")
    assertEquals(placed, session.persisted().pages.first().images.single())
    session.undo()
    session.undo()
    assertEquals(moved, session.persisted().pages.first())
    session.undo()
    assertEquals(pasted, session.persisted().pages.first())
    session.undo()
    assertEquals(plain, session.persisted().pages.first())
    session.redo()
    assertEquals(pasted, session.persisted().pages.first())
    Unit
  }

  @Test fun aSlowPasteTargetsTheOldPageAndLeavesLaterTextAlone() = runBlocking {
    val session = session()
    val cursor = PhotoCursor(plain.text.value, 4)
    session.writeAtStart("🗒️\n")
    session.showPage(1)
    assertTrue(session.addTextPhoto(plain.id, image, imageFile, cursor))
    assertSame(target, session.state.value.page)
    val page = session.persisted().pages.first()
    assertEquals("🗒️\nOnde\n e luce", page.text.value)
    assertEquals("🗒️\nOnde".length, page.text.figures.single().offset)
    assertEquals(120f, page.images.single().top)
    assertEquals(ink, page.strokes.single())
    assertEquals(4, cursor.resolve("Onde ultime e luce"))
    assertNull(cursor.resolve("Altro"))
  }

  @Test fun duplicateMoveAndContinueRemapTheFigureAndRespectAnUndo() = runBlocking {
    val session = session()
    assertTrue(session.addTextPhoto(plain.id, image, imageFile, PhotoCursor(plain.text.value, 4)))
    session.writeAtStart("A\n")
    val page = session.persisted().pages.first()
    assertTrue(session.duplicatePageAsync(session.state.value.page))
    val other = session.persisted().pages[1]
    assertNotEquals(image.id, other.images.single().id)
    assertEquals(other.images.single().id, other.text.figures.single().imageId)
    session.undo()
    session.continueText(2)
    val split = session.persisted()
    assertTrue(split.pages.first().images.isEmpty())
    assertSame(ink, session.state.value.document.pages.first().strokes.single())
    assertEquals(image.id, split.pages[1].text.figures.single().imageId)
    assertEquals(4, split.pages[1].text.figures.single().offset)
    assertEquals(80f, split.pages[1].images.single().top)
    session.undo()
    assertEquals(page, session.persisted().pages.first())
    assertTrue(session.transferSelectionAsync(session.state.value.page, setOf(image.id), target.id, false))
    val result = session.persisted()
    assertTrue(result.pages.first().images.isEmpty())
    assertTrue(result.pages.first().text.figures.none { it.imageId != null })
    assertEquals(image.id, result.pages.last().images.single().id)
    assertTrue(result.pages.last().text.figures.isEmpty())
    Unit
  }

  @Test fun removingABreakKeepsThePhotoAndDoesNotReattachItToUnrelatedText() = runBlocking {
    val session = session()
    session.addTextPhoto(plain.id, image, imageFile, PhotoCursor(plain.text.value, 4))
    val attached = session.state.value.page
    val editor = PageTextEditor(attached.text)
    editor.replace(4, 5, "")
    session.edit(attached.copy(text = editor.page))
    val fixed = session.persisted().pages.first()
    assertTrue(fixed.text.figures.isEmpty())
    assertEquals(attached.images.single(), fixed.images.single())
    session.undo()
    assertEquals(attached, session.persisted().pages.first())
    val dragged = InkEdits.move(attached, setOf(image.id), 0f, 92f)
    session.edit(dragged)
    val placed = session.persisted().pages.first()
    assertTrue(placed.text.figures.none { it.imageId != null })
    assertEquals(172f, placed.images.single().top)
    assertFalse(session.reframePicture(attached.id, attached.images.single(), null, pin = false))
    assertEquals(placed, session.persisted().pages.first())
    Unit
  }

  @Test fun pinAndDeleteDuringALateEditCannotResurrectAnAttachment() = runBlocking {
    val session = session()
    session.addTextPhoto(plain.id, image, imageFile, PhotoCursor(plain.text.value, 4))
    val attached = session.state.value.page
    val photo = attached.images.single()
    assertTrue(session.reframePicture(attached.id, photo, photo, pin = true))
    val ime = PageTextEditor(attached.text)
    ime.replace(0, 0, "Titolo\n")
    session.editFrom(attached, attached.copy(text = ime.page))
    val updated = session.persisted().pages.first()
    assertTrue(updated.text.figures.none { it.imageId != null })
    assertEquals(photo, updated.images.single())
    assertTrue(session.reframePicture(attached.id, photo, null, pin = false))
    assertTrue(session.persisted().pages.first().images.isEmpty())
  }

  @Test fun pastingMissingMediaMakesTheBytesAvailableThroughUndoAndReopen() = runBlocking {
    val old = image.copy(id = "waiting")
    val initial = store.save(book.copy(pages = listOf(plain.copy(images = listOf(old))),
      missingMedia = setOf(image.asset.sha256)))
    val session = session(initial)
    var cleanup = 0
    assertTrue(session.addTextPhoto(plain.id, image, imageFile, PhotoCursor(plain.text.value, 4)) { cleanup++ })
    val result = session.persisted()
    assertEquals(1, cleanup)
    assertTrue(result.missingMedia.isEmpty())
    store.verifyAsset(session.noteId, image.asset)
    session.undo()
    assertTrue(session.persisted().missingMedia.isEmpty())
    store.verifyAsset(session.noteId, image.asset)
    session.redo()
    assertEquals(2, session.persisted().pages.single().images.size)
    store.verifyAsset(session.noteId, image.asset)
  }

  @Test fun oldEditorDeletesOnlyThePreviousBreakWhenThePasteSuppliesAnAdjacentBreak() = runBlocking {
    val original = plain.copy(text = PageText("A\nB"))
    val session = session(book.copy(pages = listOf(original)))
    assertTrue(session.addTextPhoto(original.id, image, imageFile, PhotoCursor("A\nB", 1)))
    session.editFrom(original, original.copy(text = PageText("AB")))
    val updated = session.persisted().pages.single()
    assertEquals("A\nB", updated.text.value)
    assertEquals(image.id, updated.text.figures.single().imageId)
    assertEquals(1, updated.text.figures.single().offset)
  }

  @Test fun aLateImeUpdateRespectsTheUndoOfPinningAndTheRestoredSize() = runBlocking {
    val session = session()
    session.addTextPhoto(plain.id, image, imageFile, PhotoCursor(plain.text.value, 4))
    val photo = session.state.value.page.images.single()
    assertTrue(session.reframePicture(plain.id, photo, photo, pin = true))
    val pinned = session.state.value.page
    session.undo()
    val editor = PageTextEditor(pinned.text)
    editor.replace(0, 0, "Titolo\n")
    session.editFrom(pinned, pinned.copy(text = editor.page))
    val restored = session.persisted().pages.first()
    assertEquals(photo.id, restored.text.figures.single().imageId)
    assertEquals(120f, restored.images.single().top)
  }

  @Test fun slowPasteMovesWithAnIdenticalLineAddedAbove() {
    assertEquals(3, PhotoCursor("A\nB", 1).resolve("A\nA\nB"))
  }

  @Test fun rotatingAndPinningAtOnceUsesTheSameLayoutAsApplyingTheRotationFirst() = runBlocking {
    fun insert() = session().also { session ->
      assertTrue(session.addTextPhoto(plain.id, image, imageFile, PhotoCursor(plain.text.value, 4)))
    }
    val combined = insert()
    val photo = combined.state.value.page.images.single()
    val rotated = photo.copy(rotation = 90f)
    assertTrue(combined.reframePicture(plain.id, photo, rotated, pin = true))
    val once = combined.persisted().pages.first()
    assertEquals(324, once.text.figures.single().height)
    assertNull(once.text.figures.single().imageId)
    combined.undo()
    assertTrue(combined.reframePicture(plain.id, photo, rotated, pin = false))
    val placed = combined.state.value.page.images.single()
    assertTrue(combined.reframePicture(plain.id, placed, placed, pin = true))
    assertEquals(once, combined.persisted().pages.first())
  }

  @Test fun movingTheEmptyNumberedItemAfterAPhotoLeavesOneMarkerOnEachPage() = runBlocking {
    val input = PageTextEditor(PageText("Uno"))
    input.toggleList(ParagraphList.NUMBERED)
    val page = plain.copy(text = input.page)
    val session = session(book.copy(pages = listOf(page)))
    assertTrue(session.addTextPhoto(page.id, image, imageFile, PhotoCursor("Uno", 3)))
    assertEquals(listOf(0, 4), session.state.value.page.text.paragraphs.map { it.start })
    session.continueText(4)
    val pages = session.persisted().pages
    assertEquals(2, pages.size)
    assertEquals(listOf(0), pages.first().text.paragraphs.map { it.start })
    assertEquals(image.id, pages.first().text.figures.single().imageId)
    assertEquals(2, pages.last().text.paragraphs.single().numberStart)
  }
}
