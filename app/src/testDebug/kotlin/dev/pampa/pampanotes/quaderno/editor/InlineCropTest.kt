package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import android.graphics.Bitmap
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.editing.PhotoCursor
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.text.PageTextEditor
import dev.pampa.pampanotes.quaderno.text.layoutFigures
import dev.pampa.pampanotes.quaderno.text.paperLayout
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "mdpi")
class InlineCropTest {
  @get:Rule val folder: TemporaryFolder = TemporaryFolder.builder().assureDeletion().build()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val layout = { page: NotePage, paginated: Boolean -> page.layoutFigures(app, paginated) }

  @Test fun trimmingThenPinningLeavesTheBottomInPlace() = trim(pin = true)
  @Test fun trimmingThenTypingKeepsTheNewOffsetInsideTheReservedLine() = trim(pin = false)

  private fun trim(pin: Boolean) = runBlocking {
    val directory = folder.newFolder()
    val file = folder.newFile()
    val bitmap = Bitmap.createBitmap(320, 100, Bitmap.Config.ARGB_8888)
    try { file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) } }
    finally { bitmap.recycle() }
    val image = PageImage("image", Asset(NotebookArchive.sha256(file), file.length(), "image/png"),
      130f, 60f, 160f, 100f, Crop(0f, 0f, .5f, 1f), rotation = 90f)
    val page = NotePage(width = 600f, height = 800f, text = PageText("Hello"))
    val store = NotebookStore(directory)
    val original = store.save(NotebookDocument(paginated = true, pages = listOf(page)))
    val session = NotebookSession(original, layout, store::save)
    assertTrue(session.addTextPhoto(page.id, image, file, PhotoCursor("Hello", 5)))
    val placed = session.state.value.page
    val current = placed.images.single()
    val view = cropToVisual(current.crop, 1)
    val crop = visualToCrop(view.copy(top = .125f), 1, current.crop)
    val edited = requireNotNull(current.reframed(crop, 1f, 90f))
    fun bottom(value: PageImage) = value.top + value.height / 2 + value.width / 2
    assertEquals(bottom(current), bottom(edited), .001f)
    assertTrue(session.reframePicture(page.id, current, edited, pin))
    val framed = session.state.value.page
    assertEquals(edited, framed.images.single())
    assertEquals(if (pin) null else current.id, framed.text.figures.single().imageId)
    session.undo()
    assertEquals(placed, session.state.value.page)
    session.redo()
    assertEquals(framed, session.state.value.page)
    assertTrue(session.flush())
    assertTrue(session.finishIfSaved(session.state.value.document.revision))
    val fresh = NotebookStore(directory)
    val saved = fresh.load(original.info.id)
    assertEquals(framed, saved.pages.single())
    val again = NotebookSession(saved, layout, fresh::save)
    fun insert(offset: Int, words: String) {
      val old = again.state.value.page
      val editor = PageTextEditor(old.text).apply { replace(offset, offset, words) }
      again.edit(old.copy(text = editor.page))
    }
    insert(framed.text.value.length, "caption")
    assertEquals(edited, again.state.value.page.images.single())
    insert(0, "One\nTwo\n")
    val moved = again.state.value.page
    val before = placed.text.paperBottom()
    val delta = moved.text.paperBottom() - before
    assertTrue(delta > 0)
    assertEquals(bottom(edited) + if (pin) 0 else delta, bottom(moved.images.single()), .001f)
    assertTrue(again.flush())
    assertTrue(again.finishIfSaved(again.state.value.document.revision))
    assertEquals(moved, fresh.load(original.info.id).pages.single())
  }

  private fun PageText.paperBottom(): Int {
    val figure = figures.single()
    val plain = copy(figures = emptyList())
    val layout = plain.paperLayout(app, 600f)
    return layout.getLineBottom(layout.getLineForOffset(figure.offset))
  }

  private fun sample() = folder.newFile().also { file ->
    val bitmap = Bitmap.createBitmap(160, 100, Bitmap.Config.ARGB_8888)
    try { file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) } }
    finally { bitmap.recycle() }
  }

  @Test fun trimmingAndScalingThenTypingACaptionDoesNotDependOnReopening() = runBlocking {
    for (mode in listOf("immediate", "reopen", "undo", "ink", "lock", "widen")) {
      val file = sample()
      val photo = PageImage("image", Asset(NotebookArchive.sha256(file), file.length(), "image/png"),
        130f, 60f, 160f, 100f)
      val store = NotebookStore(folder.newFolder())
      val page = NotePage(width = 600f, height = 800f, text = PageText("Hello"))
      val original = store.save(NotebookDocument(paginated = true, pages = listOf(page)))
      var session = NotebookSession(original, layout, store::save)
      assertTrue(session.addTextPhoto(page.id, photo, file, PhotoCursor("Hello", 5)))
      fun current() = session.state.value.page
      fun image() = current().images.single()
      val crop = Crop(.2f, .4f, 1f, 1f)
      val scale = if (mode == "lock" || mode == "widen") 1f else 1.15f
      val planned = requireNotNull(image().reframed(crop, scale, 0f))
      assertTrue(session.reframePicture(page.id, image(), planned, false))
      assertEquals(planned, image())
      when (mode) {
        "undo" -> { session.undo(); session.redo() }
        "ink" -> session.edit(current().copy(strokes = listOf(PenStroke(id = "s", width = 4f,
          points = InkPoints.Builder().apply { add(225f, 135f, 0) }.build()))))
        "lock" -> assertTrue(session.reframePicture(page.id, image(), image().copy(locked = true), false))
        "widen" -> assertTrue(session.reframePicture(page.id, image(),
          requireNotNull(image().reframed(crop.copy(left = .1f), 1f, 0f)), false))
        "reopen" -> {
          assertTrue(session.flush())
          assertTrue(session.finishIfSaved(session.state.value.document.revision))
          session = NotebookSession(store.load(original.info.id), layout, store::save)
        }
      }
      val input = PageTextEditor(current().text)
      input.replace(input.page.value.length, input.page.value.length, "caption")
      session.edit(current().copy(text = input.page))
      assertTrue(session.flush())
      assertTrue(session.finishIfSaved(session.state.value.document.revision))
      val saved = store.load(original.info.id).pages.single()
      assertEquals(mode, planned.top, saved.images.single().top, .001f)
    }
  }

  @Test fun pinningTheFirstPhotoNowOrLaterKeepsTheSecondPhotoInTheSamePlace() = runBlocking {
    for (pinFirst in listOf(false, true)) {
      val file = sample()
      val photo = PageImage("a", Asset(NotebookArchive.sha256(file), file.length(), "image/png"),
        220f, 60f, 160f, 100f)
      val store = NotebookStore(folder.newFolder())
      val page = NotePage(width = 600f, height = 1000f, text = PageText("Hello\nWorld"))
      val note = store.save(NotebookDocument(paginated = true, pages = listOf(page)))
      val session = NotebookSession(note, layout, store::save)
      fun current() = session.state.value.page
      fun image(id: String) = current().images.single { it.id == id }
      assertTrue(session.addTextPhoto(page.id, photo, file, PhotoCursor(page.text.value, 5)))
      assertTrue(session.flush())
      val text = current().text.value
      assertTrue(session.addTextPhoto(page.id, photo.copy(id = "b"), sample(), PhotoCursor(text, text.length)))
      val cut = requireNotNull(image("b").reframed(Crop(0f, .4f, 1f, 1f), 1f, 0f))
      assertTrue(session.reframePicture(page.id, image("b"), cut, false))
      val big = requireNotNull(image("a").reframed(Crop(), 1.15f, 0f))
      assertTrue(session.reframePicture(page.id, image("a"), big, pinFirst))
      if (!pinFirst) assertTrue(session.reframePicture(page.id, image("a"), image("a"), true))
      assertTrue(session.flush())
      assertTrue(session.finishIfSaved(session.state.value.document.revision))
      val saved = store.load(note.info.id).pages.single()
      assertEquals(cut.top + 15f, saved.images.single { it.id == "b" }.top, .001f)
      assertNull(saved.text.figures.first().imageId)
    }
  }

  private suspend fun verifySecondFrame(mode: String) {
    val file = sample()
    val asset = Asset(NotebookArchive.sha256(file), file.length(), "image/png")
    val photo = PageImage("photo", asset, 180f, 60f, 240f, 300f)
    val page = NotePage(width = 600f, height = 800f, text = PageText("Hello"))
    val store = NotebookStore(folder.newFolder())
    val note = store.save(NotebookDocument(paginated = true, pages = listOf(page)))
    var session = NotebookSession(note, layout, store::save)
    fun current() = session.state.value.page
    fun image() = current().images.single()
    suspend fun finish() {
      assertTrue(session.flush())
      assertTrue(session.finishIfSaved(session.state.value.document.revision))
    }
    assertTrue(session.addTextPhoto(page.id, photo, file, PhotoCursor("Hello", 5)))
    val crop = Crop(top = if (mode == "current") .131f else .5f)
    val initial = requireNotNull(image().reframed(crop, if (mode == "current" || mode == "reset") 1.15f else 1f, 0f))
    assertTrue(session.reframePicture(page.id, image(), initial, false))
    if (mode == "reset") {
      val restored = requireNotNull(image().reframed(Crop(), 1f / 1.15f, 0f))
      assertTrue(session.reframePicture(page.id, image(), restored, false))
    }
    val centre = image().top + image().height / 2
    val dot = PenStroke(id = "s", width = 4f, points = InkPoints.Builder().apply { add(300f, centre, 0) }.build())
    session.edit(current().copy(strokes = listOf(dot)))
    finish()
    val destination = if (mode == "current") NotebookStore(folder.newFolder()) else store
    val restored = if (mode == "current") {
      val exported = folder.newFile()
      kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
        store.export(listOf(note.info.id), exported, images = dev.pampa.pampanotes.quaderno.media.NotebookMedia(app, store))
        destination.importCurrent(exported).single()
      }
    } else store.load(note.info.id)
    session = NotebookSession(restored, layout, destination::save)
    if (mode !in listOf("current", "reset")) {
      val scaled = requireNotNull(image().reframed(image().crop, 1.15f, 0f))
      assertTrue(session.reframePicture(page.id, image(), scaled.copy(locked = mode == "lock"), mode == "pin"))
      if (mode == "later") assertTrue(session.reframePicture(page.id, image(), image().copy(locked = true), false))
    }
    val input = PageTextEditor(current().text)
    input.replace(input.page.value.length, input.page.value.length, "caption")
    session.edit(current().copy(text = input.page))
    finish()
    val saved = destination.load(restored.info.id).pages.single()
    val framed = saved.images.single()
    assertEquals(mode, centre, saved.strokes.single().points.y(0), .001f)
    assertEquals(mode, centre, framed.top + framed.height / 2, .001f)
  }

  @Test fun scalingAnAlreadyCroppedPhotoKeepsTheCentre() = runBlocking {
    for (mode in listOf("scale", "later", "pin", "lock")) verifySecondFrame(mode)
  }

  @Test fun restoringTheFullCropThenReopeningKeepsItsOffset() = runBlocking { verifySecondFrame("reset") }

  @Test fun importingACleanCopyKeepsThePositionForTheNextCaption() = runBlocking { verifySecondFrame("current") }
}
