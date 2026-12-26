package dev.pampa.pampanotes.quaderno.oldlibrary

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.unit.IntSize
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.backup.BackupArchive
import dev.pampa.pampanotes.core.backup.BackupCounts
import dev.pampa.pampanotes.core.backup.BackupFailure
import dev.pampa.pampanotes.core.backup.BackupManifest
import dev.pampa.pampanotes.core.db.*
import dev.pampa.pampanotes.core.quaderno.archives.SeekableZip
import dev.pampa.pampanotes.core.quaderno.backup.BackupVersion
import dev.pampa.pampanotes.core.quaderno.legacy.OldLibraryDamaged
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.transcription.RawWord
import dev.pampa.pampanotes.core.transcription.VoiceNames
import dev.pampa.pampanotes.core.transcription.WordTimings
import dev.pampa.pampanotes.quaderno.LocalBackupManager
import dev.pampa.pampanotes.quaderno.NotebookFiles
import dev.pampa.pampanotes.quaderno.OldLibraryAlone
import dev.pampa.pampanotes.quaderno.library.libraryPreferences
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.media.NotebookPdf
import dev.pampa.pampanotes.quaderno.notebookFolders
import dev.pampa.pampanotes.quaderno.syntheticSamsung
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Lotto CU · The library of the app which came before, out of a backup made by that app, with invented data. */
// ImageDecoder reads files on this SDK.
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class, qualifiers = "it-w800dp-h1200dp-mdpi")
class OldLibraryImportTest {
  @get:Rule val folder = TemporaryFolder()
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val directory by lazy { File(folder.root, "library") }
  private val store by lazy { NotebookStore(directory) }
  private val media by lazy { NotebookMedia(app, store) { _, file -> if (file.readText() == "%PDF-chiuso") throw java.io.IOException("password") else Pages } }

  private object Pages : NotebookPdf {
    override val locked = false
    override val count = 2
    override suspend fun size(index: Int) = IntSize(595, 842)
    override suspend fun render(index: Int, target: IntSize) = ImageBitmap(target.width, target.height)
    override fun close() {}
  }

  @Before fun empty() = clean()
  @After fun clean() {
    File(app.filesDir, "quaderno-old-library.json").delete()
    app.deleteDatabase(DATABASE)
    runBlocking { app.libraryPreferences.updateData { LibraryPreferences() } }
  }

  // ── The app of before ────────────────────────────────────────────────────────────────────────────────────

  private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()
  private inner class Old {
    val folders = mutableListOf(FolderEntity("f", "Fisica", tone = "Info", icon = "science", createdAt = 1, updatedAt = 1), FolderEntity("o", "Ottica", "f", createdAt = 2, updatedAt = 2),
      FolderEntity("v", "Viaggi", kind = FolderEntity.KIND_PERSONAL, createdAt = 3, updatedAt = 3), FolderEntity("e", "Vuota", createdAt = 4, updatedAt = 4))
    val notes = linkedMapOf<String, NoteEntity>()
    val sessions = mutableListOf<SessionEntity>()
    val parts = mutableListOf<AudioPartEntity>()
    val transcripts = mutableListOf<TranscriptEntity>()
    val segments = mutableListOf<SegmentEntity>()
    val sources = mutableListOf<SourceEntity>()
    val tags = mutableListOf<NoteTagEntity>()
    val audio = linkedMapOf<String, ByteArray>()
    val files = linkedMapOf<String, ByteArray>()

    fun note(id: String, title: String, body: String = "", folder: String = "o") { notes[id] = NoteEntity(id, folder, title, body, createdAt = 1_000, updatedAt = 2_000) }
    fun sound(id: String, session: String, position: Int, bytes: ByteArray, here: Boolean = true, at: Long? = null) {
      parts += AudioPartEntity(id, session, position, "$id.m4a", "Voce $position", "audio/mp4", bytes.size.toLong(), 60_000, sha(bytes), 1, recordedAtEpochMs = at)
      if (here) audio["$id.m4a"] = bytes
    }
    fun file(id: String, note: String, kind: SourceKind, name: String, mime: String, bytes: ByteArray, chars: Int = 0, from: String? = null, here: Boolean = true) {
      sources += SourceEntity(id, note, kind, name, mime, bytes.size.toLong(), sha(bytes), "$id.bin", chars, importedAt = sources.size + 1L, derivedFromId = from)
      if (here) files["$id.bin"] = bytes
    }

    fun backup(name: String = "backup.zip", change: (BackupManifest) -> BackupManifest = { it }): File = runBlocking {
      app.deleteDatabase(DATABASE)
      val db = PampaDatabase.build(app, DATABASE)
      db.folders().upsertAll(folders)
      db.notes().upsertAll(notes.values.toList())
      db.tags().insertAll(tags)
      db.sessions().upsertAll(sessions)
      db.audioParts().upsertAll(parts)
      transcripts.forEach { db.transcripts().upsert(it) }
      db.segments().insertAll(segments)
      sources.forEach { db.sources().upsert(it) }
      db.close()
      val room = folder.newFolder()
      fun put(all: Map<String, ByteArray>) = all.map { (name, bytes) -> File(room, name).apply { writeBytes(bytes) } }
      val database = app.getDatabasePath(DATABASE)
      val manifest = BackupManifest(createdAt = 9_000, app = "Pampa Notes 1.5", databaseVersion = PAMPA_DATABASE_VERSION, includesAudio = true, includesSources = true,
        databaseBytes = database.length(), counts = BackupCounts(folders.size, notes.size, sessions.size, parts.size, transcripts.size, sources.size))
      File(folder.root, name).also { file -> file.outputStream().use { BackupArchive.write(it, change(manifest), database, put(audio), put(files)) } }
    }
  }

