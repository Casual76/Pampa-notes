package dev.pampa.pampanotes.core.quaderno.legacy

import android.app.Instrumentation
import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.os.Bundle
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dev.antigravity.fluidengine.ai.keys.SecretCipher
import dev.pampa.pampanotes.core.archive.ArchiveFetcher
import dev.pampa.pampanotes.core.archive.ArchiveHttp
import dev.pampa.pampanotes.core.archive.ComputerOnlyScope
import dev.pampa.pampanotes.core.db.*
import dev.pampa.pampanotes.core.export.*
import dev.pampa.pampanotes.core.files.AppFiles
import dev.pampa.pampanotes.core.files.FilesInUse
import dev.pampa.pampanotes.core.files.Hashing
import dev.pampa.pampanotes.core.importing.PampaBundleArchive
import dev.pampa.pampanotes.core.importing.PampaBundleAttachment
import dev.pampa.pampanotes.core.importing.PampaBundleNote
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.*
import dev.pampa.pampanotes.core.quaderno.transcription.LocalMode
import dev.pampa.pampanotes.core.quaderno.transcription.TranscriptionLedger
import dev.pampa.pampanotes.core.quaderno.transcription.TranscriptionLedgerFile
import dev.pampa.pampanotes.core.quaderno.transcription.TranscriptionOwner
import dev.pampa.pampanotes.core.relay.*
import dev.pampa.pampanotes.core.settings.PampaSettingsStore
import dev.pampa.pampanotes.core.transcription.ComputerAuth
import dev.pampa.pampanotes.core.transcription.EndpointResolver
import dev.pampa.pampanotes.core.transcription.RawWord
import dev.pampa.pampanotes.core.transcription.VoiceNames
import dev.pampa.pampanotes.core.transcription.WordTimings
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.util.zip.ZipFile
import kotlin.math.PI
import kotlin.math.sin
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

/** T09. Synthetic data only. Room v15 and ExportService are covered only with the release tokenizer. */
@RunWith(AndroidJUnit4::class)
class LegacyRoomDeviceTest {
  private lateinit var root: File
  private lateinit var files: AppFiles
  private val school = FolderEntity("school", "Scuola", createdAt = 1, updatedAt = 2)
  private val subject = FolderEntity("subject", "Fisica", school.id, createdAt = 3, updatedAt = 4)
  private val lesson = NoteEntity("lesson", subject.id, "L’energia e la città",
    "  ## Perché? 📝\r\n\r\n- **Più** luce  \r\n- `x*y` e caffè\r\n", true, "it", 5, 6)
  private val plain = NoteEntity("plain", school.id, "Promemoria", "Solo testo.\r\n", createdAt = 7, updatedAt = 8)
  private val tags = listOf("città", "energia")
  private val destination = "imported"
  private val owner = TranscriptionOwner("synthetic-school", "synthetic-device")

  // Probe only the FTS4 clause from schema 15. Never recover from a Room or export failure.
  private fun supportsReleaseTokenizer(): Boolean = SQLiteDatabase.create(null).use { probe ->
    try {
      probe.execSQL("CREATE VIRTUAL TABLE probe USING FTS4(body, tokenize=unicode61 `remove_diacritics=2`)")
      true
    } catch (failure: SQLiteException) {
      if (failure.message?.startsWith("unknown tokenizer") != true) throw failure
      false
    }
  }

