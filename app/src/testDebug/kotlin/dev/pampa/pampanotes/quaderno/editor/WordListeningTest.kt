package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import android.view.MotionEvent
import android.view.View.MeasureSpec
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.timeline.ListeningIndex
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import org.junit.Assert.*
import androidx.test.core.app.ApplicationProvider
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@org.robolectric.annotation.GraphicsMode(org.robolectric.annotation.GraphicsMode.Mode.NATIVE)
@Config(sdk = [26, 30, 35], application = Application::class)
class WordListeningTest {
  @Test fun oneTapOffersOnlyDistinctMomentsAndRecordings() {
    checkWordListening(ApplicationProvider.getApplicationContext<Application>())
  }

  @Test fun anImmediateTapAfterMovingAWordUsesTheInkAndTextOnScreen() {
    val context = ApplicationProvider.getApplicationContext<Application>()
    val part = RecordingPart("a", Asset("a".repeat(64), 100, "audio/wav"), 300_000L)
    val recording = Recording(parts = listOf(part))
    val original = AudioAnchor(part.id, 12_000L)
    val correction = AudioAnchor(part.id, 145_000L)
    fun item(x: Float, audio: AudioAnchor) = PenStroke(id = "s", audio = audio,
      points = InkPoints.Builder().apply { add(x, 280f, 0); add(x + 24f, 280f, 30) }.build())
    val word = NotePage(id = "first", strokes = listOf(item(180f, original)))
    val sheet = NotebookSheet(context)
    val actions = mutableListOf<List<AudioAnchor>>()
    sheet.listening.index = ListeningIndex(NotebookDocument(pages = listOf(word), recordings = listOf(recording)))
    sheet.listening.onJump = { actions += it }
    fun display(page: NotePage) {
      sheet.bind(page, NotebookTools(), dark = false, paginated = false)
      sheet.measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(780, MeasureSpec.EXACTLY))
      sheet.layout(0, 0, 1080, 780)
    }
    fun tap(x: Double, y: Double = 280.0, whileDown: () -> Unit = {}) {
      val spot = sheet.pageToScreen(SheetPoint(x, y))
      fun send(action: Int, at: Long) {
        val e = MotionEvent.obtain(100L, at, action, spot.x.toFloat(), spot.y.toFloat(), 0)
        try { sheet.dispatchTouchEvent(e) } finally { e.recycle() }
      }
      send(MotionEvent.ACTION_DOWN, 100L)
      whileDown()
      send(MotionEvent.ACTION_UP, 125L)
    }
    display(word)
    tap(192.0)
    assertEquals(listOf(listOf(original)), actions)
    actions.clear()
    // The background rebuild has not completed yet. The page and stroke identifiers are the same.
    display(word.copy(strokes = listOf(item(580f, original))))
    tap(192.0)
    assertTrue("The old location no longer has the link", actions.isEmpty())
    tap(592.0)
    assertEquals(listOf(listOf(original)), actions)
    actions.clear()
    display(word.copy(strokes = listOf(item(180f, correction))))
    tap(192.0)
    assertEquals(listOf(listOf(correction)), actions)
    actions.clear()
    display(word.copy(strokes = emptyList()))
    tap(192.0)
    assertTrue(actions.isEmpty())

    val line = PageText("luce", anchors = listOf(TextAnchor(0, 4, original)))
    val text = word.copy(strokes = emptyList(), text = line)
    display(text)
    val layout = requireNotNull(sheet.editor.layout)
    val x = sheet.editor.totalPaddingLeft + layout.getLineWidth(0) * .5
    val y = sheet.editor.totalPaddingTop + layout.getLineBottom(0) * .5
    tap(x, y)
    assertEquals(listOf(listOf(original)), actions)
    actions.clear()
    display(text.copy(text = line.copy(anchors = listOf(TextAnchor(0, 4, correction)))))
    tap(x, y)
    assertEquals(listOf(listOf(correction)), actions)
    actions.clear()
    display(word)
    tap(192.0) { display(word.copy(strokes = listOf(item(180f, correction)))) }
    assertTrue("A new destination under a held finger needs its own tap", actions.isEmpty())
    tap(192.0)
    assertEquals(listOf(listOf(correction)), actions)
  }
}