  private fun lesson() = Old().apply {
    note("n", "Lezione 7", "# La luce\n\nVa **dritta**, fino a $PLACE.")
    tags += NoteTagEntity("n", "ottica")
    notes["n"] = notes.getValue("n").copy(pinned = true)
    sessions += SessionEntity("s", "n", date = "2026-10-09", position = 0, activeTranscriptId = "fine", createdAt = 1, updatedAt = 1,
      voiceNames = VoiceNames.encode(mapOf(VoiceNames.key("p1", "SPEAKER_00") to "Marco")))
    sound("p1", "s", 0, "prima voce".toByteArray(), at = 1_760_000_000_000)
    sound("p2", "s", 1, "seconda voce".toByteArray(), here = false)
    transcripts += TranscriptEntity("raw", "s", TranscriptKind.RAW, "custom", "whisper", "it", "Sì. La luce. Sì.\n\nFine.", wordCount = 5, createdAt = 5)
    transcripts += TranscriptEntity("fine", "s", TranscriptKind.REFINED, "groq", "llm", "it", "Sì, la luce. Fine.", parentId = "raw", wordCount = 4, createdAt = 6)
    fun said(part: String, index: Int, from: Long, to: Long, text: String, speaker: String, words: String? = null) =
      SegmentEntity(transcriptId = "raw", partId = part, indexInPart = index, partStartMs = from, partEndMs = to, sessionStartMs = from, sessionEndMs = to, text = text, speaker = speaker, wordsJson = words)
    segments += said("p1", 0, 0, 1_000, "Sì.", "SPEAKER_00")
    segments += said("p1", 1, 1_000, 3_000, "La luce.", "SPEAKER_01", WordTimings.encode(listOf(RawWord(1_000, 1_500, "La"), RawWord(1_500, 3_000, "luce.")), 1_000))
    segments += said("p1", 2, 3_000, 4_000, "Sì.", "SPEAKER_00")
    segments += said("p2", 0, 2_000, 3_000, "Fine.", "SPEAKER_00")
  }

  // ── Here ─────────────────────────────────────────────────────────────────────────────────────────────────

  private var printed = "Testo\ndel PDF"
  private fun <T> opened(file: File, block: suspend (OldLibraryImport) -> T): T = runBlocking {
    assertTrue(OldLibraryImport.recognizes(app, Uri.fromFile(file)))
    OldLibraryImport.open(app, store, media, Uri.fromFile(file), { printed }) { fail("it can be read where it is") }.use { block(it) }
  }
  private fun bring(file: File, audio: Boolean = true, gone: Boolean = false) = opened(file) { it.bring(audio, gone) { _, _ -> } }
  private fun coming(file: File, audio: Boolean = true) = opened(file) { it.review() }.counts(audio).run { listOf(fresh, changed + voices, beside) }
  private fun words(note: NotebookDocument) = note.pages.map { it.text.value.trim() }
  private fun all() = store.catalog().notes.map { store.load(it.id) }
  private fun titled(title: String) = all().single { it.info.title == title }
  private val tree get() = runBlocking { app.notebookFolders() }
  private fun path(id: String) = tree.pathTo(id).drop(1).map { tree.folders.getValue(it).name }

  @Test fun aLessonComesWithItsWordsAndItsVoices() {
    val old = lesson()
    val file = old.backup()
    val review = opened(file) { it.review() }
    assertEquals(listOf(4, 1), listOf(review.folders, review.recordings))
    assertEquals(120_000L, review.recordedMs)
    assertEquals(listOf(1, 0, 0, 0, 1), review.counts(true).run { listOf(fresh, changed, beside, here, missingAudio) })
    assertTrue("nothing is written by looking", store.catalog().notes.isEmpty())

    val result = bring(file)
    assertEquals(emptyList<Any>(), result.failures)
    assertEquals(listOf(1, 1), listOf(result.fresh, result.missingAudio))
    val note = titled("Lezione 7")
    assertEquals(listOf("Fisica", "Ottica"), path(note.info.folderId))
    assertEquals(setOf("Fisica", "Ottica", "Registrazioni personali", "Viaggi", "Vuota"), tree.folders.values.mapTo(hashSetOf()) { it.name })
    assertEquals("science" to "info", tree.folders.values.single { it.name == "Fisica" }.run { icon to color })
    assertTrue(note.info.pinned)
    assertEquals(setOf("ottica"), note.info.tags)
    assertEquals(1_000L to 2_000L, note.info.createdAt to note.info.updatedAt)
    val text = note.pages.single().text
    assertEquals(listOf("La luce", "Va dritta, fino a $PLACE."), text.value.split('\n').filter { it.isNotEmpty() })
    assertEquals(listOf("dritta"), text.spans.filter { it.style.bold && it.style.fontSize == null }.map { text.value.substring(it.start, it.end) })

    val voice = note.recordings.single()
    assertEquals("9 ottobre 2026", voice.title)
    assertEquals(1_760_000_000_000L, voice.startedAt)
    val (one, two) = voice.parts
    assertEquals(setOf(two.asset.sha256), note.missingMedia)
    assertEquals(sha("seconda voce".toByteArray()), two.asset.sha256)
    store.verifyAsset(note.info.id, one.asset)
    val (raw, fine) = voice.versions
    assertEquals("Sì, la luce. Fine.", fine.text)
    assertEquals("the one which was in use", fine.id, voice.currentVersion)
    // What was said twice is twice in its place.
    assertEquals(listOf("Sì." to 0L, "La" to 1_000L, "luce." to 1_500L, "Sì." to 3_000L, "Fine." to 2_000L),
      raw.anchors.map { raw.text.substring(it.start, it.end) to it.audio.startMs })
    assertEquals(listOf(one.id, one.id, one.id, one.id, two.id), raw.anchors.map { it.audio.partId })
    assertEquals(listOf("Marco", "Voce 2", "Marco", "Voce 3"), raw.voices.map { it.label })
  }