  private fun isolated(
    scope: ExportScope,
    folders: List<FolderEntity>,
    makeLesson: () -> PampaBundleNote = { PampaBundleNote(lesson) },
    test: (File, PampaBundleNote) -> Unit,
  ) = runTest {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val base = instrumentation.targetContext
    val expected = "dev.pampa.pampanotes.core.test"
    require(instrumentation.context.packageName == expected && base.packageName == expected &&
      base.applicationContext.packageName == expected)
    root = Files.createTempDirectory(base.noBackupFilesDir.toPath(), "legacy-room-v15-").toFile()
    try {
      val context = object : ContextWrapper(base) {
        override fun getApplicationContext(): Context = this
        override fun getFilesDir() = root.resolve("files").also { it.mkdirs() }
        override fun getCacheDir() = root.resolve("cache").also { it.mkdirs() }
        override fun getNoBackupFilesDir() = root
      }
      files = AppFiles(context)
      val graph = makeLesson()
      val notes = listOf(PampaBundleNote(plain), graph)
      val generator = "Pampa Notes T09"

      fun exercise(set: ExportSet, source: String) {
        val input = root.resolve("legacy.pn")
        input.outputStream().use { PampaNoteWriter(files.audio, files.sources).write(set, it) }
        instrumentation.sendStatus(2, Bundle().apply {
          putString("legacySource", source)
          putString(Instrumentation.REPORT_KEY_STREAMRESULT, "\nT09 legacySource=$source\n")
        })
        val original = input.readBytes()
        test(input, graph)
        assertArrayEquals(original, input.readBytes())
      }

      val canUseRoom = supportsReleaseTokenizer()
      if (InstrumentationRegistry.getArguments().getString("requireLegacyRoom") == "true") {
        assertTrue("The Room v15 export path was explicitly requested on this installation", canUseRoom)
      }
      if (canUseRoom) {
        val db = PampaDatabase.inMemory(context)
        try {
          assertEquals(15, db.openHelper.writableDatabase.version)
          db.seed(folders, notes)
          val before = db.rows()
          val set = offlineExporter(context, db).gather(scope, ExportTarget.PAMPA.defaults(), generator, school.name)
          exercise(set, "Room-v15+ExportService+PampaNoteWriter")
          assertTrue(db.jobs().all().isEmpty())
          assertEquals(before, db.rows())
        } finally {
          db.close()
        }
      } else {
        // The typed PN writer reads the native graph, including local filenames for hashing.
        val set = ExportSet(school.name, "scuola", notes.map {
          ExportNote(it.note, emptyList(), it.tags, emptyList(), emptyList(), native = it)
        }, generator, 15L, folders = folders)
        exercise(set, "synthetic+PampaNoteWriter (FTS4 tokenizer unavailable)")
      }
    } finally {
      assertTrue(root.deleteRecursively())
    }
  }

  // gather only reads local rows. Never allow discovery, authentication or persistent settings.
  private fun offlineExporter(context: Context, db: PampaDatabase): ExportService {
    fun forbidden(): Nothing = throw AssertionError("Unexpected external access in T09")
    val preferences = object : DataStore<Preferences> {
      override val data = flowOf(emptyPreferences())
      override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences = forbidden()
    }
    val cipher = object : SecretCipher {
      override fun encrypt(plain: String) = forbidden()
      override fun decrypt(blob: String) = forbidden()
    }
    val settings = PampaSettingsStore(preferences, cipher, cipher)
    val inUse = FilesInUse()
    val relay = RelayRepository(object : RelayAccounts {
      override suspend fun snapshot(): RelaySession = forbidden()
      override suspend fun isCurrent(session: RelaySession): Boolean = forbidden()
    }, AndroidRelayLocalFiles(db, files, inUse), RelayHttp { forbidden() },
      RelayJournal(root.resolve("journal")), object : RelayClock {
        override fun elapsedMillis() = 1000L
        override fun wallMillis() = 1000L
      })
    val auth = ComputerAuth(account = { forbidden() }, manualCode = { forbidden() },
      fetch = { _, _ -> forbidden() }, clock = { 1000L })
    val fetcher = ArchiveFetcher(files, settings, EndpointResolver({ forbidden() }, { 1000L }),
      ArchiveHttp(userAgent = "T09"), db.audioParts(), db.sources(), auth,
      ComputerOnlyScope(settings, db.folders(), db.sync()), relay)
    return ExportService(context, db.notes(), db.folders(), db.tags(), db.sessions(), db.transcripts(),
      db.segments(), db.sources(), db.audioParts(), files, fetcher, inUse)
  }

  private suspend fun PampaDatabase.seed(folders: List<FolderEntity>, notes: List<PampaBundleNote>) {
    folders().upsertAll(folders)
    notes().upsertAll(notes.map { it.note })
    for (graph in notes) {
      if (graph.tags.isNotEmpty()) tags().replace(graph.note.id, graph.tags)
      graph.sessions.forEach { sessions().upsert(it) }
      audioParts().upsertAll(graph.parts.reversed())
      transcripts().upsertAll(graph.transcripts)
      segments().insertAll(graph.segments)
      graph.sources.forEach { sources().upsert(it) }
    }
  }

  private suspend fun PampaDatabase.rows() = listOf(
    folders().all().sortedBy { it.id }, notes().all().sortedBy { it.id }, tags().all().sortedBy { it.tag },
    sessions().all(), audioParts().all().sortedBy { it.id }, transcripts().all().sortedBy { it.id },
    segments().all().sortedBy { it.id }, sources().all(), jobs().all(),
  )

