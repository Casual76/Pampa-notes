package dev.pampa.pampanotes.core.quaderno.timeline

import dev.pampa.pampanotes.core.quaderno.model.*
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class TranscriptLinksTest {
  private val first = RecordingPart("z", Asset("a".repeat(64), 1, "audio/mp4"), 100_000)
  private val second = RecordingPart("a", first.asset.copy(sha256 = "b".repeat(64)), 100_000)
  private val early = AudioAnchor(first.id, 12, 34)
  private val late = AudioAnchor(first.id, 900, 920)
  private val next = AudioAnchor(second.id, 1, 21)

  private fun version(text: String, anchors: List<TextAnchor>) =
    RecordingVersion("current", text, "model", anchors)

  private fun recording(version: RecordingVersion) =
    Recording(parts = listOf(first, second), versions = listOf(version), currentVersion = version.id)

  private fun links(text: String, vararg anchors: TextAnchor): TranscriptLinks {
    val version = version(text, anchors.toList())
    return TranscriptLinks(recording(version), version)
  }

  @Test fun clipsInAbsoluteOffsetsAndLeavesUntimedGapsSilent() {
    val index = links("..uno \t due! ...",
      TextAnchor(8, 11, late), TextAnchor(2, 5, early), TextAnchor(11, 12, next))
    assertEquals(listOf(3..4, 8..9), index.ranges(3, 10))
    assertEquals(listOf(8..10, 11..11), index.ranges(5, 12))
    assertEquals(listOf(early), index.at(4))
    assertEquals(listOf(late), index.at(8))
    assertEquals(listOf(next), index.at(11))
    for (offset in listOf(-1, 0, 5, 6, 7, 12, 16, Int.MAX_VALUE)) assertTrue(index.at(offset).isEmpty())
    assertTrue(index.ranges(5, 8).isEmpty())
    assertTrue(index.ranges(5, 5).isEmpty())
    assertTrue(index.ranges(12, 3).isEmpty())
    assertTrue(index.ranges(Int.MIN_VALUE, -2).isEmpty())
    assertTrue(index.ranges(16, Int.MAX_VALUE).isEmpty())
  }

  @Test fun splitsOnlyWhenDistinctDestinationsChangeAndUsesRecordingOrder() {
    val otherEnd = early.copy(endMs = 57)
    val index = links("abcdefghij",
      TextAnchor(2, 6, next), TextAnchor(4, 8, late), TextAnchor(0, 5, early),
      TextAnchor(1, 7, otherEnd), TextAnchor(7, 8, early), TextAnchor(9, 10, early))
    assertEquals(listOf(0..1, 2..3, 4..5, 6..7, 9..9), index.ranges(0, 10))
    assertEquals(listOf(early, late, next), index.at(4))
    assertEquals(listOf(otherEnd, late, next), index.at(5))
    assertEquals(listOf(early, late), index.at(7))
    assertTrue(index.at(8).isEmpty())
  }

  @Test fun onlyTheCurrentStoredVersionMaySupplyTimes() {
    val current = version("abc", listOf(TextAnchor(0, 3, early)))
    val old = current.copy(id = "old")
    val session = recording(current).copy(versions = listOf(old, current))
    for (index in listOf(
      TranscriptLinks(session, old),
      TranscriptLinks(session.copy(currentVersion = null), current),
      TranscriptLinks(session.copy(versions = listOf(old)), current),
      TranscriptLinks(session, current.copy(text = "xyz")),
      TranscriptLinks(session, current.copy(anchors = listOf(TextAnchor(0, 3, late)))),
    )) {
      assertTrue(index.ranges(0, 3).isEmpty())
      assertTrue(index.at(1).isEmpty())
    }
    assertEquals(listOf(early), TranscriptLinks(session, current.copy()).at(0))
  }

  @Test fun rejectsBadTextAndTimeBoundsForeignPartsAndPartsAwaitingReview() {
    val valid = AudioAnchor(first.id, first.durationMs)
    val version = version("abc", listOf(
      TextAnchor(-1, 2, early), TextAnchor(1, 4, late), TextAnchor(2, 2, early), TextAnchor(2, 1, late),
      TextAnchor(0, 3, AudioAnchor("elsewhere", 3)), TextAnchor(0, 3, next),
      TextAnchor(0, 3, early.copy(startMs = -1)), TextAnchor(0, 3, early.copy(endMs = 0)),
      TextAnchor(0, 3, early.copy(endMs = first.durationMs + 1)), TextAnchor(1, 2, valid),
    ))
    val session = recording(version).copy(parts = listOf(first, second.copy(needsReview = true)))
    val index = TranscriptLinks(session, version)
    assertEquals(listOf(1..1), index.ranges(0, 3))
    assertEquals(listOf(valid), index.at(1))
    assertTrue(index.at(0).isEmpty())
    assertTrue(index.at(2).isEmpty())
  }

  @Test fun neitherAnAnchorNorAPassageMayAuthorizePartOfAGrapheme() {
    for (cluster in listOf("e\u0301", "😀", "👍🏽", "👩🏿‍💻", "🇮🇹", "1\uFE0F\u20E3", "\r\n")) {
      val text = "a${cluster}b"
      val right = text.lastIndex
      val whole = links(text, TextAnchor(0, text.length, early))
      for (cut in 2 until right) {
        assertEquals(listOf(0..0), whole.ranges(0, cut))
        assertEquals(listOf(right..right), whole.ranges(cut, text.length))
        assertEquals(listOf(early), whole.at(cut))
        val split = links(text, TextAnchor(0, cut, early), TextAnchor(cut, text.length, late))
        assertEquals(listOf(0..0, right..right), split.ranges(0, text.length))
        for (i in 1 until right) assertTrue(split.at(i).isEmpty())
      }
    }
  }

  @Test fun anIncompleteOverlapCannotRemoveOrAddAJumpOnAWholeCluster() {
    val index = links("🇮🇹🇪🇸", TextAnchor(0, 8, late), TextAnchor(2, 6, early))
    assertEquals(listOf(0..7), index.ranges(0, 8))
    assertEquals(listOf(4..7), index.ranges(2, 8))
    for (offset in 0..7) assertEquals(listOf(late), index.at(offset))
  }

  @Test fun indexingCanBeInterrupted() {
    val version = version("x", List(50_000) { TextAnchor(0, 1, early) })
    var checks = 0
    assertThrows(CancellationException::class.java) {
      TranscriptLinks(recording(version), version) {
        if (++checks == 6) throw CancellationException()
      }
    }
    assertEquals(6, checks)
  }

  @Test fun findsShortPassagesAndIndividualWordsAcrossFiftyThousandTimings() {
    val count = 50_000
    val version = version("uno ".repeat(count), List(count) {
      TextAnchor(4 * it, 4 * it + 3, AudioAnchor(first.id, it.toLong()))
    }.asReversed())
    val index = TranscriptLinks(recording(version), version)
    for (word in 0 until count step 7) {
      val start = 4 * word
      assertEquals(listOf(start + 1..start + 2), index.ranges(start + 1, start + 4))
      assertEquals(listOf(AudioAnchor(first.id, word.toLong())), index.at(start + 2))
      assertTrue(index.at(start + 3).isEmpty())
    }
    assertEquals(listOf(199_996..199_998), index.ranges(199_996, 200_000))
  }

  @Test fun deeplyNestedTimingsNeedNoCopyOfTheAlternativesAtEachBoundary() {
    val count = 12_000
    val version = version("x".repeat(2 * count), List(count) {
      TextAnchor(it, 2 * count - it, AudioAnchor(first.id, (count - it).toLong()))
    })
    val index = TranscriptLinks(recording(version), version)
    assertEquals(2 * count - 1, index.ranges(0, 2 * count).size)
    assertEquals(listOf(count - 1..count), index.ranges(count - 1, count + 1))
    assertEquals((1..count).map { AudioAnchor(first.id, it.toLong()) }, index.at(count))
    assertEquals(listOf(AudioAnchor(first.id, count.toLong())), index.at(2 * count - 1))
  }

  @Test fun anOrdinaryLetterFollowingAJoinerCanHaveItsOwnTime() {
    val index = links("a\u200Db", TextAnchor(2, 3, early))
    assertEquals(listOf(2..2), index.ranges(0, 3))
    assertEquals(listOf(early), index.at(2))
    assertTrue(index.at(1).isEmpty())
  }

  @Test fun activeRangePrefersWordOverEnclosingPhraseAndRespectsPausesAndBounds() {
    val text = "Luce e onde nel cielo"
    val sentence = TextAnchor(0, text.length, AudioAnchor(first.id, 1_000, 6_000))
    val word1 = TextAnchor(0, 4, AudioAnchor(first.id, 1_000, 1_500))
    val word2 = TextAnchor(7, 11, AudioAnchor(first.id, 1_800, 2_200))
    val latePhrase = TextAnchor(16, 21, AudioAnchor(first.id, 9_000, 10_000))
    val index = links(text, sentence, word1, word2, latePhrase)

    assertNull("before first word", index.activeRangeAt(first.id, 999))
    assertEquals(0..3, index.activeRangeAt(first.id, 1_000))
    assertEquals(0..3, index.activeRangeAt(first.id, 1_499))
    assertEquals("gap inside sentence falls back to phrase", 0..20, index.activeRangeAt(first.id, 1_600))
    assertEquals(7..10, index.activeRangeAt(first.id, 1_800))
    assertEquals("after sentence ends, brief hold keeps sentence", 0..20, index.activeRangeAt(first.id, 6_500))
    assertNull("long silence clears active highlight", index.activeRangeAt(first.id, 7_500))
    assertEquals(16..20, index.activeRangeAt(first.id, 9_200))
    assertNull("foreign part never matches", index.activeRangeAt("other", 1_200))
    assertNull("other part without anchors never matches", index.activeRangeAt(second.id, 1_200))
  }

  @Test fun activeRangeWorksForPhraseOnlyWordOnlyAndPointTimings() {
    val phraseOnly = links("Prima frase. Seconda frase.",
      TextAnchor(0, 12, AudioAnchor(first.id, 2_000, 5_000)),
      TextAnchor(13, 27, AudioAnchor(first.id, 5_000, 8_000)))
    assertEquals(0..11, phraseOnly.activeRangeAt(first.id, 3_500))
    assertEquals("exact boundary hands over to next phrase", 13..26, phraseOnly.activeRangeAt(first.id, 5_000))

    val wordOnly = links("uno due",
      TextAnchor(0, 3, AudioAnchor(first.id, 1_000, 1_400)),
      TextAnchor(4, 7, AudioAnchor(first.id, 1_700, 2_100)))
    assertEquals("brief inter-word gap holds last word", 0..2, wordOnly.activeRangeAt(first.id, 1_550))
    assertEquals(4..6, wordOnly.activeRangeAt(first.id, 1_700))

    val point = links("uno due",
      TextAnchor(0, 3, AudioAnchor(first.id, 1_000, 1_000)),
      TextAnchor(4, 7, AudioAnchor(first.id, 4_000, 4_000)))
    assertEquals(0..2, point.activeRangeAt(first.id, 1_000))
    assertEquals(0..2, point.activeRangeAt(first.id, 1_500))
    assertNull(point.activeRangeAt(first.id, 2_500))
    assertEquals(4..6, point.activeRangeAt(first.id, 4_000))
  }

  @Test fun activeRangeRespectsTrimsNonCurrentVersionsAndLargeTranscripts() {
    val trimmed = first.copy(trimStartMs = 10_000, trimEndMs = 20_000)
    val version = version("tagliato dentro bordo fuori", listOf(
      TextAnchor(0, 8, AudioAnchor(trimmed.id, 8_000, 9_500)),
      TextAnchor(9, 15, AudioAnchor(trimmed.id, 9_800, 11_000)),
      TextAnchor(16, 21, AudioAnchor(trimmed.id, 19_500, 20_500)),
      TextAnchor(22, 27, AudioAnchor(trimmed.id, 21_000, 22_000)),
    ))
    val rec = Recording(parts = listOf(trimmed), versions = listOf(version), currentVersion = version.id)
    val index = TranscriptLinks(rec, version)
    assertNull("before trim start", index.activeRangeAt(trimmed.id, 9_000))
    assertEquals("straddling trim start highlights inside kept window", 9..14, index.activeRangeAt(trimmed.id, 10_000))
    assertEquals("straddling trim end highlights before cut", 16..20, index.activeRangeAt(trimmed.id, 19_900))
    assertNull("at trim end", index.activeRangeAt(trimmed.id, 20_000))
    assertNull("after trim end", index.activeRangeAt(trimmed.id, 21_500))

    // Trimmed-away anchor just before trimStart must not bleed via HOLD_MS.
    val cutOnly = version("tagliato dopo", listOf(
      TextAnchor(0, 8, AudioAnchor(trimmed.id, 9_000, 9_900)),
      TextAnchor(9, 13, AudioAnchor(trimmed.id, 12_000, 13_000)),
    ))
    val cutIndex = TranscriptLinks(rec.copy(versions = listOf(cutOnly), currentVersion = cutOnly.id), cutOnly)
    assertNull(cutIndex.activeRangeAt(trimmed.id, 10_000))
    assertEquals(9..12, cutIndex.activeRangeAt(trimmed.id, 12_500))

    // Non-current version supplies no active range.
    val otherVersion = version.copy(id = "other")
    val stale = TranscriptLinks(rec.copy(versions = listOf(version, otherVersion)), otherVersion)
    assertNull(stale.activeRangeAt(trimmed.id, 10_500))

    // Large transcript lookup stays fast and accurate.
    val count = 50_000
    val big = version("uno ".repeat(count), List(count) { i ->
      TextAnchor(4 * i, 4 * i + 3, AudioAnchor(first.id, i * 2L, i * 2L + 2L))
    })
    val bigIndex = TranscriptLinks(recording(big), big)
    assertEquals(0..2, bigIndex.activeRangeAt(first.id, 0))
    assertEquals(199_996..199_998, bigIndex.activeRangeAt(first.id, 99_999))
  }

  @Test fun earliestInFindsChronologicalFirstAnchorInRange() {
    val index = links("uno due tre quattro",
      TextAnchor(0, 7, AudioAnchor(first.id, 5_000, 8_000)),
      TextAnchor(8, 11, AudioAnchor(second.id, 1_000, 2_000)),
      TextAnchor(12, 19, AudioAnchor(first.id, 9_000, 10_000)))
    assertEquals(AudioAnchor(first.id, 5_000, 8_000), index.earliestIn(4..11))
    assertEquals(AudioAnchor(second.id, 1_000, 2_000), index.earliestIn(8..11))
    assertEquals(AudioAnchor(first.id, 9_000, 10_000), index.earliestIn(8..18))
    assertNull(index.earliestIn(7..7))
    assertNull(index.earliestIn(IntRange.EMPTY))
  }

  @Test fun hasTimingsForDistinguishesUntimedAndFullyTrimmedParts() {
    val untimed = links("prima parte", TextAnchor(0, 5, AudioAnchor(first.id, 1_000, 2_000)))
    assertTrue(untimed.hasTimings)
    assertTrue(untimed.hasTimingsFor(first.id))
    assertFalse("part without anchors has no timings", untimed.hasTimingsFor(second.id))

    val trimmedOut = first.copy(trimStartMs = 10_000, trimEndMs = 20_000)
    val ver = version("fuori taglio", listOf(TextAnchor(0, 5, AudioAnchor(trimmedOut.id, 1_000, 2_000))))
    val rec = Recording(parts = listOf(trimmedOut), versions = listOf(ver), currentVersion = ver.id)
    val cutIndex = TranscriptLinks(rec, ver)
    assertFalse("all anchors trimmed out leaves hasTimings false", cutIndex.hasTimings)
    assertFalse(cutIndex.hasTimingsFor(trimmedOut.id))
  }
}