  @Test fun nothingComesTwiceAndNothingWrittenIsLost() {
    val old = lesson()
    bring(old.backup("1.zip"))
    val first = titled("Lezione 7")
    assertEquals(0, opened(old.backup("2.zip")) { it.review() }.counts(true).coming)
    assertEquals(0, bring(old.backup("3.zip")).fresh)
    assertEquals(1, all().size)

    // Changed there, and not here: it takes the place of the one of before.
    old.notes["n"] = old.notes.getValue("n").copy(body = "Nuovo testo", updatedAt = 3_000)
    assertEquals(1, opened(old.backup("4.zip")) { it.review() }.counts(true).changed)
    assertEquals(1, bring(old.backup("5.zip")).changed)
    val second = titled("Lezione 7")
    assertEquals(first.info.id to "Nuovo testo", second.info.id to second.pages.single().text.value.trim())

    // Written here, and changed there too.
    val mine = store.save(second.copy(pages = second.pages.map { it.copy(text = PageText("Il mio testo")) }), emptyMap())
    old.notes["n"] = old.notes.getValue("n").copy(body = "Ancora un altro", updatedAt = 4_000)
    assertEquals(1, bring(old.backup("6.zip")).beside)
    assertEquals(setOf("Il mio testo", "Ancora un altro"), all().mapTo(hashSetOf()) { it.pages.single().text.value.trim() })
    assertEquals(mine, store.load(mine.info.id))
    assertEquals(0, opened(old.backup("7.zip")) { it.review() }.counts(true).coming)

    // The voice which was only on the computer comes with another backup, also in a note which was written on.
    old.audio["p2.m4a"] = "seconda voce".toByteArray()
    bring(old.backup("8.zip"))
    val whole = store.load(mine.info.id)
    assertTrue(whole.missingMedia.isEmpty())
    assertEquals("Il mio testo", whole.pages.single().text.value)
    whole.recordings.single().parts.forEach { store.verifyAsset(whole.info.id, it.asset) }

    // Thrown away here: it does not come back by itself.
    for (one in all()) store.save(one.copy(info = one.info.copy(trashedAt = 9_000)), emptyMap())
    old.notes["n"] = old.notes.getValue("n").copy(updatedAt = 5_000)
    assertEquals(0, opened(old.backup("9.zip")) { it.review() }.counts(true).coming)
  }

  /** Lotto DB · What has come in is written down once: when it cannot be read nobody starts again from nothing, and nobody writes over it. */
  @Test fun aRegisterWhichCannotBeReadIsNotAnEmptyOne() {
    val old = lesson()
    bring(old.backup("1.zip"))
    val register = File(app.filesDir, "quaderno-old-library.json")
    val written = register.readBytes()
    assertTrue(written.isNotEmpty())
    old.notes["n"] = old.notes.getValue("n").copy(body = "Nuovo testo", updatedAt = 3_000)
    old.note("m", "Lezione 8", "Altro")
    val later = old.backup("2.zip")
    org.junit.Assume.assumeTrue(register.setReadable(false) && !register.canRead())
    try {
      assertThrows(IOException::class.java) { bring(later) }
    } finally { register.setReadable(true) }
    assertArrayEquals(written, register.readBytes())
    assertEquals("nothing came in without it", 1, all().size)
    val result = bring(later)
    assertEquals(1 to 1, result.fresh to result.changed)
  }

  /** Rotten for good: it does not stop who wants the rest of the library, and it is not thrown away. */
  @Test fun aRegisterWhichSaysNothingIsPutAside() {
    val old = lesson()
    bring(old.backup("1.zip"))
    File(app.filesDir, "quaderno-old-library.json").writeText("{")
    assertEquals("they are known by their own name", 0, bring(old.backup("2.zip")).fresh)
    assertEquals("{", File(app.filesDir, "quaderno-old-library.json.unread").readText())
    assertEquals(1, all().size)
  }

