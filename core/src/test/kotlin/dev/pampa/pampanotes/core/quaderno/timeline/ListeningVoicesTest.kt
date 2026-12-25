package dev.pampa.pampanotes.core.quaderno.timeline

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.text.Handout
import dev.pampa.pampanotes.core.quaderno.text.handouts
import org.junit.Assert.*
import org.junit.Test

/** Lotto CM · Points which say which voice they are of, and handouts which are found from any page. */
class ListeningVoicesTest {
  private val asset = Asset("a".repeat(64), 100, "audio/mp4")
  private fun part(id: String) = RecordingPart(id, asset, 600_000L)
  private fun stroke(part: String, from: Long, to: Long = from + 300) =
    PenStroke(brush = Brush.FOUNTAIN, color = 0, width = 3f, points = InkPoints.Builder().apply { add(1f, 1f, 0) }.build(), audio = AudioAnchor(part, from, to))
  private fun typed(value: String, part: String, at: Long) = PageText(value, anchors = listOf(TextAnchor(0, value.length, AudioAnchor(part, at))))

  @Test fun theSameWordAtTheSameMinuteOfTwoRecordings() {
    val note = NotebookDocument(paginated = true,
      pages = listOf(NotePage(text = typed("Definizione", "p1", 130_000)), NotePage(text = typed("Definizione", "p2", 130_000)), NotePage(text = typed("Persa", "via", 5))),
      recordings = listOf(Recording(id = "r1", title = "Lezione", parts = listOf(part("p0"), part("p1"))), Recording(id = "r2", title = "Lezione", parts = listOf(part("p2"))),
        Recording(id = "r3", title = "Altro", parts = listOf(part("p3")))))
    val voices = note.listeningVoices()
    assertEquals(listOf(Triple("r1", 2, 1), Triple("r2", 1, 2), Triple(null, 0, 0)), voices.map { Triple(it.recording?.id, it.number, it.sameName) })
    assertEquals(listOf(0, 1, 2), voices.map { it.points.single().page })
    assertEquals("Persa", voices.last().points.single().text)
    assertEquals(listOf(1, 2, 0), voices.map { it.order })
    // Without a title they are told apart by their number, and not by a name which they do not have.
    assertEquals(listOf(0, 0, 0), note.copy(recordings = note.recordings.map { it.copy(title = " ") }).listeningVoices().map { it.sameName })
  }

  @Test fun theStrokesOfAWordAreOnePoint() {
    val word = List(12) { stroke("p", 10_000L + it * 700L) }
    val later = listOf(stroke("p", 60_000L))
    val endless = List(100) { stroke("p", 100_000L + it * 500L) }
    val note = NotebookDocument(paginated = true, pages = listOf(NotePage(strokes = (later + word).shuffled() + endless), NotePage(strokes = listOf(stroke("p", 10_100L)))),
      recordings = listOf(Recording(id = "r", parts = listOf(part("p")))))
    val points = note.listeningVoices().single().points
    assertEquals(listOf(12, 1, 1), points.filter { it.anchor.startMs < 100_000L }.map { it.strokes })
    assertEquals(listOf(0, 1, 0), points.take(3).map { it.page })
    assertEquals(AudioAnchor("p", 10_000L, 18_000L), points.first().anchor)
    assertEquals("who never stops still has some", 3, points.count { it.anchor.startMs >= 100_000L })
    assertEquals(114, points.sumOf { it.strokes })
  }

  /** What was said there was cut away: all that was written meanwhile is heard from the first word which is left. */
  @Test fun whatWasWrittenOverACutIsOnePoint() {
    val strokes = listOf(1_000L, 30_000L, 90_000L, 121_000L, 300_000L).map { stroke("p", it) }
    val note = NotebookDocument(paginated = true, pages = listOf(NotePage(strokes = strokes)),
      recordings = listOf(Recording(id = "r", parts = listOf(part("p").copy(trimStartMs = 120_000L)))))
    assertEquals(listOf(4, 1), note.listeningVoices().single().points.map { it.strokes })
    val lost = note.copy(recordings = emptyList(), pages = note.pages + NotePage(strokes = listOf(stroke("altra", 2_000L))))
    assertEquals(listOf(1_000L, 2_000L, 30_000L), lost.listeningVoices().single().points.take(3).map { it.anchor.startMs })
  }

  @Test fun theHandoutsOfANote() {
    fun pdf(letter: Char, index: Int) = PdfBackground(Asset(letter.toString().repeat(64), 100, "application/pdf"), index)
    val note = NotebookDocument(paginated = true, pages = listOf(NotePage(id = "0"), NotePage(id = "1", pdf = pdf('a', 0)), NotePage(id = "2"), NotePage(id = "3", pdf = pdf('a', 1)),
      NotePage(id = "4", pdf = pdf('b', 0))))
    assertEquals(listOf(Handout(1, 3, "1"), Handout(4, 4, "4")), note.handouts(0))
    assertEquals(listOf("3", "4"), note.handouts(4).map { it.nearest })
    assertTrue(NotebookDocument().handouts(0).isEmpty())
  }
}
