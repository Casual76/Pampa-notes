package dev.pampa.pampanotes.quaderno.editor

import android.content.Context
import android.view.MotionEvent
import android.view.View.MeasureSpec
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.timeline.ListeningIndex
import dev.pampa.pampanotes.quaderno.tools.NotebookTools
import org.junit.Assert.*

/** A small word with one dot, two more pen strokes and an independent annotation. */
internal fun checkWordListening(context: Context) {
  val material = Asset("a".repeat(64), 100, "audio/wav")
  val first = RecordingPart("lesson", material, 3_600_000L)
  val second = first.copy(id = "review")
  val recordings = listOf(Recording(parts = listOf(first)), Recording(parts = listOf(second)))
  val sheet = NotebookSheet(context)
  val received = mutableListOf<List<AudioAnchor>>()
  sheet.listening.onJump = { received += it }
  val edits = mutableListOf<NotePage>()
  sheet.onChange = { edits += it }
  fun tap(vararg times: AudioAnchor, sources: List<Recording> = recordings): List<AudioAnchor> {
    val ink = times.mapIndexed { i, audio ->
      PenStroke(id = "stroke$i", audio = audio, points = InkPoints.Builder().apply {
        add(300f + i, 280f, 0)
        add(302f + i, 295f, 120)
      }.build())
    }
    val page = NotePage(id = "one", strokes = ink)
    val note = NotebookDocument(pages = listOf(page), recordings = sources)
    sheet.bind(page, NotebookTools(), dark = false, paginated = false)
    sheet.measure(MeasureSpec.makeMeasureSpec(1080, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(780, MeasureSpec.EXACTLY))
    sheet.layout(0, 0, 1080, 780)
    val timeline = ListeningIndex(note)
    sheet.listening.index = timeline
    val spot = sheet.pageToScreen(SheetPoint(301.0, 285.0))
    val count = received.size
    fun send(action: Int, at: Long) {
      val e = MotionEvent.obtain(100L, at, action, spot.x.toFloat(), spot.y.toFloat(), 0)
      try { sheet.dispatchTouchEvent(e) } finally { e.recycle() }
    }
    send(MotionEvent.ACTION_DOWN, 100L)
    send(MotionEvent.ACTION_UP, 132L)
    assertEquals(count + 1, received.size)
    assertEquals("The source remains precise", times.toSet(), timeline.hit(page.id, 301f, 285f, 14f).toSet())
    assertEquals(times.toList(), sheet.page.strokes.map { it.audio })
    return received.last()
  }
  val start = AudioAnchor(first.id, 120_000L, 120_120L)
  val middle = AudioAnchor(first.id, 120_450L, 120_570L)
  val end = AudioAnchor(first.id, 121_880L, 122_100L)
  val later = AudioAnchor(first.id, 122_320L)
  val other = AudioAnchor(second.id, 120_020L)
  assertEquals(listOf(start), tap(end, start, middle))
  assertEquals(listOf(start, later), tap(middle, later, start, end))
  assertEquals(listOf(start, other), tap(end, other, middle, start))
  assertEquals(listOf(start, later, other), tap(other, later, middle, end, start))
  val kept = first.copy(trimStartMs = 30_000L, trimEndMs = 3_000_000L)
  val trimmed = listOf(Recording(parts = listOf(kept)))
  assertEquals(listOf(2_000L), tap(AudioAnchor(first.id, 2_000L), AudioAnchor(first.id, 20_000L),
    sources = trimmed).map { it.startMs })
  assertEquals(listOf(3_300_000L), tap(AudioAnchor(first.id, 3_300_000L), AudioAnchor(first.id, 3_400_000L),
    sources = trimmed).map { it.startMs })
  assertTrue(edits.isEmpty())
}
