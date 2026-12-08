package dev.pampa.pampanotes.core.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface FolderDao {
  @Query(
    """
    SELECT f.*,
      (SELECT COUNT(*) FROM notes n WHERE n.folderId = f.id) AS noteCount,
      (SELECT COUNT(*) FROM folders c WHERE c.parentId = f.id) AS childCount
    FROM folders f
    WHERE f.parentId IS :parentId
    ORDER BY f.sortOrder, f.name COLLATE NOCASE
    """,
  )
  fun observeChildren(parentId: String?): Flow<List<FolderRow>>

  @Query("SELECT * FROM folders ORDER BY name COLLATE NOCASE")
  fun observeAll(): Flow<List<FolderEntity>>

  @Query("SELECT * FROM folders")
  suspend fun all(): List<FolderEntity>

  @Query("SELECT id, parentId, name FROM folders ORDER BY id")
  suspend fun searchMetas(): List<FolderSearchMeta>

  @Query("SELECT * FROM folders WHERE id = :id")
  suspend fun get(id: String): FolderEntity?

  @Query("SELECT * FROM folders WHERE id = :id")
  fun observe(id: String): Flow<FolderEntity?>

  @Query("SELECT * FROM folders WHERE parentId IS :parentId ORDER BY sortOrder, name COLLATE NOCASE")
  suspend fun children(parentId: String?): List<FolderEntity>

  @Upsert
  suspend fun upsert(folder: FolderEntity)

  @Upsert
  suspend fun upsertAll(folders: List<FolderEntity>)

  @Query("DELETE FROM folders WHERE id = :id")
  suspend fun delete(id: String)

  @Query("SELECT COUNT(*) FROM folders")
  suspend fun count(): Int

  @Query("SELECT COUNT(*) FROM folders")
  fun observeCount(): Flow<Int>

  /**
   * La cartella con piu' audio dentro. Null finche' non c'e' una registrazione. Solo fra le materie:
   * diciannove ore di una registrazione personale non fanno di «Viaggio» la materia piu' ascoltata.
   */
  @Query(
    """
    SELECT f.name AS name, COALESCE(SUM(p.durationMs), 0) AS durationMs
    FROM folders f
      JOIN notes n ON n.folderId = f.id
      JOIN sessions s ON s.noteId = n.id
      JOIN audio_parts p ON p.sessionId = s.id
    WHERE f.id NOT IN ${PersonalSql.FOLDER_IDS}
    GROUP BY f.id ORDER BY durationMs DESC LIMIT 1
    """,
  )
  fun observeTopSubject(): Flow<SubjectMinutes?>

  @Query("SELECT COUNT(*) FROM folders WHERE parentId IS :parentId AND name = :name COLLATE NOCASE AND id != :excludeId")
  suspend fun countSiblingsNamed(parentId: String?, name: String, excludeId: String): Int
}

@Dao
interface NoteDao {
  @Query(
    """
    SELECT n.*,
      (SELECT COUNT(*) FROM sessions s WHERE s.noteId = n.id) AS sessionCount,
      (SELECT COUNT(*) FROM audio_parts p JOIN sessions s ON p.sessionId = s.id WHERE s.noteId = n.id) AS audioCount,
      (SELECT COALESCE(SUM(p.durationMs), 0) FROM audio_parts p JOIN sessions s ON p.sessionId = s.id WHERE s.noteId = n.id) AS audioDurationMs,
      (SELECT COUNT(*) FROM sources src WHERE src.noteId = n.id) AS sourceCount,
      (SELECT COUNT(*) FROM sessions s WHERE s.noteId = n.id AND s.activeTranscriptId IS NULL
         AND EXISTS (SELECT 1 FROM audio_parts p WHERE p.sessionId = s.id)) AS untranscribedSessions
    FROM notes n
    WHERE n.folderId = :folderId
    ORDER BY n.pinned DESC, n.updatedAt DESC
    """,
  )
  fun observeRows(folderId: String): Flow<List<NoteRow>>

  @Query(
    """
    SELECT n.*,
      (SELECT COUNT(*) FROM sessions s WHERE s.noteId = n.id) AS sessionCount,
      (SELECT COUNT(*) FROM audio_parts p JOIN sessions s ON p.sessionId = s.id WHERE s.noteId = n.id) AS audioCount,
      (SELECT COALESCE(SUM(p.durationMs), 0) FROM audio_parts p JOIN sessions s ON p.sessionId = s.id WHERE s.noteId = n.id) AS audioDurationMs,
      (SELECT COUNT(*) FROM sources src WHERE src.noteId = n.id) AS sourceCount,
      (SELECT COUNT(*) FROM sessions s WHERE s.noteId = n.id AND s.activeTranscriptId IS NULL
         AND EXISTS (SELECT 1 FROM audio_parts p WHERE p.sessionId = s.id)) AS untranscribedSessions
    FROM notes n
    WHERE n.folderId NOT IN ${PersonalSql.FOLDER_IDS}
    ORDER BY n.pinned DESC, n.updatedAt DESC
    LIMIT :limit
    """,
  )
  fun observeRecent(limit: Int): Flow<List<NoteRow>>

  /**
   * Le note della sezione Registrazioni, di tutte le sue cartelle, dalla piu' recente. E' l'elenco
   * della sezione: li' le cartelle sono poche e le registrazioni lunghe, e quello che si cerca e'
   * «quella di ieri», non «quella dentro la cartella giusta».
   */
  @Query(
    """
    SELECT n.*,
      (SELECT COUNT(*) FROM sessions s WHERE s.noteId = n.id) AS sessionCount,
      (SELECT COUNT(*) FROM audio_parts p JOIN sessions s ON p.sessionId = s.id WHERE s.noteId = n.id) AS audioCount,
      (SELECT COALESCE(SUM(p.durationMs), 0) FROM audio_parts p JOIN sessions s ON p.sessionId = s.id WHERE s.noteId = n.id) AS audioDurationMs,
      (SELECT COUNT(*) FROM sources src WHERE src.noteId = n.id) AS sourceCount,
      (SELECT COUNT(*) FROM sessions s WHERE s.noteId = n.id AND s.activeTranscriptId IS NULL
         AND EXISTS (SELECT 1 FROM audio_parts p WHERE p.sessionId = s.id)) AS untranscribedSessions
    FROM notes n
    WHERE n.folderId IN ${PersonalSql.FOLDER_IDS}
    ORDER BY n.pinned DESC, n.updatedAt DESC
    """,
  )
  fun observePersonalRows(): Flow<List<NoteRow>>