  private fun wave(ms: Int, hz: Int): ByteArray {
    val rate = 16_000
    val samples = rate * ms / 1000
    val size = samples * 2
    return ByteBuffer.allocate(44 + size).order(ByteOrder.LITTLE_ENDIAN).apply {
      put("RIFF".encodeToByteArray()).putInt(36 + size).put("WAVEfmt ".encodeToByteArray())
      putInt(16).putShort(1).putShort(1).putInt(rate).putInt(rate * 2).putShort(2).putShort(16)
      put("data".encodeToByteArray()).putInt(size)
      repeat(samples) { putShort((8000 * sin(2 * PI * hz * it / rate)).toInt().toShort()) }
    }.array()
  }

  private val waves by lazy { listOf(wave(1000, 440), wave(750, 660)) }
  private val sourceBytes = "# FONTE-PRIVATA\r\nDati di prova.\r\n".encodeToByteArray()
  private val raw = TranscriptEntity("raw", "session", TranscriptKind.RAW, "custom", "misurata",
    text = "Più luce\nMeno calore", wordCount = 4, createdAt = 11)
  private val refined = raw.copy(id = "refined", kind = TranscriptKind.REFINED, model = "revisione",
    text = "STORIA-PRIVATA della lezione", parentId = raw.id, wordCount = 3, createdAt = 12)

  private fun schoolLesson(selected: TranscriptEntity): PampaBundleNote {
    val session = SessionEntity(raw.sessionId, lesson.id, "Esperimento", "2026-03-08", 0, selected.id, 9, 13,
      voiceNames = VoiceNames.encode(mapOf(
        VoiceNames.key("p1", "SPEAKER_00") to "Ada", VoiceNames.key("p2", "SPEAKER_00") to "Nicolò")))
    val parts = waves.mapIndexed { index, bytes ->
      val id = "p${index + 1}"
      val file = files.audioFile("$id.wav").apply { writeBytes(bytes) }
      AudioPartEntity(id, session.id, index, file.name, "Tono ${index + 1}.wav", "audio/wav",
        bytes.size.toLong(), (bytes.size - 44L) / 32, Hashing.sha256(bytes.inputStream()), 10,
        recordedAtLocal = session.date, recordedAtPrecision = "day")
    }
    val segments = listOf(
      SegmentEntity(41, raw.id, "p1", 0, 100, 800, 100, 800, "Più luce", speaker = "SPEAKER_00",
        wordsJson = WordTimings.encode(listOf(RawWord(120, 330, "Più"), RawWord(370, 770, "luce")), 100)),
      SegmentEntity(42, raw.id, "p2", 0, 150, 690, 1150, 1690, "Meno calore", speaker = "SPEAKER_00"),
    )
    val original = SourceEntity("source", lesson.id, SourceKind.MARKDOWN, "Scheda.md", "text/markdown",
      sourceBytes.size.toLong(), Hashing.sha256(sourceBytes.inputStream()), "source.md", importedAt = 14)
    files.sourceFile(requireNotNull(original.storedFileName)).writeBytes(sourceBytes)
    return PampaBundleNote(lesson, tags, listOf(session), parts, listOf(raw, refined), segments, listOf(original))
  }

  // The portable graph retains all content and drops local storage paths.
  private fun PampaBundleNote.portable() = copy(
    parts = parts.map { it.copy(fileName = "") },
    sources = sources.map { it.copy(storedFileName = null) },
    attachments = parts.map { PampaBundleAttachment(it.id, true, "blobs/${it.sha256}", it.sizeBytes, it.sha256) } +
      sources.map { PampaBundleAttachment(it.id, false, "blobs/${it.sha256}", it.sizeBytes, it.sha256) },
  )

  private fun speech() = NotebookTranscriptions(TranscriptionLedger(files.jobs, owner),
    { TranscriptionPreferences(paired = false, pc = false, local = LocalMode.ALWAYS) },
    { it.folderId == destination })

  private fun openStore() = NotebookStore(root.resolve("library"), speech())

  private fun assertNoOrders(notes: List<NotebookDocument> = emptyList()) {
    val state = TranscriptionLedgerFile(files.jobs, owner).read()
    assertTrue(state.queue.jobs.isEmpty())
    assertTrue(state.batches.isEmpty())
    val library = speech().library(root.resolve("library"))
    for (note in notes) {
      ZipFile(library.resolve("${note.info.id}.pn")).use { zip ->
        assertNull(NotebookArchive.publicationMarker(zip))
      }
    }
  }

