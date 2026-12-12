package dev.pampa.pampanotes.core.quaderno.legacy

import dev.pampa.pampanotes.core.db.*
import dev.pampa.pampanotes.core.export.*
import dev.pampa.pampanotes.core.importing.PampaBundleArchive
import dev.pampa.pampanotes.core.importing.PampaBundleData
import dev.pampa.pampanotes.core.importing.PampaBundleNote
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CancellationException
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlinx.serialization.encodeToString
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class LegacyNotebookImportTest {
  @get:Rule val temp = TemporaryFolder()
  private val media by lazy { temp.newFolder() }
  private val root = FolderEntity("base", "Scuola", createdAt = 1, updatedAt = 2)
  private val leaf = FolderEntity("leaf", "Fisica", root.id, createdAt = 3, updatedAt = 4)
  private val body = "  ## Energia 📝\r\n\r\n*testo* e \u0060a*b\u0060  \n"
  private val note = NoteEntity("old", leaf.id, "  Titolo  ", body, true, "it", 5, 6)
  private val plain = PampaBundleNote(note.copy(id = "other", folderId = root.id, body = "ALTRO-TESTO"))
  private val session = SessionEntity("s", note.id, "Lezione", "2026-01-03", 0, "chosen", 7, 8)
  private val raw = TranscriptEntity("raw", "s", TranscriptKind.RAW, "provider", "model",
    text = "Ciao 📝\nancora", wordCount = 3, createdAt = 9)

  private fun mixed(): PampaBundleNote {
    val audio = File(media, "a").apply { writeBytes(ByteArray(140_000) { it.toByte() }) }
    val page = File(media, "b").apply { writeText("FOGLIO-PRIVATO") }
    val first = AudioPartEntity("p", "s", 1, audio.name, "Audio", "audio/mp4", audio.length(), 1000,
      NotebookArchive.sha256(audio), 10, recordedAtLocal = "2026-01-03", recordedAtPrecision = "day")
    val second = first.copy(id = "q", position = 3)
    val chosen = raw.copy(id = "chosen", kind = TranscriptKind.REFINED, text = "Ciao, ancora!",
      model = "clean", parentId = raw.id)
    val segment = SegmentEntity(transcriptId = raw.id, partId = first.id, indexInPart = 0, partStartMs = 100,
      partEndMs = 800, sessionStartMs = 100, sessionEndMs = 800, text = "Ciao 📝",
      wordsJson = "-10,200,Ciao\n220,700,📝", speaker = "Voce 1")
    val last = segment.copy(partId = second.id, sessionStartMs = 1100, sessionEndMs = 1800, text = "ancora",
      wordsJson = "80,620,ancora", wordsEstimated = true)
    val original = SourceEntity("p", note.id, SourceKind.IMAGE, "Foglio", "image/png", page.length(),
      NotebookArchive.sha256(page), page.name, importedAt = 20)
    return PampaBundleNote(note, listOf("uno", "dùe"), listOf(session), listOf(second, first),
      listOf(raw, chosen, raw.copy(id = "newer", text = "VERSIONE-PRIVATA", createdAt = 99)),
      listOf(last, segment), listOf(original))
  }

  private fun pn(vararg notes: PampaBundleNote, folders: List<FolderEntity> = listOf(root, leaf)): File {
    val set = ExportSet("Test", "test", notes.map {
      ExportNote(it.note, emptyList(), it.tags, emptyList(), emptyList(), native = it)
    }, "Pampa Notes test", 123, folders = folders)
    return temp.newFile().also { PampaNoteWriter(media, media).writeContainer(set, it.outputStream()) }
  }

  private fun prepare(file: File, scratch: File = temp.newFolder()) =
    LegacyNotebookImport.prepare(file, scratch, "dest")

  @Test fun preservesCopiesSelectionSourcesAndOnlyCertainPartLocalTimes() {
    val graph = mixed()
    val input = pn(graph, plain)
    val before = input.readBytes()
    val scratch = temp.newFolder()
    val result = prepare(input, scratch)
    val first = result.documents.first()
    assertEquals(2, result.documents.size)
    assertEquals("dest", first.info.folderId)
    assertNotEquals(note.id, first.info.id)
    assertEquals(note.title, first.info.title)
    assertEquals(note.createdAt, first.info.createdAt)
    assertEquals(note.updatedAt, first.info.updatedAt)
    assertTrue(first.info.pinned)
    assertEquals(graph.tags.toSet(), first.info.tags)
    assertEquals(PageText(body), first.pages.single().text)
    assertTrue(first.pages.single().images.isEmpty())
    assertTrue(first.pages.single().strokes.isEmpty())
    assertNull(first.pages.single().pdf)
    assertTrue(LegacyWarning.SURFACES_NOT_EDITABLE in result.warnings)
    assertTrue(LegacyWarning.TIMINGS_PRIVATE_ONLY in result.warnings)
    val recording = first.recordings.single()
    assertEquals(session.title, recording.title)
    assertEquals(graph.transcripts.map { it.text }, recording.versions.map { it.text })
    assertEquals("clean", recording.versions.single { it.id == recording.currentVersion }.model)
    assertTrue(recording.versions[1].anchors.isEmpty())
    assertEquals(2, recording.parts.size)
    val (a, b) = recording.parts
    assertNotEquals(a.id, b.id)
    assertEquals(a.asset, b.asset)
    assertEquals(listOf(
      TextAnchor(0, 4, AudioAnchor(a.id, 90, 300)),
      TextAnchor(5, 7, AudioAnchor(a.id, 320, 800)),
      TextAnchor(8, 14, AudioAnchor(b.id, 100, 800)),
    ), recording.versions.first().anchors)
    assertEquals("FOGLIO-PRIVATO", result.assets.getValue(first.originals.single { it.mime == "image/png" }.sha256).readText())
    assertEquals(result.documents.flatMap { it.assets() }.map { it.sha256 }.toSet(), result.assets.keys)
    assertEquals(result.assets.values.toSet(), scratch.listFiles()!!.toSet())
    result.assets.forEach { (digest, file) -> assertEquals(digest, NotebookArchive.sha256(file)) }
    val metadata = first.originals.single { it.mime == "application/vnd.pampa.legacy-note+json" }
    val privateCopy = PampaBundleArchive.json.decodeFromString(LegacyMetadata.serializer(),
      result.assets.getValue(metadata.sha256).readText())
    assertEquals(PampaBundleArchive.read(input).data.notes.first(), privateCopy.graph)
    assertEquals(listOf(root, leaf), privateCopy.ancestors)
    assertEquals(recording.id, privateCopy.sessionIds[session.id])
    assertEquals(a.id, privateCopy.partIds["p"])
    assertEquals(recording.currentVersion, privateCopy.versionIds[session.activeTranscriptId])
    val copy = prepare(input).documents.first()
    assertNotEquals(first.info.id, copy.info.id)
    assertNotEquals(recording.id, copy.recordings.single().id)
    assertNotEquals(a.id, copy.recordings.single().parts.first().id)
    assertArrayEquals(before, input.readBytes())
  }

  @Test fun noActiveSelectionUsesLegacyRawRuleAndNeverPublishesAnUnselectedRefinement() {
    val graph = mixed().copy(sessions = listOf(session.copy(activeTranscriptId = null)))
    val implicit = prepare(pn(graph))
    val recording = implicit.documents.single().recordings.single()
    assertEquals("VERSIONE-PRIVATA", recording.versions.single { it.id == recording.currentVersion }.text)
    assertTrue(LegacyWarning.IMPLICIT_RAW_SELECTION in implicit.warnings)
    val refined = graph.transcripts[1].copy(parentId = null)
    val orphan = prepare(pn(graph.copy(transcripts = listOf(refined), segments = emptyList())))
    val document = orphan.documents.single()
    assertTrue(document.recordings.single().versions.isEmpty())
    assertTrue(LegacyWarning.UNSELECTED_VERSIONS_PRIVATE_ONLY in orphan.warnings)
    assertTrue(document.originals.any { refined.text in orphan.assets.getValue(it.sha256).readText() })
  }

  @Test fun orderedRepeatedPhrasesWithMismatchedWordsUseOnlyMeasuredPhraseTimes() {
    val graph = mixed()
    val changed = graph.copy(
      segments = graph.segments.map { it.copy(text = "Ciao", wordsJson = "0,50,altro") },
      transcripts = listOf(raw.copy(text = "Ciao Ciao")),
      sessions = listOf(session.copy(activeTranscriptId = raw.id)),
    )
    val result = prepare(pn(changed))
    val recording = result.documents.single().recordings.single()
    assertEquals(listOf(
      TextAnchor(0, 4, AudioAnchor(recording.parts[0].id, 100, 800)),
      TextAnchor(5, 9, AudioAnchor(recording.parts[1].id, 100, 800)),
    ), recording.versions.single().anchors)
    assertTrue(LegacyWarning.TIMINGS_PRIVATE_ONLY in result.warnings)
  }

  @Test fun privateMaterialIsConfinedToOneNoteAndNeverPublishedBySaveAs() {
    val result = prepare(pn(mixed(), plain))
    val library = temp.newFolder()
    val store = NotebookStore(library)
    val (first, second) = store.importCopies(result.documents, "dest") { result.assets.getValue(it.sha256).inputStream() }
    assertNotEquals(result.documents.first().info.id, first.info.id)
    result.assets.values.forEach { assertTrue(it.delete()) }
    assertEquals(first, store.load(first.info.id))
    val archive = temp.newFile()
    store.export(listOf(first.info.id), archive, audio = { part, source, target ->
      source.copyTo(target, overwrite = true)
      part.asset.mime
    })
    val current = NotebookArchive.readCurrent(archive).single()
    assertTrue(current.originals.isEmpty())
    assertEquals("Ciao, ancora!", current.recordings.single().versions.single().text)
    assertEquals(first.recordings.single().parts, current.recordings.single().parts)
    fun contents(file: File) = ZipFile(file).use { zip ->
      zip.entries().asSequence().joinToString { entry -> zip.getInputStream(entry).use { it.readBytes().decodeToString() } }
    }
    val firstText = contents(File(library, first.info.id + ".pn"))
    val secondText = contents(File(library, second.info.id + ".pn"))
    val published = contents(archive)
    assertFalse("ALTRO-TESTO" in firstText)
    assertFalse("Fisica" in secondText)
    for (privateValue in listOf("FOGLIO-PRIVATO", "VERSIONE-PRIVATA", "Voce 1", "80,620,ancora", "day")) {
      assertTrue(privateValue in firstText)
      assertFalse(privateValue in secondText)
      assertFalse(privateValue in published)
    }
  }

  @Test fun noAmbiguousSubstringEstimatedWordOrClampedTimeBecomesAnAnchor() {
    val graph = mixed()
    val segment = graph.segments.last()
    for ((value, text) in listOf(
      segment to "Ciao 📝 Ciao 📝",
      segment.copy(text = "Ciao", wordsJson = null) to "Ciaone",
      segment.copy(partEndMs = 1200, sessionEndMs = 1200, wordsJson = null) to "Ciao 📝",
      segment.copy(partStartMs = 0, sessionStartMs = 0, partEndMs = 0, sessionEndMs = 0, wordsJson = null) to "Ciao 📝",
    )) {
      val changed = graph.copy(segments = listOf(value), transcripts = graph.transcripts.map {
        if (it.id == raw.id) it.copy(text = text) else it
      })
      val result = prepare(pn(changed))
      assertTrue(result.documents.single().recordings.single().versions.first().anchors.isEmpty())
      assertTrue(LegacyWarning.TIMINGS_PRIVATE_ONLY in result.warnings)
    }
  }

  private fun released(): File = temp.newFile().also {
    it.writeBytes(requireNotNull(javaClass.getResourceAsStream("/released120/released120-synthetic.zip")).use { it.readBytes() })
  }

  private fun rewrite(input: File, change: (String, ByteArray) -> ByteArray): File = temp.newFile().also { changed ->
    ZipFile(input).use { zip ->
      ZipOutputStream(changed.outputStream()).use { out ->
        for (entry in zip.entries()) {
          val data = zip.getInputStream(entry).use { it.readBytes() }
          out.putNextEntry(ZipEntry(entry.name))
          out.write(change(entry.name, data))
          out.closeEntry()
        }
      }
    }
  }

  @Test fun releasedSchemaThreePreservesIndependentSessionsAndVerifiesEachPathSharingADigest() {
    val input = released()
    val result = prepare(input)
    val lesson = result.documents.single { it.recordings.isNotEmpty() }
    assertEquals(listOf(1, 2), lesson.recordings.map { it.parts.size })
    assertEquals("Energia sintetica, ripulita.", lesson.recordings.first().let { r ->
      r.versions.single { it.id == r.currentVersion }.text
    })
    assertEquals(4, lesson.recordings.last().versions.single().anchors.size)
    assertEquals(1, lesson.recordings.flatMap { it.parts }.distinctBy { it.asset.sha256 }.size)
    assertEquals(2, lesson.originals.count { it.mime == "text/markdown" })
    for (name in listOf("Tono 3.m4a", "r120-source-b.md")) {
      val changed = rewrite(input) { path, data ->
        if (path.endsWith(name)) data[0] = (data[0] + 1).toByte()
        data
      }
      val scratch = temp.newFolder()
      assertThrows(IllegalArgumentException::class.java) { prepare(changed, scratch) }
      assertTrue(scratch.list()!!.isEmpty())
    }
  }

  @Test fun schemaThreeRejectsSwappedAudioAndPublicSourcesMissingFromNativeGraph() {
    val input = released()
    val swapped = rewrite(input) { path, data ->
      if (!path.endsWith("/manifest.json")) data else data.decodeToString()
        .replace("01-Tono 1.m4a", "placeholder")
        .replace("01-Tono 2.m4a", "01-Tono 1.m4a")
        .replace("placeholder", "01-Tono 2.m4a").toByteArray()
    }
    assertThrows(IncompleteLegacyAudio::class.java) { prepare(swapped) }
    val dropped = rewrite(input) { path, data ->
      if (!path.endsWith("/native.json")) data else {
        val json = PampaBundleArchive.json
        val graph = json.decodeFromString(PampaBundleData.serializer(), data.decodeToString())
        json.encodeToString(graph.copy(notes = graph.notes.map { note ->
          note.copy(sources = emptyList(), attachments = note.attachments.filter { it.audio })
        })).toByteArray()
      }
    }
    assertThrows(IllegalArgumentException::class.java) { prepare(dropped) }
  }

  private fun legacy(schema: Int, parts: Int = 1): File {
    val files = linkedMapOf("note.md" to body, "a.wav" to "audio")
    val extras = if (schema == 1) emptyList() else {
      files["t.md"] = "# Registrazione\n\nUna parola"
      files["p.png"] = "IMMAGINE"
      listOf(ManifestFile("t.md", "transcript", session = 1, startMs = 100, endMs = 700), ManifestFile("p.png", "handwriting"))
    }
    val lesson = ManifestSession(session.date, session.title, parts, 15, audio = listOf("a.wav"))
    val row = ManifestNote("one", "Test", "note.md", "Test", "Test", listOf("tag"), session.date, session.date,
      sessions = listOf(lesson), sources = emptyList(), files = extras)
    val manifest = ExportManifest(schema, "Pampa Notes test", "2026-01-01", "Test", ExportOptions(),
      ExportStats(1, 1, 1, parts, 15, 0), listOf(row))
    files["manifest.json"] = PampaBundleArchive.json.encodeToString(manifest)
    return temp.newFile().also {
      ZipOutputStream(it.outputStream()).use { zip ->
        files.forEach { (path, value) ->
          zip.putNextEntry(ZipEntry("folder/" + path))
          zip.write(value.toByteArray())
          zip.closeEntry()
        }
      }
    }
  }

  @Test fun publicZipKeepsWholeMarkdownAndNeverConvertsRoundedMinutesToDuration() {
    for (schema in 1..2) {
      val result = prepare(legacy(schema))
      val doc = result.documents.single()
      assertEquals(body, doc.pages.single().text.value)
      val recording = doc.recordings.single()
      assertEquals(0L, recording.parts.single().durationMs)
      assertTrue(LegacyWarning.AUDIO_DURATION_UNKNOWN in result.warnings)
      assertTrue(LegacyWarning.SECTION_UNKNOWN in result.warnings)
      if (schema == 1) assertTrue(recording.versions.isEmpty()) else {
        assertEquals("# Registrazione\n\nUna parola", recording.versions.single().text)
        assertTrue(recording.versions.single().anchors.isEmpty())
        assertTrue(LegacyWarning.TIMINGS_PRIVATE_ONLY in result.warnings)
        assertTrue(LegacyWarning.SURFACES_NOT_EDITABLE in result.warnings)
        assertTrue(doc.originals.any { result.assets.getValue(it.sha256).readText() == "IMMAGINE" })
      }
    }
  }

  @Test fun refusesPartialAudioAndPersonalAncestorsAcrossTheWholeBatch() {
    val graph = mixed()
    val restricted = root.copy(kind = FolderEntity.KIND_PERSONAL)
    val school = root.copy(id = "school")
    val input = pn(plain.copy(note = plain.note.copy(folderId = school.id)), graph, folders = listOf(school, restricted, leaf))
    assertThrows(SecurityException::class.java) { prepare(input) }
    val incomplete = pn(plain, graph.copy(parts = graph.parts.mapIndexed { i, part ->
      if (i == 0) part.copy(fileName = "missing") else part
    }))
    for (file in listOf(incomplete, legacy(1, 2), legacy(2, 2))) {
      val scratch = temp.newFolder()
      val failure = assertThrows(IllegalArgumentException::class.java) { prepare(file, scratch) }
      assertTrue(failure.message.orEmpty().contains("audio", ignoreCase = true))
      assertTrue(scratch.list()!!.isEmpty())
    }
  }

  @Test fun refusesUnlinkedAudioOmissionsAndEmptyPartsBeforePublishingAnyDocument() {
    val source = SourceEntity("source", note.id, SourceKind.AUDIO, "Tono", "audio/mp4", 10, "", importedAt = 1)
    assertThrows(IncompleteLegacyAudio::class.java) { prepare(pn(PampaBundleNote(note, sources = listOf(source)))) }
    val graph = mixed()
    val empty = File(media, "empty").apply { writeBytes(byteArrayOf()) }
    val bad = graph.copy(parts = graph.parts.map { it.copy(fileName = empty.name, sizeBytes = 0, sha256 = "") })
    assertThrows(IncompleteLegacyAudio::class.java) { prepare(pn(bad)) }
  }

  @Test fun distinguishesMissingOriginalsFromFilelessText() {
    val clip = SourceEntity("clip", note.id, SourceKind.CLIPBOARD, "Testo", "text/plain", 5, "", importedAt = 1)
    val fileless = prepare(pn(PampaBundleNote(note, sources = listOf(clip))))
    assertFalse(LegacyWarning.SOURCES_MISSING in fileless.warnings)
    val missing = prepare(pn(PampaBundleNote(note, sources = listOf(clip.copy(kind = SourceKind.PDF)))))
    assertTrue(LegacyWarning.SOURCES_MISSING in missing.warnings)
    assertTrue(LegacyWarning.SURFACES_NOT_EDITABLE in missing.warnings)
  }

  @Test fun emptyTextSourceIsVerifiedAndKeptAsMetadataWithoutAnInvalidZeroByteAsset() {
    val empty = File(media, "empty.txt").apply { writeBytes(byteArrayOf()) }
    val source = SourceEntity("empty", note.id, SourceKind.TEXT, empty.name, "text/plain", 0,
      NotebookArchive.sha256(empty), empty.name, importedAt = 1)
    val result = prepare(pn(PampaBundleNote(note, sources = listOf(source))))
    val doc = result.documents.single()
    assertTrue(LegacyWarning.EMPTY_SOURCES_METADATA_ONLY in result.warnings)
    assertFalse(LegacyWarning.SOURCES_MISSING in result.warnings)
    val metadata = doc.originals.single()
    val saved = PampaBundleArchive.json.decodeFromString(LegacyMetadata.serializer(), result.assets.getValue(metadata.sha256).readText())
    assertEquals(source.sha256, saved.graph.attachments.single().sha256)
    assertTrue(result.assets.values.all { it.length() > 0 })
  }

  @Test fun rejectsAnOversizedBatchBeforeProducingCopies() {
    val notes = Array(NotebookArchive.MAX_NOTES + 1) { plain.copy(note = plain.note.copy(id = "note-$it")) }
    val input = pn(*notes)
    val scratch = temp.newFolder()
    assertThrows(IllegalArgumentException::class.java) { prepare(input, scratch) }
    assertTrue(scratch.list()!!.isEmpty())
  }

  @Test fun cancellationDiscardsStagingAndOccupiedScratchIsUntouched() {
    val source = pn(mixed())
    val before = source.readBytes()
    val scratch = temp.newFolder()
    assertThrows(CancellationException::class.java) {
      LegacyNotebookImport.prepare(source, scratch, "dest") {
        if (scratch.listFiles()!!.any { it.length() >= 65536 }) throw CancellationException()
      }
    }
    assertTrue(scratch.list()!!.isEmpty())
    val existing = File(scratch, "keep").apply { writeText("keep") }
    assertThrows(IllegalArgumentException::class.java) { prepare(source, scratch) }
    assertEquals("keep", existing.readText())
    assertArrayEquals(before, source.readBytes())
  }

  @Test fun refusesLinkedScratchAndInvalidDestinationWithoutWriting() {
    val source = pn(plain)
    val outside = temp.newFolder()
    val link = File(temp.newFolder(), "link")
    Files.createSymbolicLink(link.toPath(), outside.toPath())
    assertThrows(IllegalArgumentException::class.java) { prepare(source, link) }
    assertThrows(IllegalArgumentException::class.java) { LegacyNotebookImport.prepare(source, outside, "../dest") }
    assertTrue(outside.list()!!.isEmpty())
  }

  @Test fun archivedTranscriptSurvivesDeliberateRemovalOfAllAudioParts() {
    val graph = mixed().copy(parts = emptyList(), segments = emptyList())
    val result = prepare(pn(graph))
    val note = result.documents.single()
    val detached = note.recordings.single()
    assertTrue(detached.parts.isEmpty())
    assertEquals("Ciao, ancora!", detached.versions.single { it.id == detached.currentVersion }.text)
    assertTrue(detached.versions.all { it.anchors.isEmpty() })
    val store = NotebookStore(temp.newFolder())
    val saved = store.save(note, result.assets)
    val clean = temp.newFile()
    store.export(listOf(saved.info.id), clean)
    assertEquals("Ciao, ancora!", NotebookArchive.readCurrent(clean).single().recordings.single().versions.single().text)
  }

  @Test fun neverSilentlyDropASchemaThreeTranscriptMissingFromTheNativeGraph() {
    val input = rewrite(released()) { path, data ->
      if (!path.endsWith("/native.json")) data else {
        val json = PampaBundleArchive.json
        val graph = json.decodeFromString(PampaBundleData.serializer(), data.decodeToString())
        json.encodeToString(graph.copy(notes = graph.notes.map { note ->
          note.copy(sessions = note.sessions.map { it.copy(activeTranscriptId = null) },
            transcripts = emptyList(), segments = emptyList())
        })).toByteArray()
      }
    }
    val scratch = temp.newFolder()
    assertThrows(IncompleteLegacyTranscript::class.java) { prepare(input, scratch) }
    assertTrue(scratch.list()!!.isEmpty())
  }

  @Test fun saveAsRetainsTheSpeakerOfTheCurrentTranscriptButNoOtherVoices() {
    val names = dev.pampa.pampanotes.core.transcription.VoiceNames
    val current = session.copy(activeTranscriptId = raw.id,
      voiceNames = names.encode(mapOf(names.key("p", "Voce 1") to "Docente")))
    val prepared = prepare(pn(mixed().copy(sessions = listOf(current))))
    val store = NotebookStore(temp.newFolder())
    val saved = store.save(prepared.documents.single(), prepared.assets)
    val clean = temp.newFile()
    store.export(listOf(saved.info.id), clean, audio = { part, source, target ->
      source.copyTo(target, overwrite = true)
      part.asset.mime
    })
    val exported = NotebookArchive.readCurrent(clean).single().recordings.single()
    val spoken = exported.versions.single()
    assertEquals(listOf(VoiceSpan(0, 7, exported.parts.first().id, "Docente"),
      VoiceSpan(8, 14, exported.parts.last().id, "Voce 1")), spoken.voices)
    assertTrue(NotebookArchive.readCurrent(clean).single().originals.isEmpty())
  }
}
