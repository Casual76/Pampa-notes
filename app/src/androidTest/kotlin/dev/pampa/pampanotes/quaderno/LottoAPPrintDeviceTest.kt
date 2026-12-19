package dev.pampa.pampanotes.quaderno

import android.graphics.Color
import android.net.Uri
import android.os.Bundle
import android.os.Parcel
import androidx.lifecycle.SavedStateHandle
import androidx.test.platform.app.InstrumentationRegistry
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidPageText
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.output.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LottoAPPrintDeviceTest {
  private val app = InstrumentationRegistry.getInstrumentation().targetContext
  @get:Rule val folder = TemporaryFolder(app.cacheDir)

  @Test fun ap01ThePrintedLessonKeepsTheTextScaleAndManualBreaks() = runBlocking(Dispatchers.IO) {
    assumeTrue(app.packageName == "dev.pampa.pampanotes.quaderno")
    val store = NotebookStore(folder.newFolder())
    val media = NotebookMedia(app, store)
    val print = NotebookPrint(app, media)
    fun note(id: String, height: Float, end: Float, body: String = ""): NotebookDocument {
      val stroke = PenStroke(brush = Brush.MONOLINE, color = Color.RED, width = 8f,
        points = InkPoints.Builder().apply {
          add(40f, 60f, 0)
          add(40f, end, 1000)
        }.build())
      val page = NotePage(id = id + "p", height = height, text = PageText(body), strokes = listOf(stroke))
      return store.save(NotebookDocument(info = NoteInfo(id = id), pages = listOf(page), paginated = false))
    }
    val lines = (1..180).map { "Riga " + it.toString().padStart(3, '0') + " lezione" }
    val lesson = note("lesson", 7900f, 7420f, lines.joinToString("\n"))
    val auto = note("automatic", 1780f, 1460f)
    val manual = note("chosen", 1780f, 1460f)
    val docs = listOf(lesson, auto, manual)
    val cuts = mapOf(breakKey(manual.info.id, manual.pages.single().id) to listOf(1527f))
    val split = print.dryRunPdf(docs, cuts, OversizedPolicy.SPLIT)
    val fit = print.dryRunPdf(docs, cuts, OversizedPolicy.FIT_PAGE)
    assertEquals(8, fit.outputPages)
    assertEquals(split.continuousSheets, fit.continuousSheets)
    assertEquals(listOf(5, 1, 2), fit.continuousSheets.map { it.slices.size })
    assertTrue(fit.continuousSheets.first().slices.none { it.fitToPage })
    val target = folder.newFile("lezione.pdf")
    target.outputStream().use { print.writePdf(docs, it, cuts, OversizedPolicy.FIT_PAGE) }
    val imported = media.pdfNote(target, "Controllo", NoteInfo.ROOT)
    val asset = imported.assets().single()
    val note = store.save(imported, mapOf(asset.sha256 to target))
    assertEquals(fit.outputPages, note.pages.size)

    val rows = mutableListOf<String>()
    var capitalHeight = 0f
    val paper = PrintText(app, lesson.pages.single())
    val rendered = media.pdfPages()
    try {
      for (index in note.pages.indices) {
        val layout = rendered.read(note.info.id, asset, index) { (it as FluidPageText).pageText(index) }
        val text = layout.text
        // A sparse page can make PDFium insert CRLF between letters on the same
        // baseline. Check each printed glyph against its physical row and the scale
        // of the first page, independently of those inferred separators.
        val slice = fit.continuousSheets.first().slices.getOrNull(index)
        val expected = paper.lines.withIndex().filter { slice != null &&
          it.value.top >= slice.top && it.value.bottom <= slice.bottom }
        val printed = expected.map { StringBuilder() }
        var rowIndex = 0
        for (i in text.indices) {
          if (text[i].isWhitespace()) continue
          val bounds = requireNotNull(layout.box(i)) { "No box for character $i on page ${index + 1}" }
          val y = requireNotNull(slice).top + bounds.center.y * a4Capacity(lesson.pages.single().width)
          while (rowIndex < expected.size && y >= expected[rowIndex].value.bottom) rowIndex++
          assertTrue("Unexpected character $i at $y on page ${index + 1}",
            rowIndex < expected.size && y >= expected[rowIndex].value.top)
          printed[rowIndex].append(text[i])
          if (text[i] == 'R') {
            if (capitalHeight == 0f) capitalHeight = bounds.height
            assertEquals("Scale on page ${index + 1}", capitalHeight, bounds.height, capitalHeight * 0.02f)
          }
        }
        val found = printed.map { it.toString() }
        rows += found
        val bitmap = rendered.render(note.info.id, asset, index, 842) {}
        try {
          // A 40-unit margin stays in the same horizontal position on all A4 sheets.
          val x = (40f * bitmap.width / 1080f).toInt()
          var red = 0
          var ink = 0
          val row = IntArray(bitmap.width)
          for (y in 0 until bitmap.height) {
            bitmap.getPixels(row, 0, row.size, 0, y, row.size, 1)
            if (Color.red(row[x]) > 160 && Color.blue(row[x]) < 120) red++
            for (p in row) if (Color.red(p) < 120) ink++
          }
          if (index == 7) assertEquals(0, red) else assertTrue("Margin line on page " + (index + 1), red > bitmap.height / 2)
          val details = "Page ${index + 1}, ink=$ink, characters=${text.length}"
          assertEquals(details, expected.isNotEmpty(), ink > 100)
          assertEquals(details, expected.map { lines[it.index].replace(" ", "") }, found)
        } finally { bitmap.recycle() }
      }
    } finally { rendered.close() }
    assertEquals(lines.map { it.replace(" ", "") }, rows)
    assertEquals(lesson, store.load(lesson.info.id))
    InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply {
      putString("stream", "\nQUADERNO_H test=AP01 lesson=5 automatic=1 manual=2 lines=180 verified=1\n")
    })
    Unit
  }

  @Test fun ap02ThePickerReturnsTheSameManualPagesAndFit() = runBlocking(Dispatchers.IO) {
    assumeTrue(app.packageName == "dev.pampa.pampanotes.quaderno")
    val store = NotebookStore(folder.newFolder())
    val media = NotebookMedia(app, store)
    fun save(id: String, x: Float, endX: Float, bottom: Float): NotebookDocument {
      val stroke = PenStroke(brush = Brush.MONOLINE, color = Color.RED, width = 12f,
        points = InkPoints.Builder().apply { add(x, 60f, 0); add(endX, bottom, 1000) }.build())
      val page = NotePage(id = id + "p", height = 4600f, strokes = listOf(stroke))
      return store.save(NotebookDocument(info = NoteInfo(id = id), pages = listOf(page), paginated = false))
    }
    val margin = save("margin", 40f, 108f, 4480f)
    val drawing = save("drawing", 540f, 540f, 3750f)
    val docs = listOf(margin, drawing)
    val desired = mapOf(breakKey(margin.info.id, margin.pages.single().id) to listOf(1150.5f, 2560.25f, 3950f, 4510f))
    val policy = OversizedPolicy.FIT_PAGE
    val plan = NotebookPrint(app, media).dryRunPdf(docs, desired, policy)
    assertEquals(6, plan.outputPages)
    assertEquals(desired.values.single(), plan.continuousSheets.first().autoBreaks)
    assertTrue(plan.continuousSheets.last().slices.single().fitToPage)
    val settings = withContext(Dispatchers.Main) {
      val state = SavedStateHandle()
      PendingPrint(state).prepare(desired, policy)
      val out = Bundle()
      for (key in state.keys()) out.putBundle(key, state.get<Bundle>(key))
      val parcel = Parcel.obtain()
      try {
        parcel.writeBundle(out)
        parcel.setDataPosition(0)
        val restored = requireNotNull(parcel.readBundle(javaClass.classLoader))
        val copy = SavedStateHandle(restored.keySet().associateWith { restored.getBundle(it) })
        requireNotNull(PendingPrint(copy).take())
      } finally { parcel.recycle() }
    }
    val request = ExportRequest(docs.map { it.info.id }, false, NotebookFormat.PDF, settings.breaks, settings.policy)
    val target = folder.newFile("salti.pdf")
    val delivery = NotebookFiles(app, store, media).export(request, Uri.fromFile(target))
    assertTrue(delivery.failures.isEmpty())
    val imported = media.pdfNote(target, "Controllo", NoteInfo.ROOT)
    val asset = imported.assets().single()
    val note = store.save(imported, mapOf(asset.sha256 to target))
    assertEquals(plan.outputPages, note.pages.size)
    media.pdfPages().use { rendered ->
      for ((index, slice) in plan.continuousSheets.first().slices.withIndex()) {
        val bitmap = rendered.render(note.info.id, asset, index, 842) {}
        try {
          val scale = bitmap.width / 1080f
          var red = 0
          for (row in 0 until bitmap.height) {
            val y = slice.top + row / scale
            val x = (scale * (40f + 68f * (y - 60f) / (4480f - 60f))).toInt()
            val color = bitmap.getPixel(x, row)
            if (Color.red(color) > 160 && Color.blue(color) < 120) red++
          }
          val expected = (minOf(4480f, slice.bottom) - maxOf(60f, slice.top)).coerceAtLeast(0f) * scale
          if (index == 4) assertEquals("The chosen blank page is still there", 0, red)
          else assertEquals("Ink on page " + (index + 1), expected, red.toFloat(), 12f)
        } finally { bitmap.recycle() }
      }
    }
    InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply {
      putString("stream", "\nQUADERNO_H test=AP02 manual=4 retainedBlank=1 fitted=1 pages=6 verified=1\n")
    })
    Unit
  }
}