  /**
   * Le note con qualcosa da fare: una sessione con l'audio e senza trascrizione, o un lavoro in
   * corso. La sezione «Da fare» della home, che e' della scuola: una registrazione personale ha la
   * sua sezione, e non deve stare in testa alle lezioni da trascrivere per settimane.
   */
  @Query(
    """
    SELECT n.*,
      (SELECT COUNT(*) FROM sessions s WHERE s.noteId = n.id) AS sessionCount,
      (SELECT COUNT(*) FROM audio_parts p JOIN sessions s ON p.sessionId = s.id WHERE s.noteId = n.id) AS audioCount,
      (SELECT COALESCE(SUM(p.durationMs), 0) FROM audio_parts p JOIN sessions s ON p.sessionId = s.id WHERE s.noteId = n.id) AS audioDurationMs,
      (SELECT COUNT(*) FROM sources src WHERE src.noteId = n.id) AS sourceCount,
      (SELECT COUNT(*) FROM sessions s WHERE s.noteId = n.id AND s.activeTranscriptId IS NULL
         AND EXISTS (SELECT 1 FROM audio_parts p WHERE p.sessionId = s.id)) AS untranscribedSessions
    FROM notes n
    WHERE n.folderId NOT IN ${PersonalSql.FOLDER_IDS}
      AND (EXISTS (SELECT 1 FROM sessions s WHERE s.noteId = n.id AND s.activeTranscriptId IS NULL
                    AND EXISTS (SELECT 1 FROM audio_parts p WHERE p.sessionId = s.id))
       OR EXISTS (SELECT 1 FROM jobs j JOIN sessions s ON j.sessionId = s.id WHERE s.noteId = n.id
                    AND j.state IN ('QUEUED','PREPARING','UPLOADING','TRANSCRIBING','STITCHING','CANCEL_REQUESTED')))
    ORDER BY n.updatedAt DESC
    LIMIT :limit
    """,
  )
  fun observeTodo(limit: Int): Flow<List<NoteRow>>

  @Query("SELECT * FROM notes WHERE id = :id")
  suspend fun get(id: String): NoteEntity?

  @Query("SELECT * FROM notes WHERE id = :id")
  fun observe(id: String): Flow<NoteEntity?>

  @Query("SELECT * FROM notes WHERE id IN (:ids)")
  suspend fun getAll(ids: List<String>): List<NoteEntity>

  @Query("SELECT * FROM notes WHERE folderId = :folderId ORDER BY pinned DESC, updatedAt DESC")
  suspend fun byFolder(folderId: String): List<NoteEntity>

  @Query("SELECT * FROM notes ORDER BY updatedAt DESC")
  suspend fun all(): List<NoteEntity>

  @Query("SELECT id, folderId, title, updatedAt, pinned, LENGTH(body) AS bodyLen FROM notes ORDER BY updatedAt DESC, id")
  suspend fun searchMetas(): List<NoteSearchMeta>

  @Query(
    """
    SELECT COUNT(*) AS count,
      COALESCE(SUM(updatedAt), 0) AS maxTs,
      COALESCE(SUM(LENGTH(title) + LENGTH(body)), 0) AS metricA,
      COALESCE(SUM(pinned), 0) AS metricB
    FROM notes
    """,
  )
  suspend fun searchSummary(): SearchTableSummary

  @Query("SELECT * FROM notes WHERE title LIKE '%' || :query || '%' ORDER BY updatedAt DESC LIMIT :limit")
  suspend fun byTitle(query: String, limit: Int): List<NoteEntity>

  /**
   * Le note con esattamente quel titolo, senza badare a maiuscole e spazi in testa o in coda. Non
   * [byTitle] filtrato dopo: con dieci note piu' recenti che *contengono* «Fichte» la nota che si
   * chiama proprio cosi' restava fuori, e l'aggiornamento non veniva proposto.
   */
  @Query("SELECT * FROM notes WHERE TRIM(title) = TRIM(:title) COLLATE NOCASE ORDER BY updatedAt DESC")
  suspend fun byExactTitle(title: String): List<NoteEntity>

  @Upsert
  suspend fun upsert(note: NoteEntity)

  @Upsert
  suspend fun upsertAll(notes: List<NoteEntity>)

  @Query("UPDATE notes SET body = :body, updatedAt = :updatedAt WHERE id = :id")
  suspend fun updateBody(id: String, body: String, updatedAt: Long)

  @Query("UPDATE notes SET title = :title, updatedAt = :updatedAt WHERE id = :id")
  suspend fun updateTitle(id: String, title: String, updatedAt: Long)

  @Query("UPDATE notes SET folderId = :folderId, updatedAt = :updatedAt WHERE id = :id")
  suspend fun move(id: String, folderId: String, updatedAt: Long)

  @Query("UPDATE notes SET pinned = :pinned, updatedAt = :updatedAt WHERE id = :id")
  suspend fun setPinned(id: String, pinned: Boolean, updatedAt: Long)

  @Query("UPDATE notes SET updatedAt = :updatedAt WHERE id = :id")
  suspend fun touch(id: String, updatedAt: Long)

  /** Le date vere di una nota importata: quelle di dove e' stata scritta (vedi `NoteDates`). */
  @Query("UPDATE notes SET createdAt = :createdAt, updatedAt = :updatedAt WHERE id = :id")
  suspend fun setDates(id: String, createdAt: Long, updatedAt: Long)

  @Query("DELETE FROM notes WHERE id = :id")
  suspend fun delete(id: String)

  @Query("SELECT COUNT(*) FROM notes")
  fun observeCount(): Flow<Int>

  /** Le note di una sezione sola: le materie ([personal] falso) o Registrazioni. */
  @Query("SELECT COUNT(*) FROM notes WHERE (folderId IN ${PersonalSql.FOLDER_IDS}) = :personal")
  fun observeCountIn(personal: Boolean): Flow<Int>

  @Query("SELECT COUNT(*) FROM notes")
  suspend fun count(): Int

  /**
   * [block] in una transazione sola: le letture e le scritture della nota che fa dentro vedono lo
   * stesso database, senza un giro di sync che si infila in mezzo (vedi `NoteRepository.saveEdit`).
   */
  @Transaction
  suspend fun inTransaction(block: suspend () -> NoteEntity?): NoteEntity? = block()
}

@Dao
interface NoteTagDao {
  @Query("SELECT tag FROM note_tags WHERE noteId = :noteId ORDER BY tag")
  fun observe(noteId: String): Flow<List<String>>

  @Query("SELECT tag FROM note_tags WHERE noteId = :noteId ORDER BY tag")
  suspend fun tags(noteId: String): List<String>

  @Query("SELECT * FROM note_tags")
  suspend fun all(): List<NoteTagEntity>

  @Query("SELECT DISTINCT tag FROM note_tags ORDER BY tag")
  fun observeAllTags(): Flow<List<String>>

  @Query("DELETE FROM note_tags WHERE noteId = :noteId")
  suspend fun clear(noteId: String)

  @Insert(onConflict = OnConflictStrategy.IGNORE)
  suspend fun insertAll(tags: List<NoteTagEntity>)

