package dev.pampa.pampanotes.core.quaderno.timeline

import dev.pampa.pampanotes.core.quaderno.editing.findHeard
import dev.pampa.pampanotes.core.quaderno.model.*
import org.junit.Assert.*
import org.junit.Test

/** Lotto CS · What a transcript says of the time: the silences, the stretches of a long lesson, the minute of a word. */
class SpokenPartsTest {
  private fun part(id: String, seconds: Long, from: Long = 0, to: Long? = null) =
    RecordingPart(id, Asset(id.padEnd(64, '0'), 10, "audio/mp4"), seconds * 1_000, trimStartMs = from * 1_000, trimEndMs = to?.times(1_000))

  /** «words» said between two seconds of a part, one version for all. */
  private class Said(val part: String, val from: Long, val to: Long, val words: String)
  private fun version(id: String, vararg said: Said): RecordingVersion {
    val text = StringBuilder()
    val anchors = said.map { one ->
      if (text.isNotEmpty()) text.append(' ')
      val start = text.length
      text.append(one.words)
      TextAnchor(start, text.length, AudioAnchor(one.part, one.from * 1_000, one.to * 1_000))
    }
    return RecordingVersion(id, text.toString(), "m", anchors)
  }
  private fun recording(parts: List<RecordingPart>, vararg versions: RecordingVersion) =
    Recording("r", parts = parts, versions = versions.toList(), currentVersion = versions.lastOrNull()?.id)

  @Test fun aSilenceIsWhereNobodySpeaksInAnyVersion() {
    val one = part("a", 100)
    val full = version("v1", Said("a", 20, 30, "prima"), Said("a", 35, 60, "poi"))
    val voice = recording(listOf(one, part("b", 50)), full)
    assertEquals(listOf(0L to 20_000L, 60_000L to 100_000L), voice.silences(one).map { it.startMs to it.endMs })
    assertTrue("nobody has listened to it yet", voice.silences(voice.parts[1]).isEmpty())
    // A corrected passage has lost its times: it was said all the same.
    val corrected = version("v2", Said("a", 20, 30, "prima"))
    assertEquals(2, recording(listOf(one), full, corrected).silences(one).size)
    val cut = part("a", 100, from = 10, to = 65)
    assertTrue("what was cut away is not a silence", recording(listOf(cut), full).silences(cut).isEmpty())
  }

  @Test fun aLongRecordingHasItsStretches() {
    val said = listOf("Buongiorno a tutti.", "Dopo la pausa parliamo di luce.", "E adesso gli esercizi per casa.")
    val parts = listOf(part("a", 3_000), part("b", 3_000))
    val voice = recording(parts, version("v", Said("a", 0, 300, said[0]), Said("a", 1_500, 1_900, said[1]), Said("b", 1_000, 1_400, said[2])))
    val found = voice.chapters()
    assertEquals(said, found.map { it.quote })
    assertEquals(listOf("a" to 0L, "a" to 1_500_000L, "b" to 1_000_000L), found.map { it.at.partId to it.at.startMs })
    assertEquals(300_000L, found[0].speechMs)
    assertTrue("a lesson with a break in the middle is not a list", recording(parts, version("v", Said("a", 0, 300, said[0]), Said("a", 1_500, 1_900, said[1]))).chapters().isEmpty())
    assertTrue(recording(parts).chapters().isEmpty())
  }

  @Test fun aWordHasItsMinute() {
    val words = version("v", Said("a", 5, 6, "La"), Said("a", 6, 8, "rifrazione"), Said("a", 9, 10, "è"), Said("b", 2, 3, "rifrazione"))
    assertEquals(6_000L, words.momentAt(3)!!.startMs)
    assertEquals("in the middle of it", 6_000L, words.momentAt(8)!!.startMs)
    assertNull(RecordingVersion("x", "senza tempi", "m").momentAt(0))
    val note = NotebookDocument(recordings = listOf(recording(listOf(part("a", 100), part("b", 50, from = 10)), words)))
    val found = note.findHeard("RIFRAZIONE")
    assertEquals(listOf(3 to 6_000L, 16 to null), found.matches.map { it.start to it.at?.startMs })
    assertTrue(found.matches[0].snippet.contains("rifrazione"))
    assertEquals("without its accent", 1, note.findHeard("rifrazione e").matches.size)
    assertTrue(note.findHeard("  ").matches.isEmpty() && note.findHeard("specchio").matches.isEmpty())
    assertTrue(note.findHeard("r", limit = 2).truncated)
    // Only the version which is in use.
    val other = note.copy(recordings = note.recordings.map { it.copy(versions = it.versions + RecordingVersion("w", "specchio", "m"), currentVersion = "w") })
    assertEquals(1, other.findHeard("specchio").matches.size)
    assertTrue(other.findHeard("rifrazione").matches.isEmpty())
  }
}
