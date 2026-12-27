package dev.pampa.pampanotes.core.repo

import dev.pampa.pampanotes.core.db.NoteDao
import dev.pampa.pampanotes.core.db.NoteEntity
import dev.pampa.pampanotes.core.db.NoteRow
import dev.pampa.pampanotes.core.db.NoteTagDao
import dev.pampa.pampanotes.core.model.Ids
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.Flow

@Singleton
class NoteRepository @Inject constructor(
  private val notes: NoteDao,
  private val tags: NoteTagDao,
  private val storage: StorageRepository,
) {
  fun observeRows(folderId: String): Flow<List<NoteRow>> = notes.observeRows(folderId)
  fun observePersonalRows(): Flow<List<NoteRow>> = notes.observePersonalRows()
  fun observeRecent(limit: Int = 8): Flow<List<NoteRow>> = notes.observeRecent(limit)
  fun observe(id: String): Flow<NoteEntity?> = notes.observe(id)
  fun observeCount(): Flow<Int> = notes.observeCount()
  fun observeTags(noteId: String): Flow<List<String>> = tags.observe(noteId)
  fun observeAllTags(): Flow<List<String>> = tags.observeAllTags()

  suspend fun get(id: String): NoteEntity? = notes.get(id)
  suspend fun byFolder(folderId: String): List<NoteEntity> = notes.byFolder(folderId)
  suspend fun all(): List<NoteEntity> = notes.all()
  suspend fun getAll(ids: List<String>): List<NoteEntity> = if (ids.isEmpty()) emptyList() else notes.getAll(ids)
  suspend fun tags(noteId: String): List<String> = tags.tags(noteId)
  suspend fun searchByTitle(query: String, limit: Int = 20): List<NoteEntity> = notes.byTitle(query, limit)

  /** [untitled] e' il titolo di una nota senza titolo nella lingua di chi chiama: il modulo core non ha stringhe. */
  suspend fun create(folderId: String, title: String, body: String = "", language: String? = null, untitled: String = "Senza titolo"): NoteEntity {
    val now = System.currentTimeMillis()
    val note = NoteEntity(
      id = Ids.newId(),
      folderId = folderId,
      title = title.trim().ifEmpty { untitled },
      body = body,
      language = language,
      createdAt = now,
      updatedAt = now,
    )
    notes.upsert(note)
    return note
  }

  /**
   * La prima scrittura di una nota nata come bozza nell'editor («+» in una cartella): la riga nasce adesso,
   * con l'id che l'editor aveva gia' in mano, e solo se ancora non c'e'. Una nota vuota non entra mai nel
   * database ne' nel sync: l'editor chiama questo solo quando c'e' qualcosa di scritto.
   *
   * @return la nota creata, o null se una nota con quell'id c'era gia'.
   */
  suspend fun createDraft(
    id: String,
    folderId: String,
    title: String,
    body: String,
    untitled: String = "Senza titolo",
  ): NoteEntity? = notes.inTransaction {
    if (notes.get(id) != null) return@inTransaction null
    val now = System.currentTimeMillis()
    val note = NoteEntity(
      id = id,
      folderId = folderId,
      title = title.trim().ifEmpty { untitled },
      body = body,
      createdAt = now,
      updatedAt = now,
    )
    notes.upsert(note)
    note
  }

  suspend fun setTitle(id: String, title: String) =
    notes.updateTitle(id, title.trim().ifEmpty { "Senza titolo" }, System.currentTimeMillis())

  suspend fun setBody(id: String, body: String) = notes.updateBody(id, body, System.currentTimeMillis())

  /**
   * Salva quello che l'editor ha in mano, senza schiacciare quello che e' arrivato nel frattempo.
   *
   * [baseBody] e' il corpo su cui l'editor ha cominciato a scrivere (o l'ultimo che ha salvato).
   * Se nel database adesso c'e' altro — un giro di sync, un `.sdocx` aggiornato mentre si scriveva —
   * le due versioni sono cambiate tutte e due. Si fa come il sync: vince la piu' recente, che e'
   * quella che si sta scrivendo adesso, e l'altra diventa una nota «(conflitto — altrove, data)»
   * nella stessa cartella. Il testo di qualcuno non si perde mai, e l'editor non si vede cambiare
   * le parole sotto le dita.
   *
   * Il titolo si scrive solo se l'editor l'ha cambiato ([title] non null): chi ha aperto la nota e
   * scrive nel corpo non deve riportare indietro un titolo rinominato altrove mentre scriveva.
   *
   * Lettura, confronto e scritture stanno in una transazione: un giro di sync che applica una
   * versione nuova fra la lettura e la scrittura verrebbe sovrascritto senza passare dal confronto.
   *
   * @param title il titolo nuovo, o null se l'editor non l'ha toccato
   * @param body il corpo nuovo, o null se l'editor ha cambiato solo il titolo
   * @param conflictId l'id da assegnare all'eventuale copia di conflitto (pre-registrato su disco
   *   prima della transazione cosi' una morte del processo non lascia copie orfane)
   * @param expectedTitle per un titolo ricavato dalla prima riga (non scritto da qualcuno): si scrive solo se
   *   il titolo nel database e' ancora questo. Una rinomina arrivata nel frattempo — dal sync, da un'altra
   *   pagina — vince, e il titolo resta il suo. Null per un titolo scritto a mano, che si scrive comunque.
   * @return la nota di conflitto, se e' nata
   */
  suspend fun saveEdit(
    id: String,
    title: String?,
    body: String?,
    baseBody: String,
    conflictId: String = Ids.newId(),
    expectedTitle: String? = null,
  ): NoteEntity? = notes.inTransaction {
    val current = notes.get(id) ?: return@inTransaction null
    val now = System.currentTimeMillis()
    var conflict: NoteEntity? = null
    if (body != null && current.body != baseBody && current.body != body) {
      val stamp = java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale.getDefault()).format(java.util.Date(now))
      conflict = current.copy(
        id = conflictId,
        title = "${current.title} (conflitto — altrove, $stamp)",
        pinned = false,
        createdAt = now,
        updatedAt = now,
      )
      notes.upsert(conflict)
    }
    val cleanTitle = title?.trim()?.ifEmpty { current.title } ?: current.title
    val titleAllowed = expectedTitle == null || current.title == expectedTitle
    if (titleAllowed && cleanTitle != current.title) notes.updateTitle(id, cleanTitle, now)
    if (body != null && body != current.body) notes.updateBody(id, body, now)
    conflict
  }

  /**
   * Identita' di una copia di conflitto al momento in cui e' stata mostrata all'utente.
   * Serve a verificare nella transazione di risoluzione che la copia non sia cambiata nel frattempo.
   */
  data class NoteRevisionSnapshot(
    val id: String,
    val body: String,
    val updatedAt: Long,
  )

  /** Esito di [resolveConflict]. */
  sealed class ConflictResolutionResult {
    /** Risoluzione commessa in un'unica transazione. */
    data class Applied(
      val title: String,
      val body: String,
      val updatedAt: Long,
    ) : ConflictResolutionResult()

    /**
     * Nel frattempo la nota principale o una copia di conflitto e' cambiata (es. per un giro di sync):
     * la scelta vecchia non e' stata applicata e il chiamante deve mostrare le revisioni aggiornate.
     */
    data class Stale(
      val latestNote: NoteEntity?,
      val latestCopies: List<NoteEntity>,
      val newConflict: NoteEntity?,
    ) : ConflictResolutionResult()
  }

  /**
   * Risolve un conflitto di modifica in un'unica transazione SQLite, controllando che ne' la nota
   * principale ne' le copie mostrate nel foglio siano cambiate nel frattempo.
   *
   * - Se la nota principale e' cambiata altrove mentre l'editor aveva testo non salvato ([draftBody]),
   *   la versione arrivata nel frattempo viene messa al sicuro in una copia di conflitto aggiuntiva
   *   (come fa [saveEdit]) e ritorna [ConflictResolutionResult.Stale] senza eliminare nulla.
   * - Se e' cambiata la nota principale senza modifiche locali non salvate, o se una copia di conflitto
   *   e' cambiata o sparita, ritorna [ConflictResolutionResult.Stale] senza scrivere ne' cancellare.
   * - Se tutte le revisioni corrispondono, applica l'eventuale titolo modificato ([draftTitle]),
   *   aggiorna il corpo secondo [keepIds] ed elimina in transazione le sole copie scartate (e la copia
   *   promossa a nota principale quando non si tiene la versione attuale).
   */
  suspend fun resolveConflict(
    noteId: String,
    expectedMainBody: String,
    draftTitle: String?,
    draftBody: String,
    expectedCopies: List<NoteRevisionSnapshot>,
    keepIds: Set<String>,
    extraConflictId: String = Ids.newId(),
  ): ConflictResolutionResult {
    lateinit var result: ConflictResolutionResult
    notes.inTransaction {
      val current = notes.get(noteId)
      if (current == null) {
        result = ConflictResolutionResult.Stale(null, emptyList(), null)
        return@inTransaction null
      }
      val livePairs = expectedCopies.map { it to notes.get(it.id) }
      val copyChanged = livePairs.any { (expected, live) ->
        live == null || live.body != expected.body || live.updatedAt != expected.updatedAt
      }
      val mainChanged = current.body != expectedMainBody
      val now = System.currentTimeMillis()

      if (mainChanged || copyChanged) {
        var extraConflict: NoteEntity? = null
        var latestMain = current
        if (mainChanged && draftBody != expectedMainBody && draftBody != current.body) {
          val stamp = java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale.getDefault()).format(java.util.Date(now))
          val forked = current.copy(
            id = extraConflictId,
            title = "${current.title} (conflitto — altrove, $stamp)",
            pinned = false,
            createdAt = now,
            updatedAt = now,
          )
          notes.upsert(forked)
          val cleanTitle = draftTitle?.trim()?.ifEmpty { current.title } ?: current.title
          if (cleanTitle != current.title) notes.updateTitle(noteId, cleanTitle, now)
          notes.updateBody(noteId, draftBody, now)
          extraConflict = forked
          latestMain = current.copy(title = cleanTitle, body = draftBody, updatedAt = now)
        }
        val latestCopies = livePairs.mapNotNull { it.second } + listOfNotNull(extraConflict)
        result = ConflictResolutionResult.Stale(
          latestNote = latestMain,
          latestCopies = latestCopies,
          newConflict = extraConflict,
        )
        return@inTransaction null
      }

      val cleanTitle = draftTitle?.trim()?.ifEmpty { current.title } ?: current.title
      if (cleanTitle != current.title) notes.updateTitle(noteId, cleanTitle, now)

      val keepCurrent = noteId in keepIds
      val finalBody = if (keepCurrent) {
        if (draftBody != current.body) notes.updateBody(noteId, draftBody, now)
        expectedCopies.filter { it.id !in keepIds }.forEach { notes.delete(it.id) }
        draftBody
      } else {
        val promoted = livePairs.firstOrNull { (expected, _) -> expected.id in keepIds }?.second
        if (promoted == null) {
          result = ConflictResolutionResult.Stale(current, livePairs.mapNotNull { it.second }, null)
          return@inTransaction null
        }
        if (promoted.body != current.body) notes.updateBody(noteId, promoted.body, now)
        expectedCopies
          .filter { it.id == promoted.id || it.id !in keepIds }
          .forEach { notes.delete(it.id) }
        promoted.body
      }

      result = ConflictResolutionResult.Applied(title = cleanTitle, body = finalBody, updatedAt = now)
      null
    }
    if (result is ConflictResolutionResult.Applied) {
      storage.sweepOrphans()
    }
    return result
  }

  /** Aggiunge testo in fondo alla nota, separato da una riga vuota: quello che fa ogni import. */
  suspend fun appendBody(id: String, text: String) {
    val note = notes.get(id) ?: return
    val merged = if (note.body.isBlank()) text.trim() else note.body.trimEnd() + "\n\n" + text.trim()
    notes.updateBody(id, merged, System.currentTimeMillis())
  }

  suspend fun move(id: String, folderId: String) = notes.move(id, folderId, System.currentTimeMillis())

  suspend fun setPinned(id: String, pinned: Boolean) = notes.setPinned(id, pinned, System.currentTimeMillis())

  suspend fun setTags(id: String, values: List<String>) {
    tags.replace(id, values.map { it.trim().lowercase() }.filter { it.isNotEmpty() }.distinct())
    notes.touch(id, System.currentTimeMillis())
  }

  suspend fun touch(id: String) = notes.touch(id, System.currentTimeMillis())

  /**
   * Cancella la nota e, subito dopo, i file che erano solo suoi.
   *
   * Le righe se ne vanno in cascata dal database; i file no, e restare senza padrone e' il modo in
   * cui una cartella di audio diventa il doppio dello spazio che l'app dice di occupare.
   */
  suspend fun delete(id: String) {
    val cited = storage.citedFiles()
    notes.delete(id)
    storage.sweepOrphans(cited)
  }
}