  @Transaction
  suspend fun replace(noteId: String, tags: List<String>) {
    clear(noteId)
    insertAll(tags.map { NoteTagEntity(noteId, it) })
  }
}

@Dao
interface SessionDao {
  @Transaction
  @Query("SELECT * FROM sessions WHERE noteId = :noteId ORDER BY position")
  fun observeByNote(noteId: String): Flow<List<SessionWithParts>>

  @Transaction
  @Query("SELECT * FROM sessions WHERE noteId = :noteId ORDER BY position")
  suspend fun byNote(noteId: String): List<SessionWithParts>

  @Transaction
  @Query("SELECT * FROM sessions WHERE id = :id")
  fun observe(id: String): Flow<SessionWithParts?>

  @Transaction
  @Query("SELECT * FROM sessions WHERE id = :id")
  suspend fun getWithParts(id: String): SessionWithParts?

  @Query("SELECT * FROM sessions WHERE id = :id")
  suspend fun get(id: String): SessionEntity?

  @Query("SELECT * FROM sessions WHERE id IN (:ids)")
  suspend fun getAll(ids: List<String>): List<SessionEntity>

  @Query("SELECT * FROM sessions ORDER BY noteId, position")
  suspend fun all(): List<SessionEntity>

  @Query("SELECT * FROM sessions WHERE noteId = :noteId ORDER BY position DESC LIMIT 1")
  suspend fun last(noteId: String): SessionEntity?

  @Query("SELECT * FROM sessions WHERE noteId = :noteId ORDER BY position")
  suspend fun plainByNote(noteId: String): List<SessionEntity>

  @Query("SELECT * FROM sessions WHERE noteId = :noteId AND position < :position ORDER BY position DESC LIMIT 1")
  suspend fun previous(noteId: String, position: Int): SessionEntity?

  @Query("SELECT COALESCE(MAX(position), -1) + 1 FROM sessions WHERE noteId = :noteId")
  suspend fun nextPosition(noteId: String): Int

  @Upsert
  suspend fun upsert(session: SessionEntity)

  @Upsert
  suspend fun upsertAll(sessions: List<SessionEntity>)

  @Query("UPDATE sessions SET activeTranscriptId = :transcriptId, updatedAt = :updatedAt WHERE id = :id")
  suspend fun setActiveTranscript(id: String, transcriptId: String?, updatedAt: Long)

  @Query("UPDATE sessions SET title = :title, date = :date, updatedAt = :updatedAt WHERE id = :id")
  suspend fun rename(id: String, title: String, date: String, updatedAt: Long)

  /** «Rinomina le voci»: una modifica vera, e alza `updatedAt` come il titolo (vedi `VoiceNames`). */
  @Query("UPDATE sessions SET voiceNames = :voiceNames, updatedAt = :updatedAt WHERE id = :id")
  suspend fun setVoiceNames(id: String, voiceNames: String?, updatedAt: Long)

  @Query("UPDATE sessions SET position = :position, updatedAt = :updatedAt WHERE id = :id")
  suspend fun setPosition(id: String, position: Int, updatedAt: Long)

  @Query("DELETE FROM sessions WHERE id = :id")
  suspend fun delete(id: String)

  // --- il segno «in trascrizione su» (vedi TranscribingMarker) ---

  /** Le sessioni con un segno, di chiunque: poche, e la UI le guarda tutte insieme. */
  @Query("SELECT id, noteId, activeTranscriptId, transcribingOn, transcribingSince FROM sessions WHERE transcribingOn IS NOT NULL")
  fun observeMarkers(): Flow<List<SessionMarkerRow>>

  @Query("SELECT id, noteId, activeTranscriptId, transcribingOn, transcribingSince FROM sessions WHERE transcribingOn = :device")
  suspend fun markedBy(device: String): List<SessionMarkerRow>

  /** Senza toccare `updatedAt`: il segno e' uno stato, non una modifica di chi ha scritto la sessione. */
  @Query("UPDATE sessions SET transcribingOn = :device, transcribingSince = :since WHERE id = :id")
  suspend fun setMarker(id: String, device: String?, since: Long?)

  /** Toglie il segno solo se e' ancora di [device]: nel frattempo puo' averlo preso un altro. */
  @Query("UPDATE sessions SET transcribingOn = NULL, transcribingSince = NULL WHERE id = :id AND transcribingOn = :device")
  suspend fun clearMarker(id: String, device: String): Int

  /** I giorni di lezione: quelli delle materie, non quelli in cui si e' registrato altro. */
  @Query("SELECT COUNT(DISTINCT s.date) FROM sessions s JOIN notes n ON n.id = s.noteId WHERE n.folderId NOT IN ${PersonalSql.FOLDER_IDS}")
  fun observeLessonDays(): Flow<Int>

  @Query("SELECT COUNT(*) FROM sessions")
  suspend fun count(): Int

  @Query(
    """
    SELECT COUNT(*) AS count,
      COALESCE(SUM(updatedAt), 0) AS maxTs,
      COALESCE(SUM(CASE WHEN activeTranscriptId IS NOT NULL THEN 1 ELSE 0 END), 0) AS metricA,
      COALESCE(SUM(LENGTH(title) + LENGTH(date)), 0) AS metricB
    FROM sessions
    """,
  )
  suspend fun searchSummary(): SearchTableSummary
}

@Dao
interface AudioPartDao {
  @Query("SELECT * FROM audio_parts WHERE sessionId = :sessionId ORDER BY position")
  fun observeBySession(sessionId: String): Flow<List<AudioPartEntity>>

  @Query("SELECT * FROM audio_parts WHERE sessionId = :sessionId ORDER BY position")
  suspend fun bySession(sessionId: String): List<AudioPartEntity>

  @Query("SELECT * FROM audio_parts WHERE id = :id")
  suspend fun get(id: String): AudioPartEntity?

  @Query("SELECT * FROM audio_parts")
  suspend fun all(): List<AudioPartEntity>

  @Query("SELECT COALESCE(MAX(position), -1) + 1 FROM audio_parts WHERE sessionId = :sessionId")
  suspend fun nextPosition(sessionId: String): Int

  @Upsert
  suspend fun upsert(part: AudioPartEntity)

  @Upsert
  suspend fun upsertAll(parts: List<AudioPartEntity>)

  @Query("UPDATE audio_parts SET sessionId = :sessionId, position = :position WHERE id = :id")
  suspend fun move(id: String, sessionId: String, position: Int)

  @Query("UPDATE audio_parts SET originalName = :originalName WHERE id = :id")
  suspend fun rename(id: String, originalName: String)

  @Query("DELETE FROM audio_parts WHERE id = :id")
  suspend fun delete(id: String)

