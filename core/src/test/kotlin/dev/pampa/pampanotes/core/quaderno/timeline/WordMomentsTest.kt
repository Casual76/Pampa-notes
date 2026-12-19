package dev.pampa.pampanotes.core.quaderno.timeline

import dev.pampa.pampanotes.core.quaderno.model.*
import org.junit.Assert.*
import org.junit.Test

class WordMomentsTest {
  private val asset = Asset("a".repeat(64), 100, "audio/wav")
  private val a = RecordingPart("a", asset, 3_600_000L)
  private val b = a.copy(id = "b")

  private fun mark(y: Int, at: Long, partId: String = a.id) = PenStroke(
    brush = Brush.MONOLINE, width = 3f, audio = AudioAnchor(partId, at),
    points = InkPoints.Builder().apply { add(100f, y.toFloat(), 0); add(130f, y.toFloat(), 200) }.build(),
  )

  private fun index(vararg ink: PenStroke, part: RecordingPart = a, body: PageText = PageText()) =
    ListeningIndex(NotebookDocument(pages = listOf(NotePage("p", strokes = ink.toList(), text = body)),
      recordings = listOf(Recording(parts = listOf(part)), Recording(parts = listOf(b)))))

  @Test fun neverMergeDifferentRecordingsOrChainIndefinitelyThroughAnEntireLesson() {
    val index = index(mark(100, 2_500), mark(100, 500), mark(100, 2_501), mark(100, 700, "b"),
      mark(100, 4_501), mark(100, 4_502))
    val points = index.tap("p", 112f, 100f, 15f)
    assertEquals(listOf(AudioAnchor("a", 500L), AudioAnchor("a", 2_501L), AudioAnchor("a", 4_502L),
      AudioAnchor("b", 700L)), points)
  }

  @Test fun theNearbyRowDoesNotOpenAListWhenTheFingerIsOnTheWord() {
    val upper = mark(65, 20_000)
    val word = mark(100, 50_000)
    val lower = mark(135, 80_000)
    val index = index(upper, word, lower)
    val phone = 14f * 1080f / 411f
    assertEquals(3, index.hit("p", 112f, 100f, phone).size)
    assertEquals(listOf(word.audio), index.tap("p", 112f, 100f, phone))
    assertEquals(listOf(upper.audio, word.audio), index.tap("p", 112f, 82f, phone))
    assertEquals(listOf(upper.audio), index.tap("p", 112f, 31f, phone))
  }

  @Test fun aSecondRecordingStaysAvailableAndSoDoTwoTimesWrittenOverOneAnother() {
    val upper = mark(65, 20_000)
    val word = mark(100, 50_000)
    val correction = mark(103, 55_000)
    val other = mark(130, 50_000, "b")
    val index = index(upper, correction, word, other)
    assertEquals(listOf(word.audio, correction.audio, other.audio), index.tap("p", 112f, 100f, 37f))
    assertEquals(listOf(word.audio), index.tap("p", 112f, 100f, .5f))
  }

  @Test fun theExactTextOffsetAndOverlaidInkRemainTwoDistinctDestinations() {
    val body = PageText("parola", anchors = listOf(TextAnchor(0, 6, AudioAnchor("a", 200_000))))
    val index = index(mark(69, 150_000), mark(100, 180_000), body = body)
    assertEquals(listOf(180_000L, 200_000L), index.tap("p", 112f, 100f, 37f, 3).map { it.startMs })
  }

  @Test fun trimProjectsOnlyTheTapAndNeverChangesTheSourceOrHighlightsTheRemovedWord() {
    val outside = mark(80, 29_900)
    val inside = mark(150, 32_000)
    val end = mark(260, 3_300_000)
    val trimmed = a.copy(trimStartMs = 30_000L, trimEndMs = 3_000_000L)
    val index = index(outside, inside, end, part = trimmed)
    assertNull(index.at(a.id, 30_000L))
    assertNull(index.at(a.id, 29_900L))
    assertEquals(inside.audio, index.at(a.id, 32_000L)?.anchor)
    assertEquals(end.audio, index.hit("p", 110f, 260f, 1f).single())
    assertEquals(3_300_000L, index.tap("p", 110f, 260f, 1f).single().startMs)
    assertEquals(29_900L, index.tap("p", 110f, 80f, 1f).single().startMs)
    assertEquals(end.audio, index(outside, inside, end).tap("p", 110f, 260f, 1f).single())
  }

  @Test fun aWordWithItsAudioIntactWinsOverAnAdjacentCutPoint() {
    val nearStart = mark(100, 31_900)
    val nearEnd = mark(100, 2_999_129)
    val original = mark(100, 1000)
    val cut = mark(100, 3_300_000)
    val trimmed = a.copy(trimStartMs = 30_000L, trimEndMs = 3_000_000L)
    val choices = index(original, nearStart, nearEnd, cut, part = trimmed).tap("p", 112f, 100f, 14f)
    assertEquals(listOf(nearStart.audio, nearEnd.audio), choices)
  }

  @Test fun aWordStraddlingTwoSecondsFromTheCutHasOneStartAndLaterThoughtsStaySeparate() {
    val trimmed = a.copy(trimStartMs = 10_000L, trimEndMs = 50_000L)
    val outside = mark(100, 1_000)
    val first = mark(100, 11_900)
    val second = mark(100, 12_100)
    val later = mark(100, 13_901)
    val choices = index(outside, first, second, later, part = trimmed).tap("p", 112f, 100f, 14f)
    assertEquals(listOf(first.audio, later.audio), choices)
  }
}
