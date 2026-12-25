package dev.pampa.pampanotes.core.quaderno.legacy

import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import dev.pampa.pampanotes.core.db.*
import java.io.Closeable
import java.io.File

/**
 * The rows of the app which came before, out of a copy of its database. They are asked for by name and without Room: a column which did not exist
 * yet keeps the value a new row would have, nothing has to be migrated, and the search tables are not needed, which some phones cannot even open.
 */
internal class OldDatabase(file: File) : Closeable {
  // A damaged copy is not thrown away and made again empty, as Android would do by itself.
  private val db = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS) { throw OldLibraryDamaged() }
  val version get() = db.version
  override fun close() = db.close()

  fun folders() = rows("folders", "") {
    FolderEntity(text("id"), text("name"), textOrNull("parentId"), int("sortOrder"), textOrNull("tone"), textOrNull("icon"), long("createdAt"), long("updatedAt"),
      textOrNull("kind") ?: FolderEntity.KIND_SCHOOL)
  }

  /** The words stay where they are until [body] is asked for. */
  fun notes() = rows("notes", "", without = setOf("body", "bundleBodyBase")) {
    NoteEntity(text("id"), text("folderId"), text("title"), pinned = int("pinned") != 0, language = textOrNull("language"),
      createdAt = long("createdAt"), updatedAt = long("updatedAt"))
  }

  fun body(noteId: String, check: () -> Unit) = long("notes", "body", noteId, check).orEmpty()

  fun tags() = rows("note_tags", "ORDER BY tag") { NoteTagEntity(text("noteId"), text("tag")) }

  fun sessions() = rows("sessions", "ORDER BY noteId, position, id") {
    SessionEntity(text("id"), text("noteId"), text("title"), text("date"), int("position"), textOrNull("activeTranscriptId"), long("createdAt"), long("updatedAt"),
      voiceNames = textOrNull("voiceNames"))
  }

  fun parts() = rows("audio_parts", "ORDER BY sessionId, position, id") {
    AudioPartEntity(text("id"), text("sessionId"), int("position"), text("fileName"), text("originalName"), text("mime"), long("sizeBytes"), long("durationMs"),
      text("sha256"), long("createdAt"), long("archivedAt"), longOrNull("recordedAtEpochMs"), textOrNull("recordedAtLocal"), textOrNull("recordedAtZoneId"),
      textOrNull("recordedAtSource"), textOrNull("recordedAtPrecision"))
  }

  /** Without their words: [words]. */
  fun transcripts() = rows("transcripts", "ORDER BY createdAt, id", without = setOf("text", "cloudSourceJson")) {
    TranscriptEntity(text("id"), text("sessionId"), one(text("kind"), TranscriptKind.RAW), text("provider"), text("model"), textOrNull("language"), "",
      textOrNull("preset"), textOrNull("promptHash"), textOrNull("parentId"), int("wordCount"), one(text("status"), TranscriptStatus.OK), long("createdAt"))
  }

  fun words(transcriptId: String, check: () -> Unit) = long("transcripts", "text", transcriptId, check).orEmpty()
  fun cloudSource(transcriptId: String, check: () -> Unit) = if ("cloudSourceJson" in columns("transcripts")) long("transcripts", "cloudSourceJson", transcriptId, check) else null

  fun segments(transcriptId: String) = rows("segments", "WHERE transcriptId = ? ORDER BY sessionStartMs, id", arrayOf(transcriptId)) {
    SegmentEntity(long("id"), transcriptId, text("partId"), int("indexInPart"), long("partStartMs"), long("partEndMs"), long("sessionStartMs"), long("sessionEndMs"),
      text("text"), floatOrNull("noSpeechProb"), floatOrNull("avgLogProb"), textOrNull("wordsJson"), int("wordsEstimated") != 0, textOrNull("speaker"))
  }

  fun sources() = rows("sources", "ORDER BY importedAt, id") {
    SourceEntity(text("id"), text("noteId"), one(text("kind"), SourceKind.OTHER), text("originalName"), text("mime"), long("sizeBytes"), text("sha256"),
      textOrNull("storedFileName"), int("extractedChars"), one(text("status"), SourceStatus.OK), textOrNull("detail"), long("importedAt"), long("archivedAt"),
      textOrNull("derivedFromId"), longOrNull("sdocxCreatedAtMillis"))
  }

  private inline fun <reified E : Enum<E>> one(name: String, otherwise: E): E = enumValues<E>().firstOrNull { it.name == name } ?: otherwise

  private fun columns(table: String): List<String> = db.rawQuery("PRAGMA table_info(`$table`)", null).use { found ->
    val name = found.getColumnIndexOrThrow("name")
    buildList { while (found.moveToNext()) add(found.getString(name)) }
  }

  private fun <T> rows(table: String, rest: String, args: Array<String> = emptyArray(), without: Set<String> = emptySet(), read: Row.() -> T): List<T> {
    val columns = columns(table) - without
    if (columns.isEmpty()) throw OldLibraryDamaged()
    return db.rawQuery("SELECT ${columns.joinToString { "`$it`" }} FROM `$table` $rest", args).use { found ->
      val row = Row(found)
      buildList(found.count) { while (found.moveToNext()) add(row.read()) }
    }
  }

  /** A text which can be longer than what a cursor takes at a time. */
  private fun long(table: String, column: String, id: String, check: () -> Unit): String? {
    val whole = StringBuilder()
    var from = 1
    while (true) {
      check()
      if (whole.length > MAX_TEXT) throw OldLibraryDamaged()
      val piece = db.rawQuery("SELECT substr(`$column`, $from, $PIECE) FROM `$table` WHERE id = ?", arrayOf(id)).use { if (it.moveToFirst()) it.getString(0) else null }
        ?: return if (from == 1) null else whole.toString()
      whole.append(piece)
      if (piece.codePointCount(0, piece.length) < PIECE) return whole.toString()
      from += PIECE
    }
  }

  private class Row(private val row: Cursor) {
    private val columns = HashMap<String, Int>()
    private fun at(name: String) = columns.getOrPut(name) { row.getColumnIndex(name) }.takeIf { it >= 0 && !row.isNull(it) }
    fun textOrNull(name: String): String? = at(name)?.let(row::getString)
    fun text(name: String): String = textOrNull(name).orEmpty()
    fun longOrNull(name: String): Long? = at(name)?.let(row::getLong)
    fun long(name: String): Long = longOrNull(name) ?: 0L
    fun int(name: String): Int = at(name)?.let(row::getInt) ?: 0
    fun floatOrNull(name: String): Float? = at(name)?.let(row::getFloat)
  }

  private companion object {
    const val PIECE = 200_000
    /** More than a note holds, whatever is written in it. */
    const val MAX_TEXT = 16 shl 20
  }
}

/** What was chosen is a backup, but not all of it can be read. */
class OldLibraryDamaged(cause: Throwable? = null) : java.io.IOException("Damaged backup", cause)