  @Query("SELECT * FROM audio_parts WHERE sha256 = :sha LIMIT 1")
  suspend fun findBySha(sha: String): AudioPartEntity?

  @Query("SELECT * FROM audio_parts WHERE sha256 = :sha")
  suspend fun allBySha(sha: String): List<AudioPartEntity>

  @Query("SELECT COUNT(*) FROM audio_parts WHERE sessionId = :sessionId")
  suspend fun countIn(sessionId: String): Int

  @Query("SELECT COUNT(*) AS count, COALESCE(SUM(sizeBytes), 0) AS bytes FROM audio_parts")
  fun observeTotal(): Flow<SizeTotal>

  @Query("SELECT COALESCE(SUM(durationMs), 0) FROM audio_parts")
  fun observeTotalDuration(): Flow<Long>

  /** L'audio di una sezione sola: le materie ([personal] falso) o Registrazioni. */
  @Query(
    "SELECT COALESCE(SUM(p.durationMs), 0) FROM audio_parts p JOIN sessions s ON s.id = p.sessionId " +
      "JOIN notes n ON n.id = s.noteId WHERE (n.folderId IN ${PersonalSql.FOLDER_IDS}) = :personal",
  )
  fun observeDurationIn(personal: Boolean): Flow<Long>

  @Query("SELECT fileName FROM audio_parts")
  suspend fun fileNames(): List<String>

  @Query("SELECT * FROM audio_parts WHERE archivedAt = 0 ORDER BY createdAt")
  suspend fun notArchived(): List<AudioPartEntity>

  @Query("UPDATE audio_parts SET archivedAt = :at WHERE id = :id")
  suspend fun markArchived(id: String, at: Long)

  @Query("SELECT COUNT(*) AS count, COALESCE(SUM(sizeBytes), 0) AS bytes FROM audio_parts WHERE archivedAt > 0")
  suspend fun archivedTotal(): SizeTotal

  /** Quelle che il computer di casa ha: fra queste stanno i file che qui possono mancare. */
  @Query("SELECT * FROM audio_parts WHERE archivedAt > 0 ORDER BY createdAt DESC")
  suspend fun archived(): List<AudioPartEntity>
}

@Dao
interface TranscriptDao {
  @Query("SELECT * FROM transcripts WHERE sessionId = :sessionId ORDER BY createdAt")
  fun observeBySession(sessionId: String): Flow<List<TranscriptEntity>>

  /** Le parole trascritte in tutto. Solo le grezze: una raffinata e' la stessa lezione detta di nuovo. */
  @Query("SELECT COALESCE(SUM(wordCount), 0) FROM transcripts WHERE kind = 'RAW'")
  fun observeWordTotal(): Flow<Long>

  /** Lo stesso, per una sezione sola: le materie ([personal] falso) o Registrazioni. */
  @Query(
    "SELECT COALESCE(SUM(t.wordCount), 0) FROM transcripts t JOIN sessions s ON s.id = t.sessionId " +
      "JOIN notes n ON n.id = s.noteId WHERE t.kind = 'RAW' AND (n.folderId IN ${PersonalSql.FOLDER_IDS}) = :personal",
  )
  fun observeWordTotalIn(personal: Boolean): Flow<Long>

  @Query("SELECT * FROM transcripts WHERE sessionId = :sessionId ORDER BY createdAt")
  suspend fun bySession(sessionId: String): List<TranscriptEntity>

  @Query("SELECT * FROM transcripts WHERE id = :id")
  suspend fun get(id: String): TranscriptEntity?

  @Query("SELECT * FROM transcripts WHERE id = :id")
  fun observe(id: String): Flow<TranscriptEntity?>

  @Query("SELECT * FROM transcripts")
  suspend fun all(): List<TranscriptEntity>

  @Query("SELECT * FROM transcripts WHERE sessionId = :sessionId AND kind = 'RAW' ORDER BY createdAt DESC LIMIT 1")
  suspend fun rawForSession(sessionId: String): TranscriptEntity?

  @Query("SELECT id FROM transcripts WHERE parentId = :parentId")
  suspend fun childIds(parentId: String): List<String>

  /**
   * Tutte le grezze senza il testo, per sapere chi le ha fatte e quando: il testo di una
   * registrazione di diciannove ore sono megabyte, e qui non serve (vedi `RetranscribeOffer`).
   */
  @Query("SELECT id, sessionId, provider, createdAt FROM transcripts WHERE kind = 'RAW'")
  fun observeRawStamps(): Flow<List<dev.pampa.pampanotes.core.repo.RawStamp>>

  @Upsert
  suspend fun upsert(transcript: TranscriptEntity)

  @Upsert
  suspend fun upsertAll(transcripts: List<TranscriptEntity>)

  @Query("DELETE FROM transcripts WHERE id = :id")
  suspend fun delete(id: String)

  @Query("DELETE FROM transcripts WHERE parentId = :parentId")
  suspend fun deleteChildren(parentId: String)

  @Query("UPDATE transcripts SET text = :text, wordCount = :wordCount WHERE id = :id")
  suspend fun updateText(id: String, text: String, wordCount: Int)

  @Query("SELECT COUNT(*) FROM transcripts")
  suspend fun count(): Int

  @Query("SELECT id, sessionId, kind, wordCount, createdAt, LENGTH(text) AS textLen FROM transcripts ORDER BY createdAt, id")
  suspend fun searchMetas(): List<TranscriptSearchMeta>

  @Query(
    """
    SELECT COUNT(*) AS count,
      COALESCE(SUM(createdAt), 0) AS maxTs,
      COALESCE(SUM(wordCount), 0) AS metricA,
      COALESCE(MAX(createdAt), 0) AS metricB
    FROM transcripts
    """,
  )
  suspend fun searchSummary(): SearchTableSummary
}

@Dao
interface SegmentDao {
  @Query("SELECT * FROM segments WHERE transcriptId = :transcriptId ORDER BY sessionStartMs, id")
  fun observe(transcriptId: String): Flow<List<SegmentEntity>>

  @Query("SELECT * FROM segments WHERE transcriptId = :transcriptId ORDER BY sessionStartMs, id")
  suspend fun byTranscript(transcriptId: String): List<SegmentEntity>

  /**
   * I segmenti senza le parole coi tempi, per la ricerca che salta al minuto: di una registrazione
   * di diciannove ore le parole sono decine di megabyte, e per trovare *dove* si dice una cosa basta
   * il testo. Le parole servono solo del segmento trovato ([wordsOf]).
   */
  @Query(
    "SELECT id, transcriptId, partId, indexInPart, partStartMs, partEndMs, sessionStartMs, sessionEndMs, text, " +
      "noSpeechProb, avgLogProb, NULL AS wordsJson, wordsEstimated, speaker " +
      "FROM segments WHERE transcriptId = :transcriptId ORDER BY sessionStartMs, id",
  )
  suspend fun byTranscriptWithoutWords(transcriptId: String): List<SegmentEntity>

