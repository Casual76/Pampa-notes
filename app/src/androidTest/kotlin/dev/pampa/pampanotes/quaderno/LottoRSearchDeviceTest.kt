package dev.pampa.pampanotes.quaderno

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Rect
import android.view.View.MeasureSpec
import androidx.core.graphics.createBitmap
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.search.NotebookSearchIndex
import dev.pampa.pampanotes.core.quaderno.search.SearchSource
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import dev.pampa.pampanotes.quaderno.editor.SpokenPassages
import dev.pampa.pampanotes.quaderno.editor.VoiceSearchMark
import dev.pampa.pampanotes.quaderno.editor.textIn
import dev.pampa.pampanotes.quaderno.tools.EditorTool
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Test

/** Only synthetic material in the lab. No activity, microphone, system clipboard or personal library. */
class LottoRSearchDeviceTest : LongNoteDeviceBench() {
  @Test fun r01ReopenAndLocateTheCellAndTheLastTranscriptSection() = probe("R01", generate = false) {
    val term = "ambra viola"
    val table = TextTable("t", 11, listOf(listOf("esempio", "", term)))
    val body = PageText("ambra verde\n", tables = listOf(table))
    val page = NotePage(id = "p", text = body)
    val version = RecordingVersion(id = "v", text = "onda\n".repeat(16_000) + "caffe\u0300 lunare", model = "Locale")
    val rec = Recording(id = "r", parts = emptyList(), versions = listOf(version), currentVersion = version.id)
    val doc = NotebookDocument(NoteInfo(id = "n"), pages = listOf(page), recordings = listOf(rec), revision = 1)
    doc.validate()
    val cache = context.cacheDir.resolve("derived")
    NotebookSearchIndex(cache).use { it.upsert(doc) }
    NotebookSearchIndex(cache).use { index ->
      val match = SearchJump.fromHit(index.search(term).noteHits.single(), term)
      val position = checkNotNull(match.position)
      assertTrue(position.appliesTo(doc))
      val cell = position.source as SearchSource.Cell
      assertEquals(SearchSource.Cell("p", "t", 0, 2), cell)
      val voice = SearchJump.fromHit(index.search("caffe lunare").transcriptHits.single(), "caffe lunare")
      val target = checkNotNull(voice.position)
      assertTrue(target.appliesTo(doc))
      val source = target.source as SearchSource.Voice
      val mark = VoiceSearchMark(source.recordingId, source.versionId, source.bookmarkId, target.start, target.end)
      assertEquals(80_000, mark.start)
      assertEquals(version.text, mark.textIn(doc))
      val sections = SpokenPassages(rec, version)
      val section = sections.pages.indexOfFirst { mark.start in it }
      assertEquals(200, section)
      assertEquals("caffe\u0300 lunare", version.text.substring(sections.pages[section]))

      withContext(Dispatchers.Main.immediate) {
        val sheet = NotebookSheet(context)
        val keyboard = NotebookTools(selected = EditorTool.TEXT)
        sheet.bind(doc.pages, 0, keyboard, dark = false, paginated = false, fromLibrary = true)
        sheet.measure(MeasureSpec.makeMeasureSpec(720, MeasureSpec.EXACTLY),
          MeasureSpec.makeMeasureSpec(440, MeasureSpec.EXACTLY))
        sheet.layout(0, 0, 720, 440)
        assertFalse(sheet.editor.isFocused)
        val selection = sheet.editor.selectionStart to sheet.editor.selectionEnd
        sheet.readingMark.visitCell(page.id, body, cell.tableId, cell.row, cell.column,
          position.start, position.end, Color.RED)
        assertTrue(sheet.readingMark.visible)
        val marked = pixels(sheet)
        sheet.readingMark.clear()
        val plain = pixels(sheet)
        val changed = Rect()
        for (i in marked.indices) {
          if (marked[i] == plain[i]) continue
          val x = i % sheet.width
          val y = i / sheet.width
          changed.union(x, y, x + 1, y + 1)
        }
        assertFalse(changed.isEmpty)
        assertTrue("Wrong column $changed", changed.centerX() > sheet.width * .6)
        assertEquals(selection, sheet.editor.selectionStart to sheet.editor.selectionEnd)
        assertFalse(sheet.editor.isFocused)
        assertEquals(page, sheet.page)
      }
      report("phase=verified row=1 column=3 voiceSection=" + (section + 1) + " voiceStart=" + mark.start)
    }
  }

  private fun pixels(sheet: NotebookSheet): IntArray {
    val bitmap = createBitmap(sheet.width, sheet.height, Bitmap.Config.ARGB_8888)
    try {
      sheet.draw(Canvas(bitmap))
      return IntArray(sheet.width * sheet.height).also {
        bitmap.getPixels(it, 0, sheet.width, 0, 0, sheet.width, sheet.height)
      }
    } finally { bitmap.recycle() }
  }
}
