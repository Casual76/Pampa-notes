package dev.pampa.pampanotes.quaderno.oldlibrary

import android.content.ContentValues
import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteDatabase
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import dev.pampa.pampanotes.core.audio.PcmDecoder
import dev.pampa.pampanotes.core.backup.BackupArchive
import dev.pampa.pampanotes.core.backup.BackupCounts
import dev.pampa.pampanotes.core.backup.BackupManifest
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.LongNoteDeviceBench
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.notebookFolders
import java.io.File
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test

/** Lotto CU · A library of the app which came before, with real sounds and a real PDF, is brought here and stays as it was. */
class OldLibraryDeviceTest : LongNoteDeviceBench() {
  @Test fun cu01TheOldLibraryComesHere() = probe("CU01", generate = false) {
    val own = File(context.cacheDir, "files").apply { mkdirs() }
    val real = object : ContextWrapper(context.baseContext) {
      override fun getApplicationContext(): Context = this
      override fun getFilesDir(): File = own
    }
    val audio = File(context.cacheDir, "audio").apply { mkdirs() }
    val sources = File(context.cacheDir, "sources").apply { mkdirs() }
    val sound = File(audio, "p.m4a").apply { outputStream().use { out -> InstrumentationRegistry.getInstrumentation().context.assets.open("lottoct/iphone.m4a").use { it.copyTo(out) } } }
    val sheet = File(sources, "d.pdf")
    PdfDocument().apply {
      for (n in 1..3) startPage(PdfDocument.PageInfo.Builder(842, 595, n).create()).let { page -> page.canvas.drawText("Pagina $n", 90f, 90f, Paint().apply { textSize = 30f }); finishPage(page) }
      sheet.outputStream().use(::writeTo)
      close()
    }
    fun sha(file: File) = MessageDigest.getInstance("SHA-256").digest(file.readBytes()).toHexString()
    val database = File(context.cacheDir, "old.db")
    SQLiteDatabase.openOrCreateDatabase(database, null).use { db ->
      for (table in listOf("folders(id TEXT, name TEXT, parentId TEXT, tone TEXT, kind TEXT)", "notes(id TEXT, folderId TEXT, title TEXT, body TEXT, createdAt INTEGER, updatedAt INTEGER)",
        "note_tags(noteId TEXT, tag TEXT)", "sessions(id TEXT, noteId TEXT, title TEXT, date TEXT, position INTEGER, activeTranscriptId TEXT, updatedAt INTEGER)",
        "audio_parts(id TEXT, sessionId TEXT, position INTEGER, fileName TEXT, mime TEXT, sizeBytes INTEGER, durationMs INTEGER, sha256 TEXT)",
        "transcripts(id TEXT, sessionId TEXT, kind TEXT, model TEXT, text TEXT, status TEXT, createdAt INTEGER)",
        "segments(id INTEGER, transcriptId TEXT, partId TEXT, indexInPart INTEGER, partStartMs INTEGER, partEndMs INTEGER, sessionStartMs INTEGER, sessionEndMs INTEGER, text TEXT)",
        "sources(id TEXT, noteId TEXT, kind TEXT, originalName TEXT, mime TEXT, sizeBytes INTEGER, sha256 TEXT, storedFileName TEXT, extractedChars INTEGER, status TEXT, importedAt INTEGER)")) db.execSQL("CREATE TABLE $table")
      fun put(table: String, vararg values: Pair<String, Any?>) = assertTrue(table, db.insert(table, null, ContentValues().apply {
        for ((name, value) in values) when (value) { is Number -> put(name, value.toLong()); else -> put(name, value?.toString()) }
      }) >= 0)
      db.beginTransaction()
      put("folders", "id" to "f", "name" to "Fisica", "tone" to "Info", "kind" to "school")
      for (i in 0 until NOTES) put("notes", "id" to "n$i", "folderId" to "f", "title" to "Lezione $i", "body" to "# Lezione $i\n\n" + "Una riga di **appunti** come tante.\n".repeat(30), "createdAt" to i, "updatedAt" to i)
      put("sessions", "id" to "s", "noteId" to "n0", "title" to "Ottica", "date" to "2026-10-09", "position" to 0, "activeTranscriptId" to "t", "updatedAt" to 1)
      put("audio_parts", "id" to "p", "sessionId" to "s", "position" to 0, "fileName" to "p.m4a", "mime" to "audio/mp4", "sizeBytes" to sound.length(), "durationMs" to 3_000, "sha256" to sha(sound))
      put("transcripts", "id" to "t", "sessionId" to "s", "kind" to "RAW", "model" to "m", "text" to "Prima frase. Seconda frase.", "status" to "OK", "createdAt" to 1)
      put("segments", "id" to 1, "transcriptId" to "t", "partId" to "p", "indexInPart" to 0, "partStartMs" to 0, "partEndMs" to 1_000, "text" to "Prima frase.")
      put("segments", "id" to 2, "transcriptId" to "t", "partId" to "p", "indexInPart" to 1, "partStartMs" to 1_000, "partEndMs" to 2_500, "sessionStartMs" to 1_000, "text" to "Seconda frase.")
      put("sources", "id" to "d", "noteId" to "n1", "kind" to "PDF", "originalName" to "d.pdf", "mime" to "application/pdf", "sizeBytes" to sheet.length(), "sha256" to sha(sheet), "storedFileName" to "d.pdf", "extractedChars" to 0, "status" to "OK", "importedAt" to 1)
      db.setTransactionSuccessful()
      db.endTransaction()
      db.version = 15
    }
    val backup = File(context.cacheDir, "pampa-notes-backup.zip")
    backup.outputStream().use { BackupArchive.write(it, BackupManifest(createdAt = 1, app = "prova", databaseVersion = 15, databaseBytes = database.length(), counts = BackupCounts(1, NOTES, 1, 1, 1, 1)), database, listOf(sound), listOf(sheet)) }
    val before = sha(backup)

    val store = NotebookStore(library)
    val media = NotebookMedia(context.baseContext, store)
    suspend fun <T> opened(block: suspend (OldLibraryImport) -> T): T = OldLibraryImport.open(real, store, media, Uri.fromFile(backup)) { fail("it can be read where it is") }.use { block(it) }
    assertTrue(OldLibraryImport.recognizes(real, Uri.fromFile(backup)))
    assertEquals(NOTES, opened { it.review() }.counts(true).fresh)
    val started = System.nanoTime()
    val result = opened { it.bring(true) { _, _ -> } }
    val took = (System.nanoTime() - started) / 1_000_000
    assertEquals(result.failures.toString(), listOf(NOTES, 0, 0), listOf(result.fresh, result.missingAudio, result.failures.size))
    assertEquals(0, opened { it.review() }.counts(true).coming)
    assertEquals("the backup is as it was", before, sha(backup))

    val notes = store.catalog().notes.associateBy { it.title }
    assertEquals(NOTES, notes.size)
    assertEquals("Fisica", real.notebookFolders().folders.getValue(notes.getValue("Lezione 0").folderId).name)
    val lesson = store.load(notes.getValue("Lezione 0").id)
    val voice = lesson.recordings.single()
    assertEquals(listOf(0L, 1_000L), voice.versions.single().anchors.map { it.audio.startMs })
    val heard = File(context.cacheDir, "heard.m4a")
    heard.outputStream().use { store.copyAsset(lesson.info.id, voice.parts.single().asset, it) }
    var samples = 0L
    PcmDecoder.stream(heard) { mono, _ -> samples += mono.size }
    assertTrue("$samples", samples > 20_000)
    val handout = store.load(notes.getValue("Lezione 1").id)
    assertEquals(listOf(null, 0, 1, 2), handout.pages.map { it.pdf?.index })
    report("phase=verified notes=$NOTES ms=$took")
  }

  private companion object { const val NOTES = 60 }
}