  @Test fun theFilesOfANoteAreItsPages() {
    val samsung = File(folder.root, "onde.sdocx").also { syntheticSamsung(it, newId(), "Onde nello stagno") }.readBytes()
    val photo = java.io.ByteArrayOutputStream().also { Bitmap.createBitmap(40, 20, Bitmap.Config.ARGB_8888).compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
    val old = Old().apply {
      note("a", "Samsung", "Onde nello stagno\n\nAggiunto in Pampa")
      file("sx", "a", SourceKind.SDOCX, "onde.sdocx", "application/sdocx", samsung, chars = "Onde nello stagno".length)
      file("sp", "a", SourceKind.IMAGE, "pagina 1", "image/png", photo, from = "sx")
      note("b", "Dispensa", "Prima\n\n## ottica.pdf\n\nTesto del PDF")
      file("sb", "b", SourceKind.PDF, "ottica.pdf", "application/pdf", "%PDF-aperto".toByteArray(), chars = "Testo del PDF\n".length)
      note("c", "Corretta", "## ottica.pdf\n\nTesto del PDF, corretto")
      file("sc", "c", SourceKind.PDF, "ottica.pdf", "application/pdf", "%PDF-aperto".toByteArray(), chars = "Testo del PDF\n".length)
      note("d", "Chiusa", "Solo parole")
      file("sd", "d", SourceKind.PDF, "chiuso.pdf", "application/pdf", "%PDF-chiuso".toByteArray())
      file("sw", "d", SourceKind.DOCX, "tesi.docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document", "word".toByteArray())
      note("g", "Foto")
      file("sg", "g", SourceKind.IMAGE, "lavagna.png", "image/png", photo)
      note("h", "Lontana", "Resta il testo")
      file("sh", "h", SourceKind.SDOCX, "lontana.sdocx", "application/sdocx", samsung, here = false)
      file("sj", "h", SourceKind.IMAGE, "pagina 1", "image/png", photo, from = "sh")
    }
    val result = bring(old.backup())
    assertEquals(emptyList<Any>(), result.failures)
    assertEquals("only the one with a password stays closed", listOf(6, 1, 1), listOf(result.fresh, result.missingFiles, result.unreadable))

    val drawn = titled("Samsung")
    assertEquals(listOf("Aggiunto in Pampa", "Onde nello stagno"), words(drawn))
    assertTrue("the picture of a page which is there is not shown again", drawn.pages.all { it.images.isEmpty() })
    assertEquals(sha(samsung), drawn.originals.single { it.mime == "application/sdocx" }.sha256)
    assertEquals(setOf(sha(samsung)), store.samsungSources())

    val handout = titled("Dispensa")
    assertEquals(listOf("Prima", "", ""), words(handout))
    assertEquals(listOf(null, 0, 1), handout.pages.map { it.pdf?.index })
    assertEquals(listOf("Testo del PDF, corretto"), words(titled("Corretta")).filter { it.isNotEmpty() }.map { it.substringAfter("ottica.pdf").trim() })
    val closed = titled("Chiusa")
    assertEquals(listOf("Solo parole"), words(closed))
    assertEquals(setOf(sha("%PDF-chiuso".toByteArray()), sha("word".toByteArray())), closed.originals.mapTo(hashSetOf()) { it.sha256 } - closed.originals.last().sha256)
    assertEquals(1, titled("Foto").pages.single().images.size)
    val far = titled("Lontana")
    assertEquals(listOf("Resta il testo", ""), words(far))
    assertTrue(far.pages.last().images.single().locked)
    for (note in all()) for (asset in note.assets()) store.verifyAsset(note.info.id, asset)
  }

  /** Another backup can have less: made without the files, or after they were left only on the computer. */
  @Test fun aPoorerBackupTakesNothingAway() {
    val old = lesson().apply {
      file("pdf", "n", SourceKind.PDF, "ottica.pdf", "application/pdf", "%PDF-aperto".toByteArray())
      note("w", "Solo voce")
      sessions += SessionEntity("sw", "w", date = "2026-10-10", position = 0, createdAt = 1, updatedAt = 1)
      sound("pw", "sw", 0, "terza voce".toByteArray())
    }
    assertEquals(2, bring(old.backup("1.zip")).fresh)
    val before = all().associateBy { it.info.title }
    old.files.clear()
    old.audio.clear()
    assertEquals(listOf(0, 0, 0), coming(old.backup("2.zip")))
    assertEquals(listOf(0, 0, 0), coming(old.backup("3.zip"), audio = false))

    // The voice is here, and the words are new: they come without it, and it stays.
    old.notes["w"] = old.notes.getValue("w").copy(body = "Con un appunto", updatedAt = 3_000)
    // The PDF is not in this backup: the one with the new words comes beside the one which has it.
    old.notes["n"] = old.notes.getValue("n").copy(body = "Nuovo testo", updatedAt = 3_000)
    val poor = old.backup("4.zip")
    assertEquals(listOf(0, 1, 1), coming(poor))
    val result = bring(poor)
    assertEquals(emptyList<Any>(), result.failures)
    val voice = titled("Solo voce")
    assertEquals(before.getValue("Solo voce").info.id to "Con un appunto", voice.info.id to words(voice).single())
    assertTrue(voice.missingMedia.isEmpty())
    store.verifyAsset(voice.info.id, voice.recordings.single().parts.single().asset)
    val lesson = before.getValue("Lezione 7")
    assertEquals(lesson, store.load(lesson.info.id))
    assertEquals(3, lesson.pages.size)
    val copy = all().single { it.info.title == "Lezione 7" && it.info.id != lesson.info.id }
    assertEquals(listOf("Nuovo testo"), words(copy))
    assertEquals(listOf(0, 0, 0), coming(old.backup("5.zip")))

    // Another one without the files: the PDF is still here.
    old.notes["n"] = old.notes.getValue("n").copy(body = "Terzo testo", updatedAt = 4_000)
    val third = old.backup("6.zip")
    assertEquals(listOf(0, 0, 1), coming(third))
    bring(third)
    assertEquals(lesson, store.load(lesson.info.id))
    // And when they come with the new words, the first one has them all.
    old.files["pdf.bin"] = "%PDF-aperto".toByteArray()
    assertEquals(listOf(0, 1, 0), coming(old.backup("7.zip")))
    bring(old.backup("8.zip"))
    assertEquals(listOf("Terzo testo", "", ""), words(store.load(lesson.info.id)))
    assertTrue(store.load(lesson.info.id).recordings.single().parts.first().asset.sha256 !in store.load(lesson.info.id).missingMedia)
  }

  /** The other phone, or a backup which stayed among the downloads. */
  @Test fun whatIsOlderDoesNotTakeThePlaceOfWhatIsNewer() {
    val old = lesson()
    val first = old.backup("old.zip") { it.copy(createdAt = 10_000) }
    old.notes["n"] = old.notes.getValue("n").copy(body = "Definitivo", updatedAt = 20_000)
    bring(old.backup("new.zip") { it.copy(createdAt = 20_000) })
    assertEquals(listOf(0, 0, 0), coming(first))
    assertEquals(0, bring(first).changed)
    assertEquals(listOf("Definitivo"), words(titled("Lezione 7")))
    // Made later, with something older inside: it is another library, and nothing of it is thrown away.
    old.notes["n"] = old.notes.getValue("n").copy(body = "Dall'altro telefono", updatedAt = 15_000)
    assertEquals(1, bring(old.backup("other.zip") { it.copy(createdAt = 30_000) }).beside)
    assertEquals(setOf("Definitivo", "Dall'altro telefono"), all().mapTo(hashSetOf()) { words(it).single() })
  }

  /** A recording which was added later, and whose file came with a third backup. */
  @Test fun aNewRecordingOfAWholeNoteIsWaitedForToo() {
    val old = lesson()
    old.audio["p2.m4a"] = "seconda voce".toByteArray()
    bring(old.backup("1.zip"))
    assertTrue(titled("Lezione 7").missingMedia.isEmpty())
    old.sound("p3", "s", 2, "terza voce".toByteArray(), here = false)
    old.notes["n"] = old.notes.getValue("n").copy(updatedAt = 3_000)
    assertEquals(1, bring(old.backup("2.zip")).changed)
    assertEquals(1, titled("Lezione 7").missingMedia.size)
    old.audio["p3.m4a"] = "terza voce".toByteArray()
    val whole = old.backup("3.zip")
    assertEquals(1, opened(whole) { it.review() }.counts(true).voices)
    bring(whole)
    assertTrue(titled("Lezione 7").missingMedia.isEmpty())
    // Thrown away for good, with one beside it which waits: both can be asked for.
    val mine = store.save(titled("Lezione 7").let { it.copy(pages = listOf(NotePage(text = PageText("Mio")))) }, emptyMap())
    old.audio.clear()
    old.notes["n"] = old.notes.getValue("n").copy(body = "Suo", updatedAt = 4_000)
    assertEquals(1, bring(old.backup("4.zip")).beside)
    store.save(mine.copy(info = mine.info.copy(trashedAt = 5)), emptyMap()).let { store.purge(it.info.id, it.revision) }
    old.audio["p1.m4a"] = "prima voce".toByteArray()
    val review = opened(old.backup("5.zip")) { it.review() }
    assertEquals(listOf(1, 1, 1), listOf(review.gone, review.counts(true).voices, review.counts(true, gone = true).fresh))
  }

  /** One line more or less, among many which are the same, is of somebody too. */
  @Test fun aLineWhichIsRepeatedIsCounted() {
    printed = "ab\nab\nFine"
    val old = Old().apply {
      note("a", "Tolta", "## r.pdf\n\nab\nFine")
      file("sa", "a", SourceKind.PDF, "r.pdf", "application/pdf", "%PDF-aperto".toByteArray(), printed.length)
      note("b", "Intera", "## r.pdf\n\nab\nFine\nab")
      file("sb", "b", SourceKind.PDF, "r.pdf", "application/pdf", "%PDF-aperto".toByteArray(), printed.length)
    }
    bring(old.backup())
    assertTrue("ab\nFine" in words(titled("Tolta")).first())
    assertEquals(listOf("", ""), words(titled("Intera")))
  }

  /** The app ended after having written the note, and before having written where it came from. */
  @Test fun whatWasInterruptedIsNotDoneTwice() {
    val old = lesson()
    val book = File(app.filesDir, "quaderno-old-library.json")
    bring(old.backup("1.zip"))
    fun interrupted(note: String, revision: Long, content: String, before: org.json.JSONObject?, fresh: Boolean = false) {
      val whole = org.json.JSONObject(book.readText())
      val now = whole.getJSONObject("notes").getJSONObject("n")
      val notes = org.json.JSONObject().apply { if (before != null) put("n", before) }
      book.writeText(whole.put("notes", notes).put("going", org.json.JSONObject().put("id", "n").put("note", note).put("revision", revision).put("content", content).put("arrival", now).put("fresh", fresh)).put("domani", 1).toString())
    }
    val note = titled("Lezione 7")
    interrupted(note.info.id, 1, org.json.JSONObject(book.readText()).getJSONObject("notes").getJSONObject("n").getString("content"), null)
    assertEquals(listOf(0, 0, 0), coming(old.backup("2.zip")))
    old.notes["n"] = old.notes.getValue("n").copy(body = "Secondo", updatedAt = 3_000)
    assertEquals("it is still known where it came from", 1, bring(old.backup("3.zip")).changed)

    // The one beside it.
    val mine = store.save(titled("Lezione 7").let { it.copy(pages = listOf(NotePage(text = PageText("Mio")))) }, emptyMap())
    val before = org.json.JSONObject(book.readText()).getJSONObject("notes").getJSONObject("n")
    old.notes["n"] = old.notes.getValue("n").copy(body = "Terzo", updatedAt = 4_000)
    assertEquals(1, bring(old.backup("4.zip")).beside)
    val copy = all().single { it.info.id != mine.info.id }
    // It was also written on, before anybody opened the backup again.
    val written = store.save(copy.copy(pages = listOf(NotePage(text = PageText("Sua")))), emptyMap())
    interrupted(copy.info.id, 1, "?", before, fresh = true)
    val again = bring(old.backup("5.zip"))
    assertEquals(listOf(0, 0), listOf(again.beside, again.failures.size))
    assertEquals(2, all().size)
    // And it is one of the notes which wait for the voices.
    old.audio["p2.m4a"] = "seconda voce".toByteArray()
    assertEquals(1, bring(old.backup("voices.zip")).changed)
    assertTrue(all().all { it.missingMedia.isEmpty() })
    assertEquals(written.pages, store.load(written.info.id).pages)
    // It never came in: it does now.
    book.writeText("""{"notes":{},"going":{"id":"z","note":"mai","revision":1,"content":"x","arrival":{"note":"mai"}}}""")
    old.note("z", "Nuova", "Ciao")
    assertEquals(1, bring(old.backup("6.zip")).fresh)
    assertEquals("Ciao", words(titled("Nuova")).single())
  }

  @Test fun theNameAndThePlaceChosenHereStay() {
    val old = lesson()
    bring(old.backup("1.zip"))
    val note = titled("Lezione 7")
    val mine = store.save(note.copy(info = note.info.copy(title = "La luce", folderId = NoteInfo.ROOT, pinned = false, locked = true)), emptyMap())
    old.notes["n"] = old.notes.getValue("n").copy(title = "Lezione 7 bis", body = "Nuovo testo", updatedAt = 3_000)
    old.tags += NoteTagEntity("n", "esame")
    assertEquals(1, bring(old.backup("2.zip")).changed)
    val now = store.load(mine.info.id)
    assertEquals(listOf("Nuovo testo"), words(now))
    assertEquals(mine.info.copy(tags = setOf("ottica", "esame"), updatedAt = 3_000), now.info)
    // However many times it changes there.
    old.notes["n"] = old.notes.getValue("n").copy(title = "Lezione 7 ter", body = "Terzo testo", updatedAt = 4_000)
    assertEquals(1, bring(old.backup("3.zip")).changed)
    assertEquals(now.info.copy(updatedAt = 4_000), store.load(mine.info.id).info)
  }

  @Test fun aNoteThrownAwayForGoodComesBackOnlyWhenAsked() {
    val old = lesson()
    bring(old.backup("1.zip"))
    val note = titled("Lezione 7")
    val binned = store.save(note.copy(info = note.info.copy(trashedAt = 5)), emptyMap())
    store.purge(binned.info.id, binned.revision)
    val again = old.backup("2.zip")
    val review = opened(again) { it.review() }
    assertEquals(listOf(1, 0, 1), listOf(review.gone, review.counts(true).coming, review.counts(true, gone = true).coming))
    assertEquals(0, bring(again).fresh)
    assertTrue(all().isEmpty())
    assertEquals(1, bring(again, gone = true).fresh)
    assertEquals(note.pages.single().text, titled("Lezione 7").pages.single().text)
    assertEquals(listOf(0, 0, 0), coming(again))
  }

  @Test fun theOneBesideHasItsVoicesToo() {
    val old = lesson()
    old.audio.clear()
    bring(old.backup("1.zip"))
    val mine = titled("Lezione 7").let { store.save(it.copy(pages = listOf(NotePage(text = PageText("Mio")))), emptyMap()) }
    old.sound("p3", "s", 2, "terza voce".toByteArray(), here = false)
    old.notes["n"] = old.notes.getValue("n").copy(body = "Suo", updatedAt = 3_000)
    assertEquals(1, bring(old.backup("2.zip")).beside)
    old.audio += mapOf("p1.m4a" to "prima voce".toByteArray(), "p2.m4a" to "seconda voce".toByteArray(), "p3.m4a" to "terza voce".toByteArray())
    // The first one is in the bin, and the other one still waits; then it comes back, and it was waiting too.
    val binned = store.save(mine.copy(info = mine.info.copy(trashedAt = 5)), emptyMap())
    assertEquals(1, bring(old.backup("bin.zip")).changed)
    assertTrue(all().single { it.info.id != mine.info.id }.missingMedia.isEmpty())
    store.save(binned.copy(info = binned.info.copy(trashedAt = null)), emptyMap())
    val whole = old.backup("3.zip")
    assertEquals(listOf(0, 0, 0), coming(whole, audio = false))
    assertEquals(listOf(0, 1, 0), coming(whole))
    val result = bring(whole)
    assertEquals(listOf(1, 0, 0), listOf(result.changed, result.missingAudio, result.missingFiles))
    assertEquals(listOf(2, 3), all().map { it.recordings.single().parts.size }.sorted())
    for (note in all()) {
      assertTrue(note.missingMedia.isEmpty())
      for (asset in note.assets()) store.verifyAsset(note.info.id, asset)
    }
    assertEquals("Mio", store.load(mine.info.id).pages.single().text.value)
    assertEquals(listOf(0, 0, 0), coming(old.backup("4.zip")))
  }

  /** Only what the file says is taken away: as many letters as before can be others. */
  @Test fun whatWasWrittenBesideAFileStays() {
    fun samsung(text: String) = File(folder.root, "${newId()}.sdocx").also { syntheticSamsung(it, newId(), text) }.readBytes()
    val pdf = "%PDF-aperto".toByteArray()
    val chars = "Testo\ndel PDF".length
    val one = samsung("La seconda farebbe rifrazione")
    val two = samsung("Un altro quaderno")
    val old = Old().apply {
      note("a", "Stessa lunghezza", "## ottica.pdf\n\nTesto\ndel DOC")
      file("sa", "a", SourceKind.PDF, "ottica.pdf", "application/pdf", pdf, chars)
      note("a2", "Una parola in meno", "## ottica.pdf\n\nTesto\nPDF")
      file("sa2", "a2", SourceKind.PDF, "ottica.pdf", "application/pdf", pdf, chars)
      note("a3", "Come arrivata", "Prima\n\n## ottica.pdf\n\nTesto\ndel PDF")
      file("sa3", "a3", SourceKind.PDF, "ottica.pdf", "application/pdf", pdf, chars + 2)
      note("b", "Senza titolo", "Testo\ndel PDF")
      file("sb", "b", SourceKind.PDF, "ottica.pdf", "application/pdf", pdf, chars)
      note("c", "Da fare", "La seconda farebbe rifrazione\n\nda fare")
      file("sc", "c", SourceKind.SDOCX, "a.sdocx", "application/sdocx", one, "La seconda farebbe rifrazione".length)
      note("d", "Solo un pezzo", "rifrazione")
      file("sd", "d", SourceKind.SDOCX, "a.sdocx", "application/sdocx", one, "La seconda farebbe rifrazione".length)
      note("e", "Due", "La seconda farebbe rifrazione\n\n## Quaderno di ottica\n\nUn altro quaderno")
      file("se", "e", SourceKind.SDOCX, "a.sdocx", "application/sdocx", one, "La seconda farebbe rifrazione".length)
      file("sf", "e", SourceKind.SDOCX, "b.sdocx", "application/sdocx", two, "Un altro quaderno".length)
    }
    assertEquals(emptyList<Any>(), bring(old.backup()).failures)
    assertTrue("Testo\ndel DOC" in words(titled("Stessa lunghezza")).first())
    assertTrue("Testo\nPDF" in words(titled("Una parola in meno")).first())
    assertEquals("Prima", words(titled("Come arrivata")).first())
    assertEquals("Testo\ndel PDF", words(titled("Senza titolo")).first())
    assertEquals(listOf("da fare", "La seconda farebbe rifrazione"), words(titled("Da fare")))
    assertEquals(listOf("rifrazione", "La seconda farebbe rifrazione"), words(titled("Solo un pezzo")))
    assertEquals(listOf("La seconda farebbe rifrazione", "Un altro quaderno"), words(titled("Due")))
    assertEquals("both are known, and another one can still be compared", setOf(sha(one), sha(two)), store.samsungSources())
  }

  /** A minute for each word of twenty hours does not fit: then each sentence has its own. */
  @Test fun aVeryLongRecordingKeepsTheMinutesOfItsSentences() {
    val old = Old().apply {
      note("l", "Venti ore")
      sessions += SessionEntity("sl", "l", date = "2026-10-09", position = 0, createdAt = 1, updatedAt = 1)
      parts += AudioPartEntity("pl", "sl", 0, "pl.m4a", "Voce", "audio/mp4", 10, 72_000_000, sha("pl".toByteArray()), 1)
      val sentence = List(100) { "parola" }.joinToString(" ")
      transcripts += TranscriptEntity("tl", "sl", TranscriptKind.RAW, "custom", "whisper", "it", List(1_500) { sentence }.joinToString(" "), wordCount = 150_000, createdAt = 5)
      repeat(1_500) { i ->
        val from = i * 40_000L
        segments += SegmentEntity(transcriptId = "tl", partId = "pl", indexInPart = i, partStartMs = from, partEndMs = from + 40_000, sessionStartMs = from, sessionEndMs = from + 40_000, text = sentence,
          wordsJson = WordTimings.encode(List(100) { RawWord(from + it * 400, from + it * 400 + 300, "parola") }, from))
      }
    }
    assertEquals(emptyList<Any>(), bring(old.backup()).failures)
    val version = titled("Venti ore").recordings.single().versions.single()
    assertEquals(150_000, version.text.split(' ').size)
    assertEquals(1_500, version.anchors.size)
  }

  @Test fun aTimeBeforeTheBeginningDoesNotStopTheNote() {
    val old = lesson()
    old.segments[0] = old.segments[0].copy(partStartMs = -10)
    old.segments[1] = old.segments[1].copy(wordsJson = "-1500,200,La\n500,2000,luce.")
    assertEquals(emptyList<Any>(), bring(old.backup()).failures)
    assertTrue(titled("Lezione 7").recordings.single().versions.first().anchors.all { it.audio.startMs >= 0 })
  }

  @Test fun theSameVoiceInTwoPlacesIsNotMissing() {
    val old = lesson()
    old.parts[1] = old.parts[1].copy(sha256 = old.parts[0].sha256, sizeBytes = 0)
    old.parts.reverse()
    assertEquals(emptyList<Any>(), bring(old.backup()).failures)
    val note = titled("Lezione 7")
    assertTrue(note.missingMedia.isEmpty())
    assertEquals(1, note.assets().count { it.mime == "audio/mp4" })
  }

  /** The stick was taken out: the other notes would not come in either, and nobody is told that they cannot be read. */
  @Test fun whenTheBackupGoesAwayItStops() {
    val old = lesson().apply { repeat(3) { note("x$it", "Altra $it"); file("s$it", "x$it", SourceKind.OTHER, "a.bin", "application/octet-stream", ByteArray(50_000) { i -> (i * 31 % 251).toByte() }) } }
    val file = old.backup()
    assertThrows(SeekableZip.Lost::class.java) { opened(file) { open ->
      java.io.RandomAccessFile(file, "rw").use { it.setLength(0) }
      open.bring(true) { _, _ -> }
    } }
  }

  @Test fun anotherAppCanLendItOnlyFromTheBeginningToTheEnd() {
    val file = lesson().backup()
    val uri = Uri.parse("content://lontano/backup.zip")
    org.robolectric.Shadows.shadowOf(app.contentResolver).registerInputStreamSupplier(uri) { file.inputStream() }
    runBlocking {
      assertTrue(OldLibraryImport.recognizes(app, uri))
      OldLibraryImport.open(app, store, media, uri) { file.copyTo(it, overwrite = true) }.use { assertEquals(1, it.review().counts(true).fresh) }
      // Together with other files it is not even copied.
      assertThrows(OldLibraryAlone::class.java) { runBlocking { NotebookFiles(app, store, media).prepare(uri, NoteInfo.ROOT) } }
    }
  }

  @Test fun whatIsNotWholeIsRefusedBeforeAnything() {
    val old = lesson()
    val good = old.backup("good.zip")
    val bytes = good.readBytes()
    val cut = File(folder.root, "cut.zip").apply { writeBytes(bytes.copyOf(bytes.size - 200)) }
    assertThrows(OldLibraryDamaged::class.java) { opened(cut) {} }
    // A letter of its database has changed.
    val at = bytes.indices.first { i -> bytes.size > i + 30 && String(bytes, i, 20, Charsets.ISO_8859_1) == "database/pampa_notes" } + 2_000
    assertThrows(OldLibraryDamaged::class.java) { opened(File(folder.root, "changed.zip").apply { writeBytes(bytes.copyOf().also { it[at] = (it[at] + 1).toByte() }) }) {} }
    assertThrows(OldLibraryDamaged::class.java) { opened(old.backup("few.zip") { it.copy(counts = it.counts.copy(notes = 2)) }) {} }
    val newer = assertThrows(BackupFailure::class.java) { opened(old.backup("newer.zip") { it.copy(databaseVersion = PAMPA_DATABASE_VERSION + 1) }) {} }
    assertEquals(BackupFailure.Reason.NEWER, newer.reason)
    assertTrue(store.catalog().notes.isEmpty())
    assertTrue("nothing is left behind", app.cacheDir.listFiles().orEmpty().none { it.name.startsWith("quaderno-import-") })
  }

  /** The first version of that app had fewer columns. */
  @Test fun aBackupOfTheFirstDaysIsReadToo() {
    val file = old1()
    assertEquals(1, bring(file).fresh)
    assertEquals("Vecchia" to "Ciao", titled("Vecchia").run { info.title to pages.single().text.value.trim() })
  }

  private fun old1(): File {
    val path = File("../core/schemas/dev.pampa.pampanotes.core.db.PampaDatabase/1.json")
    val schema = org.json.JSONObject(path.readText()).getJSONObject("database").getJSONArray("entities")
    val database = File(folder.root, "one.db")
    android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(database, null).use { db ->
      for (i in 0 until schema.length()) {
        val table = schema.getJSONObject(i)
        if ("fts" !in table.getString("tableName")) db.execSQL(table.getString("createSql").replace("\${TABLE_NAME}", table.getString("tableName")))
      }
      db.execSQL("INSERT INTO folders (id, name, sortOrder, createdAt, updatedAt) VALUES ('f', 'Fisica', 0, 1, 1)")
      db.execSQL("INSERT INTO notes (id, folderId, title, body, pinned, createdAt, updatedAt) VALUES ('n', 'f', 'Vecchia', 'Ciao', 0, 1, 1)")
      db.version = 1
    }
    return File(folder.root, "one.zip").also { file -> file.outputStream().use {
      BackupArchive.write(it, BackupManifest(createdAt = 1, app = "0.1", databaseVersion = 1, databaseBytes = database.length(), counts = BackupCounts(1, 1)), database)
    } }
  }

  /** A library with a voice which stayed on the computer has a copy all the same, and the copy says it. */
  @Test fun theLibraryCanBeKeptAlsoWhileAVoiceIsMissing() {
    bring(lesson().backup())
    val copies = folder.newFolder()
    val phrase = "una frase lunga"
    val version: BackupVersion = LocalBackupManager.captureToDirectory(copies, folder.newFolder(), store, tree, phrase.toCharArray())
    assertEquals(1 to 1, version.notes to version.waiting)
    val other = NotebookStore(folder.newFolder())
    LocalBackupManager.restoreFromDirectory(copies, folder.newFolder(), other, phrase.toCharArray()) { true }
    val note = titled("Lezione 7")
    assertEquals(note.copy(revision = 1), other.load(note.info.id).copy(revision = 1))
    assertEquals(1, other.load(note.info.id).missingMedia.size)
  }

  private companion object {
    const val DATABASE = "old-test.db"
    const val PLACE = "il muro"
  }
}
