package dev.pampa.pampanotes.quaderno

import android.graphics.Color
import android.os.Bundle
import androidx.test.platform.app.InstrumentationRegistry
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidPageText
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.search.NotebookSearchIndex
import dev.pampa.pampanotes.core.quaderno.search.pdfCacheKey
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.media.NotebookPdfReader
import dev.pampa.pampanotes.quaderno.output.NotebookPrint
import dev.pampa.pampanotes.quaderno.output.OversizedPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LottoARPrintedWordsDeviceTest {
  private val app = InstrumentationRegistry.getInstrumentation().targetContext
  @get:Rule val folder = TemporaryFolder(app.cacheDir)

  @Test fun ar01FromTheLibraryToTheLastSixRowsOfTheActualPdf() = runBlocking(Dispatchers.IO) {
    assumeTrue(app.packageName == "dev.pampa.pampanotes.quaderno")
    val store = NotebookStore(folder.newFolder())
    val media = NotebookMedia(app, store)
    val print = NotebookPrint(app, media)
    val source = folder.newFile("lezione.pdf")
    val rows = (1..180).map { "Riga " + it.toString().padStart(3, '0') + " lezione" }
    val line = PenStroke(brush = Brush.MONOLINE, color = Color.RED, width = 8f,
      points = InkPoints.Builder().apply {
        add(40f, 60f, 0)
        add(40f, 7420f, 1000)
      }.build())
    val page = NotePage(height = 7900f, text = PageText(rows.joinToString("\n")), strokes = listOf(line))
    val original = store.save(NotebookDocument(pages = listOf(page), paginated = false))
    source.outputStream().use { print.writePdf(listOf(original), it, emptyMap(), OversizedPolicy.FIT_PAGE) }
    val imported = media.pdfNote(source, "Dispensa", NoteInfo.ROOT)
    val asset = imported.assets().single()
    val note = store.save(imported, mapOf(asset.sha256 to source))
    assertEquals(5, note.pages.size)
    val pages = media.pdfPages()
    val text = try {
      note.pages.indices.associate { index ->
        val layout = pages.read(note.info.id, asset, index) { (it as FluidPageText).pageText(index) }
        val printed = layout.text.trim().replace(Regex("\\s+"), " ")
        if (index == 4) {
          val geometry = layout.text.indices.filter { !layout.text[it].isWhitespace() }.take(14)
            .map { layout.box(it) }
          assertEquals("Printed word boxes $geometry", rows.takeLast(6).joinToString(" "), printed)
        }
        pdfCacheKey(asset.sha256, index) to layout.text
      }
    } finally { pages.close() }
    val cache = folder.newFolder()
    NotebookSearchIndex(cache).use { it.upsert(note, text) }
    val reader = NotebookPdfReader(note.info.id, media)
    try {
      val image = reader.bitmap(note.pages.last().pdf!!, 842)
      try {
        NotebookSearchIndex(cache).use { library ->
          for (number in 175..180) {
            val term = "Riga $number"
            val result = library.search(term)
            assertFalse(result.incomplete)
            val hit = result.noteHits.single()
            assertEquals(note.pages.last().id, hit.pageId)
            val found = reader.findOnPage(note, 4, term, expected = requireNotNull(hit.position))
            val bounds = found.matches.single().bounds
            assertTrue(bounds.isNotEmpty())
            var dark = 0
            for (box in bounds) {
              for (x in (box.left * image.width).toInt() until (box.right * image.width).toInt()) {
                for (y in (box.top * image.height).toInt() until (box.bottom * image.height).toInt()) {
                  if (Color.red(image.getPixel(x, y)) < 128) dark++
                }
              }
            }
            assertTrue("The reader must highlight the printed text", dark > 8)
          }
        }
      } finally { image.recycle() }
      assertEquals(6, reader.findOnPage(note, 4, "lezione").matches.size)
      assertEquals(note, store.load(note.info.id))
    } finally { reader.dispose() }
    InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply {
      putString("stream", "\nQUADERNO_H test=AR01 pages=5 lastRows=6 verified=1\n")
    })
    Unit
  }
}
