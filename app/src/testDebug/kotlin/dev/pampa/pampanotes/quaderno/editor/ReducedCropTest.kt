package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View.MeasureSpec
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.ink.InkClip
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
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
class ReducedCropTest {
  @get:Rule val folder: TemporaryFolder = TemporaryFolder.builder().assureDeletion().build()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val root by lazy { folder.newFolder() }
  private val store by lazy { NotebookStore(root) }
  private val media by lazy { NotebookMedia(app, store) }

  private fun makeSource(grid: Boolean): File {
    val file = folder.newFile()
    val bitmap = Bitmap.createBitmap(2560, 800, Bitmap.Config.ARGB_8888)
    try {
      bitmap.eraseColor(Color.RED)
      Canvas(bitmap).apply {
        drawRect(100f, 101f, 200f, 194f, Paint().apply { color = Color.BLUE })
        val green = Paint().apply { color = Color.GREEN }
        if (grid) drawRect(140f, 110f, 160f, 130f, green)
        else drawRect(142f, 116f, 158f, 132f, green)
      }
      file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
    } finally { bitmap.recycle() }
    return file
  }

  private fun picture(asset: Asset) = PageImage("photo", asset, 139.5f, 160.5f, 300f, 279f,
    Crop(100f / 2560, 101f / 800, 200f / 2560, 194f / 800), rotation = 90f)

