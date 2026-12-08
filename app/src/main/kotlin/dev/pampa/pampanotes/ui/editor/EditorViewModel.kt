package dev.pampa.pampanotes.ui.editor

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.antigravity.fluidengine.revisions.FluidVersionDecision
import dev.pampa.pampanotes.core.db.NoteEntity
import dev.pampa.pampanotes.core.model.Ids
import dev.pampa.pampanotes.core.repo.NoteRepository
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Una copia di conflitto nata mentre si scriveva (o ricaricata dopo «Decidi dopo»), con il proprio
 * token di revisione per `FluidVersionChoiceSheet` (`engine-revisions`).
 */
data class EditorConflict(
  val conflictNoteId: String,
  val title: String,
  val otherBody: String,
  val otherUpdatedAt: Long,
  val currentUpdatedAt: Long,
  val revisionToken: String = noteRevisionToken(conflictNoteId, otherUpdatedAt, otherBody),
) {
  /** Nome dispositivo/autore estratto da «Titolo (conflitto — Nome, 12/03 10:00)», se presente. */
  val sourceLabel: String?
    get() {
      val marker = "(conflitto — "
      val start = title.lastIndexOf(marker)
      if (start < 0) return null
      val after = title.substring(start + marker.length)
      val comma = after.indexOf(',')
      val raw = (if (comma >= 0) after.substring(0, comma) else after.substringBefore(')')).trim()
      return raw.takeIf { it.isNotBlank() && !it.equals("altrove", ignoreCase = true) }
    }
}

data class EditorUiState(
  val noteId: String = "",
  val title: String = "",
  val body: String = "",
  val updatedAt: Long = 0L,
  /** Token di revisione della versione attuale mostrata nell'editor. */
  val currentRevisionToken: String = "",
  val saving: Boolean = false,
  val loaded: Boolean = false,
  /** Mentre si scriveva e' arrivata un'altra versione: e' finita in una nota «(conflitto)». */
  val conflictTitle: String? = null,
  /** Le copie di conflitto ancora da risolvere con `FluidVersionChoiceSheet`. */
  val conflicts: List<EditorConflict> = emptyList(),
)

/** Token deterministico che cambia se cambia id, timestamp o contenuto della nota. */
internal fun noteRevisionToken(id: String, updatedAt: Long, body: String): String {
  val digest = MessageDigest.getInstance("SHA-256").digest(body.toByteArray(Charsets.UTF_8))
  val shortHash = buildString(16) {
    for (i in 0 until 8) append("%02x".format(digest[i]))
  }
  return "$id|$updatedAt|$shortHash"
}

/**
 * Il titolo di una nota nata come bozza (A2 · «+» in una cartella apre subito l'editor, senza chiedere il titolo).
 *
 * Solo per la bozza e finche' nessuno gliene da' uno: la prima riga non vuota del corpo, senza i segni del Markdown
 * (`#`, `-`, `*`, `>`, `1.`) e tagliata a una parola intera. Una nota che c'era gia' e si chiama «Senza titolo»
 * resta com'e': il titolo lo cambia chi lo scrive (vedi [EditorViewModel]).
 */
object EditorTitles {
  /** I titoli di serie, in tutte le lingue dell'app (quelli di `note_untitled` e di `NoteRepository.create`). */
  val PLACEHOLDERS: Set<String> = setOf("senza titolo", "untitled")

  const val MAX_CHARS = 60

  fun isPlaceholder(title: String): Boolean {
    val clean = title.trim()
    return clean.isEmpty() || clean.lowercase() in PLACEHOLDERS
  }

  fun fromBody(body: String): String? {
    val line = body.lineSequence()
      .map { it.trim() }
      .map { it.replace(Regex("""^(#{1,6}\s+|[-*+>]\s+|\d+[.)]\s+|\[[ xX]]\s+)+"""), "").trim() }
      .firstOrNull { it.isNotEmpty() && !isPlaceholder(it) }
      ?: return null
    if (line.length <= MAX_CHARS) return line
    val cut = line.take(MAX_CHARS).substringBeforeLast(' ').ifBlank { line.take(MAX_CHARS) }
    return "$cut…"
  }
}

