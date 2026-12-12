package dev.pampa.pampanotes.core.quaderno.timeline

import dev.pampa.pampanotes.core.quaderno.ink.InkEdits
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class ListeningIndexTest {
  private val asset = Asset("a".repeat(64), 100, "audio/mp4")
  private val lesson = Recording(parts = listOf(
    RecordingPart("intro", asset, 10_000),
    RecordingPart("body", asset, 3_600_000),
  ))
  private val second = Recording(parts = listOf(RecordingPart("extra", asset, Long.MAX_VALUE)))

  private fun note(vararg pages: NotePage) = NotebookDocument(
    pages = pages.toList(), paginated = pages.size > 1, recordings = listOf(lesson, second),
  )

  private fun pen(id: String, audio: AudioAnchor?, vararg xy: Int) = PenStroke(
    id, width = 2f, audio = audio, points = InkPoints.Builder(xy.size / 2).apply {
      for (i in xy.indices step 2) add(xy[i].toFloat(), xy[i + 1].toFloat(), i * 50)
    }.build(),
  )

  @Test fun hitsTheActualSegmentsAndRoundEndsIncludingWidthAndTangencies() {
    val line = AudioAnchor("body", 200, 300)
    val dot = AudioAnchor("body", 400)
    val still = AudioAnchor("body", 500)
    val index = ListeningIndex(note(NotePage("p", strokes = listOf(
      pen("line", line, 0, 0, 100, 0, 100, 100),
      pen("dot", dot, 53, 54),
      pen("still", still, 53, 54, 53, 54),
      pen("silent", null, 0, 0, 100, 100),
    ))))
    assertEquals(listOf(line), index.hit("p", 50f, 3f, 2f))
    assertTrue(index.hit("p", 50f, 3.01f, 2f).isEmpty())
    assertEquals(listOf(line), index.hit("p", 101f, 100f, 0f))
    assertTrue(index.hit("p", 101f, 101f, 0f).isEmpty())
    assertEquals(listOf(dot, still), index.hit("p", 50f, 50f, 4f))
    assertTrue(index.hit("p", 50f, 50f, 3.99f).isEmpty())
    assertTrue(index.hit("p", Float.NaN, 0f, 1f).isEmpty())
    assertTrue(index.hit("p", 0f, 0f, -1f).isEmpty())
  }

  @Test fun combinesDistinctTextAndInkAnchorsInRecordingPartAndTimeOrderOnOnePage() {
    val intro = AudioAnchor("intro", 9000)
    val early = AudioAnchor("body", 30, 60)
    val later = AudioAnchor("body", 100)
    val longer = AudioAnchor("body", 100, 110)
    val other = AudioAnchor("extra", 30, 60)
    val text = PageText("abc", anchors = listOf(
      TextAnchor(1, 3, other), TextAnchor(0, 2, intro), TextAnchor(0, 2, early.copy()),
    ))
    val page = NotePage("p", text = text, strokes = listOf(
      pen("long", longer, 10, 10), pen("short", later, 10, 10),
      pen("first", early, 10, 10), pen("duplicate", early.copy(), 10, 10),
    ))
    val otherPage = NotePage("q", strokes = listOf(pen("unrelated", AudioAnchor("intro", 0), 10, 10)))
    val document = note(page, otherPage).also { it.validate() }
    val index = ListeningIndex(document)
    assertEquals(listOf(intro, early, later, longer, other), index.hit("p", 10f, 10f, 0f, 1))
    assertEquals(listOf(early, later, longer), index.hit("p", 10f, 10f, 0f))
    assertEquals(listOf(other), index.hit("p", 90f, 90f, 0f, 2))
    assertTrue(index.hit("unknown", 10f, 10f, 0f, 1).isEmpty())
    assertEquals(listOf(page, otherPage), document.pages)
  }

  @Test fun textOffsetsAreHalfOpenAndUntimedInsertionsNeverInheritAnAnchor() {
    val first = AudioAnchor("intro", 0)
    val next = AudioAnchor("intro", 200)
    val text = PageText("ab_cd!", anchors = listOf(
      TextAnchor(0, 2, first), TextAnchor(3, 5, first), TextAnchor(5, 6, next),
    ))
    val index = ListeningIndex(note(NotePage("p", text = text)))
    fun hit(offset: Int?) = index.hit("p", 0f, 0f, 0f, offset)
    for (offset in listOf(null, -1, 2, 6)) assertTrue(hit(offset).isEmpty())
    for (offset in listOf(0, 1, 3, 4)) assertEquals(listOf(first), hit(offset))
    assertEquals(listOf(next), hit(5))
    assertEquals(WritingMoment("p", textStart = 0, textEnd = 2, anchor = first), index.at("intro", 0))
  }

  @Test fun bookmarksTranscriptsAndUnlinkedSamplesAreNotWriting() {
    val audio = AudioAnchor("intro", 100)
    val version = RecordingVersion(text = "abc", model = "m", anchors = listOf(TextAnchor(0, 3, audio)))
    val recording = lesson.copy(versions = listOf(version), currentVersion = version.id,
      bookmarks = listOf(Bookmark(label = "b", audio = audio)))
    val page = NotePage("p", text = PageText("abc"), strokes = listOf(pen("silent", null, 0, 0, 50, 0)))
    val document = note(page).copy(recordings = listOf(recording)).also { it.validate() }
    val index = ListeningIndex(document)
    assertTrue(index.hit("p", 25f, 0f, 2f, 1).isEmpty())
    assertNull(index.at("intro", 100))
    assertNull(ListeningIndex(NotebookDocument()).at("unknown", 0))
  }

  @Test fun followsOnlyTheRequestedPartAcrossPagesAndSeeksWithOneSecondOfPersistence() {
    val ink = AudioAnchor("intro", 400, 1800)
    val text = AudioAnchor("intro", 4500)
    val other = AudioAnchor("body", 400, 600)
    val front = NotePage("front", text = PageText("note", anchors = listOf(TextAnchor(1, 4, text))))
    val back = NotePage("back", strokes = listOf(pen("ink", ink, 4, 5), pen("other", other, 8, 9)))
    val index = ListeningIndex(note(front, back))
    val stroke = WritingMoment("back", strokeId = "ink", anchor = ink)
    val word = WritingMoment("front", textStart = 1, textEnd = 4, anchor = text)
    assertNull(index.at("intro", -1))
    assertNull(index.at("intro", 399))
    assertEquals(stroke, index.at("intro", 400))
    assertEquals(stroke, index.at("intro", 1800))
    assertEquals(stroke, index.at("intro", 2800))
    assertNull(index.at("intro", 2801))
    assertNull(index.at("intro", 4499))
    assertEquals(word, index.at("intro", 4500))
    assertEquals(word, index.at("intro", 5000))
    assertNull(index.at("body", 4500))
    assertEquals(WritingMoment("back", "other", anchor = other), index.at("body", 400))
    assertSame(index.at("intro", 400), index.at("intro", 1300))
  }

  @Test fun anActiveGestureResumesAfterAnOverlappingShorterOneEnds() {
    val page = NotePage("p", strokes = listOf(
      pen("short", AudioAnchor("intro", 3500, 3800), 1, 0),
      pen("outer", AudioAnchor("intro", 500, 7000), 2, 0),
      pen("inner", AudioAnchor("intro", 1200, 4000), 3, 0),
    ))
    val index = ListeningIndex(note(page))
    fun at(ms: Long) = index.at("intro", ms)?.strokeId
    assertEquals("short", at(3800))
    assertEquals("inner", at(3801))
    assertEquals("outer", at(4001))
    assertEquals("outer", at(7999))
    assertNull(at(8001))
  }

  @Test fun movingAndPartiallyErasingAStrokeLeavesOnlyTheSurvivingAnchors() {
    val stroke = pen("s", AudioAnchor("body", 8000, 8100), 0, 0, 100, 0)
    val page = NotePage("p", strokes = listOf(stroke))
    val moved = InkEdits.move(page, setOf("s"), 0f, 100f)
    val cut = InkEdits.erase(moved, listOf(SheetPoint(50.0, 100.0)), 9f, false, false)
    val index = ListeningIndex(note(cut))
    assertTrue(index.hit("p", 10f, 0f, 0f).isEmpty())
    assertTrue(index.hit("p", 50f, 100f, 0f).isEmpty())
    assertEquals(listOf(AudioAnchor("body", 8000, 8040)), index.hit("p", 10f, 100f, 0f))
    assertEquals(listOf(AudioAnchor("body", 8060, 8100)), index.hit("p", 90f, 100f, 0f))
    assertEquals(cut.strokes.last().id, index.at("body", 8060)?.strokeId)
  }

  @Test fun overlappingAndEqualTimesMatchALinearSearchInDocumentOrder() {
    val random = Random(53)
    val strokes = List(250) { i ->
      val start = random.nextLong(100) * 500
      pen("s$i", AudioAnchor("body", start, start + random.nextLong(10) * 100), i, 0)
    }
    val index = ListeningIndex(note(NotePage("p", strokes = strokes)))
    for (time in 0L..52_000L step 50L) {
      val started = strokes.filter { it.audio!!.startMs <= time }
      val active = started.filter { it.audio!!.endMs >= time }.maxByOrNull { it.audio!!.startMs }
      val recent = started.maxWithOrNull(compareBy({ it.audio!!.endMs }, { it.audio!!.startMs }))
      val expected = active ?: recent?.takeIf { time - it.audio!!.endMs <= 1000 }
      assertEquals("time=$time", expected?.id, index.at("body", time)?.strokeId)
    }
  }

  @Test fun partBoundariesAndLongTimesDoNotWrap() {
    val last = AudioAnchor("intro", 9900)
    val extreme = AudioAnchor("extra", Long.MAX_VALUE - 50, Long.MAX_VALUE - 10)
    val index = ListeningIndex(note(NotePage("p", strokes = listOf(
      pen("last", last, 1, 0), pen("extreme", extreme, 2, 0),
    ))))
    assertEquals(last, index.at("intro", 10_000)?.anchor)
    assertNull(index.at("intro", 10_001))
    assertNull(index.at("body", 0))
    assertEquals(extreme, index.at("extra", Long.MAX_VALUE)?.anchor)
  }

  @Test fun aLongStripSupportsRandomSeeksAndDistantHitsWithoutChangingStrokeOrder() {
    val count = 20_000
    val strokes = List(count) { i ->
      val time = (count - i) * 150L
      pen("s$i", AudioAnchor("body", time, time + 40), 20, i * 400, 80, i * 400)
    }
    val page = NotePage("strip", height = 8_000_000f, strokes = strokes)
    val index = ListeningIndex(note(page))
    val random = Random(107)
    repeat(2000) {
      val i = random.nextInt(count)
      assertEquals("s$i", index.at("body", (count - i) * 150L + 20)?.strokeId)
    }
    for (i in listOf(0, 31, 32, 500, count - 1)) {
      assertEquals(listOf(strokes[i].audio), index.hit("strip", 50f, i * 400f, 1f))
      assertEquals("s$i", page.strokes[i].id)
    }
  }
}
