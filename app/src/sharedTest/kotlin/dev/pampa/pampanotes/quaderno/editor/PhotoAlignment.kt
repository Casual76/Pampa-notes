package dev.pampa.pampanotes.quaderno.editor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View.MeasureSpec
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.editing.isPaperBackgroundPhoto
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.output.NotebookPrint
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipFile
import kotlin.math.sqrt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.Assert.*

/** A green square on one half of a photo and a pen mark over its centre. */
internal suspend fun photoAlignment(context: Context, directory: File, main: suspend (() -> Unit) -> Unit) {
  check(directory.mkdirs())
  val png = File(directory, "source.png")
  val source = Bitmap.createBitmap(320, 100, Bitmap.Config.ARGB_8888)
  try {
    source.eraseColor(Color.RED)
    Canvas(source).run {
      drawRect(160f, 0f, 320f, 100f, Paint().apply { color = Color.BLUE })
      drawRect(12f, 12f, 28f, 28f, Paint().apply { color = Color.GREEN })
    }
    png.outputStream().use { assertTrue(source.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    val asset = Asset(NotebookArchive.sha256(png), png.length(), "image/png")
    val first = PageImage("a", asset, 70f, 60f, 160f, 100f, Crop(0f, 0f, .5f, 1f))
    val second = PageImage("b", asset, 285f, 60f, 160f, 100f, Crop(.5f, 0f, 1f, 1f))
    val paper = first.copy(id = "paper", left = 0f, top = 0f, width = 400f, height = 650f, locked = true)
    val cover = NotePage(width = 400f, height = 650f, images = listOf(paper, second.copy(id = "low", left = 40f, top = 500f)))
    val x = 150f - 30f / sqrt(2f)
    val y = 110f - 90f / sqrt(2f)
    val mark = PenStroke(id = "mark", color = Color.BLACK, width = 6f, points = InkPoints.Builder().apply {
      add(x - 4, y, 0)
      add(x + 4, y, 10)
    }.build())
    val content = NotePage(width = 900f, height = 600f, strokes = listOf(mark),
      images = listOf(first.copy(rotation = 45f), second.copy(rotation = 45f)))
    val rotated = first.copy(id = "quarter", crop = Crop(0f, .1f, .5f, 1f), height = 90f, rotation = 90f)
    val other = second.copy(id = "duplicate")
    val detail = NotePage(width = 600f, height = 500f, images = listOf(rotated, other))
    val root = File(directory, "notes")
    val store = NotebookStore(root)
    val media = NotebookMedia(context, store)
    val note = store.save(NotebookDocument(paginated = true, pages = listOf(cover, content, detail)),
      mapOf(asset.sha256 to png))
    val session = NotebookSession(note, store::save)
    assertFalse(session.rotatePage(0))
    assertFalse(session.state.value.canUndo)
    assertFalse(session.reframePicture(cover.id, paper, paper.copy(locked = false), false))

    session.showPage(1)
    main {
      val view = NotebookSheet(context).apply {
        wet.surfaceFactory = { _, _ -> null }
        bitmap = { _, _ -> source }
        commitPage = { before, after -> session.editFrom(before, after) }
        bind(content, NotebookTools(), false, true)
        measure(MeasureSpec.makeMeasureSpec(900, MeasureSpec.EXACTLY),
          MeasureSpec.makeMeasureSpec(600, MeasureSpec.EXACTLY))
        layout(0, 0, 900, 600)
      }
      val selection = view.selection
      selection.select(setOf("a", "b", "mark"))
      val bounds = selection.area
      val right = view.pageToScreen(SheetPoint(bounds.right.toDouble(), bounds.centerY().toDouble()))
      assertNull(view.gripCenter(Grip.RIGHT))
      assertNotEquals(Grip.RIGHT, view.gripAt(right))
      selection.begin(Grip.RIGHT, view.screenToPage(right))
      assertFalse(selection.active)
      val corner = requireNotNull(view.gripCenter(Grip.BOTTOM_RIGHT))
      selection.begin(Grip.BOTTOM_RIGHT, view.screenToPage(corner))
      selection.drag(SheetPoint((bounds.right + bounds.width()).toDouble(), (bounds.bottom + bounds.height()).toDouble()))
      val preview = Bitmap.createBitmap(900, 600, Bitmap.Config.ARGB_8888)
      try {
        view.draw(Canvas(preview))
        selection.finish()
        view.clearSelection()
        val after = session.state.value.page
        assertEquals(view.page, after)
        assertEquals(320f, after.images.first().width, .1f)
        preview.checkMark(after.strokes.single())
      } finally { preview.recycle() }
    }
    val group = session.state.value.page
    session.showPage(2)
    val visual = cropToVisual(rotated.crop, 1)
    val next = visualToCrop(visual.copy(top = visual.top + .05f), 1, rotated.crop)
    assertEquals(rotated.crop.top, next.top, 0f)
    val edited = requireNotNull(rotated.reframed(next, 1f, 90f))
    assertTrue(session.reframePicture(detail.id, rotated, edited, false))
    val after = session.state.value.document.pages
    session.undo()
    session.undo()
    assertEquals(note.pages, session.state.value.document.pages)
    session.redo()
    session.redo()
    assertEquals(after, session.state.value.document.pages)
    assertTrue(session.flush())
    assertTrue(session.finishIfSaved(session.state.value.document.revision))
    val disk = NotebookStore(root)
    val loaded = disk.load(note.info.id)
    assertEquals(after, loaded.pages)
    assertTrue(loaded.pages[0].isPaperBackgroundPhoto(paper))
    assertEquals(group, loaded.pages[1])
    assertEquals(other, loaded.pages[2].images.last())
    disk.verifyAsset(note.info.id, asset)

    val pageBytes = ByteArrayOutputStream()
    NotebookPrint(context, media).writePageImage(loaded, 1, pageBytes)
    val printed = requireNotNull(BitmapFactory.decodeByteArray(pageBytes.toByteArray(), 0, pageBytes.size()))
    try { printed.checkMark(group.strokes.single()) } finally { printed.recycle() }
    val export = File(directory, "out.pn")
    withContext(Dispatchers.IO) { store.export(listOf(note.info.id), export, images = media) }
    val clean = NotebookArchive.readCurrent(export).single()
    val crop = clean.pages[2].images.first()
    ZipFile(export).use { zip ->
      val blob = zip.getEntry("blobs/" + crop.asset.sha256)
      val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
      zip.getInputStream(blob).use { BitmapFactory.decodeStream(it, null, options) }
      assertEquals(144, options.outWidth)
      assertEquals(90, options.outHeight)
    }
  } finally { source.recycle() }
}

private fun Bitmap.checkMark(mark: PenStroke) {
  val row = IntArray(width)
  var count = 0
  var sumX = 0.0
  var sumY = 0.0
  for (y in 0 until height) {
    getPixels(row, 0, width, 0, y, width, 1)
    for (x in row.indices) {
      val c = row[x]
      if (Color.green(c) > 180 && Color.red(c) < 70 && Color.blue(c) < 70) {
        count++
        sumX += x + .5
        sumY += y + .5
      }
    }
  }
  assertTrue(count > 40)
  val centre = (mark.points.x(0) + mark.points.x(1)) * .5
  assertEquals(centre, 900.0 * sumX / count / width, 1.5)
  assertEquals(mark.points.y(0).toDouble(), 600.0 * sumY / count / height, 1.5)
  val pixel = getPixel((centre * width / 900).toInt(), (mark.points.y(0) * height / 600).toInt())
  assertTrue(Color.red(pixel) < 80 && Color.green(pixel) < 80 && Color.blue(pixel) < 80)
}
