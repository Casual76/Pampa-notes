package dev.pampa.pampanotes.quaderno

import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.media.NotebookPdfReader
import dev.pampa.pampanotes.quaderno.output.NotebookPrint
import java.io.File
import org.junit.Assert.*
import org.junit.Test

/** Lotto CQ · A handout with notes on it goes out, comes in on another device, and its words can still be found. */
class LottoCQWordsDeviceTest : LongNoteDeviceBench() {
  @Test fun cq01TheWordsOfAHandoutAreStillThere() = probe("CQ01", generate = false) {
    val real = context.baseContext
    val file = File(context.cacheDir, "slide.pdf")
    PdfDocument().apply {
      // More than what is written at once: the pieces are joined, and each has its own letters.
      for (n in 1..13) {
        val sheet = startPage(PdfDocument.PageInfo.Builder(842, 595, n).create())
        sheet.canvas.drawText("Rifrazione numero $n", 100f, 120f, Paint().apply { textSize = 28f; color = Color.BLACK })
        sheet.canvas.drawText("soluzione segreta", 100f, 300f, Paint().apply { textSize = 28f; color = Color.BLACK })
        finishPage(sheet)
      }
      file.outputStream().use(::writeTo)
      close()
    }
    val store = NotebookStore(library)
    val media = NotebookMedia(real, store)
    val raw = media.pdfNote(file, "Slide", NoteInfo.ROOT)
    val scale = raw.pages[0].width / 842f
    val tape = PenStroke(brush = Brush.TAPE, color = Color.YELLOW, width = 60f * scale, points = InkPoints.Builder().apply { add(90f * scale, 292f * scale, 0); add(420f * scale, 292f * scale, 30) }.build())
    val pages = raw.pages.mapIndexed { i, page -> if (i == 1) page.turnedClockwise()!! else if (i == 2) page.copy(strokes = listOf(tape)) else page }
    val note = store.save(raw.copy(pages = pages), mapOf(raw.assets().single().sha256 to file))
    val out = File(context.cacheDir, "uscito.pdf")
    out.outputStream().use { NotebookPrint(real, media).writePdf(listOf(note), it, searchable = true) }
    val again = media.pdfNote(out, "Uscito", NoteInfo.ROOT)
    val back = store.save(again, mapOf(again.assets().single().sha256 to out))
    val reader = NotebookPdfReader(back.info.id, media)
    val texts = try {
      back.pages.map { page -> checkNotNull(reader.words(back, page.id)).text.replace(Regex("\\s+"), " ") }
    } finally { reader.dispose() }
    for ((i, text) in texts.withIndex()) assertTrue("page $i: $text", text.contains("Rifrazione numero ${i + 1}"))
    assertTrue(texts[0], texts[0].contains("soluzione segreta"))
    assertFalse("under the tape: ${texts[2]}", texts[2].contains("segreta") || texts[2].contains("soluzione"))
    // On paper there is nothing to look for, and the words stay out of what goes to the printer.
    val paper = File(context.cacheDir, "stampa.pdf")
    paper.outputStream().use { NotebookPrint(real, media).writePdf(listOf(note.copy(pages = note.pages.take(1))), it) }
    val sheet = media.pdfNote(paper, "Stampa", NoteInfo.ROOT).let { store.save(it, mapOf(it.assets().single().sha256 to paper)) }
    NotebookPdfReader(sheet.info.id, media).let { plain ->
      try { assertNull("on paper", plain.words(sheet, sheet.pages[0].id)) } finally { plain.dispose() }
    }
    report("phase=verified letters=${texts.sumOf { it.length }} out=${out.length()}")
  }
}
