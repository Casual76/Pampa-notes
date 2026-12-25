package dev.pampa.pampanotes.core.quaderno.transcription

import dev.pampa.pampanotes.core.quaderno.model.Asset
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.Recording
import dev.pampa.pampanotes.core.quaderno.model.RecordingPart
import dev.pampa.pampanotes.core.quaderno.model.RecordingVersion
import dev.pampa.pampanotes.core.transcription.RawSegment
import dev.pampa.pampanotes.core.transcription.RawWord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Lotto CR · What the computer has heard becomes the words of a recording, each at its moment. */
class HeardRecordingTest {
  private val first = part("p1")
  private val second = part("p2")

  private fun part(id: String, from: Long = 0, to: Long? = null) =
    RecordingPart(id, Asset(id.padEnd(64, '0').replace('p', 'a'), 10, "audio/mp4"), 60_000, trimStartMs = from, trimEndMs = to)

  /** Every word lasts as long as the others. */
  private fun said(text: String, start: Long, end: Long, voice: String? = null, aligned: Boolean = true): RawSegment {
    val words = text.split(' ')
    val each = (end - start) / words.size
    return RawSegment(start, end, " $text", speaker = voice,
      words = if (aligned) words.mapIndexed { i, word -> RawWord(start + i * each, start + (i + 1) * each, word) } else emptyList())
  }

  private fun version(vararg heard: HeardPart) = heardVersion(heard.toList(), "m", { "Voce $it" }, "v")!!.also { version ->
    NotebookDocument(recordings = listOf(Recording("r", parts = heard.map { it.part }, versions = listOf(version), currentVersion = "v"))).validate()
  }

  private fun RecordingVersion.moments() = anchors.map { Triple(text.substring(it.start, it.end), it.audio.partId, it.audio.startMs) }

  @Test fun everyWordHasItsMoment() {
    val heard = version(HeardPart(first, listOf(said("La luce, dunque.", 0, 3_000), said("Rifrange", 3_500, 4_000))), HeardPart(second, listOf(said("Domani.", 0, 1_000))))
    assertEquals("La luce, dunque. Rifrange\n\nDomani.", heard.text)
    assertEquals(listOf(Triple("La", "p1", 0L), Triple("luce,", "p1", 1_000L), Triple("dunque.", "p1", 2_000L), Triple("Rifrange", "p1", 3_500L), Triple("Domani.", "p2", 0L)), heard.moments())
    assertTrue("a voice alone has no name", heard.voices.isEmpty())
  }

  @Test fun aPauseBeginsAParagraphAndSoDoesALongOne() {
    assertEquals("Uno\n\ndue tre", version(HeardPart(first, listOf(said("Uno", 0, 1_000), said("due", 3_000, 4_000), said("tre", 4_100, 5_000)))).text)
    val many = List(20) { said("frase$it" + if (it % 3 == 0) "." else "", it * 1_000L, it * 1_000L + 900) }
    val paragraphs = version(HeardPart(first, many)).text.split("\n\n")
    assertEquals("only where a sentence ends", listOf("frase9.", "frase18.", "frase19"), paragraphs.map { it.substringAfterLast(' ') })
  }

  @Test fun wordsWhichAreNotTheOnesOfTheTextGiveTheWholeSentence() {
    val strange = said("Tre virgola quattordici", 0, 3_000).copy(text = "3,14")
    val heard = version(HeardPart(first, listOf(strange, said("poi", 3_000, 4_000, aligned = false))))
    assertEquals(listOf(Triple("3,14", "p1", 0L), Triple("poi", "p1", 3_000L)), heard.moments())
  }

  @Test fun whatWasCutAwayIsNotHeard() {
    val cut = part("p1", from = 2_000, to = 10_000)
    val heard = version(HeardPart(cut, listOf(said("prima", 0, 1_000), said("prima adesso ancora", 1_000, 4_000), said("senza parole", 1_000, 2_500, aligned = false),
      said("fine", 9_000, 9_900), said("dopo", 11_000, 12_000))))
    assertEquals("adesso ancora\n\nfine", heard.text)
    assertEquals(listOf(2_000L, 3_000L, 9_000L), heard.moments().map { it.third })
  }

  @Test fun aCutLeavesNumbersAndTimesInTheirPlace() {
    val cut = part("p1", from = 2_000, to = 10_000)
    // Nobody knows when «3,14» was said, and it is between two words which are kept.
    val segment = said("ecco vale 3,14 circa", 1_000, 5_000).let { it.copy(words = it.words.filter { word -> word.text != "3,14" }) }
    val heard = version(HeardPart(cut, listOf(segment, said("poi", 6_500, 7_000))))
    assertEquals("vale 3,14 circa poi", heard.text)
    assertEquals(2_000L, heard.anchors.first().audio.startMs)
    val inside = RawSegment(0, 5_000, "prima fino in casa", words = listOf(RawWord(0, 1_000, "prima"), RawWord(2_500, 3_500, "in"), RawWord(3_600, 4_500, "casa")))
    assertEquals("in casa", version(HeardPart(cut, listOf(inside))).text)
    // Who spoke only in what was cut away is not there, and the other one has no number.
    assertTrue(version(HeardPart(cut, listOf(said("prima", 0, 1_000, "A"), said("dopo", 3_000, 4_000, "B")))).voices.isEmpty())
  }

  @Test fun aDayOfWordsKeepsAMomentForEverySentence() {
    val long = RecordingPart("p1", first.asset, 200_000_000)
    val heard = version(HeardPart(long, List(7_000) { said("uno due tre quattro cinque sei sette otto nove", it * 10_000L, it * 10_000L + 9_000) }))
    assertEquals(7_000, heard.anchors.size)
    // Half of a letter cannot be written.
    assertEquals("a?b", version(HeardPart(first, listOf(said("x", 0, 900, aligned = false).copy(text = "a\uD800b")))).text.replace('\uFFFD', '?'))
  }

  @Test fun theVoicesAreNamedPartByPart() {
    val heard = version(
      HeardPart(first, listOf(said("Chi sa?", 0, 1_000, "A"), said("Dica.", 1_000, 2_000, "A"), said("Io.", 2_000, 3_000, "B"))),
      HeardPart(second, listOf(said("Bene.", 0, 1_000, "A"))),
    )
    assertEquals("Chi sa? Dica.\n\nIo.\n\nBene.", heard.text)
    assertEquals(listOf("Voce 1" to "Chi sa? Dica.", "Voce 2" to "Io.", "Voce 3" to "Bene."), heard.voices.map { it.label to heard.text.substring(it.start, it.end) })
    assertTrue(version(HeardPart(first, listOf(said("Sola.", 0, 1_000, "A"))), HeardPart(second, listOf(said("Sola.", 0, 1_000, "A")))).voices.isEmpty())
  }

  @Test fun withoutWordsThereIsNoVersion() {
    assertNull(heardVersion(listOf(HeardPart(first, listOf(said(" ", 0, 1_000, aligned = false)))), "m", { "" }))
    // Longer than its file by a hair, as it happens.
    assertEquals(60_000L, version(HeardPart(first, listOf(said("Fine.", 59_000, 60_020)))).anchors.single().audio.endMs)
    assertEquals("Uno due", version(HeardPart(first, listOf(said("x", 0, 900, aligned = false).copy(text = "Uno\n\u0000 due")))).text)
  }
}