  @Query("SELECT wordsJson FROM segments WHERE id = :id")
  suspend fun wordsOf(id: Long): String?

  @Query("SELECT * FROM segments")
  suspend fun all(): List<SegmentEntity>

  /**
   * I segmenti delle parti indicate, da qualunque trascrizione vengano.
   *
   * Una parte che cambia sessione si porta dietro i suoi segmenti: i loro tempi dentro la parte non
   * sono mai cambiati, quindi non c'e' niente da ritrascrivere, solo da ricollocare.
   */
  @Query("SELECT * FROM segments WHERE partId IN (:partIds) ORDER BY partStartMs, indexInPart")
  suspend fun byParts(partIds: List<String>): List<SegmentEntity>

  @Query("DELETE FROM segments WHERE partId = :partId")
  suspend fun deleteByPart(partId: String)

  /** Le parti che questa trascrizione copre: quelle che non compaiono non sono state trascritte. */
  @Query("SELECT DISTINCT partId FROM segments WHERE transcriptId = :transcriptId")
  fun observeCoveredParts(transcriptId: String): Flow<List<String>>

  @Insert(onConflict = OnConflictStrategy.REPLACE)
  suspend fun insertAll(segments: List<SegmentEntity>)

  @Query("DELETE FROM segments WHERE transcriptId = :transcriptId")
  suspend fun deleteByTranscript(transcriptId: String)

  @Query("SELECT COUNT(*) FROM segments WHERE transcriptId = :transcriptId")
  suspend fun count(transcriptId: String): Int
}

@Dao
interface SourceDao {
  @Query("SELECT * FROM sources WHERE noteId = :noteId ORDER BY importedAt DESC")
  fun observeByNote(noteId: String): Flow<List<SourceEntity>>

  @Query("SELECT * FROM sources WHERE noteId = :noteId ORDER BY importedAt DESC")
  suspend fun byNote(noteId: String): List<SourceEntity>

  @Query("SELECT * FROM sources WHERE id = :id")
  suspend fun get(id: String): SourceEntity?

  @Query("SELECT * FROM sources")
  suspend fun all(): List<SourceEntity>

  @Query("SELECT * FROM sources WHERE sha256 = :sha ORDER BY importedAt DESC LIMIT 1")
  suspend fun findBySha(sha: String): SourceEntity?

  /** Le pagine ricavate da una fonte, nell'ordine in cui stavano nel quaderno. */
  @Query("SELECT * FROM sources WHERE derivedFromId = :sourceId ORDER BY importedAt, originalName")
  suspend fun derivedFrom(sourceId: String): List<SourceEntity>

  @Query("SELECT * FROM sources WHERE kind = :kind ORDER BY importedAt")
  suspend fun byKind(kind: SourceKind): List<SourceEntity>

  /** Never overwrite identity learned concurrently or rewrite attachment/archive state. */
  @Query("UPDATE sources SET sdocxCreatedAtMillis = :createdAt WHERE id = :id AND kind = 'SDOCX' AND sdocxCreatedAtMillis IS NULL")
  suspend fun rememberSdocxCreation(id: String, createdAt: Long): Int

  @Upsert
  suspend fun upsert(source: SourceEntity)

  @Upsert
  suspend fun upsertAll(sources: List<SourceEntity>)

  @Query("DELETE FROM sources WHERE id = :id")
  suspend fun delete(id: String)

  @Query("SELECT COUNT(*) AS count, COALESCE(SUM(sizeBytes), 0) AS bytes FROM sources WHERE storedFileName IS NOT NULL")
  fun observeTotal(): Flow<SizeTotal>

  @Query("SELECT storedFileName FROM sources WHERE storedFileName IS NOT NULL")
  suspend fun storedFileNames(): List<String>

  @Query("SELECT * FROM sources WHERE archivedAt = 0 AND storedFileName IS NOT NULL ORDER BY importedAt")
  suspend fun notArchived(): List<SourceEntity>

  @Query("UPDATE sources SET archivedAt = :at WHERE id = :id")
  suspend fun markArchived(id: String, at: Long)

  @Query("SELECT COUNT(*) AS count, COALESCE(SUM(sizeBytes), 0) AS bytes FROM sources WHERE archivedAt > 0")
  suspend fun archivedTotal(): SizeTotal

  @Query("SELECT * FROM sources WHERE archivedAt > 0 AND storedFileName IS NOT NULL ORDER BY importedAt DESC")
  suspend fun archived(): List<SourceEntity>

  @Query(
    """
    SELECT id, noteId, originalName, detail, sizeBytes, importedAt
    FROM sources
    WHERE derivedFromId IS NULL
    ORDER BY importedAt DESC, id
    """,
  )
  suspend fun searchMetas(): List<SourceSearchMeta>

  @Query(
    """
    SELECT COUNT(*) AS count,
      COALESCE(SUM(importedAt), 0) AS maxTs,
      COALESCE(SUM(sizeBytes), 0) AS metricA,
      COALESCE(SUM(LENGTH(originalName) + COALESCE(LENGTH(detail), 0)), 0) AS metricB
    FROM sources
    WHERE derivedFromId IS NULL
    """,
  )
  suspend fun searchSummary(): SearchTableSummary
}

@Dao
interface JobDao {
  @Query("UPDATE jobs SET model = :model, optionsJson = :options, updatedAt = :now WHERE id = :id AND state = 'QUEUED' AND provider = :expectedProvider AND model IS :expectedModel AND optionsJson IS :expectedOptions")
  suspend fun pinTranscription(id: String, model: String?, options: String, now: Long, expectedProvider: String, expectedModel: String?, expectedOptions: String?): Int
  @Query("SELECT * FROM jobs ORDER BY createdAt DESC")
  fun observeAll(): Flow<List<JobEntity>>

  @Query("SELECT * FROM jobs WHERE state IN ('QUEUED','PREPARING','UPLOADING','TRANSCRIBING','STITCHING','CANCEL_REQUESTED') ORDER BY createdAt")
  fun observeActive(): Flow<List<JobEntity>>

  @Query("SELECT COUNT(*) FROM jobs WHERE state IN ('QUEUED','PREPARING','UPLOADING','TRANSCRIBING','STITCHING','CANCEL_REQUESTED')")
  fun observeActiveCount(): Flow<Int>

  @Query("SELECT * FROM jobs WHERE sessionId = :sessionId ORDER BY createdAt DESC")
  fun observeBySession(sessionId: String): Flow<List<JobEntity>>