  private fun NotebookStore.bytes(note: NotebookDocument, asset: Asset): ByteArray =
    ByteArrayOutputStream().also { copyAsset(note.info.id, asset, it) }.toByteArray()

  private fun assertPrivate(store: NotebookStore, note: NotebookDocument, graph: PampaBundleNote,
    ancestors: List<FolderEntity>): LegacyMetadata {
    val original = graph.note
    assertNotEquals(original.id, note.info.id)
    assertEquals(NoteInfo(note.info.id, original.title, destination, original.createdAt, original.updatedAt,
      original.pinned, graph.tags.toSet()), note.info)
    assertEquals(PageText(original.body), note.pages.single().text)
    assertTrue(note.missingMedia.isEmpty())
    assertEquals(1 + graph.sources.size, note.originals.size)
    val metadata = note.originals.single { it.mime == "application/vnd.pampa.legacy-note+json" }
    val saved = PampaBundleArchive.json.decodeFromString(LegacyMetadata.serializer(),
      store.bytes(note, metadata).decodeToString())
    assertEquals(ancestors, saved.ancestors)
    assertEquals(graph, saved.graph)
    assertNull(saved.publicRow)
    return saved
  }

  private fun assertRecording(store: NotebookStore, note: NotebookDocument, saved: LegacyMetadata) {
    val recording = note.recordings.single()
    val session = saved.graph.sessions.single()
    assertEquals(session.title, recording.title)
    assertTrue(recording.canTranscribe)
    assertEquals(listOf(1000L, 750L), recording.parts.map { it.durationMs })
    recording.parts.forEachIndexed { index, part ->
      val old = saved.graph.parts[index]
      assertEquals(saved.partIds.getValue(old.id), part.id)
      assertEquals(Asset(old.sha256, old.sizeBytes, old.mime), part.asset)
      assertArrayEquals(waves[index], store.bytes(note, part.asset))
    }
    val (a, b) = recording.parts
    val timed = RecordingVersion(saved.versionIds.getValue(raw.id), raw.text, raw.model, listOf(
      TextAnchor(0, 3, AudioAnchor(a.id, 120, 330)),
      TextAnchor(4, 8, AudioAnchor(a.id, 370, 770)),
      TextAnchor(9, 20, AudioAnchor(b.id, 150, 690)),
    ), listOf(VoiceSpan(0, 8, a.id, "Ada"), VoiceSpan(9, 20, b.id, "Nicolò")))
    val edited = RecordingVersion(saved.versionIds.getValue(refined.id), refined.text, refined.model)
    assertEquals(listOf(timed, edited), recording.versions)
    assertEquals(saved.versionIds.getValue(requireNotNull(session.activeTranscriptId)), recording.currentVersion)
    val source = saved.graph.sources.single()
    val attachment = note.originals.single { it.mime == source.mime }
    assertEquals(Asset(source.sha256, source.sizeBytes, source.mime), attachment)
    assertArrayEquals(sourceBytes, store.bytes(note, attachment))
  }

  private fun assertCurrent(store: NotebookStore, copies: List<NotebookDocument>, selected: TranscriptEntity) {
    val file = root.resolve("current.pn")
    // These synthetic WAVs consist solely of a PCM header and samples.
    store.export(copies.map { it.info.id }, file, audio = { part, input, target ->
      input.copyTo(target, overwrite = true)
      part.asset.mime
    })
    val current = NotebookArchive.readCurrent(file)
    assertEquals(2, current.size)
    for (copy in copies) {
      val published = current.single { it.info.id == copy.info.id }
      assertEquals(copy.info.copy(folderId = NoteInfo.ROOT), published.info)
      assertEquals(copy.pages, published.pages)
      assertTrue(published.originals.isEmpty())
      assertEquals(copy.recordings.map { recording ->
        val active = recording.versions.single { it.id == recording.currentVersion }
        assertEquals(selected.text, active.text)
        recording.copy(versions = listOf(active))
      }, published.recordings)
    }
    val excluded = if (selected == raw) refined else raw
    val markers = listOf(excluded.model, excluded.text.lineSequence().first(), "FONTE-PRIVATA",
      "SPEAKER_00", "application/vnd.pampa.legacy-note+json") +
      if (selected == refined) listOf("Ada", "Nicolò") else emptyList()
    val audio = current.flatMap { it.recordings }.single().parts.map { NotebookArchive.blob(it.asset.sha256) }
    ZipFile(file).use { zip ->
      for (asset in copies.flatMap { it.originals }) assertNull(zip.getEntry(NotebookArchive.blob(asset.sha256)))
      audio.forEachIndexed { index, path ->
        zip.getInputStream(requireNotNull(zip.getEntry(path))).use { assertArrayEquals(waves[index], it.readBytes()) }
      }
      for (entry in zip.entries()) {
        if (entry.name in audio) continue
        val content = zip.getInputStream(entry).use { it.readBytes().decodeToString() }
        for (marker in markers) {
          assertFalse("Private value in ${entry.name}: $marker", marker in content)
        }
      }
    }
  }

