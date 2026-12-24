package dev.pampa.pampanotes.quaderno

import android.graphics.Color
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import dev.pampa.pampanotes.core.quaderno.ink.PrintedHighlight
import dev.pampa.pampanotes.core.quaderno.input.ScreenPoint
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.editor.NotebookSheet
import dev.pampa.pampanotes.quaderno.editor.PRINTED_ALPHA
import dev.pampa.pampanotes.quaderno.editor.printedReader
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.media.NotebookPdfReader
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.*
import org.junit.Test

/** Lotto CA · The words of a real PDF, read by the real reader in its own process and touched on a real window. */
class LottoCAPrintedDeviceTest : LongNoteDeviceBench() {
  @Test fun ca01AFingerTakesTheWordsOfAHandoutAndHighlightsThem() = probe("CA01", generate = false) {
    val real = context.baseContext
    val lines = listOf("La luce", "Il vetro cambia la direzione dei raggi: e' la defini-", "zione di rifrazione, perché il mezzo è più denso.", "ace")
    val file = File(context.cacheDir, "dispensa.pdf")
    PdfDocument().run {
      val page = startPage(PdfDocument.PageInfo.Builder(595, 842, 1).create())
      val ink = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = 14f }
      lines.forEachIndexed { i, line -> page.canvas.drawText(line, 60f, 100f + i * 22f, ink) }
      finishPage(page)
      file.outputStream().use(::writeTo)
      close()
    }
    val store = NotebookStore(library)
    val media = NotebookMedia(real, store)
    val raw = media.pdfNote(file, "Dispensa", NoteInfo.ROOT)
    val note = store.save(raw, mapOf(raw.assets().single().sha256 to file))
    val reader = NotebookPdfReader(note.info.id, media)
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    try {
      val words = checkNotNull(reader.words(note, note.pages.single().id))
      val page = note.pages.single()
      ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
        lateinit var sheet: NotebookSheet
        fun <T> main(block: () -> T): T { var out: Result<T>? = null; scenario.onActivity { out = runCatching(block) }; return checkNotNull(out).getOrThrow() }
        fun until(what: String, condition: () -> Boolean) {
          val end = SystemClock.elapsedRealtime() + 60_000
          while (!main(condition)) { check(SystemClock.elapsedRealtime() < end) { what }; SystemClock.sleep(30) }
        }
        scenario.onActivity {
          sheet = NotebookSheet(it)
          it.setContentView(sheet)
          sheet.readPrinted = scope.printedReader(reader) { note }
          sheet.bind(note.pages, 0, NotebookTools(), false, true)
        }
        until("the sheet has a size") { sheet.transform != null }
        fun at(word: String): ScreenPoint {
          val from = words.text.indexOf(word).also { assertTrue("$word in ${words.text}", it >= 0) }
          val box = words.lines(from until from + word.length).first().area
          return main { sheet.pageToScreen(SheetPoint(box.center.x * page.width.toDouble(), box.center.y * page.height.toDouble())) }
        }
        var down = 0L
        fun send(action: Int, point: ScreenPoint) = main {
          if (action == MotionEvent.ACTION_DOWN) down = SystemClock.uptimeMillis()
          val props = MotionEvent.PointerProperties().apply { id = 0; toolType = MotionEvent.TOOL_TYPE_FINGER }
          val coords = MotionEvent.PointerCoords().apply { x = point.x.toFloat(); y = point.y.toFloat(); pressure = 1f; size = .05f }
          val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, 1, arrayOf(props), arrayOf(coords), 0, 0, 1f, 1f, 0, 0,
            InputDevice.SOURCE_TOUCHSCREEN, 0)
          try { sheet.dispatchTouchEvent(event) } finally { event.recycle() }
        }
        send(MotionEvent.ACTION_DOWN, at("defini"))
        SystemClock.sleep(ViewConfiguration.getLongPressTimeout() + 100L)
        until("the word is taken") { sheet.printed.active }
        send(MotionEvent.ACTION_UP, at("defini"))
        assertEquals("definizione", main { sheet.printed.chosen!!.text })
        send(MotionEvent.ACTION_DOWN, at("vetro"))
        SystemClock.sleep(ViewConfiguration.getLongPressTimeout() + 100L)
        until("another word is taken") { sheet.printed.chosen == null && sheet.printed.active }
        send(MotionEvent.ACTION_MOVE, at("raggi"))
        send(MotionEvent.ACTION_MOVE, at("rifrazione"))
        send(MotionEvent.ACTION_UP, at("rifrazione"))
        val chosen = main { sheet.printed.chosen!! }
        assertEquals("vetro cambia la direzione dei raggi: e' la definizione di rifrazione", chosen.text)
        // The strokes lie on the ink of those words and not on that of the words next to them.
        val marked = PrintedHighlight.mark(page, chosen.words.linesOn(page, chosen.range), 0xffda27 or PRINTED_ALPHA)
        assertEquals(2, marked.strokes.size)
        val image = reader.bitmap(page.pdf!!, 1600)
        val scale = image.width / page.width
        fun ink(left: Float, right: Float, y: Float, half: Float): Int {
          var dark = 0
          for (x in (left * scale).toInt() until (right * scale).toInt()) for (v in ((y - half) * scale).toInt() until ((y + half) * scale).toInt()) {
            if (Color.red(image.getPixel(x, v)) < 128) dark++
          }
          return dark
        }
        for (stroke in marked.strokes) {
          val y = stroke.points.y(0)
          val half = stroke.width / 2
          val left = stroke.points.x(0) - half
          val right = stroke.points.x(1) + half
          assertTrue(ink(left, right, y, half) > 200)
          assertEquals("nothing sticks out above", 0, ink(left, right, y - half - 1.5f, 1f))
          assertEquals("nor below", 0, ink(left, right, y + half + 1.5f, 1f))
          assertEquals("the letter before is outside", 0, ink(left - 3f, left - 1f, y, half))
        }
        image.recycle()
        val saved = store.save(note.copy(pages = listOf(marked)))
        assertEquals(marked.strokes, store.load(saved.info.id).pages.single().strokes)
      }
      val sign = words.text[words.text.indexOf("defini") + 6].code
      report("phase=verified letters=${words.text.length} strokes=2 division=$sign")
    } finally {
      scope.cancel()
      reader.dispose()
    }
  }
}
