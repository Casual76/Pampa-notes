package dev.pampa.pampanotes.core.quaderno.voice

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.AudioProjection
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.transcription.*
import dev.pampa.pampanotes.core.quaderno.voice.TranscriptCorrections.renameSpeaker
import dev.pampa.pampanotes.core.quaderno.voice.TranscriptCorrections.replace
import java.util.zip.ZipFile
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TranscriptCorrectionsTest {
  @get:Rule val folder = TemporaryFolder()

  private val first = AudioAnchor("part", 25, 300)
  private val second = AudioAnchor("part", 410, 730)
  private val original = RecordingVersion(
    text = "una mela\ndue pere", model = "local",
    anchors = listOf(TextAnchor(0, 8, first), TextAnchor(9, 17, second)),
    voices = listOf(VoiceSpan(0, 8, "part", "A"), VoiceSpan(9, 17, "part", "B")),
  )

  @Test fun correctionsKeepTheOriginalAudioAndShiftFollowingOffsetsInUtf16() {
    val edited = replace(original, 4, 8, "pesca 🍑")!!
    assertNotEquals(original.id, edited.id)
    assertNotEquals(edited.id, replace(original, 4, 8, "pesca 🍑")!!.id)
    assertEquals(original.copy(id = edited.id, text = "una pesca 🍑\ndue pere",
      anchors = listOf(TextAnchor(0, 12, first), TextAnchor(13, 21, second)),
      voices = listOf(VoiceSpan(0, 12, "part", "A"), VoiceSpan(13, 21, "part", "B"))), edited)
    assertEquals("una mela\ndue pere", original.text)
    assertEquals(TextAnchor(9, 17, second), original.anchors.last())
    assertEquals(VoiceSpan(9, 17, "part", "B"), original.voices.last())
  }

  @Test fun aWholePhraseAndAnInsertionStrictlyInsideItHaveOneSource() {
    val edited = replace(original, 0, 8, "mele")!!
    val longer = replace(edited, 2, 2, "  \n")!!
    assertEquals("me  \nle\ndue pere", longer.text)
    assertEquals(TextAnchor(0, 7, first), longer.anchors.first())
    assertEquals(VoiceSpan(0, 7, "part", "A"), longer.voices.first())
    assertEquals(edited, replace(longer, 2, 5, "")!!.copy(id = edited.id))
  }

  @Test fun repeatedWordsAtEdgesOrInAGapGetNoNearbyTimingOrSpeaker() {
    val adjacent = replace(original, 8, 9, "")!!
    for (offset in listOf(0, 8, adjacent.text.length)) {
      val edited = replace(adjacent, offset, offset, "mela")!!
      assertEquals(2, edited.anchors.size)
      assertEquals(2, edited.voices.size)
      assertEquals(listOf("una mela", "due pere"), edited.anchors.map { edited.text.substring(it.start, it.end) })
      assertEquals(listOf("una mela", "due pere"), edited.voices.map { edited.text.substring(it.start, it.end) })
    }
    val gap = replace(original, 8, 9, " mela \n\n")!!
    assertEquals(listOf(TextAnchor(0, 8, first), TextAnchor(16, 24, second)), gap.anchors)
    assertEquals(listOf(VoiceSpan(0, 8, "part", "A"), VoiceSpan(16, 24, "part", "B")), gap.voices)
  }

  @Test fun spanningTwoPhrasesKeepsOnlyUntouchedFragmentsAndNeverInterpolatesTimes() {
    val edited = replace(original, 4, 12, "o più")!!
    assertEquals("una o più pere", edited.text)
    assertEquals(listOf(TextAnchor(0, 4, first), TextAnchor(9, 14, second)), edited.anchors)
    assertEquals(listOf(VoiceSpan(0, 4, "part", "A"), VoiceSpan(9, 14, "part", "B")), edited.voices)
    val cleared = replace(original, 0, original.text.length, "")!!
    assertEquals("", cleared.text)
    assertTrue(cleared.anchors.isEmpty() && cleared.voices.isEmpty())
    val added = replace(cleared, 0, 0, original.text)!!
    assertTrue(added.anchors.isEmpty() && added.voices.isEmpty())
  }

  @Test fun onePartialIntersectionIsNotEnoughToCoverAnEditThatAlsoReplacesAGap() {
    val edited = replace(original, 4, 9, "pera ")!!
    assertEquals("una pera due pere", edited.text)
    assertEquals(listOf(TextAnchor(0, 4, first), TextAnchor(9, 17, second)), edited.anchors)
    assertEquals(listOf(VoiceSpan(0, 4, "part", "A"), VoiceSpan(9, 17, "part", "B")), edited.voices)
    val removed = replace(original, 0, 8, "")!!
    assertEquals(listOf(TextAnchor(1, 9, second)), removed.anchors)
    assertEquals(listOf(VoiceSpan(1, 9, "part", "B")), removed.voices)
  }

  @Test fun evenPartialOverlapPreventsTimingButThePhraseCanStillIdentifyTheSpeaker() {
    val overlapping = original.copy(anchors = listOf(TextAnchor(0, 8, first), TextAnchor(5, 8, second)))
    val edited = replace(overlapping, 2, 6, "X")!!
    assertEquals(listOf(TextAnchor(0, 2, first), TextAnchor(3, 5, first), TextAnchor(3, 5, second)), edited.anchors)
    assertEquals(VoiceSpan(0, 5, "part", "A"), edited.voices.first())
  }

  @Test fun anInsertionBetweenOverlappingVoicesDoesNotPickEitherOne() {
    val overlapping = original.copy(voices = listOf(VoiceSpan(0, 8, "part", "A"), VoiceSpan(2, 6, "part", "B")))
    val edited = replace(overlapping, 4, 4, "X")!!
    assertEquals(TextAnchor(0, 9, first), edited.anchors.first())
    assertEquals(listOf(VoiceSpan(0, 4, "part", "A"), VoiceSpan(2, 4, "part", "B"),
      VoiceSpan(5, 9, "part", "A"), VoiceSpan(5, 7, "part", "B")), edited.voices)
  }

  @Test fun invalidOffsetsAndUnchangedSelectionsDoNotCreateVersions() {
    assertNull(replace(original, -1, 3, "X"))
    assertNull(replace(original, 4, 2, "X"))
    assertNull(replace(original, 0, Int.MAX_VALUE, "X"))
    assertNull(replace(original, 4, 4, ""))
    assertNull(replace(original, 3, 9, " mela\n"))
    assertNull(replace(original, 0, 1, "\uD800"))
    assertNull(replace(original, 0, 1, "\uDC00"))
    assertNull(replace(RecordingVersion(text = "\uD800", model = "pc"), 0, 1, "X"))
  }

  @Test fun invalidExistingRangesAndLabelsAreNeverCopiedToANewVersion() {
    for (input in listOf(
      original.copy(anchors = listOf(TextAnchor(0, 18, first))),
      original.copy(anchors = listOf(TextAnchor(0, 5, first.copy(startMs = -1)))),
      original.copy(voices = original.voices + VoiceSpan(2, 2, "part", "C")),
      original.copy(voices = original.voices + VoiceSpan(2, 4, "part", " ")),
    )) {
      assertNull(replace(input, 0, 1, "U"))
      assertNull(renameSpeaker(input, "A", "Ada"))
    }
  }

  @Test fun bothEndsMustBeGraphemeBoundariesBeforeAndAfterTheEdit() {
    for (cluster in listOf("🌀", "e\u0301", "👩‍🔬", "👍🏽", "🇮🇹", "\r\n")) {
      val input = RecordingVersion(text = "a${cluster}b", model = "pc")
      for (inside in 2..cluster.length) {
        assertNull(replace(input, inside, inside, "x"))
        assertNull(replace(input, 1, inside, "x"))
        assertNull(replace(input, inside, 1 + cluster.length, "x"))
      }
      assertEquals("axb", replace(input, 1, 1 + cluster.length, "x")!!.text)
    }
    assertNull(replace(original, 1, 1, "\u0301"))
    assertNull(replace(original, 1, 1, "a\u200D"))
    assertNull(replace(RecordingVersion(text = "\r.\n", model = "pc"), 1, 2, ""))
    val separated = RecordingVersion(text = "👩.🔬", model = "pc")
    assertNull(replace(separated, 2, 3, "\u200D"))
    assertEquals("👩‍🔬", replace(separated, 0, 5, "👩‍🔬")!!.text)
  }

  @Test fun theSameSpeakerLabelInAnotherPartIsNotTheSamePerson() {
    val anchors = original.anchors.toMutableList()
    val voices = mutableListOf(VoiceSpan(0, 3, "part", "A"), VoiceSpan(4, 8, "part", "a"),
      VoiceSpan(9, 12, "other", "A"), VoiceSpan(13, 17, "other", "A B"))
    val input = original.copy(anchors = anchors, voices = voices)
    assertNull(renameSpeaker(input, "A", "  Ada Rossi  "))
    val renamed = renameSpeaker(input, "part", "A", "  Ada Rossi  ")!!
    assertNotEquals(input.id, renamed.id)
    assertEquals(listOf("A", "a", "A", "A B"), input.voices.map { it.label })
    val expected = input.copy(id = renamed.id, anchors = original.anchors, voices = listOf(
      voices[0].copy(label = "Ada Rossi"), voices[1], voices[2], voices[3]))
    anchors.clear()
    voices.clear()
    assertEquals(expected, renamed)
  }

  @Test fun renameRejectsEmptyUnknownMalformedUnchangedOrOversizedNames() {
    for (invalid in listOf("", " \t\n", "A", " A ", "x".repeat(257), "\uD800", "\uDC00")) {
      assertNull(renameSpeaker(original, "A", invalid))
    }
    for (missing in listOf("", " ", "a", " A ", "C")) assertNull(renameSpeaker(original, missing, "Ada"))
    val label = "🌀".repeat(128)
    assertEquals(label, renameSpeaker(original, "A", label)!!.voices.first().label)
  }

  @Test fun aLongTranscriptWithManyRepeatedPhrasesKeepsAllUneditedOccurrences() {
    val count = 50_000
    val phrase = "una mela\ndue pere\n"
    val long = RecordingVersion(text = phrase.repeat(count), model = "pc",
      anchors = List(count) { TextAnchor(it * phrase.length, (it + 1) * phrase.length, first) },
      voices = List(count) { VoiceSpan(it * phrase.length, (it + 1) * phrase.length, "part", "A") })
    val start = phrase.length * (count / 2)
    val edited = replace(long, start + 4, start + 8, "pera verde")!!
    assertEquals(count, edited.anchors.size)
    assertEquals(count, edited.voices.size)
    assertEquals(long.anchors.first(), edited.anchors.first())
    assertEquals(TextAnchor(start, start + phrase.length + 6, first), edited.anchors[count / 2])
    assertEquals(long.text.length + 6, edited.anchors.last().end)
    assertEquals(edited.text.length, edited.voices.last().end)
    assertEquals(count, renameSpeaker(edited, "A", "B")!!.voices.count { it.label == "B" })
  }

  @Test fun aDelayedPcPassOffersAComparisonAndKeepsTheCorrectedLocalVersion() {
    val part = RecordingPart("part", Asset("a".repeat(64), 100, "audio/wav"), 800)
    val session = Recording(parts = listOf(part))
    val source = TranscriptionSource(NotebookDocument(revision = 1, recordings = listOf(session)), session.id, true)
    val owner = TranscriptionOwner("account", "tablet")
    val order = TranscriptionOrder(owner, "save", Origin.NOTES_RECORDING, paired = true, local = LocalMode.ALWAYS)
    val pending = order.prepare(source)!!
    val queue = TranscriptionQueue(owner).confirm("save", listOf(pending), listOf(source)).queue
    val offline = Conditions(owner, PcAvailability.OFFLINE, localAvailable = true)
    val local = queue.next(pending.requestKey, source, offline)
    val ready = local.queue.complete(local.ticket!!, source, offline, original)
    val corrected = replace(original, 4, 8, "pesca")!!
    val current = session.copy(versions = listOf(original, corrected), currentVersion = corrected.id)
    val updated = source.copy(document = ready.document!!.copy(recordings = listOf(current)))
    val online = offline.copy(pc = PcAvailability.ONLINE)
    val improve = ready.queue.next(pending.requestKey, updated, online)
    val pc = RecordingVersion(text = "altro testo", model = "desktop")
    val done = improve.queue.complete(improve.ticket!!, updated, online, pc)
    assertTrue(done.compare)
    assertEquals(current.copy(versions = current.versions + pc), done.document!!.recordings.single())
  }

  @Test fun currentPnRoundTripKeepsTheCorrectionEvenWhenAPcResultArrivedLater() {
    val file = folder.newFile().apply { writeBytes(byteArrayOf(1, 2, 3, 4)) }
    val part = RecordingPart("part", Asset(NotebookArchive.sha256(file), file.length(), "audio/wav"), 800)
    val fixed = replace(original, 4, 8, "pesca")!!
    val chosen = renameSpeaker(fixed, "A", "Ada")!!
    val pc = RecordingVersion(text = "PC private", model = "desktop")
    val recording = Recording(parts = listOf(part), versions = listOf(original, fixed, chosen, pc),
      currentVersion = chosen.id, manuallySelected = true)
    val store = NotebookStore(folder.newFolder())
    val note = store.save(NotebookDocument(recordings = listOf(recording)), mapOf(part.asset.sha256 to file))
    val target = folder.newFile("current.pn")
    store.export(listOf(note.info.id), target, audio = AudioProjection { sourcePart, source, output ->
      source.copyTo(output, overwrite = true)
      sourcePart.asset.mime
    })
    val current = NotebookArchive.readCurrent(target).single().recordings.single()
    assertEquals(chosen.id, current.currentVersion)
    assertEquals(listOf(chosen), current.versions)
    assertEquals(listOf(part), current.parts)
    ZipFile(target).use { zip ->
      for (entry in zip.entries().asSequence()) {
        val content = zip.getInputStream(entry).use { it.readBytes().decodeToString() }
        for (marker in listOf(original.id, fixed.id, pc.id, "mela", pc.text)) assertFalse(marker in content)
      }
    }
    val fresh = NotebookStore(folder.newFolder())
    val imported = fresh.importCurrent(target).single()
    val reloaded = fresh.load(imported.info.id).recordings.single()
    assertNotEquals(current.id, reloaded.id)
    assertEquals(current.copy(id = reloaded.id), reloaded)
    assertEquals(recording, store.load(note.info.id).recordings.single())
  }
}
