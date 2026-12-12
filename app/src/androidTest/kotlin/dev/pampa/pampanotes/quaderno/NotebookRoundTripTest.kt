package dev.pampa.pampanotes.quaderno

import android.graphics.Color
import android.graphics.pdf.PdfDocument
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NotebookRoundTripTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  @get:Rule val folder = TemporaryFolder(context.cacheDir)

  @Test fun aLongDrawingSurvivesIncrementalAppendsAndACleanCopy() = runBlocking(Dispatchers.IO) {
    assumeTrue(context.packageName == "dev.pampa.pampanotes.quaderno")
    val directory = folder.newFolder()
    val store = NotebookStore(directory)
    var note = store.save(NotebookDocument(info = NoteInfo(title = "Appunti sintetici")))
    val points = InkPoints.Builder().apply {
      repeat(640) { add(100f + it, 550f + it, 4 * it, .75f, .4f, -.1f) }
    }.build()
    repeat(5) {
      val old = note.pages.single()
      val edited = old.copy(strokes = old.strokes + PenStroke(points = points), text = PageText("Appunti " + it))
      note = store.save(note.copy(pages = listOf(edited)))
    }
    val reopened = NotebookStore(directory).load(note.info.id)
    assertEquals(note, reopened)
    val media = NotebookMedia(context, store)
    val files = NotebookFiles(context, store, media)
    val output = folder.newFile("Quaderno.pn")
    val request = ExportRequest(listOf(note.info.id), false, NotebookFormat.PN)
    assertEquals(1, files.export(request, Uri.fromFile(output)).completed)
    val portable = NotebookArchive.readCurrent(output).single()
    assertEquals(note.pages, portable.pages)
    val reimported = store.importCurrent(output).single()
    assertNotEquals(note.info.id, reimported.info.id)
    assertEquals(reopened.pages, store.load(reimported.info.id).pages)
  }

  @Test fun isolatedPdfServiceRendersOnlyThePagesStillLinkedAfterTwoExports() = runBlocking(Dispatchers.IO) {
    assumeTrue(context.packageName == "dev.pampa.pampanotes.quaderno")
    val source = folder.newFile("start.pdf")
    val pdf = PdfDocument()
    try {
      listOf(Color.RED, Color.BLUE).forEachIndexed { index, color ->
        val page = pdf.startPage(PdfDocument.PageInfo.Builder(360, 540, index + 1).create())
        page.canvas.drawColor(color)
        pdf.finishPage(page)
      }
      source.outputStream().use { pdf.writeTo(it) }
    } finally { pdf.close() }
    val library = NotebookStore(folder.newFolder())
    val media = NotebookMedia(context, library)
    val files = NotebookFiles(context, library, media)
    val prepared = media.pdfNote(source, "Sintetico", "root")
    assertEquals(2, prepared.pages.size)
    val original = prepared.assets().single()
    val edited = prepared.copy(pages = listOf(prepared.pages.last()))
    var note = library.save(edited, mapOf(original.sha256 to source))
    assertTrue(source.delete())
    repeat(2) { number ->
      val request = ExportRequest(listOf(note.info.id), false, NotebookFormat.PN)
      val path = folder.newFile("current-$number.pn")
      assertEquals(1, files.export(request, Uri.fromFile(path)).completed)
      note = library.importCurrent(path).single()
      val copy = note.pages.single().pdf!!
      assertEquals(0, copy.index)
      assertNotEquals(original.sha256, copy.asset.sha256)
      val bitmap = media.bitmap(note.info.id, copy.asset, 160, copy.index)
      try {
        assertEquals(Color.BLUE, bitmap.getPixel(bitmap.width / 2, bitmap.height / 2))
      } finally { bitmap.recycle() }
    }
  }

  @Test fun rotatedSelectionKeepsOnlyTheInsideOfTheCropInItsEditablePn() = runBlocking(Dispatchers.IO) {
    assumeTrue(context.packageName == "dev.pampa.pampanotes.quaderno")
    val store = NotebookStore(folder.newFolder())
    val media = NotebookMedia(context, store)
    val input = folder.newFile()
    val image = android.graphics.Bitmap.createBitmap(20, 20, android.graphics.Bitmap.Config.ARGB_8888)
    image.eraseColor(Color.BLUE)
    for (x in 1 until 19) for (y in 1 until 19) image.setPixel(x, y, Color.RED)
    try {
      input.outputStream().use { assertTrue(image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)) }
    } finally { image.recycle() }
    val raw = media.imageNote(input, "Figure", NoteInfo.ROOT)
    val picture = raw.pages.single().images.single().copy(crop = Crop(.05f, .05f, .95f, .95f))
    val stroke = PenStroke(points = InkPoints.Builder().apply {
      add(490f, 600f, 0)
      add(590f, 610f, 80)
    }.build())
    val typed = PageText("Esercizio", listOf(TextSpan(1, 4, TextStyle(italic = true))))
    val page = raw.pages.single().copy(images = listOf(picture), strokes = listOf(stroke), text = typed)
    val result = requireNotNull(dev.pampa.pampanotes.core.quaderno.ink.SelectionEdits.adjust(
      page, setOf(picture.id, stroke.id), .75f, 90f, Color.GREEN))
    val note = store.save(raw.copy(pages = listOf(result)), mapOf(picture.asset.sha256 to input))
    assertTrue(input.delete())
    val output = folder.newFile("exercise.pn")
    val files = NotebookFiles(context, store, media)
    val request = ExportRequest(listOf(note.info.id), false, NotebookFormat.PN)
    assertEquals(1, files.export(request, Uri.fromFile(output)).completed)
    val imported = store.importCurrent(output).single()
    val restored = imported.pages.single()
    assertEquals(typed, restored.text)
    assertEquals(result.strokes, restored.strokes)
    val clean = restored.images.single()
    assertEquals(Crop(), clean.crop)
    assertEquals(90f, clean.rotation, 0f)
    assertNotEquals(picture.asset.sha256, clean.asset.sha256)
    val interior = media.bitmap(imported.info.id, clean.asset, 18)
    try {
      assertEquals(18, interior.width)
      assertEquals(18, interior.height)
      for (x in 0 until 18) for (y in 0 until 18) assertEquals(Color.RED, interior.getPixel(x, y))
    } finally { interior.recycle() }
    assertEquals(picture.asset, store.load(note.info.id).pages.single().images.single().asset)
  }
}