  private fun roundTrip(selected: TranscriptEntity) = isolated(
    ExportScope.Folder(school.id), listOf(school, subject), { schoolLesson(selected) },
  ) { input, native ->
    val graph = native.portable()
    val bundle = PampaBundleArchive.read(input).data
    assertEquals(setOf(school, subject), bundle.folders.toSet())
    assertEquals(setOf(graph, PampaBundleNote(plain)), bundle.notes.toSet())

    val scratch = root.resolve("scratch").apply { check(mkdir()) }
    val prepared = LegacyNotebookImport.prepare(input, scratch, destination)
    assertEquals(setOf(LegacyWarning.MARKDOWN_AS_PLAIN_TEXT, LegacyWarning.SOURCES_PRIVATE_ONLY,
      LegacyWarning.METADATA_PRIVATE_ONLY), prepared.warnings)
    val copies = openStore().importCopies(prepared.documents, destination, transcribe = false) { asset ->
      prepared.assets.getValue(asset.sha256).inputStream()
    }
    assertEquals(2, copies.size)
    assertNoOrders(copies)
    assertTrue(scratch.deleteRecursively())

    val reopened = openStore()
    val catalog = reopened.catalog()
    assertFalse(catalog.transcriptionUnavailable)
    assertEquals(0, catalog.unreadable)
    assertEquals(copies.map { it.info }.toSet(), catalog.notes.toSet())
    val loaded = reopened.loadSelection(copies.map { it.info.id })
    assertEquals(copies, loaded)
    val textOnly = loaded.single { it.info.title == plain.title }
    assertPrivate(reopened, textOnly, PampaBundleNote(plain), listOf(school))
    assertTrue(textOnly.recordings.isEmpty())
    val recorded = loaded.single { it.info.title == lesson.title }
    val saved = assertPrivate(reopened, recorded, graph, listOf(school, subject))
    // importCopies assigns a fresh recording identity. The legacy map describes the prepared graph.
    val preparedNote = prepared.documents.single { it.info.title == lesson.title }
    assertNotEquals(preparedNote.info.id, recorded.info.id)
    val preparedRecording = preparedNote.recordings.single()
    assertEquals(mapOf(raw.sessionId to preparedRecording.id), saved.sessionIds)
    assertNotEquals(preparedRecording.id, recorded.recordings.single().id)
    assertRecording(reopened, recorded, saved)
    assertCurrent(reopened, loaded, selected)
    assertEquals(loaded, openStore().loadSelection(loaded.map { it.info.id }))
    assertNoOrders(loaded)
    waves.forEachIndexed { index, bytes ->
      assertArrayEquals(bytes, files.audioFile("p${index + 1}.wav").readBytes())
    }
    assertArrayEquals(sourceBytes, files.sourceFile("source.md").readBytes())
  }

  @Test fun selectedRawKeepsMeasuredWordsPartLocalTimesAndNamedVoicesInCurrent() = roundTrip(raw)

  @Test fun selectedRefinementKeepsItsTimedRawParentPrivate() = roundTrip(refined)

  @Test fun protectedAncestorRejectsTheWholeMixedExportBeforePublication() {
    val personal = school.copy(id = "protected", name = "Registrazioni", kind = FolderEntity.KIND_PERSONAL)
    val child = subject.copy(parentId = personal.id)
    isolated(ExportScope.Notes(listOf(plain.id, lesson.id), "T09"), listOf(school, personal, child)) { input, _ ->
      val bundle = PampaBundleArchive.read(input).data
      assertEquals(setOf(school, personal, child), bundle.folders.toSet())
      assertEquals(setOf(plain, lesson), bundle.notes.map { it.note }.toSet())
      val scratch = root.resolve("scratch").apply { check(mkdir()) }
      assertThrows(SecurityException::class.java) { LegacyNotebookImport.prepare(input, scratch, destination) }
      assertTrue(requireNotNull(scratch.list()).isEmpty())
      assertFalse(root.resolve("library").exists())
      assertNoOrders()
    }
  }
}
