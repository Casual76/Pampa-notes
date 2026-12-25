package dev.pampa.pampanotes.core.quaderno

import dev.pampa.pampanotes.core.quaderno.aria.LocalNoteSummary
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.merge.MergeResult
import dev.pampa.pampanotes.core.quaderno.merge.NotebookMerge
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.output.NotebookMarkdown
import dev.pampa.pampanotes.core.quaderno.storage.*
import dev.pampa.pampanotes.core.quaderno.text.PageTextEditor
import dev.pampa.pampanotes.core.quaderno.text.TextPreset
import dev.pampa.pampanotes.core.quaderno.transcription.*
import dev.pampa.pampanotes.core.quaderno.voice.TranscriptExportFormat
import dev.pampa.pampanotes.core.quaderno.voice.TranscriptFormatter
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipFile
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LottoFCoreTest {
  @get:Rule val temp = TemporaryFolder()

  private fun dummyAsset(name: String, content: ByteArray, mime: String): Pair<File, Asset> {
    val file = File(temp.root, name).apply { writeBytes(content) }
    return file to Asset(NotebookArchive.sha256(file), file.length(), mime)
  }

  private fun pcmWavBytes(durationMs: Int, sampleRate: Int = 16_000): ByteArray {
    val samples = (sampleRate * durationMs) / 1000
    val dataSize = samples * 2
    val out = ByteArrayOutputStream(44 + dataSize)
    fun writeIntLE(v: Int) {
      out.write(v and 0xFF)
      out.write((v shr 8) and 0xFF)
      out.write((v shr 16) and 0xFF)
      out.write((v shr 24) and 0xFF)
    }
    fun writeShortLE(v: Int) {
      out.write(v and 0xFF)
      out.write((v shr 8) and 0xFF)
    }
    out.write("RIFF".toByteArray(Charsets.US_ASCII))
    writeIntLE(36 + dataSize)
    out.write("WAVE".toByteArray(Charsets.US_ASCII))
    out.write("fmt ".toByteArray(Charsets.US_ASCII))
    writeIntLE(16)
    writeShortLE(1)
    writeShortLE(1)
    writeIntLE(sampleRate)
    writeIntLE(sampleRate * 2)
    writeShortLE(2)
    writeShortLE(16)
    out.write("data".toByteArray(Charsets.US_ASCII))
    writeIntLE(dataSize)
    for (i in 0 until samples) {
      val s = ((i * 97) % 12000) - 6000
      writeShortLE(s)
    }
    return out.toByteArray()
  }

  @Test fun recordingPartTrimSerializationIsBackwardsCompatibleAndValidated() {
    val (_, audioAsset) = dummyAsset("trim-ser.wav", pcmWavBytes(4000), "audio/wav")
    val json = Json { encodeDefaults = false }
    val untrimmed = RecordingPart(id = "p1", asset = audioAsset, durationMs = 4000L)
    val untrimmedJson = json.encodeToString(untrimmed)
    assertFalse("Untrimmed part must omit trimStartMs", untrimmedJson.contains("trimStartMs"))
    assertFalse("Untrimmed part must omit trimEndMs", untrimmedJson.contains("trimEndMs"))
    assertFalse(untrimmed.isTrimmed)
    assertEquals(0L, untrimmed.effectiveStartMs)
    assertEquals(4000L, untrimmed.effectiveEndMs)
    assertEquals(4000L, untrimmed.effectiveDurationMs)

    val trimmed = RecordingPart(id = "p1", asset = audioAsset, durationMs = 4000L, trimStartMs = 500L, trimEndMs = 2500L)
    val decoded = json.decodeFromString<RecordingPart>(json.encodeToString(trimmed))
    assertEquals(trimmed, decoded)
    assertTrue(decoded.isTrimmed)
    assertEquals(500L, decoded.effectiveStartMs)
    assertEquals(2500L, decoded.effectiveEndMs)
    assertEquals(2000L, decoded.effectiveDurationMs)

    val badNegStart = NotebookDocument(
      recordings = listOf(Recording("r1", parts = listOf(RecordingPart("p1", audioAsset, 4000L, trimStartMs = -1L)))),
    )
    assertThrows(IllegalArgumentException::class.java) { badNegStart.validate() }

    val badInverted = NotebookDocument(
      recordings = listOf(Recording("r1", parts = listOf(RecordingPart("p1", audioAsset, 4000L, trimStartMs = 2000L, trimEndMs = 2000L)))),
    )
    assertThrows(IllegalArgumentException::class.java) { badInverted.validate() }

    val badOverEnd = NotebookDocument(
      recordings = listOf(Recording("r1", parts = listOf(RecordingPart("p1", audioAsset, 4000L, trimStartMs = 0L, trimEndMs = 4500L)))),
    )
    assertThrows(IllegalArgumentException::class.java) { badOverEnd.validate() }
  }

  @Test fun sessionTrimAndResetSupportSingleStepUndo() {
    val store = NotebookStore(temp.newFolder("f-trim-session"))
    val (wavFile, wavAsset) = dummyAsset("trim-sess.wav", pcmWavBytes(5000), "audio/wav")
    val doc = store.save(
      NotebookDocument(
        info = NoteInfo(title = "Lezione"),
        recordings = listOf(Recording("r1", "Audio 1", parts = listOf(RecordingPart("p1", wavAsset, 5000L)))),
      ),
      assets = mapOf(wavAsset.sha256 to wavFile),
    )
    val session = NotebookSession(doc, store::save)
    try {
      assertTrue(session.trimRecordingPart("r1", "p1", 1000L, 3500L))
      val trimmedPart = session.state.value.document.recordings.single().parts.single()
      assertTrue(trimmedPart.isTrimmed)
      assertEquals(1000L, trimmedPart.trimStartMs)
      assertEquals(3500L, trimmedPart.trimEndMs)
      assertEquals(2500L, trimmedPart.effectiveDurationMs)

      // 1-step Undo ripristina completamente.
      session.undo()
      val undone = session.state.value.document.recordings.single().parts.single()
      assertFalse(undone.isTrimmed)
      assertEquals(5000L, undone.effectiveDurationMs)

      // Redo + Reset + Undo.
      session.redo()
      assertTrue(session.state.value.document.recordings.single().parts.single().isTrimmed)
      assertTrue(session.resetRecordingTrim("r1", "p1"))
      assertFalse(session.state.value.document.recordings.single().parts.single().isTrimmed)
      runBlocking { assertTrue(session.flush()) }

      // M3 · Rifiuta ritaglio su parte `needsReview` o `missingMedia`.
      val reviewDoc = store.save(
        NotebookDocument(
          info = NoteInfo(title = "Review"),
          recordings = listOf(Recording("r2", parts = listOf(RecordingPart("p2", wavAsset, 5000L, needsReview = true)))),
        ),
        assets = mapOf(wavAsset.sha256 to wavFile),
      )
      val reviewSession = NotebookSession(reviewDoc, store::save)
      try {
        assertFalse(reviewSession.trimRecordingPart("r2", "p2", 1000L, 3000L))
      } finally {
        runBlocking { reviewSession.flush() }
        reviewSession.finishIfSaved(reviewSession.state.value.document.revision)
      }
    } finally {
      runBlocking { session.flush() }
      session.finishIfSaved(session.state.value.document.revision)
    }
  }

  @Test fun currentCopyMaterializesTrimRemapsAnchorsAndMarkdownUsesEffectiveDuration() {
    val store = NotebookStore(temp.newFolder("f-current-trim"))
    val (wavFile, wavAsset) = dummyAsset("trim-export.wav", pcmWavBytes(6000), "audio/wav")
    val stroke = PenStroke(
      id = "s1",
      brush = Brush.FOUNTAIN,
      color = 0xFF000000.toInt(),
      width = 3f,
      points = InkPoints.Builder().apply { add(10f, 10f, 0); add(50f, 50f, 10) }.build(),
      audio = AudioAnchor("p1", startMs = 2500L, endMs = 4500L),
    )
    val pageText = PageText(
      value = "Formula chiave",
      anchors = listOf(TextAnchor(0, 7, AudioAnchor("p1", startMs = 500L, endMs = 2200L))),
    )
    val version = RecordingVersion(
      id = "v1",
      text = "Introduzione corpo finale",
      model = "locale",
      anchors = listOf(
        TextAnchor(0, 12, AudioAnchor("p1", startMs = 200L, endMs = 800L)),
        TextAnchor(13, 18, AudioAnchor("p1", startMs = 1800L, endMs = 2600L)),
      ),
    )
    val rec = Recording(
      id = "r1",
      title = "Seminario",
      parts = listOf(RecordingPart("p1", wavAsset, durationMs = 6000L, trimStartMs = 1000L, trimEndMs = 4000L)),
      bookmarks = listOf(
        Bookmark("bm-early", "Prima", AudioAnchor("p1", startMs = 400L)),
        Bookmark("bm-mid", "Centro", AudioAnchor("p1", startMs = 2200L)),
        Bookmark("bm-late", "Dopo", AudioAnchor("p1", startMs = 5500L)),
      ),
      versions = listOf(version),
      currentVersion = "v1",
    )
    val saved = store.save(
      NotebookDocument(
        info = NoteInfo(title = "Trimmed Note"),
        pages = listOf(NotePage(text = pageText, strokes = listOf(stroke))),
        recordings = listOf(rec),
      ),
      assets = mapOf(wavAsset.sha256 to wavFile),
    )

    // Markdown usa effectiveDurationMs (3s = 00:03), non 6s!
    val md = NotebookMarkdown.render(saved)
    assertTrue("Markdown deve riportare 00:03: $md", md.contains("00:03"))
    assertFalse("Markdown non deve riportare 00:06: $md", md.contains("00:06"))

    val exportedZip = File(temp.root, "trimmed-current.pn")
    val projection = AudioProjection { part, _, target ->
      // Simula taglio effettivo producendo un WAV della durata effettiva (digest diverso dall'originale!).
      target.writeBytes(pcmWavBytes(part.effectiveDurationMs.toInt()))
      "audio/wav"
    }
    store.export(listOf(saved.info.id), exportedZip, audio = projection)

    val imported = ZipFile(exportedZip).use { zip ->
      NotebookArchive.read(zip, NotebookArchive.Profile.CURRENT, verifyAssets = true).single()
    }
    val cleanPart = imported.recordings.single().parts.single()
    assertFalse("Copia current non deve restare segnata ritagliata", cleanPart.isTrimmed)
    assertEquals(3000L, cleanPart.durationMs)
    assertNotEquals(wavAsset.sha256, cleanPart.asset.sha256)

    // Verifica rimappatura ancore rispetto a [1000..4000) -> [0..3000): fuori finestra eliminati, sovrapposti tagliati.
    val remappedStroke = imported.pages.single().strokes.single().audio!!
    assertEquals(1500L, remappedStroke.startMs)
    assertEquals(3000L, remappedStroke.endMs)
    val remappedText = imported.pages.single().text.anchors.single().audio
    assertEquals(0L, remappedText.startMs)
    assertEquals(1200L, remappedText.endMs)
    val bms = imported.recordings.single().bookmarks.associateBy { it.id }
    assertFalse("Segnalibro prima del ritaglio rimosso", "bm-early" in bms)
    assertFalse("Segnalibro dopo il ritaglio rimosso", "bm-late" in bms)
    assertEquals(1200L, bms.getValue("bm-mid").audio.startMs)
    val remappedTranscript = imported.recordings.single().versions.single().anchors
    assertEquals(1, remappedTranscript.size)
    assertEquals(800L, remappedTranscript[0].audio.startMs)
    assertEquals(1600L, remappedTranscript[0].audio.endMs)
  }

  @Test fun mergeHandlesSingleSidedTrimAndTranscriptionOrderCapturesTrimFingerprint() {
    val (_, wavAsset) = dummyAsset("merge-trim.wav", pcmWavBytes(5000), "audio/wav")
    val base = NotebookDocument(
      info = NoteInfo(title = "Condivisa"),
      revision = 1L,
      recordings = listOf(Recording("r1", parts = listOf(RecordingPart("p1", wavAsset, 5000L)))),
    )
    val localTrimmed = base.copy(
      recordings = listOf(Recording("r1", parts = listOf(RecordingPart("p1", wavAsset, 5000L, trimStartMs = 800L, trimEndMs = 4200L)))),
    )
    val remoteText = base.copy(
      pages = listOf(base.pages.single().copy(text = PageText("Appunto remoto"))),
    )
    val merged = NotebookMerge.reconcile(base, localTrimmed, remoteText)
    assertTrue("Merge a ritaglio unilaterale non deve generare falsi conflitti: $merged", merged is MergeResult.Merged)
    val mergedDoc = (merged as MergeResult.Merged).note
    assertEquals("Appunto remoto", mergedDoc.pages.single().text.value)
    assertEquals(800L, mergedDoc.recordings.single().parts.single().trimStartMs)
    assertEquals(4200L, mergedDoc.recordings.single().parts.single().trimEndMs)

    val owner = TranscriptionOwner("dev-1", "quaderno")
    val order = TranscriptionOrder(owner, "op-1", Origin.TRANSCRIBE_ALL, paired = false, pc = false, local = LocalMode.ALWAYS)
    val pBase = order.prepare(TranscriptionSource(base, "r1", authorized = true))!!
    val pTrimmed = order.prepare(TranscriptionSource(localTrimmed, "r1", authorized = true))!!
    assertNotEquals("Il fingerprint trascrizione deve cambiare con i limiti di ritaglio", pBase.audioRevision, pTrimmed.audioRevision)
  }

  @Test fun transcriptFormatterOutputsPlainTextAndMarkdownWithSpeakersAndTrimmedTimestamps() {
    val (_, wavAsset) = dummyAsset("fmt.wav", pcmWavBytes(10_000), "audio/wav")
    val rec = Recording(
      id = "r1",
      title = "Intervista #1",
      parts = listOf(RecordingPart("p1", wavAsset, durationMs = 10_000L, trimStartMs = 2_000L, trimEndMs = 9_000L)),
      versions = listOf(
        RecordingVersion(
          id = "v1",
          text = "Buongiorno a tutti. Risposta chiara.",
          model = "whisper-locale",
          voices = listOf(
            VoiceSpan(0, 19, "p1", "Docente"),
            VoiceSpan(20, 36, "p1", "Studente"),
          ),
          anchors = listOf(
            TextAnchor(0, 19, AudioAnchor("p1", startMs = 3_000L, endMs = 5_000L)),
            TextAnchor(20, 36, AudioAnchor("p1", startMs = 6_000L, endMs = 8_000L)),
          ),
        ),
      ),
      currentVersion = "v1",
    )
    val version = rec.versions.single()
    val md = TranscriptFormatter.format(rec, version, TranscriptExportFormat.MARKDOWN)
    assertTrue(md.contains("# Intervista"))
    assertTrue(md.contains("**Docente** `[00:01]`: Buongiorno a tutti."))
    assertTrue(md.contains("**Studente** `[00:04]`: Risposta chiara."))

    val txt = TranscriptFormatter.format(rec, version, TranscriptExportFormat.PLAIN_TEXT)
    assertTrue("PLAIN_TEXT header: $txt", txt.contains("Intervista #1 (whisper-locale)"))
    assertTrue("PLAIN_TEXT speaker 1: $txt", txt.contains("[00:01] Docente: Buongiorno a tutti."))
    assertTrue("PLAIN_TEXT speaker 2: $txt", txt.contains("[00:04] Studente: Risposta chiara."))

    // L8 · Ancora oltre `effectiveEndMs` viene limitata a `effectiveDurationMs` senza invadere la parte successiva.
    val clampedRec = rec.copy(
      versions = listOf(
        RecordingVersion(
          id = "v2",
          text = "Oltre fine.",
          model = "locale",
          anchors = listOf(TextAnchor(0, 11, AudioAnchor("p1", startMs = 9_900L, endMs = 10_000L))),
        ),
      ),
    )
    val clampedTxt = TranscriptFormatter.format(clampedRec, clampedRec.versions.single(), TranscriptExportFormat.PLAIN_TEXT)
    assertTrue("Timestamp oltre trimEndMs deve fermarsi a 00:07: $clampedTxt", clampedTxt.contains("[00:07]"))
  }

  /** Copying what was said in a long lesson looked at each word once for every turn of the voices: seconds of a still app. */
  @Test fun transcriptOfALongLessonLooksAtEachWordOnlyOnce() {
    val words = 40_000
    val text = buildString { repeat(words) { append("voce").append(if (it % 20 == 19) '\n' else ' ') } }
    var seen = 0L
    val anchors = List(words) { TextAnchor(it * 5, it * 5 + 4, AudioAnchor("p1", it * 300L, it * 300L + 280L)) }
    val counted = object : AbstractList<TextAnchor>() {
      override val size get() = anchors.size
      override fun get(index: Int): TextAnchor { seen++; return anchors[index] }
    }
    val asset = Asset("a".repeat(64), 1000L, "audio/wav")
    val spoken = Recording("r1", "Lezione", parts = listOf(RecordingPart("p1", asset, words * 300L)))
    val turns = List(words / 20) { VoiceSpan(it * 100, it * 100 + 99, "p1", if (it % 2 == 0) "Docente" else "Studente") }
    for (voices in listOf(turns, emptyList())) {
      seen = 0L
      val out = TranscriptFormatter.format(spoken, RecordingVersion("v1", text, "locale", counted, voices), TranscriptExportFormat.PLAIN_TEXT)
      assertTrue(out, out.contains("[01:00] "))
      assertTrue(out.trimEnd().endsWith("voce"))
      assertEquals(words / 20, out.lines().count { it.startsWith("[") })
      assertTrue("$seen", seen <= 10L * words)
    }
  }

  /** The words are asked for in the order of the text, but nothing says that they are written in it, nor that they do not overlap. */
  @Test fun transcriptMinutesDoNotDependOnTheOrderOfTheWords() {
    val asset = Asset("a".repeat(64), 1000L, "audio/wav")
    val spoken = Recording("r1", "Lezione", parts = listOf(RecordingPart("p1", asset, 100_000L)))
    val text = "Uno due.\nTre quattro.\nCinque."
    val anchors = listOf(
      TextAnchor(9, 12, AudioAnchor("p1", 30_000L, 31_000L)), TextAnchor(0, 20, AudioAnchor("p1", 20_000L, 40_000L)),
      TextAnchor(4, 7, AudioAnchor("p1", 5_000L, 6_000L)), TextAnchor(22, 28, AudioAnchor("p1", 50_000L, 51_000L)),
    )
    val out = TranscriptFormatter.format(spoken, RecordingVersion("v1", text, "locale", anchors), TranscriptExportFormat.PLAIN_TEXT)
    assertTrue(out, out.contains("[00:05] Uno due."))
    assertTrue(out, out.contains("[00:20] Tre quattro."))
    assertTrue(out, out.contains("[00:50] Cinque."))
  }

  @Test fun missingMediaReportCategorizesPdfImageAudioAndOriginalDeterministically() {
    val (_, pdfAsset) = dummyAsset("m.pdf", "%PDF-1.4\n".encodeToByteArray(), "application/pdf")
    val (_, imgAsset) = dummyAsset("m.png", byteArrayOf(1, 2, 3, 4), "image/png")
    val (_, audAsset) = dummyAsset("m.wav", pcmWavBytes(1000), "audio/wav")
    val (_, origAsset) = dummyAsset("m.sdocx", byteArrayOf(5, 6, 7, 8), "application/octet-stream")
    val doc = NotebookDocument(
      pages = listOf(
        NotePage(
          pdf = PdfBackground(pdfAsset, 0),
          images = listOf(PageImage("i1", imgAsset, 0f, 0f, 100f, 100f)),
        ),
        NotePage(pdf = PdfBackground(pdfAsset, 1)),
      ),
      recordings = listOf(Recording("r1", "Lezione", parts = listOf(RecordingPart("p1", audAsset, 1000L)))),
      originals = listOf(origAsset),
      missingMedia = setOf(pdfAsset.sha256, imgAsset.sha256, audAsset.sha256, origAsset.sha256),
    )
    val items = doc.missingMediaItems()
    assertEquals(4, items.size)
    assertEquals(MissingMediaKind.PDF, items[0].kind)
    assertEquals(listOf(1, 2), items[0].pageNumbers)
    assertEquals(8, items[0].shortSha.length)
    assertEquals(MissingMediaKind.IMAGE, items[1].kind)
    assertEquals(listOf(1), items[1].pageNumbers)
    assertEquals(MissingMediaKind.AUDIO, items[2].kind)
    assertEquals(listOf("Lezione"), items[2].recordingNames)
    assertEquals(MissingMediaKind.ORIGINAL, items[3].kind)
  }

  @Test fun localNoteSummaryAggregatesStatsAndRefusesLockedOrTrashedDocuments() {
    val ed = PageTextEditor(PageText())
    ed.replace(0, 0, "Capitolo Uno\nPrima voce\nSeconda voce")
    ed.select(0, 12)
    ed.applyPreset(TextPreset.TITLE)
    ed.select(13, 23)
    ed.toggleList(ParagraphList.CHECKLIST)
    ed.toggleCheckedAt(15)
    ed.select(24, 36)
    ed.toggleList(ParagraphList.CHECKLIST)
    val tape = PenStroke(
      id = "t1", brush = Brush.TAPE, color = 0xFFFFFF00.toInt(), width = 20f,
      points = InkPoints.Builder().apply { add(10f, 10f, 0); add(90f, 10f, 10) }.build(),
    )
    val (_, wavAsset) = dummyAsset("sum.wav", pcmWavBytes(4000), "audio/wav")
    val openDoc = NotebookDocument(
      info = NoteInfo(title = "Fisica"),
      pages = listOf(NotePage(text = ed.page, strokes = listOf(tape))),
      recordings = listOf(Recording("r1", parts = listOf(RecordingPart("p1", wavAsset, 4000L, trimStartMs = 1000L, trimEndMs = 3000L)))),
    )
    val summary = LocalNoteSummary.build(listOf(openDoc))
    assertEquals(1, summary.noteCount)
    assertEquals(1, summary.pageCount)
    assertEquals(6, summary.wordCount)
    assertEquals(1, summary.strokeCount)
    assertEquals(1, summary.tapeCount)
    assertEquals(1, summary.checklistDone)
    assertEquals(2, summary.checklistTotal)
    assertEquals(1, summary.recordingCount)
    assertEquals(2000L, summary.voiceDurationMs)
    assertEquals(listOf("Capitolo Uno"), summary.headings.map { it.title })
    assertTrue(summary.hasAnyContent)

    // D54 fail-closed: rifiuta note bloccate o nel cestino.
    val locked = openDoc.copy(info = openDoc.info.copy(locked = true))
    val trashed = openDoc.copy(info = openDoc.info.copy(trashedAt = 1234L))
    assertThrows(IllegalArgumentException::class.java) { LocalNoteSummary.build(listOf(locked)) }
    assertThrows(IllegalArgumentException::class.java) { LocalNoteSummary.build(listOf(trashed)) }
  }

  @Test fun inspectConflictDiskProtectsLockedContentAndDetectsMissingFile() {
    val store = NotebookStore(temp.newFolder("f-conflict"))
    val open = store.save(
      NotebookDocument(
        info = NoteInfo(title = "Aperta"),
        pages = listOf(NotePage(text = PageText("Tre parole semplici"))),
      ),
    )
    val locked = store.save(
      NotebookDocument(
        info = NoteInfo(title = "Protetta", locked = true),
        pages = listOf(NotePage(text = PageText("Contenuto riservato segreto"))),
      ),
    )
    val openStats = store.inspectConflictDisk(open.info.id, includeProtectedContent = false)!!
    assertEquals(open.revision, openStats.revision)
    assertEquals(3, openStats.wordCount)
    assertFalse(openStats.locked)

    val lockedHidden = store.inspectConflictDisk(locked.info.id, includeProtectedContent = false)!!
    assertEquals(locked.revision, lockedHidden.revision)
    assertEquals(0, lockedHidden.wordCount)
    assertEquals(0, lockedHidden.pageCount)
    assertTrue(lockedHidden.locked)

    val lockedAllowed = store.inspectConflictDisk(locked.info.id, includeProtectedContent = true)!!
    assertEquals(3, lockedAllowed.wordCount)
    assertEquals(1, lockedAllowed.pageCount)

    val denied = store.inspectConflictDisk(open.info.id, includeProtectedContent = true) { false }!!
    assertEquals(0, denied.wordCount)

    assertNull(store.inspectConflictDisk(newId()))
  }

  @Test fun unscopedStoreWithTranscriptionsPreservesExistingNotesAndReportsQueueStates() {
    val dir = temp.newFolder("f-unscoped-q7")
    val ledgerDir = temp.newFolder("f-ledger-q7")
    val (wavFile, wavAsset) = dummyAsset("q7.wav", pcmWavBytes(2000), "audio/wav")

    // 1. Prima salva una nota col vecchio costruttore senza trascrizioni (direttamente in `dir`).
    val legacyStore = NotebookStore(dir)
    val existing = legacyStore.save(
      NotebookDocument(
        info = NoteInfo(title = "Esistente"),
        recordings = listOf(Recording("r1", "Voce", parts = listOf(RecordingPart("p1", wavAsset, 2000L)))),
      ),
      assets = mapOf(wavAsset.sha256 to wavFile),
    )

    // 2. Riapre con `scoped = false` + `NotebookTranscriptions`: la nota esistente resta leggibile!
    var prefs = TranscriptionPreferences(paired = false, pc = false, local = LocalMode.CHARGING)
    val ledger = TranscriptionLedger(ledgerDir, TranscriptionOwner("local-device", "quaderno"))
    val transcriptions = NotebookTranscriptions(ledger, { prefs }, { !it.locked && it.trashedAt == null })
    val upgradedStore = NotebookStore(dir, transcriptions, scoped = false)
    assertEquals(listOf(existing.info.id), upgradedStore.list().map { it.id })

    // 3. Accoda via review + apply e verifica badge `CHARGING` e `WAITING_MEDIA`.
    val review = upgradedStore.reviewTranscription(listOf(existing.info.id)) { true }
    assertTrue(review.toAdd > 0)
    upgradedStore.applyTranscription(review, BatchAction.START) { true }

    val chargingStates = transcriptions.pendingStatesForNote(existing.info.id)
    assertEquals(RecordingQueueState.CHARGING, chargingStates["r1"])

    val waitingStates = transcriptions.pendingStatesForNote(existing.info.id, waitingMediaRecordingIds = setOf("r1"))
    assertEquals(RecordingQueueState.WAITING_MEDIA, waitingStates["r1"])
  }
}
