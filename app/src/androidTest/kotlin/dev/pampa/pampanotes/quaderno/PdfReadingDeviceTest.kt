package dev.pampa.pampanotes.quaderno

import android.graphics.Color
import android.os.Bundle
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidPageText
import dev.pampa.pampanotes.core.quaderno.search.NotebookSearchIndex
import dev.pampa.pampanotes.core.quaderno.search.pdfCacheKey
import androidx.test.platform.app.InstrumentationRegistry
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.media.NotebookPdfReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class PdfReadingDeviceTest {
  private val context = InstrumentationRegistry.getInstrumentation().targetContext
  @get:Rule val folder = TemporaryFolder(context.cacheDir)

  @Test fun textMatchesOutlineAndLinksUseOnlyTheRemainingNotebookPages() = runBlocking(Dispatchers.IO) {
    assumeTrue(context.packageName == "dev.pampa.pampanotes.quaderno")
    val file = folder.newFile("example.pdf").apply { writeBytes(syntheticPdf()) }
    val store = NotebookStore(folder.newFolder())
    val media = NotebookMedia(context, store)
    val raw = media.pdfNote(file, "Indice", NoteInfo.ROOT)
    val note = store.save(raw.copy(pages = listOf(
      raw.pages[2], NotePage(text = PageText("Prisma")), raw.pages[0], raw.pages[2].copy(id = newId()),
    )), mapOf(raw.assets().single().sha256 to file))
    assertTrue(file.delete())
    val reader = NotebookPdfReader(note.info.id, media)
    try {
      val result = reader.find(note, "prisma")
      assertFalse(result.truncated)
      assertEquals(0, result.unavailable)
      assertEquals(listOf(0, 2, 3), result.matches.map { it.page.index })
      assertTrue(result.matches.all { it.bounds.isNotEmpty() })
      assertTrue(reader.find(note, "scartata").matches.isEmpty())
      val details = reader.inspect(note, note.pages[2].id)
      assertTrue(details.text.contains("Prisma"))
      assertEquals(listOf(0), details.outline.map { it.page.index })
      assertEquals(listOf(0), details.links.map { it.page.index })
      val bitmap = reader.bitmap(note.pages[2].pdf!!, 800)
      try {
        val box = result.matches[1].bounds.first()
        var ink = 0
        for (x in (box.left * bitmap.width).toInt() until (box.right * bitmap.width).toInt()) {
          for (y in (box.top * bitmap.height).toInt() until (box.bottom * bitmap.height).toInt()) {
            if (Color.red(bitmap.getPixel(x, y)) < 128) ink++
          }
        }
        assertTrue("The found characters must lie in the rendered box", ink > 1)
      } finally { bitmap.recycle() }
      assertEquals(note, store.load(note.info.id))
    } finally { reader.dispose() }
    Unit
  }

  /** A 500-page notebook with two distinct PDF sources. Only real engine text enters the index. */
  @Test fun w01ARealPdfResultStillIdentifiesTheFiveHundredthPage() = runBlocking(Dispatchers.IO) {
    assumeTrue(context.packageName == "dev.pampa.pampanotes.quaderno")
    val file = folder.newFile("libro.pdf").apply { writeBytes(syntheticPdf(dense = true)) }
    val store = NotebookStore(folder.newFolder())
    val media = NotebookMedia(context, store)
    val raw = media.pdfNote(file, "Dispensa", NoteInfo.ROOT)
    val copies = List(499) { raw.pages.first().copy(id = newId()) } + raw.pages[2]
    val asset = raw.assets().single()
    val note = store.save(raw.copy(pages = copies), mapOf(asset.sha256 to file))
    assertTrue(file.delete())
    val pages = media.pdfPages()
    val text = try {
      listOf(0, 2).associate { source ->
        val value = pages.read(note.info.id, asset, source) { pdf ->
          (pdf as FluidPageText).pageText(source).text
        }
        pdfCacheKey(asset.sha256, source) to value
      }
    } finally { pages.close() }
    val first = text.getValue(pdfCacheKey(asset.sha256, 0))
    assertTrue(first.length * 499 > 512_000)
    val dir = folder.newFolder()
    NotebookSearchIndex(dir).use { it.upsert(note, text) }
    val hit = NotebookSearchIndex(dir).use {
      val response = it.search("vetro")
      assertFalse(response.incomplete)
      response.noteHits.single()
    }
    assertEquals(499, hit.pageIndex)
    assertEquals(note.pages.last().id, hit.pageId)
    val reader = NotebookPdfReader(note.info.id, media)
    try {
      val result = reader.findOnPage(note, 499, "vetro", expected = requireNotNull(hit.position))
      val match = result.matches.single()
      assertEquals(hit.pageId, match.page.id)
      assertTrue(match.bounds.isNotEmpty())
      val bitmap = reader.bitmap(note.pages.last().pdf!!, 800)
      try {
        val box = match.bounds.first()
        var ink = 0
        for (x in (box.left * bitmap.width).toInt() until (box.right * bitmap.width).toInt()) {
          for (y in (box.top * bitmap.height).toInt() until (box.bottom * bitmap.height).toInt()) {
            if (Color.red(bitmap.getPixel(x, y)) < 128) ink++
          }
        }
        assertTrue("The highlighted word must contain printed ink", ink > 1)
      } finally { bitmap.recycle() }
      assertEquals(note, store.load(note.info.id))
    } finally { reader.dispose() }
    InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply {
      putString("stream", "\nQUADERNO_H test=W01 pages=500 sourcePages=2 firstLength=" + first.length + " verified=1\n")
    })
    Unit
  }

  /** Three ASCII pages, one internal link and two bookmarks. No dependency on fonts installed by the test. */
  private fun syntheticPdf(dense: Boolean = false): ByteArray {
    fun page(stream: Int, extra: String = "") = "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 360 480] " +
      "/Resources << /Font << /F1 9 0 R >> >> /Contents $stream 0 R $extra >>"
    fun text(words: String): String {
      val command = if (dense && words == "Prisma e luce") buildString {
        append("BT /F1 8 Tf 20 450 Td ")
        repeat(34) { append("(Prisma e luce. Un raggio attraversa la lente.) Tj 0 -12 Td ") }
        append("ET\n")
      } else "BT /F1 18 Tf 42 310 Td ($words) Tj ET\n"
      return "<< /Length " + command.length + " >>\nstream\n" + command + "endstream"
    }
    val objects = listOf(
      "<< /Type /Catalog /Pages 2 0 R /Outlines 10 0 R >>",
      "<< /Type /Pages /Count 3 /Kids [3 0 R 4 0 R 5 0 R] >>",
      page(6, "/Annots [13 0 R]"), page(7), page(8),
      text("Prisma e luce"), text("Pagina scartata"), text("Prisma di vetro"),
      "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
      "<< /Type /Outlines /First 11 0 R /Last 12 0 R /Count 2 >>",
      "<< /Title (Scartata) /Parent 10 0 R /Next 12 0 R /Dest [4 0 R /Fit] >>",
      "<< /Title (Vetro) /Parent 10 0 R /Prev 11 0 R /Dest [5 0 R /Fit] >>",
      "<< /Type /Annot /Subtype /Link /Rect [20 200 160 240] /Border [0 0 0] /Dest [5 0 R /Fit] >>",
    )
    val body = StringBuilder("%PDF-1.6\n")
    val xref = StringBuilder("xref\n0 14\n0000000000 65535 f \n")
    for ((offset, obj) in objects.withIndex()) {
      xref.append(body.length.toString().padStart(10, '0')).append(" 00000 n \n")
      body.append(offset + 1).append(" 0 obj\n").append(obj).append("\nendobj\n")
    }
    val end = body.length
    return body.append(xref).append("trailer\n<< /Size 14 /Root 1 0 R >>\nstartxref\n$end\n%%EOF\n")
      .toString().toByteArray(Charsets.US_ASCII)
  }
}
