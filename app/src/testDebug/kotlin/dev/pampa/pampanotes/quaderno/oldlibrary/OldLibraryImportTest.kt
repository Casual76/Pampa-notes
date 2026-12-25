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
import dev.pampa.pampanotes.core.quaderno.backup.BackupVersion
import dev.pampa.pampanotes.core.quaderno.legacy.OldLibraryDamaged
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.transcription.RawWord
import dev.pampa.pampanotes.core.transcription.VoiceNames
import dev.pampa.pampanotes.core.transcription.WordTimings
import dev.pampa.pampanotes.quaderno.LocalBackupManager
import dev.pampa.pampanotes.quaderno.library.libraryPreferences
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.media.NotebookPdf
import dev.pampa.pampanotes.quaderno.notebookFolders
import dev.pampa.pampanotes.quaderno.syntheticSamsung
import java.io.File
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

  private fun <T> opened(file: File, block: suspend (OldLibraryImport) -> T): T = runBlocking {
    assertTrue(OldLibraryImport.recognizes(app, Uri.fromFile(file)))
    OldLibraryImport.open(app, store, media, Uri.fromFile(file)) { fail("it can be read where it is") }.use { block(it) }
  }
  private fun bring(file: File, audio: Boolean = true) = opened(file) { it.bring(audio) { _, _ -> } }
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
    assertEquals(listOf(1, 0, 0, 0, 1), review.whole.run { listOf(fresh, changed, beside, here, missingAudio) })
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
    assertEquals(0, opened(old.backup("2.zip")) { it.review() }.whole.coming)
    assertEquals(0, bring(old.backup("3.zip")).fresh)
    assertEquals(1, all().size)

    // Changed there, and not here: it takes the place of the one of before.
    old.notes["n"] = old.notes.getValue("n").copy(body = "Nuovo testo", updatedAt = 3_000)
    assertEquals(1, opened(old.backup("4.zip")) { it.review() }.whole.changed)
    assertEquals(1, bring(old.backup("5.zip")).changed)
    val second = titled("Lezione 7")
    assertEquals(first.info.id to "Nuovo testo", second.info.id to second.pages.single().text.value.trim())

    // Written here, and changed there too.
    val mine = store.save(second.copy(pages = second.pages.map { it.copy(text = PageText("Il mio testo")) }), emptyMap())
    old.notes["n"] = old.notes.getValue("n").copy(body = "Ancora un altro", updatedAt = 4_000)
    assertEquals(1, bring(old.backup("6.zip")).beside)
    assertEquals(setOf("Il mio testo", "Ancora un altro"), all().mapTo(hashSetOf()) { it.pages.single().text.value.trim() })
    assertEquals(mine, store.load(mine.info.id))
    assertEquals(0, opened(old.backup("7.zip")) { it.review() }.whole.coming)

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
    assertEquals(0, opened(old.backup("9.zip")) { it.review() }.whole.coming)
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
    fun words(note: NotebookDocument) = note.pages.map { it.text.value.trim() }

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

  @Test fun whatIsNotWholeIsRefusedBeforeAnything() {
    val old = lesson()
    val good = old.backup("good.zip")
    val bytes = good.readBytes()
    val cut = File(folder.root, "cut.zip").apply { writeBytes(bytes.copyOf(bytes.size - 200)) }
    assertThrows(OldLibraryDamaged::class.java) { opened(cut) {} }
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