/**
 * L'editor scrive da solo, poco dopo che le dita si fermano.
 *
 * Un tasto "salva" che si puo' dimenticare, in un'app che raccoglie appunti, e' il modo piu' rapido
 * di perdere mezz'ora di lavoro. Il salvataggio automatico c'e' comunque, e il tasto in barra
 * resta perche' chiude anche la schermata.
 */
@HiltViewModel
class EditorViewModel @Inject constructor(
  savedStateHandle: SavedStateHandle,
  private val notes: NoteRepository,
  private val conflictLinks: NoteConflictLinks,
) : ViewModel() {

  private val noteId: String = savedStateHandle.get<String>("noteId").orEmpty()

  /**
   * A2 · La cartella di una nota **nuova** («+» in una cartella): la rotta porta un id gia' scelto e la cartella,
   * ma la nota non c'e' ancora. Nasce alla prima scrittura con qualcosa dentro ([persistDraft]); chi torna
   * indietro senza scrivere non lascia una nota vuota ne' nel database ne' nel sync.
   */
  private val draftFolderId: String? = savedStateHandle.get<String>("draftFolder")?.takeIf { it.isNotBlank() }

  /** La nota non c'e' ancora: e' una bozza di [draftFolderId]. */
  @Volatile private var isDraft = false

  /**
   * Il titolo segue la prima riga del corpo ([EditorTitles.fromBody]). Solo per una bozza, e finche' nessuno
   * scrive nel campo del titolo o la rinomina altrove: allora il titolo e' di chi l'ha scelto.
   */
  @Volatile private var autoTitle = false

  /** «Senza titolo» nella lingua dell'app, per una bozza senza niente da cui ricavare un titolo. */
  @Volatile private var untitledLabel = "Senza titolo"

  private val _uiState = MutableStateFlow(EditorUiState(noteId = noteId))
  val uiState: StateFlow<EditorUiState> = _uiState.asStateFlow()

  private var pendingSave: Job? = null

  /** Il corpo su cui si sta scrivendo: quello caricato, poi l'ultimo salvato. */
  private var baseBody: String = ""

  /**
   * Il titolo com'era all'apertura, poi l'ultimo salvato. Se quello a schermo e' ancora questo,
   * l'editor non l'ha toccato e non lo scrive: un titolo rinominato altrove mentre si scriveva nel
   * corpo resta quello nuovo.
   */
  private var baseTitle: String = ""

  /** Modifiche non ancora salvate, tracciate separatamente tra titolo e corpo. */
  @Volatile private var titleDirty = false
  @Volatile private var bodyDirty = false

  private val hasUnsavedChanges: Boolean get() = titleDirty || bodyDirty

  /** Il salvataggio col timer, la risoluzione conflitti e l'uscita non si pestano: uno alla volta. */
  private val writing = Mutex()

  init {
    viewModelScope.launch {
      val note = notes.get(noteId)
      if (note == null && draftFolderId != null) {
        isDraft = true
        autoTitle = true
      }
      baseBody = note?.body.orEmpty()
      baseTitle = note?.title.orEmpty()
      val updatedAt = note?.updatedAt ?: System.currentTimeMillis()
      val loadedConflicts = loadPersistedConflicts(updatedAt)
      _uiState.value = EditorUiState(
        noteId = noteId,
        title = baseTitle,
        body = baseBody,
        updatedAt = updatedAt,
        currentRevisionToken = noteRevisionToken(noteId, updatedAt, baseBody),
        loaded = true,
        conflictTitle = loadedConflicts.lastOrNull()?.title,
        conflicts = loadedConflicts,
      )
    }
  }

  fun setTitle(value: String) {
    val shown = _uiState.value.title
    _uiState.update { it.copy(title = value) }
    // Chi scrive nel campo del titolo l'ha scelto: da qui non segue piu' la prima riga.
    if (value != shown) autoTitle = false
    titleDirty = value != baseTitle
    scheduleSave()
  }

  /** A2 · «Senza titolo» nella lingua dell'app, per la bozza che nasce senza niente da cui ricavare un titolo. */
  fun setUntitledLabel(label: String) {
    if (label.isNotBlank()) untitledLabel = label
  }

  fun setBody(value: String) {
    _uiState.update { current ->
      current.copy(
        body = value,
        currentRevisionToken = noteRevisionToken(noteId, current.updatedAt, value),
      )
    }
    bodyDirty = value != baseBody
    scheduleSave()
  }

  /**
   * Rilegge le copie di conflitto (e la nota principale se non sporca) prima di aprire il foglio,
   * cosi' il confronto mostra sempre le revisioni vive dal database.
   */
  fun refreshConflicts() {
    viewModelScope.launch {
      writing.withLock {
        val state = _uiState.value
        if (!state.loaded) return@withLock
        val beforeTitle = state.title
        val beforeBody = state.body
        val liveMain = notes.get(noteId)
        val liveUpdatedAt = liveMain?.updatedAt ?: state.updatedAt
        val freshConflicts = loadPersistedConflicts(liveUpdatedAt)
        // Rilegge `_uiState.value` DOPO le chiamate sospese per non sovrascrivere battiture arrivate nel frattempo.
        _uiState.update { live ->
          val canRefreshBody = !bodyDirty && live.body == beforeBody && liveMain != null
          val canRefreshTitle = !titleDirty && live.title == beforeTitle && liveMain != null
          val nextBody = if (canRefreshBody) {
            baseBody = liveMain.body
            liveMain.body
          } else {
            live.body
          }
          val nextTitle = if (canRefreshTitle) {
            baseTitle = liveMain.title
            liveMain.title
          } else {
            live.title
          }
          live.copy(
            title = nextTitle,
            body = nextBody,
            updatedAt = liveUpdatedAt,
            currentRevisionToken = noteRevisionToken(noteId, liveUpdatedAt, nextBody),
            conflictTitle = freshConflicts.lastOrNull()?.title,
            conflicts = freshConflicts,
          )
        }
      }
    }
  }

  /**
   * Applica la scelta del foglio `FluidVersionChoiceSheet` (`engine-revisions`) in un'unica
   * transazione SQLite, verificando i token di revisione sia della nota principale sia di tutte le
   * copie mostrate.
   *
   * - Se una revisione e' cambiata nel frattempo (es. per il sync), non sovrascrive e non elimina
   *   nulla: aggiorna lo stato con le revisioni nuove cosi' il foglio mostra «E' arrivata una
   *   versione nuova».
   * - Preserva sempre eventuali modifiche al titolo anche scegliendo «Tieni l'altra versione», e
   *   preserva quanto digitato mentre il salvataggio era sospeso.
   */
  fun resolveConflict(decision: FluidVersionDecision, onResolved: () -> Unit = {}) {
    pendingSave?.cancel()
    pendingSave = null
    viewModelScope.launch {
      val resolved = withContext(NonCancellable) { applyResolution(decision) }
      if (resolved) onResolved()
    }
  }

  private suspend fun applyResolution(decision: FluidVersionDecision): Boolean = writing.withLock {
    val state = _uiState.value
    if (!state.loaded) {
      _uiState.update { it.copy(saving = false) }
      return@withLock false
    }
    val activeConflicts = state.conflicts
    if (activeConflicts.isEmpty()) {
      _uiState.update { it.copy(saving = false) }
      return@withLock true
    }

    val currentToken = state.currentRevisionToken.ifEmpty { noteRevisionToken(noteId, state.updatedAt, state.body) }
    val tokenToNoteId = LinkedHashMap<String, String>(activeConflicts.size + 1).apply {
      put(currentToken, noteId)
      activeConflicts.forEach { put(it.revisionToken, it.conflictNoteId) }
    }
    val expectedShown = tokenToNoteId.keys.toList()
    if (decision.shown != expectedShown) {
      _uiState.update { it.copy(saving = false) }
      if (hasUnsavedChanges) scheduleSave()
      return@withLock false
    }

    val keepNoteIds = decision.keep.mapNotNull { tokenToNoteId[it] }.toSet()
    if (keepNoteIds.isEmpty()) {
      _uiState.update { it.copy(saving = false) }
      if (hasUnsavedChanges) scheduleSave()
      return@withLock false
    }

    val sentTitle = state.title
    val sentBody = state.body
    val sentTitleDirty = titleDirty
    val sentBodyDirty = bodyDirty
    val keepCurrent = noteId in keepNoteIds
    // Write-ahead: registra e protegge l'id dell'eventuale copia aggiuntiva PRIMA della transazione Room.
    val candidateExtraConflictId = Ids.newId()
    inFlightConflictIds.add(candidateExtraConflictId)

    try {
      conflictLinks.add(noteId, candidateExtraConflictId)
      val outcome = notes.resolveConflict(
        noteId = noteId,
        expectedMainBody = baseBody,
        draftTitle = sentTitle.takeIf { sentTitleDirty && it != baseTitle },
        draftBody = sentBody,
        expectedCopies = activeConflicts.map {
          NoteRepository.NoteRevisionSnapshot(
            id = it.conflictNoteId,
            body = it.otherBody,
            updatedAt = it.otherUpdatedAt,
          )
        },
        keepIds = keepNoteIds,
        extraConflictId = candidateExtraConflictId,
      )

      when (outcome) {
        is NoteRepository.ConflictResolutionResult.Applied -> {
          conflictLinks.remove(noteId, activeConflicts.map { it.conflictNoteId } + candidateExtraConflictId)
          baseTitle = outcome.title
          baseBody = outcome.body

          val live = _uiState.value
          val titleEditedDuringCall = live.title != sentTitle
          val bodyEditedDuringCall = live.body != sentBody
          val nextTitle = if (titleEditedDuringCall) live.title else outcome.title
          val nextBody = if (keepCurrent && bodyEditedDuringCall) live.body else outcome.body
          titleDirty = nextTitle != baseTitle
          bodyDirty = nextBody != baseBody

          _uiState.update {
            it.copy(
              title = nextTitle,
              body = nextBody,
              updatedAt = outcome.updatedAt,
              currentRevisionToken = noteRevisionToken(noteId, outcome.updatedAt, nextBody),
              saving = false,
              conflictTitle = null,
              conflicts = emptyList(),
            )
          }
          if (hasUnsavedChanges) scheduleSave()
          true
        }

        is NoteRepository.ConflictResolutionResult.Stale -> {
          val latestMain = outcome.latestNote
          val extraConflict = outcome.newConflict
          val latestUpdatedAt = latestMain?.updatedAt ?: state.updatedAt
          if (extraConflict != null) {
            baseBody = latestMain?.body ?: sentBody
            baseTitle = latestMain?.title ?: baseTitle
            bodyDirty = _uiState.value.body != baseBody
            titleDirty = _uiState.value.title != baseTitle
          } else if (latestMain != null) {
            if (!sentBodyDirty && _uiState.value.body == sentBody) {
              baseBody = latestMain.body
            }
            if (!sentTitleDirty && _uiState.value.title == sentTitle) {
              baseTitle = latestMain.title
            }
          }
          val freshConflicts = outcome.latestCopies.map { it.toEditorConflict(latestUpdatedAt) }
          conflictLinks.replace(noteId, freshConflicts.map { it.conflictNoteId })

          val live = _uiState.value
          val nextBody = if (extraConflict == null && !sentBodyDirty && live.body == sentBody && latestMain != null) {
            latestMain.body
          } else {
            live.body
          }
          val nextTitle = if (extraConflict == null && !sentTitleDirty && live.title == sentTitle && latestMain != null) {
            latestMain.title
          } else {
            live.title
          }

          _uiState.update {
            it.copy(
              title = nextTitle,
              body = nextBody,
              updatedAt = latestUpdatedAt,
              currentRevisionToken = noteRevisionToken(noteId, latestUpdatedAt, nextBody),
              saving = false,
              conflictTitle = freshConflicts.lastOrNull()?.title,
              conflicts = freshConflicts,
            )
          }
          if (hasUnsavedChanges) scheduleSave()
          freshConflicts.isEmpty()
        }
      }
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      _uiState.update { it.copy(saving = false) }
      if (hasUnsavedChanges) scheduleSave()
      false
    } finally {
      inFlightConflictIds.remove(candidateExtraConflictId)
    }
  }

  /**
   * Salva adesso: all'uscita dalla schermata, dove aspettare il timer sarebbe una scommessa.
   *
   * In [NonCancellable]: il tasto indietro toglie la schermata, e poco dopo la navigazione smonta il
   * ViewModel e annulla il suo scope. Una scrittura avviata e annullata a meta' e' l'ultima frase
   * persa, che e' proprio quella che si e' appena scritta.
   */
  fun saveNow() {
    pendingSave?.cancel()
    pendingSave = null
    viewModelScope.launch { withContext(NonCancellable) { persist() } }
  }

  /**
   * Il ViewModel se ne va senza che nessuno abbia premuto indietro — sul tablet, scegliere un'altra
   * materia dalla barra laterale chiude il dettaglio — con dentro un salvataggio col timer ancora da
   * fare. Il suo scope e' gia' annullato: si salva in uno che resta.
   */
  override fun onCleared() {
    if (hasUnsavedChanges && _uiState.value.loaded) flushScope.launch { persist() }
    super.onCleared()
  }

  private fun scheduleSave() {
    pendingSave?.cancel()
    pendingSave = viewModelScope.launch {
      _uiState.update { it.copy(saving = true) }
      delay(SAVE_DELAY_MS)
      withContext(NonCancellable) { persist() }
    }
  }

  private suspend fun persist() = writing.withLock {
    if (!_uiState.value.loaded || !hasUnsavedChanges) {
      _uiState.update { it.copy(saving = false) }
      return@withLock
    }
    if (isDraft) {
      val alreadyExisted = persistDraft()
      if (!alreadyExisted) return@withLock
    }
    val state = _uiState.value
    val sentTitle = state.title
    val sentBody = state.body
    val saveBody = sentBody.takeIf { bodyDirty && it != baseBody }
    // Una bozza («+» in una cartella) prende il titolo dalla prima riga scritta finche' nessuno gliene da' uno.
    // Mai una nota che c'era gia', anche se si chiama «Senza titolo».
    val derivedTitle = if (autoTitle && saveBody != null) EditorTitles.fromBody(sentBody)?.takeIf { it != baseTitle } else null
    val saveTitle = derivedTitle ?: sentTitle.takeIf { titleDirty && it != baseTitle }
    if (saveTitle == null && saveBody == null) {
      titleDirty = false
      bodyDirty = false
      _uiState.update { it.copy(saving = false) }
      return@withLock
    }
    titleDirty = false
    bodyDirty = false
    // Write-ahead: se il corpo sta per essere salvato, registra l'id dell'eventuale copia di
    // conflitto su disco PRIMA del commit Room e proteggilo da eventuali riaperture concorrenti.
    val candidateConflictId = if (saveBody != null) Ids.newId() else null
    if (candidateConflictId != null) inFlightConflictIds.add(candidateConflictId)
    val saved = try {
      runCatching {
        if (candidateConflictId != null) conflictLinks.add(noteId, candidateConflictId)
        notes.saveEdit(
          id = noteId,
          title = saveTitle,
          body = saveBody,
          baseBody = baseBody,
          conflictId = candidateConflictId ?: Ids.newId(),
          // Il titolo ricavato si scrive solo sopra quello che l'editor sapeva: una rinomina altrove vince.
          expectedTitle = if (derivedTitle != null) baseTitle else null,
        )
      }
    } finally {
      if (candidateConflictId != null) inFlightConflictIds.remove(candidateConflictId)
    }
    val now = System.currentTimeMillis()
    if (saved.isSuccess) {
      if (saveBody != null) baseBody = sentBody
      if (derivedTitle != null) {
        // Il titolo nel database dice se la scrittura e' passata o se qualcuno l'ha rinominata nel frattempo.
        val stored = runCatching { notes.get(noteId)?.title }.getOrNull() ?: derivedTitle
        if (stored != derivedTitle) autoTitle = false
        baseTitle = stored
        // Il campo del titolo mostra quello che vale, se nel frattempo nessuno ci ha scritto.
        _uiState.update { live -> if (live.title == sentTitle) live.copy(title = stored) else live }
      } else if (saveTitle != null) {
        baseTitle = sentTitle.trim().ifEmpty { baseTitle }
      }
      // Preserva eventuali battiture arrivate mentre `saveEdit` era sospeso.
      val live = _uiState.value
      if (live.title != sentTitle && live.title != baseTitle) titleDirty = live.title != baseTitle
      if (live.body != sentBody) bodyDirty = live.body != baseBody
    } else {
      titleDirty = _uiState.value.title != baseTitle
      bodyDirty = _uiState.value.body != baseBody
    }
    val conflict = saved.getOrNull()
    if (saved.isSuccess) {
      if (conflict == null) {
        if (candidateConflictId != null) {
          runCatching { conflictLinks.remove(noteId, listOf(candidateConflictId)) }
        }
      } else {
        // Riconferma sempre il legame dopo il commit (idempotente) nel caso una riapertura avesse riscritto le prefs.
        if (candidateConflictId != null && conflict.id != candidateConflictId) {
          runCatching { conflictLinks.remove(noteId, listOf(candidateConflictId)) }
        }
        runCatching { conflictLinks.add(noteId, conflict.id) }
      }
    }
    _uiState.update { current ->
      val nextUpdatedAt = if (saved.isSuccess) now else current.updatedAt
      val nextConflicts = if (conflict != null) {
        val entry = conflict.toEditorConflict(nextUpdatedAt)
        current.conflicts.filterNot { it.conflictNoteId == entry.conflictNoteId } + entry
      } else {
        current.conflicts
      }
      current.copy(
        saving = false,
        updatedAt = nextUpdatedAt,
        currentRevisionToken = noteRevisionToken(noteId, nextUpdatedAt, current.body),
        conflictTitle = conflict?.title ?: current.conflictTitle,
        conflicts = nextConflicts,
      )
    }
    if (hasUnsavedChanges) scheduleSave()
  }

  /**
   * A2 · La prima scrittura di una bozza: la nota nasce solo se c'e' qualcosa di scritto. Il titolo e' quello
   * scritto nel campo, o la prima riga del corpo, o «Senza titolo». Chiamata con [writing] in mano.
   *
   * @return `true` se una nota con lo stesso `noteId` esisteva gia' (es. salvata da un altro pannello dopo
   *   una rotazione prima che questo editor caricasse): in quel caso `isDraft` si spegne, `baseBody` resta
   *   vuoto (cio' che questo editor ha davvero visto) e il chiamante prosegue subito in `saveEdit`, creando
   *   una copia di conflitto invece di sovrascrivere testo mai visto.
   */
  private suspend fun persistDraft(): Boolean {
    val folderId = draftFolderId
    val state = _uiState.value
    val sentTitle = state.title
    val sentBody = state.body
    if (folderId == null || (sentBody.isBlank() && sentTitle.isBlank())) {
      // Niente di scritto (o solo spazi): nessuna nota. La bozza resta una bozza.
      titleDirty = false
      bodyDirty = false
      _uiState.update { it.copy(saving = false) }
      return false
    }
    val typedTitle = sentTitle.trim().takeUnless { EditorTitles.isPlaceholder(it) }
    val title = typedTitle ?: EditorTitles.fromBody(sentBody) ?: untitledLabel
    val created = runCatching { notes.createDraft(id = noteId, folderId = folderId, title = title, body = sentBody, untitled = untitledLabel) }
    if (created.isFailure) {
      // La cartella sparita, il database occupato: resta da scrivere, ci si riprova alla prossima lettera.
      _uiState.update { it.copy(saving = false) }
      return false
    }
    isDraft = false
    val note = created.getOrNull()
    if (note == null) {
      // La nota e' nata altrove (es. pannello precedente su tablet o sync) prima della prima scrittura
      // di questo editor: NON adottare il corpo remoto come `baseBody`, altrimenti `saveEdit` lo
      // sovrascriverebbe senza creare una copia di conflitto.
      baseBody = ""
      baseTitle = ""
      autoTitle = false
      // Rilegge lo stato live: se l'utente ha digitato nel corpo mentre `createDraft` era sospeso,
      // `bodyDirty` non va azzerato sullo snapshot precedente alla sospensione.
      val live = _uiState.value
      val liveTypedTitle = live.title.trim().takeUnless { EditorTitles.isPlaceholder(it) }
      titleDirty = liveTypedTitle != null
      bodyDirty = live.body.isNotEmpty()
      return true
    }
    baseBody = note.body
    baseTitle = note.title
    if (typedTitle != null) autoTitle = false
    val now = note.updatedAt
    _uiState.update { live ->
      val nextTitle = if (autoTitle && live.title == sentTitle) baseTitle else live.title
      live.copy(
        title = nextTitle,
        saving = false,
        updatedAt = now,
        currentRevisionToken = noteRevisionToken(noteId, now, live.body),
      )
    }
    val live = _uiState.value
    titleDirty = live.title != baseTitle
    bodyDirty = live.body != baseBody
    if (hasUnsavedChanges) scheduleSave()
    return false
  }

  private suspend fun loadPersistedConflicts(currentUpdatedAt: Long): List<EditorConflict> {
    val ids = conflictLinks.get(noteId)
    if (ids.isEmpty()) return emptyList()
    val byId = notes.getAll(ids).associateBy { it.id }
    val live = ids.mapNotNull { byId[it] }
    // Non potare id write-ahead di un salvataggio ancora in corso nello stesso processo.
    val retainedIds = ids.filter { it in byId || it in inFlightConflictIds }
    if (retainedIds.size != ids.size) {
      runCatching { conflictLinks.replace(noteId, retainedIds) }
    }
    return live.map { it.toEditorConflict(currentUpdatedAt) }
  }

  private fun NoteEntity.toEditorConflict(currentUpdatedAt: Long): EditorConflict = EditorConflict(
    conflictNoteId = id,
    title = title,
    otherBody = body,
    otherUpdatedAt = updatedAt,
    currentUpdatedAt = currentUpdatedAt,
    revisionToken = noteRevisionToken(id, updatedAt, body),
  )

  private companion object {
    /** Abbastanza da non scrivere a ogni lettera, abbastanza poco da non perdere un pensiero. */
    const val SAVE_DELAY_MS = 700L

    /** Per l'ultimo salvataggio di un editor gia' smontato: vive quanto il processo. */
    val flushScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** Id write-ahead di copie di conflitto ancora in corso di scrittura su Room. */
    val inFlightConflictIds: MutableSet<String> = ConcurrentHashMap.newKeySet()
  }
}