  /**
   * Le trascrizioni il cui ultimo tentativo e' fallito, una per sessione: la nota lo dice accanto
   * alla sessione invece di tornare a «Trascrivi» come se non fosse successo niente.
   */
  @Query(
    "SELECT * FROM jobs j WHERE j.type = 'TRANSCRIBE' AND j.state = 'FAILED' AND j.createdAt = " +
      "(SELECT MAX(createdAt) FROM jobs WHERE sessionId = j.sessionId)"
  )
  fun observeLatestFailed(): Flow<List<JobEntity>>

  @Query("SELECT * FROM jobs WHERE sessionId = :sessionId AND state IN ('QUEUED','PREPARING','UPLOADING','TRANSCRIBING','STITCHING','CANCEL_REQUESTED') ORDER BY createdAt DESC LIMIT 1")
  suspend fun activeForSession(sessionId: String): JobEntity?

  @Query("SELECT * FROM jobs WHERE id = :id")
  suspend fun get(id: String): JobEntity?

  @Query("SELECT * FROM jobs WHERE id = :id")
  fun observe(id: String): Flow<JobEntity?>

  @Query("SELECT * FROM jobs WHERE provider = :provider AND state = 'QUEUED' ORDER BY createdAt LIMIT 1")
  suspend fun nextQueued(provider: String): JobEntity?

  /**
   * Il prossimo in fila, saltando quelli che questo giro del worker ha gia' lasciato stare (una
   * sessione che un altro dispositivo sta trascrivendo): senza, il worker riprenderebbe sempre lo
   * stesso, che resta in fila apposta.
   */
  @Query("SELECT * FROM jobs WHERE provider = :provider AND state = 'QUEUED' AND id NOT IN (:skip) ORDER BY createdAt LIMIT 1")
  suspend fun nextQueuedExcept(provider: String, skip: List<String>): JobEntity?

  @Query("SELECT * FROM jobs WHERE provider = :provider AND state = 'QUEUED' ORDER BY createdAt")
  suspend fun queued(provider: String): List<JobEntity>

  @Query("SELECT COUNT(*) FROM jobs WHERE provider = :provider AND state = 'QUEUED'")
  suspend fun queuedCount(provider: String): Int

  /** Una riga per tutti quelli in fila: «in attesa del computer di casa», finche' non risponde. */
  @Query("UPDATE jobs SET phase = :phase, updatedAt = :now WHERE provider = :provider AND state = 'QUEUED'")
  suspend fun setQueuedPhase(provider: String, phase: String?, now: Long)

  /**
   * Toglie una fase dai lavori in fila che dicono proprio quella, e lascia le altre: «il computer ha
   * risposto» non deve cancellare «in trascrizione su Tab S9».
   */
  @Query("UPDATE jobs SET phase = NULL, updatedAt = :now WHERE provider = :provider AND state = 'QUEUED' AND phase = :phase")
  suspend fun clearQueuedPhase(provider: String, phase: String, now: Long)

  /** La fase di un lavoro in fila, e solo se e' ancora in fila. */
  @Query("UPDATE jobs SET phase = :phase, updatedAt = :now WHERE id = :id AND state = 'QUEUED'")
  suspend fun setPhaseIfQueued(id: String, phase: String?, now: Long): Int

  /**
   * Le trascrizioni di un servizio passano a un altro: «solo il computer di casa» acceso con dei
   * lavori per Groq gia' in fila o falliti. Solo quelli fermi: uno al lavoro e' gia' partito.
   */
  @Query(
    "UPDATE jobs SET provider = :to, phase = NULL, updatedAt = :now " +
      "WHERE provider = :from AND type = 'TRANSCRIBE' AND state IN ('QUEUED','FAILED')",
  )
  suspend fun moveTranscriptions(from: String, to: String, now: Long): Int

  @Query("SELECT * FROM jobs WHERE provider = :provider AND type = 'TRANSCRIBE' AND state IN ('QUEUED','FAILED')")
  suspend fun movableTranscriptions(provider: String): List<JobEntity>

  @Query("UPDATE jobs SET provider = :to, model = NULL, phase = NULL, updatedAt = :now WHERE id = :id AND provider = :from AND type = 'TRANSCRIBE' AND state IN ('QUEUED','FAILED') AND optionsJson IS :options")
  suspend fun moveTranscription(id: String, from: String, to: String, options: String?, now: Long): Int

  /**
   * Il lavoro parte: da `QUEUED` a [state], con un tentativo in piu'. La condizione e' il punto: un
   * «Annulla» arrivato un attimo prima l'ha gia' tolto dalla fila, e il numero di righe dice al
   * worker se il lavoro e' ancora suo.
   */
  @Query(
    "UPDATE jobs SET state = :state, model = :model, attempts = attempts + 1, phase = NULL, errorCode = NULL, " +
      "errorMessage = NULL, updatedAt = :now WHERE id = :id AND state = 'QUEUED' AND provider = :expectedProvider",
  )
  suspend fun start(id: String, state: JobState, model: String?, now: Long, expectedProvider: String): Int

  /** Pre-start metadata can suspend. Acquire only the exact pinned dispatch identity. */
  @Query(
    "UPDATE jobs SET state = :state, model = :model, attempts = attempts + 1, phase = NULL, errorCode = NULL, " +
      "errorMessage = NULL, updatedAt = :now WHERE id = :id AND state = 'QUEUED' AND provider = :expectedProvider " +
      "AND model IS :expectedModel AND optionsJson IS :expectedOptions AND attempts = :expectedAttempts",
  )
  suspend fun startOwned(id: String, state: JobState, model: String?, now: Long, expectedProvider: String,
    expectedModel: String?, expectedOptions: String?, expectedAttempts: Int): Int

  /** Finito bene: solo le colonne dell'esito, senza riscrivere la riga con una copia vecchia. */
  @Query(
    "UPDATE jobs SET state = 'DONE', progress = 1, phase = NULL, errorCode = NULL, errorMessage = NULL, " +
      "finishedAt = :now, updatedAt = :now WHERE id = :id AND state IN ('QUEUED','PREPARING','UPLOADING','TRANSCRIBING','STITCHING')",
  )
  suspend fun markDone(id: String, now: Long): Int

  /**
   * Fallito: solo le colonne dell'esito, e mai sopra un «Annulla» o un lavoro gia' chiuso. La copia
   * che il worker teneva in mano riportava indietro tentativi e modello, e sovrascriveva la
   * richiesta di annullare arrivata mentre il lavoro cadeva.
   */
  @Query(
    "UPDATE jobs SET state = 'FAILED', errorCode = :code, errorMessage = :message, phase = NULL, " +
      "finishedAt = :now, updatedAt = :now WHERE id = :id AND provider = :expectedProvider " +
      "AND model IS :expectedModel AND optionsJson IS :expectedOptions AND attempts = :expectedAttempts " +
      "AND ((:expectedQueued AND state = 'QUEUED') OR (NOT :expectedQueued AND state IN ('PREPARING','UPLOADING','TRANSCRIBING','STITCHING')))",
  )
  suspend fun fail(id: String, code: String, message: String?, now: Long, expectedProvider: String,
    expectedModel: String?, expectedOptions: String?, expectedAttempts: Int, expectedQueued: Boolean): Int

