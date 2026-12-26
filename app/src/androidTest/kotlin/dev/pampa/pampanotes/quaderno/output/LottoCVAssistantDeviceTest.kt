package dev.pampa.pampanotes.quaderno.output

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.LongNoteDeviceBench
import dev.pampa.pampanotes.quaderno.NotebookFiles
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.media.NotebookPdfReader
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.zip.ZipFile
import org.junit.Assert.*
import org.junit.Test

/** Lotto CV · A lesson with a handout, a drawing and a voice, as an assistant receives it: also on the first Android it runs on. */
class LottoCVAssistantDeviceTest : LongNoteDeviceBench() {
  @Test fun cv01ALessonGoesToAnAssistant() = probe("CV01", generate = false) {
    val own = File(context.cacheDir, "files").apply { mkdirs() }
    val real = object : ContextWrapper(context.baseContext) {
      override fun getApplicationContext(): Context = this
      override fun getFilesDir(): File = own
    }
    val slides = File(context.cacheDir, "slide.pdf")
    PdfDocument().apply {
      for (n in 1..3) startPage(PdfDocument.PageInfo.Builder(842, 595, n).create()).let { page -> page.canvas.drawText("Rifrazione $n", 90f, 90f, Paint().apply { textSize = 30f }); finishPage(page) }
      slides.outputStream().use(::writeTo)
      close()
    }
    val store = NotebookStore(library)
    // Who opens a PDF asks for the application itself.
    val media = NotebookMedia(context.baseContext, store)
    val handout = media.pdfNote(slides, "", NoteInfo.ROOT)
    val at = 1_760_000_000_000
    val stroke = PenStroke(points = InkPoints.Builder().apply { add(100f, 100f, 0); add(300f, 300f, 20) }.build())
    val said = "Buongiorno a tutti. Domani si parla di lenti."
    val part = RecordingPart("p", Asset("a".repeat(64), 10, "audio/mp4"), 60_000)
    val note = store.save(NotebookDocument(NoteInfo("lezione", "Ottica"), paginated = true,
      pages = listOf(NotePage(id = "solo", text = PageText("Solo parole.")), NotePage(id = "segno", text = PageText("Lo schema:"), strokes = listOf(stroke))) + handout.pages,
      recordings = listOf(Recording("r", "Lezione 7", listOf(part), listOf(RecordingVersion("v", said, "m", listOf(TextAnchor(0, 19, AudioAnchor("p", 0, 2_000)), TextAnchor(27, 45, AudioAnchor("p", 30_000, 32_000))),
        listOf(VoiceSpan(0, 19, "p", "Marco"), VoiceSpan(20, 45, "p", "Elena")))), "v", startedAt = at)), missingMedia = setOf(part.asset.sha256)), mapOf(handout.assets().single().sha256 to slides))
    val out = File(context.cacheDir, "assistente.zip")
    NotebookFiles(real, store, media).assistant.write(listOf(note.info.id), out)
    val pages = File(context.cacheDir, "pagine.pdf")
    ZipFile(out).use { zip ->
      val all = zip.entries().asSequence().filter { !it.isDirectory }.toList()
      fun text(name: (String) -> Boolean) = all.filter { name(it.name) }.map { entry -> zip.getInputStream(entry).use { it.readBytes() }.decodeToString() }
      val notes = text { "/notes/" in it }
      val voice = notes.single { "Buongiorno" in it }
      assertTrue(voice, "**Marco:** Buongiorno a tutti." in voice && "**Elena:** Domani si parla di lenti." in voice)
      assertTrue(voice, Instant.ofEpochMilli(at).atZone(ZoneId.systemDefault()).toLocalDate().toString() in voice)
      assertTrue(notes.single { "Solo parole." in it }, "handwritten_pages: 4" in notes.single { "Solo parole." in it })
      assertTrue("Ottica" in text { it.endsWith("INDEX.md") }.single())
      zip.getInputStream(all.single { it.name.endsWith(".pdf") }).use { input -> pages.outputStream().use { input.copyTo(it) } }
    }
    val seen = media.pdfNote(pages, "Pagine", NoteInfo.ROOT)
    assertEquals("the page with only words is not printed", 4, seen.pages.size)
    val back = store.save(seen, mapOf(seen.assets().single().sha256 to pages))
    val reader = NotebookPdfReader(back.info.id, media)
    val last = try { reader.words(back, back.pages.last().id)?.text.orEmpty() } finally { reader.dispose() }
    assertTrue(last, "Rifrazione" in last && "3" in last)
    assertTrue("nothing is left behind", real.cacheDir.listFiles().orEmpty().none { it.name.startsWith("quaderno-assistant-") })
    report("phase=verified zip=${out.length()} pdf=${pages.length()}")
  }
}