  private fun sheet(page: NotePage, preview: Bitmap) = NotebookSheet(app).apply {
    wet.enabled = false
    bitmap = { _, _ -> preview }
    bind(page, NotebookTools(), false, true)
    measure(MeasureSpec.makeMeasureSpec(900, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(600, MeasureSpec.EXACTLY))
    layout(0, 0, 900, 600)
  }

  private fun NotebookSheet.render() = Bitmap.createBitmap(900, 600, Bitmap.Config.ARGB_8888).also { draw(Canvas(it)) }

  // Pixel centres, including the half pixel. No red from the discarded part of the original in any export.
  private fun Bitmap.centre(exported: Boolean = false, columns: IntRange = 0 until width): Pair<Double, Double> {
    val row = IntArray(width)
    var count = 0
    var sx = 0.0
    var sy = 0.0
    for (y in 0 until height) {
      getPixels(row, 0, width, 0, y, width, 1)
      for (x in columns) {
        val c = row[x]
        if (exported && Color.red(c) > Color.green(c)) fail("Discarded pixel at ($x,$y)")
        if (Color.green(c) > 180 && Color.red(c) < 70 && Color.blue(c) < 70) {
          count++
          sx += x + .5
          sy += y + .5
        }
      }
    }
    assertTrue("No green detail", count > 0)
    return sx / count to sy / count
  }

  @Test fun rotatedDetailStaysUnderInkFromLiveStretchToReopenedPageAndExports() = runBlocking {
    val source = makeSource(grid = false)
    val asset = Asset(NotebookArchive.sha256(source), source.length(), "image/png")
    val photo = picture(asset)
    // At 90 degrees (150,124) is (194-124)*3 from the visible left (150), and halfway down.
    val ink = PenStroke(id = "ink", color = Color.BLACK, width = 12f, points = InkPoints.Builder().apply {
      add(348f, 300f, 0)
      add(372f, 300f, 10)
    }.build())
    val page = NotePage(width = 900f, height = 600f, images = listOf(photo), strokes = listOf(ink))
    val note = store.save(NotebookDocument(paginated = true, pages = listOf(page)), mapOf(asset.sha256 to source))
    val session = NotebookSession(note, store::save)
    val measurements = linkedMapOf<String, Pair<Double, Double>>()
    fun record(
      label: String, bitmap: Bitmap, export: Boolean = false,
      left: Double = 0.0, top: Double = 0.0, scale: Double = bitmap.width / 900.0,
    ) {
      try {
        val (x, y) = bitmap.centre(export)
        measurements[label] = left + x / scale to top + y / scale
        val penX = if (label == "before") 360.0 else 570.0
        val pixel = bitmap.getPixel(((penX - left) * scale).toInt(), ((300.0 - top) * scale).toInt())
        assertTrue("Missing ink in $label", maxOf(Color.red(pixel), Color.green(pixel), Color.blue(pixel)) < 80)
      } finally { bitmap.recycle() }
    }
    val preview = media.bitmap(note.info.id, asset, 1280)
    try {
      assertEquals(1280, preview.width)
      assertEquals(400, preview.height)
      val view = sheet(page, preview)
      view.commitPage = { before, after -> session.editFrom(before, after) }
      record("before", view.render())
      view.selection.apply {
        select(setOf(photo.id, ink.id))
        begin(Grip.RIGHT, SheetPoint(area.right.toDouble(), area.centerY().toDouble()))
        drag(SheetPoint((area.right + area.width()).toDouble(), area.centerY().toDouble()))
        record("live", view.render())
        finish()
      }
      view.clearSelection()
      record("committed", view.render())
      assertEquals(1L, media.photoDecodes)
    } finally { preview.recycle() }
    val edited = session.state.value.page
    assertEquals(558f, edited.images.single().height, .01f)
    val points = edited.strokes.single().points
    assertEquals(570f, (points.x(0) + points.x(1)) / 2, .01f)
    assertTrue(session.flush())
    assertTrue(session.finishIfSaved(session.state.value.document.revision))
    val disk = NotebookStore(root)
    val loaded = disk.load(note.info.id)
    assertEquals(edited, loaded.pages.single())
    val reopened = NotebookMedia(app, disk).bitmap(note.info.id, asset, 1280)
    try { record("reopened", sheet(loaded.pages.single(), reopened).render()) } finally { reopened.recycle() }
    val png = ByteArrayOutputStream()
    NotebookPrint(app, media).writePageImage(loaded, 0, png)
    record("PNG", requireNotNull(BitmapFactory.decodeByteArray(png.toByteArray(), 0, png.size())), true)
    val content = requireNotNull(InkClip.capture(edited, setOf(photo.id, ink.id)))
    val selection = withContext(Dispatchers.IO) { SelectionPicture.render(edited, content, { true }) { source } }
    record("selection", requireNotNull(selection), true, content.left - 8.0, content.top - 8.0, scale = 2.0)
    val file = folder.newFile()
    withContext(Dispatchers.IO) { disk.export(listOf(note.info.id), file, images = media) }
    val clean = NotebookArchive.readCurrent(file).single().pages.single()
    val image = clean.images.single()
    assertEquals(edited.images.single().copy(asset = image.asset, crop = Crop()), image)
    assertEquals(edited.strokes, clean.strokes)
    ZipFile(file).use { zip ->
      assertNull(zip.getEntry("blobs/" + asset.sha256))
      val blob = zip.getInputStream(zip.getEntry("blobs/" + image.asset.sha256)).use { BitmapFactory.decodeStream(it) }!!
      try {
        assertEquals(100, blob.width)
        assertEquals(93, blob.height)
        assertEquals(50.0 to 23.0, blob.centre(exported = true))
        record("PN", sheet(clean, blob).render())
      } finally { blob.recycle() }
    }
    println(measurements)
    for ((label, centre) in measurements) {
      assertEquals(label, if (label == "before") 360.0 else 570.0, centre.first, 1.5)
      assertEquals(label, 300.0, centre.second, 1.5)
    }
  }

  @Test fun twoCropsShareOnePreviewAndKeepTheirOwnOriginalPixelBounds() = runBlocking {
    // This marker is also aligned to the 256 x 80 decode used by the thumbnail (10:1).
    val source = makeSource(grid = true)
    val asset = Asset(NotebookArchive.sha256(source), source.length(), "image/png")
    val photo = picture(asset)
    // The exported upper edge of the first crop is 101. Scaling 100.01 directly also moves the detail.
    val first = photo.copy(crop = photo.crop.copy(top = 100.01f / 800))
    val other = PageImage("other", asset, 600f, 180f, 180f, 180f,
      Crop(120f / 2560, 102f / 800, 180f / 2560, 162f / 800))
    val page = NotePage(width = 900f, height = 600f, images = listOf(first, other))
    val note = store.save(NotebookDocument(paginated = true, pages = listOf(page)), mapOf(asset.sha256 to source))
    fun check(bitmap: Bitmap, label: String) {
      try {
        val scale = 900.0 / bitmap.width
        val (ax, ay) = bitmap.centre(columns = 0 until bitmap.width / 2)
        val (bx, by) = bitmap.centre(columns = bitmap.width / 2 until bitmap.width)
        println("$label A=(${ax * scale}, ${ay * scale}) B=(${bx * scale}, ${by * scale})")
        assertEquals(372.0, ax * scale, 1.5)
        assertEquals(300.0, ay * scale, 1.5)
        assertEquals(690.0, bx * scale, 1.5)
        assertEquals(234.0, by * scale, 1.5)
      } finally { bitmap.recycle() }
    }
    val preview = media.bitmap(note.info.id, asset, 1280)
    try {
      check(sheet(page, preview).render(), "sheet")
      assertEquals(1L, media.photoDecodes)
    } finally { preview.recycle() }
    ThumbnailSources(note.info.id, media).use {
      check(renderPageThumbnail(app, page, emptySet(), it, 384), "grid")
    }
    assertEquals(2L, media.photoDecodes)
  }

  @Test fun aReducedPreviewDoesNotPullTheDiscardedBackgroundIntoThePhoto() = runBlocking {
    val width = 5120
    val height = 800
    for (left in listOf(102, 111)) {
      val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
      val file = folder.newFile()
      try {
        bitmap.eraseColor(Color.RED)
        Canvas(bitmap).drawRect(left.toFloat(), 100f, left + 200f, 300f, Paint().apply { color = Color.BLUE })
        file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
      } finally { bitmap.recycle() }
      val asset = Asset(NotebookArchive.sha256(file), file.length(), "image/png")
      val crop = Crop(left.toFloat() / width, 100f / height, (left + 200f) / width, 300f / height)
      val image = PageImage("a", asset, 100f, 100f, 600f, 600f, crop)
      val page = NotePage(width = 800f, height = 800f, images = listOf(image))
      val note = store.save(NotebookDocument(paginated = true, pages = listOf(page)), mapOf(asset.sha256 to file))
      fun checkBlue(view: Bitmap) {
        try {
          for (x in view.width / 8 until view.width * 7 / 8) {
            assertEquals("left=$left x=$x", Color.BLUE, view.getPixel(x, view.height / 2))
          }
        } finally { view.recycle() }
      }
      for (edge in listOf(1280, 256)) {
        val preview = media.bitmap(note.info.id, asset, edge)
        try {
          val surface = Bitmap.createBitmap(800, 800, Bitmap.Config.ARGB_8888)
          PaperRenderer().draw(Canvas(surface), page, android.graphics.Matrix(), false) { _, _ -> preview }
          checkBlue(surface)
        } finally { preview.recycle() }
      }
      ThumbnailSources(note.info.id, media).use {
        checkBlue(renderPageThumbnail(app, page, emptySet(), it, 384))
      }
    }
  }

  private suspend fun edgeStripe(
    width: Int, height: Int, left: Int, jpeg: Boolean, stripe: Boolean,
  ) {
    val source = folder.newFile()
    val pixels = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
    try {
      pixels.eraseColor(Color.BLACK)
      val canvas = Canvas(pixels)
      canvas.drawRect(left.toFloat(), 100f, left + 200f, 300f, Paint().apply { color = Color.WHITE })
      if (stripe) canvas.drawRect(left.toFloat(), 160f, left + 3f, 240f, Paint().apply { color = Color.GREEN })
      source.outputStream().use {
        assertTrue(pixels.compress(if (jpeg) Bitmap.CompressFormat.JPEG else Bitmap.CompressFormat.PNG, 100, it))
      }
    } finally { pixels.recycle() }
    val asset = Asset(NotebookArchive.sha256(source), source.length(), if (jpeg) "image/jpeg" else "image/png")
    val crop = Crop(left.toFloat() / width, 100f / height, (left + 200f) / width, 300f / height)
    val image = PageImage("box", asset, 100f, 100f, 400f, 400f, crop)
    val page = NotePage(width = 600f, height = 600f, images = listOf(image))
    val note = store.save(NotebookDocument(paginated = true, pages = listOf(page)), mapOf(asset.sha256 to source))
    val preview = media.bitmap(note.info.id, asset, 1280)
    val surface = Bitmap.createBitmap(600, 600, Bitmap.Config.ARGB_8888)
    try {
      PaperRenderer().draw(Canvas(surface), page, android.graphics.Matrix(), false) { _, _ -> preview }
      if (stripe) {
        assertEquals(Color.GREEN, preview.getPixel(25, 50))
        assertTrue("The whole marker disappeared at height $height",
          (100 until 114).any { surface.getPixel(it, 300) == Color.GREEN })
      } else {
        for (x in 100 until 500) {
          val channel = Color.green(surface.getPixel(x, 300))
          assertTrue("width=$width jpeg=$jpeg x=$x value=$channel", channel >= 245)
        }
      }
    } finally { surface.recycle(); preview.recycle() }
  }

  @Test fun verticalRoundingCannotHideADetailOnTheLeftEdge() = runBlocking {
    for (height in listOf(800, 801)) edgeStripe(5120, height, 101, jpeg = false, stripe = true)
  }

  @Test fun anAveragedJpegSampleAtTheCropEdgeCannotBringBackTheBlackBackground() = runBlocking {
    edgeStripe(5120, 800, 102, jpeg = true, stripe = false)
  }

  @Test fun scaledPngsDoNotExtendMixedPixelsBeyondTheirSample() = runBlocking {
    edgeStripe(3840, 800, 103, jpeg = false, stripe = false)
    edgeStripe(3000, 800, 105, jpeg = false, stripe = false)
  }
}
