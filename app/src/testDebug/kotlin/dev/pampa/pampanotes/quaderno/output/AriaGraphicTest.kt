package dev.pampa.pampanotes.quaderno.output

import android.app.Application
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.aria.*
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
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
@Config(sdk = [34], application = Application::class)
class AriaGraphicTest {
  @get:Rule val folder = TemporaryFolder()
  private val store by lazy { NotebookStore(folder.newFolder()) }
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val renderer by lazy { AriaGraphic(store, NotebookMedia(app, store)) }

  private fun mixed(): NotebookDocument {
    fun pen(x: Float, color: Int) = PenStroke(color = color, width = 8f, points = InkPoints.Builder().apply {
      add(x, 100f, 0)
      add(x, 140f, 8)
    }.build())
    val page = NotePage(width = 500f, height = 400f, text = PageText("Appunti privati"),
      strokes = listOf(pen(45f, Color.RED), pen(240f, Color.BLACK), pen(430f, Color.RED)))
    return store.save(NotebookDocument(pages = listOf(page)))
  }

  @Test fun onlyTheAgreedRectangleIsRenderedWithoutTypedBodyOrOtherStrokes() = runBlocking {
    val note = mixed()
    val ref = NoteRevision(note.info.id, note.revision)
    val selection = NoteSelection(ref, note.pages.single().id, area = SheetArea(200.0, 60.0, 280.0, 160.0))
    val plan = AriaContext.chat(mapOf(ref.id to note), listOf(selection), ContextBudget(50, 1, 8000)) { true }
    assertTrue(plan.typed.excerpts.isEmpty())
    val image = renderer.prepare(plan.images.single()) { true }
    val bitmap = BitmapFactory.decodeByteArray(image, 0, image.size)
    try {
      assertEquals(80, bitmap.width)
      assertEquals(100, bitmap.height)
      assertEquals(Color.BLACK, bitmap.getPixel(40, 62))
      for (y in 0 until bitmap.height) for (x in 0 until bitmap.width) {
        if (x !in 34..46 || y !in 34..86) assertEquals(Color.WHITE, bitmap.getPixel(x, y))
      }
    } finally { bitmap.recycle() }
  }

  @Test fun staleSelectionOrRevocationCannotReleaseTheImage() = runBlocking {
    val note = mixed()
    val ref = NoteRevision(note.info.id, note.revision)
    val zone = LightRegion(ref, note.pages.single().id, SheetArea(200.0, 60.0, 280.0, 160.0))
    var checks = 0
    assertTrue(runCatching { renderer.prepare(zone) { ++checks == 1 } }.isFailure)
    store.save(note.copy(info = note.info.copy(title = "Rivista")))
    assertTrue(runCatching { renderer.prepare(zone) { true } }.isFailure)
  }

  @Test fun anEnlargedPhotoCannotCarryTheNeighboringColorIntoASelectedRegion() = runBlocking {
    val input = folder.newFile()
    val raw = android.graphics.Bitmap.createBitmap(8, 8, android.graphics.Bitmap.Config.ARGB_8888)
    for (x in 0..7) for (y in 0..7) raw.setPixel(x, y, if (x < 4) Color.BLUE else Color.RED)
    input.outputStream().use { check(raw.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)) }
    raw.recycle()
    val image = NotebookMedia(app, store).imageNote(input, "Figure", "root").pages.single().images.single()
    for (turn in listOf(0f, 90f)) {
      val placed = image.copy(left = 32f, top = 32f, width = 16f, height = 16f, rotation = turn)
      val source = NotePage(width = 200f, height = 200f, images = listOf(placed))
      val note = store.save(NotebookDocument(pages = listOf(source)), mapOf(image.asset.sha256 to input))
      val address = NoteRevision(note.info.id, note.revision)
      val area = if (turn == 0f) SheetArea(40.0, 32.0, 48.0, 48.0) else SheetArea(32.0, 40.0, 48.0, 48.0)
      val frame = renderer.prepare(LightRegion(address, source.id, area)) { true }
      val bitmap = BitmapFactory.decodeByteArray(frame, 0, frame.size)
      try {
        assertEquals(Color.RED, bitmap.getPixel(4, 4))
        for (x in 0 until bitmap.width) for (y in 0 until bitmap.height) {
          val color = bitmap.getPixel(x, y)
          assertEquals(Color.green(color), Color.blue(color))
        }
      } finally { bitmap.recycle() }
    }
  }

  @Test fun anAriaRegionWithSelectedIdsNeverIncludesUnselectedInkEvenInsideItsBounds() = runBlocking {
    val note = mixed()
    val page = note.pages.single()
    val area = SheetArea(0.0, 0.0, 500.0, 400.0)
    val ids = setOf(page.strokes[1].id)
    val ref = NoteRevision(note.info.id, note.revision)
    val selection = NoteSelection(ref, page.id, area = area, objects = ids)
    val plan = store.visualContext(listOf(selection), ContextBudget(50, 1, 250000)) { true }
    val raw = renderer.prepare(plan.chat.images.single()) { true }
    val picture = BitmapFactory.decodeByteArray(raw, 0, raw.size)
    try {
      assertEquals(Color.WHITE, picture.getPixel(45, 122))
      assertEquals(Color.BLACK, picture.getPixel(240, 122))
      assertEquals(Color.WHITE, picture.getPixel(430, 122))
    } finally { picture.recycle() }
  }
}