  /** Retry/privacy disposition has the same ownership fence as failure, including cancellation. */
  @Query(
    "UPDATE jobs SET state = CASE WHEN state = 'CANCEL_REQUESTED' THEN 'CANCELLED' ELSE 'QUEUED' END, " +
      "phase = CASE WHEN state = 'CANCEL_REQUESTED' THEN NULL ELSE :phase END, progress = 0, errorCode = NULL, errorMessage = NULL, " +
      "finishedAt = CASE WHEN state = 'CANCEL_REQUESTED' THEN :now ELSE NULL END, updatedAt = :now, optionsJson = :nextOptions " +
      "WHERE id = :id AND provider = :expectedProvider AND model IS :expectedModel AND optionsJson IS :expectedOptions " +
      "AND attempts = :expectedAttempts AND ((:expectedQueued AND state IN ('QUEUED','CANCEL_REQUESTED')) OR " +
      "(NOT :expectedQueued AND state IN ('PREPARING','UPLOADING','TRANSCRIBING','STITCHING','CANCEL_REQUESTED')))",
  )
  suspend fun requeueOwned(id: String, phase: String?, now: Long, expectedProvider: String,
    expectedModel: String?, expectedOptions: String?, expectedAttempts: Int, expectedQueued: Boolean, nextOptions: String?): Int

  @Query(
    "UPDATE jobs SET state = 'CANCELLED', phase = NULL, finishedAt = :now, updatedAt = :now WHERE id = :id " +
      "AND provider = :expectedProvider AND model IS :expectedModel AND optionsJson IS :expectedOptions AND attempts = :expectedAttempts " +
      "AND ((:expectedQueued AND state IN ('QUEUED','CANCEL_REQUESTED')) OR " +
      "(NOT :expectedQueued AND state IN ('PREPARING','UPLOADING','TRANSCRIBING','STITCHING','CANCEL_REQUESTED')))",
  )
  suspend fun cancelOwned(id: String, now: Long, expectedProvider: String, expectedModel: String?,
    expectedOptions: String?, expectedAttempts: Int, expectedQueued: Boolean): Int

  /** «Annulla» su un lavoro ancora in fila: si chiude subito. Il numero di righe dice se lo era. */
  @Query("UPDATE jobs SET state = 'CANCELLED', phase = NULL, finishedAt = :now, updatedAt = :now WHERE id = :id AND state = 'QUEUED'")
  suspend fun cancelIfQueued(id: String, now: Long): Int

  /** «Annulla» su un lavoro gia' partito: lo dice alla riga, e il worker che la guarda si ferma. */
  @Query(
    "UPDATE jobs SET state = 'CANCEL_REQUESTED', updatedAt = :now " +
      "WHERE id = :id AND state IN ('PREPARING','UPLOADING','TRANSCRIBING','STITCHING')",
  )
  suspend fun requestCancelIfRunning(id: String, now: Long): Int

  /** Atomic with running-to-queued transitions; terminal and missing jobs stay untouched. */
  @Query(
    "UPDATE jobs SET state = CASE WHEN state = 'QUEUED' THEN 'CANCELLED' ELSE 'CANCEL_REQUESTED' END, " +
      "phase = CASE WHEN state = 'QUEUED' THEN NULL ELSE phase END, " +
      "finishedAt = CASE WHEN state = 'QUEUED' THEN :now ELSE finishedAt END, updatedAt = :now " +
      "WHERE id = :id AND state IN ('QUEUED','PREPARING','UPLOADING','TRANSCRIBING','STITCHING')",
  )
  suspend fun requestCancel(id: String, now: Long): Int

  /** The watcher may already have exited while a result was being saved. */
  @Query("UPDATE jobs SET state = 'CANCELLED', phase = NULL, finishedAt = :now, updatedAt = :now WHERE id = :id AND state = 'CANCEL_REQUESTED'")
  suspend fun finishCancellation(id: String, now: Long): Int

  @Query("SELECT * FROM jobs WHERE state = 'FAILED'")
  suspend fun failed(): List<JobEntity>

  /**
   * Di nuovo in fila: «Riprova». I tentativi restano (una ripresa dai pezzi gia' su disco va
   * segnata tale nelle statistiche); le opzioni le decide chi chiama.
   */
  @Query(
    "UPDATE jobs SET state = 'QUEUED', model = CASE WHEN provider = :provider THEN model ELSE NULL END, provider = :provider, optionsJson = :optionsJson, errorCode = NULL, " +
      "errorMessage = NULL, phase = NULL, progress = 0, finishedAt = NULL, updatedAt = :now WHERE id = :id",
  )
  suspend fun retry(id: String, provider: String, optionsJson: String?, now: Long): Int

  /**
   * Le sessioni che hanno qui una trascrizione al lavoro adesso: partita e non ancora finita. Non
   * quelle in fila, e non un «annulla» chiesto: sono quelle che il segno «in trascrizione su» dice
   * agli altri dispositivi (vedi `TranscribingMarker`).
   */
  @Query("SELECT DISTINCT sessionId FROM jobs WHERE type = 'TRANSCRIBE' AND state IN ('PREPARING','UPLOADING','TRANSCRIBING','STITCHING') ORDER BY sessionId")
  fun observeRunningTranscriptions(): Flow<List<String>>

  @Query("SELECT DISTINCT sessionId FROM jobs WHERE type = 'TRANSCRIBE' AND state IN ('PREPARING','UPLOADING','TRANSCRIBING','STITCHING')")
  suspend fun runningTranscriptions(): List<String>

  @Upsert
  suspend fun upsert(job: JobEntity)

  @Update
  suspend fun update(job: JobEntity)

  @Query("UPDATE jobs SET state = :state, updatedAt = :updatedAt WHERE id = :id")
  suspend fun setState(id: String, state: JobState, updatedAt: Long)

  /**
   * I lavori rimasti «in corso» da un processo morto: tornano in fila. Chi stava aspettando di essere
   * annullato invece si chiude annullato — l'utente l'aveva chiesto, e rimetterlo in fila lo farebbe
   * ripartire. SQLite valuta ogni `CASE` sui valori di prima, quindi l'ordine delle colonne non conta.
   */
  @Query(
    "UPDATE jobs SET " +
      "state = CASE WHEN state = 'CANCEL_REQUESTED' THEN 'CANCELLED' ELSE 'QUEUED' END, " +
      "finishedAt = CASE WHEN state = 'CANCEL_REQUESTED' THEN :updatedAt ELSE finishedAt END, " +
      "phase = NULL, updatedAt = :updatedAt " +
      "WHERE state IN ('PREPARING','UPLOADING','TRANSCRIBING','STITCHING','CANCEL_REQUESTED')",
  )
  suspend fun requeueInterrupted(updatedAt: Long): Int

