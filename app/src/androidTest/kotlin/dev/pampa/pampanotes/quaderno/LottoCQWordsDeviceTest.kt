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
    // One which was not made by Android, with letters which are not as wide as ours: its words are as far from each other as they were.
    val written = File(context.cacheDir, "scritta.pdf").apply { writeBytes(plainPdf(listOf("Il lume e la molla di un orologio", "due parole"))) }
    val plainNote = media.pdfNote(written, "Scritta", NoteInfo.ROOT).let { store.save(it, mapOf(it.assets().single().sha256 to written)) }
    val sent = File(context.cacheDir, "scritta-uscita.pdf")
    sent.outputStream().use { NotebookPrint(real, media).writePdf(listOf(plainNote), it, searchable = true) }
    val sentNote = media.pdfNote(sent, "Scritta uscita", NoteInfo.ROOT).let { store.save(it, mapOf(it.assets().single().sha256 to sent)) }
    val sentReader = NotebookPdfReader(sentNote.info.id, media)
    val sentWords = try { sentNote.pages.map { page -> checkNotNull(sentReader.words(sentNote, page.id)).text.replace(Regex("\\s+"), " ").trim() } } finally { sentReader.dispose() }
    assertEquals(listOf("Il lume e la molla di un orologio", "due parole"), sentWords)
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

/** A PDF written by hand, as many programs make them: the letters of the document, and a space where there is one. */
internal fun plainPdf(pages: List<String>): ByteArray {
  val out = java.io.ByteArrayOutputStream()
  val at = ArrayList<Int>()
  fun put(text: String) = out.write(text.toByteArray(Charsets.ISO_8859_1))
  fun item(text: String) { at += out.size(); put("${at.size} 0 obj\n$text\nendobj\n") }
  put("%PDF-1.4\n")
  item("<< /Type /Catalog /Pages 2 0 R >>")
  item("<< /Type /Pages /Count ${pages.size} /Kids [${pages.indices.joinToString(" ") { "${4 + it * 2} 0 R" }}] >>")
  item("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /Encoding /WinAnsiEncoding >>")
  pages.forEachIndexed { i, text ->
    item("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 842 595] /Resources << /Font << /F1 3 0 R >> >> /Contents ${5 + i * 2} 0 R >>")
    val body = "BT /F1 28 Tf 100 475 Td ($text) Tj ET"
    item("<< /Length ${body.length} >>\nstream\n$body\nendstream")
  }
  val table = out.size()
  put("xref\n0 ${at.size + 1}\n0000000000 65535 f \n" + at.joinToString("") { "%010d 00000 n \n".format(it) })
  put("trailer\n<< /Size ${at.size + 1} /Root 1 0 R >>\nstartxref\n$table\n%%EOF\n")
  return out.toByteArray()
}