  /**
   * Il progresso di un lavoro, scritto senza toccare il resto della riga.
   *
   * Un `@Update` della riga intera, fatto ogni mezzo secondo con la copia che il worker tiene in
   * memoria, riscriveva `CANCEL_REQUESTED` con lo stato di prima: «Annulla» durava mezzo secondo.
   * Qui la condizione lo lascia stare, e il numero di righe toccate dice a chi scrive se il lavoro
   * e' ancora suo.
   */
  @Query(
    "UPDATE jobs SET state = :state, progress = :progress, phase = :phase, chunkTotal = :chunkTotal, " +
      "chunkDone = :chunkDone, updatedAt = :updatedAt WHERE id = :id AND state IN ('QUEUED','PREPARING','UPLOADING','TRANSCRIBING','STITCHING')",
  )
  suspend fun publishProgress(
    id: String,
    state: JobState,
    progress: Float,
    phase: String?,
    chunkTotal: Int,
    chunkDone: Int,
    updatedAt: Long,
  ): Int

  /** Requeue interrupted work, or atomically finish a cancellation after its watcher has exited. */
  @Query(
    "UPDATE jobs SET state = CASE WHEN state = 'CANCEL_REQUESTED' THEN 'CANCELLED' ELSE 'QUEUED' END, " +
      "phase = CASE WHEN state = 'CANCEL_REQUESTED' THEN NULL ELSE :phase END, progress = 0, errorCode = NULL, errorMessage = NULL, " +
      "finishedAt = CASE WHEN state = 'CANCEL_REQUESTED' THEN :updatedAt ELSE NULL END, updatedAt = :updatedAt " +
      "WHERE id = :id AND state IN ('QUEUED','PREPARING','UPLOADING','TRANSCRIBING','STITCHING','CANCEL_REQUESTED')",
  )
  suspend fun requeue(id: String, phase: String?, updatedAt: Long): Int

  /** Come [requeue], e intanto aggiorna le opzioni del lavoro (il conto delle volte che il computer e' sparito). */
  @Query(
    "UPDATE jobs SET state = CASE WHEN state = 'CANCEL_REQUESTED' THEN 'CANCELLED' ELSE 'QUEUED' END, " +
      "phase = CASE WHEN state = 'CANCEL_REQUESTED' THEN NULL ELSE :phase END, optionsJson = :optionsJson, progress = 0, errorCode = NULL, " +
      "errorMessage = NULL, finishedAt = CASE WHEN state = 'CANCEL_REQUESTED' THEN :updatedAt ELSE NULL END, updatedAt = :updatedAt " +
      "WHERE id = :id AND state IN ('QUEUED','PREPARING','UPLOADING','TRANSCRIBING','STITCHING','CANCEL_REQUESTED')",
  )
  suspend fun requeueWithOptions(id: String, phase: String?, optionsJson: String?, updatedAt: Long): Int

  /** Solo le opzioni: quello che un lavoro finito ha da dire dopo (le registrazioni tornate mute). */
  @Query("UPDATE jobs SET optionsJson = :optionsJson, updatedAt = :updatedAt WHERE id = :id")
  suspend fun setOptions(id: String, optionsJson: String?, updatedAt: Long): Int

  @Query("UPDATE jobs SET state = 'CANCELLED', phase = NULL, finishedAt = :now, updatedAt = :now WHERE id = :id")
  suspend fun markCancelled(id: String, now: Long)

  @Query("DELETE FROM jobs WHERE id = :id")
  suspend fun delete(id: String)

  @Query("DELETE FROM jobs WHERE state IN ('DONE','FAILED','CANCELLED')")
  suspend fun deleteTerminal()

  @Query("SELECT * FROM jobs")
  suspend fun all(): List<JobEntity>
}

@Dao
interface ExportPresetDao {
  @Query("SELECT * FROM export_presets ORDER BY isDefault DESC, lastUsedAt DESC")
  fun observeAll(): Flow<List<ExportPresetEntity>>

  @Query("SELECT * FROM export_presets ORDER BY isDefault DESC, lastUsedAt DESC")
  suspend fun all(): List<ExportPresetEntity>

  @Query("SELECT * FROM export_presets WHERE id = :id")
  suspend fun get(id: String): ExportPresetEntity?

  @Upsert
  suspend fun upsert(preset: ExportPresetEntity)

  @Query("UPDATE export_presets SET isDefault = 0")
  suspend fun clearDefault()

  @Query("DELETE FROM export_presets WHERE id = :id")
  suspend fun delete(id: String)
}

@Dao
interface SearchDao {
  @Query("SELECT noteId, snippet(notes_fts, '[', ']', '…', -1, 14) AS snippet FROM notes_fts WHERE notes_fts MATCH :query LIMIT :limit")
  suspend fun searchNotes(query: String, limit: Int): List<NoteHit>

  /** Search the text opening the session displays; retained alternative histories stay out. */
  @Query("""
    SELECT transcripts_fts.transcriptId, transcripts_fts.sessionId, transcripts_fts.noteId,
      snippet(transcripts_fts, '[', ']', '…', -1, 14) AS snippet
    FROM transcripts_fts JOIN sessions s ON s.id = transcripts_fts.sessionId
    WHERE transcripts_fts MATCH :query AND transcripts_fts.transcriptId = COALESCE(
      (SELECT selected.id FROM transcripts selected WHERE selected.id = s.activeTranscriptId AND selected.sessionId = s.id),
      (SELECT raw.id FROM transcripts raw WHERE raw.sessionId = s.id AND raw.kind = 'RAW' ORDER BY raw.createdAt DESC, raw.id DESC LIMIT 1)
    ) LIMIT :limit
  """)
  suspend fun searchTranscripts(query: String, limit: Int): List<TranscriptHit>

  @Query("DELETE FROM notes_fts")
  suspend fun clearNotesIndex()

  @Query("INSERT INTO notes_fts(noteId, title, body) SELECT id, title, body FROM notes")
  suspend fun fillNotesIndex()

  @Query("DELETE FROM transcripts_fts")
  suspend fun clearTranscriptsIndex()

  @Query("INSERT INTO transcripts_fts(transcriptId, sessionId, noteId, text) SELECT t.id, t.sessionId, s.noteId, t.text FROM transcripts t JOIN sessions s ON s.id = t.sessionId")
  suspend fun fillTranscriptsIndex()

  /** Ricostruisce tutto: dopo un ripristino, o dal tasto in Archiviazione. */
  @Transaction
  suspend fun rebuild() {
    clearNotesIndex()
    fillNotesIndex()
    clearTranscriptsIndex()
    fillTranscriptsIndex()
  }
}
