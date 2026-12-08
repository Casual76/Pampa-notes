package dev.pampa.pampanotes.ui.importing

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.pampa.pampanotes.core.db.FolderEntity
import dev.pampa.pampanotes.core.db.NoteEntity
import dev.pampa.pampanotes.core.db.SessionDao
import dev.pampa.pampanotes.core.db.SessionEntity
import dev.pampa.pampanotes.core.importing.AudioGrouping
import dev.pampa.pampanotes.core.importing.AudioPlacement
import dev.pampa.pampanotes.core.importing.ImportCandidate
import dev.pampa.pampanotes.core.importing.ImportCoordinator
import dev.pampa.pampanotes.core.importing.ImportFileKinds
import dev.pampa.pampanotes.core.importing.ImportFailure
import dev.pampa.pampanotes.core.importing.ImportDiagnostics
import dev.pampa.pampanotes.core.importing.ImportDiagnosticStage
import dev.pampa.pampanotes.core.importing.ImportOutcome
import dev.pampa.pampanotes.core.importing.SdocxUpdate
import dev.pampa.pampanotes.core.importing.PampaBundleImporter
import dev.pampa.pampanotes.core.importing.PampaBundleImportResult
import dev.pampa.pampanotes.core.importing.PampaBundleProgress
import dev.pampa.pampanotes.core.importing.PampaBundlePhase
import dev.pampa.pampanotes.core.importing.ImportTarget
import dev.pampa.pampanotes.core.model.Dates
import dev.pampa.pampanotes.core.repo.FolderRepository
import dev.pampa.pampanotes.core.repo.NoteRepository
import dev.pampa.pampanotes.core.repo.PersonalScope
import dev.pampa.pampanotes.core.settings.TranscriptionProviderId
import dev.pampa.pampanotes.security.RecordingsLockState
import dev.pampa.pampanotes.ui.common.FolderIcon
import dev.pampa.pampanotes.ui.sharein.ShareInSaver
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** I passi del wizard, nell'ordine in cui si attraversano. */
enum class ImportStep { INSPECTING, REVIEW, DESTINATION, AUDIO, RUNNING, DONE }

data class ImportUiState(
  val step: ImportStep = ImportStep.INSPECTING,
  val candidates: List<ImportCandidate> = emptyList(),
  val excluded: Set<String> = emptySet(),
  val folders: List<FolderEntity> = emptyList(),
  val folderPaths: Map<String, String> = emptyMap(),
  /** Le cartelle della sezione Registrazioni: l'elenco le mostra a parte, sotto le materie. */
  val personalFolderIds: Set<String> = emptySet(),
  /** Partiti dalla scheda Registrazioni ([ImportRequest.preferPersonal]): «Nuova cartella» e' di Registrazioni. */
  val preferPersonal: Boolean = false,
  val notesInFolder: List<NoteEntity> = emptyList(),
  val selectedFolderId: String? = null,
  val selectedNoteId: String? = null,
  val newNoteTitle: String = "",
  /** Nel percorso corto di Samsung Notes: aggiornare la nota che c'e' gia', invece di crearne una nuova. */
  val updateExisting: Boolean = true,
  val existingSessions: List<SessionEntity> = emptyList(),
  val appendToSessionId: String? = null,
  /**
   * Il giorno scelto a mano per la sessione nuova. Null: lo dicono le registrazioni
   * ([ImportCandidate.recordedOn]), una sessione per giorno — e' il default, perche' il giorno
   * dell'import e' quasi sempre il giorno sbagliato.
   */
  val sessionDate: String? = null,
  val progressLabel: String = "",
  val progress: Float = 0f,
  val outcome: ImportOutcome? = null,
  val bundleResult: PampaBundleImportResult? = null,
  /** Le note toccate dall'import, nell'ordine: piu' di una quando le registrazioni sono state divise. */
  val createdNotes: List<CreatedNote> = emptyList(),
  val error: String? = null,
  /** Un errore che l'app sa dire con le sue parole; [error] e' quello che arriva da sotto, cosi' com'e'. */
  @param:androidx.annotation.StringRes val errorRes: Int? = null,
  val errorDiagnostic: String? = null,
  /** Come dividere le registrazioni. Nasce entrando nel passo audio, e segue le esclusioni. */
  val grouping: AudioGrouping? = null,
  /** Vero quando la sezione «Registrazioni» e' protetta e attualmente bloccata: cartelle/note personali nascoste. */
  val hidePersonal: Boolean = false,
  /** Vero se il wizard era fissato su una nota/cartella personale ora protetta dal blocco Registrazioni. */
  val lockedPersonalTarget: Boolean = false,
) {
  val bundleCandidate: ImportCandidate? get() = candidates.singleOrNull()?.takeIf { it.bundle != null }
  val blocked: Boolean get() = candidates.any { it.inspectionError != null } ||
    (candidates.any { it.bundle != null } && (candidates.size != 1 || targetIsFixed))
  val included: List<ImportCandidate> get() = candidates.filterNot { it.id in excluded }

  /** Le materie, nell'ordine di sempre. */
  val schoolFolders: List<FolderEntity> get() = destinationFolders.filterNot { it.id in personalFolderIds }

  /** Le cartelle di Registrazioni: nascoste se la protezione della sezione e' bloccata. */
  val personalFolders: List<FolderEntity> get() =
    if (hidePersonal) emptyList() else destinationFolders.filter { it.id in personalFolderIds }

  /** Tutte le cartelle attualmente visibili nel selettore destinazione. */
  val visibleFolders: List<FolderEntity> get() = schoolFolders + personalFolders

  private val destinationFolders: List<FolderEntity> get() {
    val allowed = if (hidePersonal) folders.filterNot { it.id in personalFolderIds } else folders
    return bundleCandidate?.bundle?.let { preview ->
      allowed.filter { preview.canImportInto(it.id, folders, updateExisting) }
    } ?: allowed
  }

  internal fun withCompatibleBundleDestination(): ImportUiState {
    val preview = bundleCandidate?.bundle ?: return this
    val forbiddenPersonal = hidePersonal && selectedFolderId != null && selectedFolderId in personalFolderIds
    return if (!forbiddenPersonal && preview.canImportInto(selectedFolderId, folders, updateExisting)) {
      this
    } else {
      copy(selectedFolderId = null)
    }
  }

  /** Va in Registrazioni: le parole della scuola («lezione») li' non valgono. */
  val toPersonal: Boolean get() = selectedFolderId != null && selectedFolderId in personalFolderIds
  val hasAudio: Boolean get() = included.any { it.isAudio || (it.sdocx?.recordings?.isNotEmpty() == true) }

  /** Le registrazioni nell'ordine in cui [AudioImporter] le importa: per nome, come le numera un registratore. */
  val audioInOrder: List<ImportCandidate> get() = included.filter { it.isAudio }.sortedBy { it.displayName.lowercase() }

  /**
   * I giorni in cui le registrazioni sono state fatte, dal piu' vecchio: uno solo nel caso normale,
   * piu' d'uno quando si importa una settimana di lezioni in una volta.
   */
  val recordedDays: List<java.time.LocalDate>
    get() = audioInOrder.mapNotNull { it.recordedOn?.knownDate }.distinct().sorted()

  /**
   * Da dove viene il giorno che la schermata propone: la fonte meno affidabile fra quelle usate,
   * perche' e' quella che va detta. Tre registrazioni con la data dentro e una con la sola data
   * del file sono «dalla data del file», non «dalla registrazione».
   */
  val recordedSource: dev.pampa.pampanotes.core.importing.RecordingDateSource?
    get() = audioInOrder.mapNotNull { it.recordedOn?.source }.maxOrNull()

  /** Dividere ha senso solo con almeno due registrazioni, e non quando vanno in coda a una sessione che c'e' gia'. */
  val canGroup: Boolean get() = appendToSessionId == null && audioInOrder.size >= 2

  /** I gruppi come li vede la schermata: le registrazioni di ciascuno e il titolo, scelto o proposto. */
  val groupsView: List<AudioGroupView>
    get() {
      val grouping = grouping ?: return emptyList()
      val byId = audioInOrder.associateBy { it.id }
      return grouping.groups.mapIndexed { index, ids ->
        val items = ids.mapNotNull { byId[it] }
        AudioGroupView(
          index = index,
          firstId = ids.first(),
          items = items,
          title = grouping.title(ids).orEmpty(),
          defaultTitle = defaultGroupTitle(index, items, grouping.asNotes),
        )
      }
    }

  /**
   * Il titolo che un gruppo avrebbe se non gliene si da' uno. Per le note: il primo gruppo eredita
   * il titolo gia' scritto nel passo prima, gli altri prendono il nome del loro primo file. Per le
   * lezioni della stessa nota il titolo e' facoltativo, come lo e' per ogni sessione.
   */
  private fun defaultGroupTitle(index: Int, items: List<ImportCandidate>, asNotes: Boolean): String = when {
    !asNotes -> ""
    index == 0 && newNoteTitle.isNotBlank() -> newNoteTitle
    else -> items.firstOrNull()?.displayName?.substringBeforeLast('.').orEmpty()
  }
  /**
   * Una nota di Samsung Notes da sola: il caso di tutti i giorni, e quello con il percorso corto.
   * Non quando la nota di destinazione e' gia' decisa: il percorso corto sceglie cartella e titolo
   * e propone «Aggiorna» su un'altra nota, e chi ha premuto «Importa qui» dentro una nota ha gia'
   * detto dove va.
   */
  val samsungNote: ImportCandidate? get() = candidates.singleOrNull()?.takeIf { it.isSamsungNote && !targetIsFixed }
  val hasDocuments: Boolean get() = included.any { !it.isAudio }
  /** Quando la nota e' gia' decisa (import da dentro una nota) il passo destinazione non serve. */
  val targetIsFixed: Boolean get() = selectedNoteId != null && selectedFolderId == null
}

/** Un gruppo di registrazioni nel passo audio: quello che diventera' una nota o una lezione. */
data class AudioGroupView(
  val index: Int,
  val firstId: String,
  val items: List<ImportCandidate>,
  val title: String,
  val defaultTitle: String,
) {
  val effectiveTitle: String get() = title.ifBlank { defaultTitle }
}

data class CreatedNote(val id: String, val title: String, val recordings: Int)

@HiltViewModel
class ImportViewModel @Inject constructor(
  @dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context,
  private val coordinator: ImportCoordinator,
  private val folders: FolderRepository,
  private val notes: NoteRepository,
  private val sessions: SessionDao,
  private val requests: ImportRequestHolder,
  private val settingsStore: dev.pampa.pampanotes.core.settings.PampaSettingsStore,
  private val transcription: dev.pampa.pampanotes.core.repo.TranscriptionRepository,
  private val bundleImporter: PampaBundleImporter,
  private val scheduler: dev.pampa.pampanotes.work.WorkScheduler,
  val recordingsLock: RecordingsLockState,
) : ViewModel() {

  private val _uiState = MutableStateFlow(ImportUiState(hidePersonal = true))
  val uiState: StateFlow<ImportUiState> = _uiState.asStateFlow()
  private var ownedRequest: OwnedImportRequest? = null
  private var paneHoldToken: Long? = null
  private var handoffCleanupDir: java.io.File? = null
  private var rawCandidates: List<ImportCandidate> = emptyList()
  private var fixedNoteId: String? = null
  private var fixedFolderId: String? = null
  private var requestedPreferPersonal: Boolean = false
  private var stashedPersonalFolderId: String? = null
  private var runningTargetPersonal: Boolean = false
  private var userSelectedFolderExplicitly: Boolean = false
  @Volatile private var lockRecordingsEnabled: Boolean = false

  init {
    viewModelScope.launch {
      combine(
        settingsStore.settings.map { it.lockRecordingsSection }.distinctUntilChanged(),
        recordingsLock.unlocked,
        folders.observeAll().map { PersonalScope.folderIds(it) }.distinctUntilChanged(),
        notes.observePersonalRows().map { rows -> rows.mapTo(HashSet()) { it.note.id } }.distinctUntilChanged(),
      ) { lock, unlocked, livePersonalFolderIds, _ ->
        lockRecordingsEnabled = lock
        (lock && !unlocked) to livePersonalFolderIds
      }.collect { (hide, livePersonalFolderIds) ->
        applyPersonalVisibility(hide, livePersonalFolderIds)
      }
    }
    // La richiesta e' gia' li' quando il wizard si apre: la si prende e la si svuota, cosi' una
    // rotazione non la importa una seconda volta.
    val owned = requests.takeOwned()
    if (owned == null) {
      _uiState.value = ImportUiState(step = ImportStep.REVIEW, hidePersonal = true)
      // Fallback difensivo: se una richiesta arriva subito dopo l'apertura del wizard vuoto
      // (es. ripristino da disco), la raccoglie AL MASSIMO una volta e poi chiude il collector,
      // cosi' una seconda condivisione in coda non viene mai consumata mentre questo wizard chiude.
      viewModelScope.launch {
        requests.pending.filterNotNull().first()
        if (ownedRequest == null && _uiState.value.candidates.isEmpty() && _uiState.value.step == ImportStep.REVIEW) {
          val taken = requests.takeOwned() ?: return@launch
          ownedRequest = taken
          handoffCleanupDir = taken.request.cleanupDirPath?.let { java.io.File(it) }
          val r = taken.request
          start(r.uris, r.text, r.intoNoteId, r.intoFolderId, r.preferPersonal)
        }
      }
    } else {
      ownedRequest = owned
      handoffCleanupDir = owned.request.cleanupDirPath?.let { java.io.File(it) }
      val r = owned.request
      start(r.uris, r.text, r.intoNoteId, r.intoFolderId, r.preferPersonal)
    }
  }

  /**
   * Prepara l'import.
   *
   * @param intoNoteId quando si importa da dentro una nota: la destinazione e' gia' quella e il
   *   wizard salta il passo che la chiede.
   * @param intoFolderId quando si importa da dentro una cartella di Registrazioni: la cartella e'
   *   gia' scelta, e resta da dire solo in quale nota.
   * @param preferPersonal dalla scheda Registrazioni: di ripiego la prima cartella di Registrazioni.
   */
  private fun start(
    uris: List<Uri>,
    sharedText: String?,
    intoNoteId: String? = null,
    intoFolderId: String? = null,
    preferPersonal: Boolean = false,
  ) {
    viewModelScope.launch {
      fixedNoteId = intoNoteId
      fixedFolderId = intoFolderId
      requestedPreferPersonal = preferPersonal
      stashedPersonalFolderId = null
      runningTargetPersonal = false
      userSelectedFolderExplicitly = false
      val hidePersonal = isHidePersonalNow()
      _uiState.value = ImportUiState(
        step = ImportStep.INSPECTING,
        selectedNoteId = intoNoteId,
        preferPersonal = preferPersonal && !hidePersonal,
        hidePersonal = hidePersonal,
      )
      try {
        val fromFiles = coordinator.inspect(uris)
        val fromText = sharedText?.takeIf { it.isNotBlank() }?.let {
          listOf(coordinator.inspectText(it, defaultTextName(it)))
        }.orEmpty()
        // B1 · Un lotto misto si divide: il primo gruppo resta qui, ogni pacchetto e ogni `.sdocx` degli altri
        // torna in coda da solo, e il wizard li apre uno dopo l'altro (`closeImport`/`finishImport`).
        val batch = splitBatch(fromFiles + fromText, intoNoteId, intoFolderId, preferPersonal)
        val rawAll = batch.kept
        rawCandidates = rawAll
        val targetNoteId = batch.intoNoteId
        val targetFolderId = batch.intoFolderId
        if (targetNoteId != intoNoteId || targetFolderId != intoFolderId) {
          fixedNoteId = targetNoteId
          fixedFolderId = targetFolderId
          _uiState.update { it.copy(selectedNoteId = targetNoteId) }
        }

        val allFolders = folders.all()
        val paths = allFolders.associate { it.id to folders.parentPathString(it.id) }
        val personal = PersonalScope.folderIds(allFolders)
        val hideNow = isHidePersonalNow()
        val all = sanitizeCandidates(rawAll, personal, hideNow)
        val fixedTargetIsPersonal = (targetNoteId != null && isPersonalNote(targetNoteId, personal)) ||
          (targetFolderId != null && targetFolderId in personal)
        val startFolder = targetFolderId?.takeIf { id ->
          allFolders.any { it.id == id } && (!hideNow || id !in personal)
        }

        if (all.isEmpty()) {
          _uiState.update {
            it.copy(
              step = ImportStep.REVIEW,
              candidates = emptyList(),
              folders = allFolders,
              folderPaths = paths,
              personalFolderIds = personal,
              hidePersonal = hideNow,
              lockedPersonalTarget = hideNow && fixedTargetIsPersonal,
            )
          }
          return@launch
        }

        // Una nota di Samsung Notes porta il suo titolo: e' quello, non il nome del file.
        val samsung = all.singleOrNull()?.sdocx?.takeIf { !it.isEmpty }
        val defaultTitle = samsung?.title?.takeIf { it.isNotBlank() }?.let(SdocxUpdate::cleanTitle)
          ?: all.singleOrNull()?.takeIf { it.sdocx != null }?.let { SdocxUpdate.titleFromName(it.displayName) }
          ?: all.firstOrNull { !it.isAudio }?.displayName?.substringBeforeLast('.')
          ?: all.first().displayName.substringBeforeLast('.')
        // E dal titolo si indovina la materia: «Fichte» da solo non basta, ma «Storia» o «Filosofia»
        // nel titolo o nelle prime righe si'. Quando non si indovina resta la prima cartella.
        val effectivePreferPersonal = preferPersonal && !hideNow
        val guessedFolder = samsung?.takeUnless { effectivePreferPersonal }?.let { doc ->
          val hint = FolderIcon.guessFrom(listOfNotNull(doc.title, doc.body.take(400)).joinToString(" "))
          // Solo fra le materie: una nota di scuola non si indovina dentro Registrazioni.
          if (hint == FolderIcon.Folder) null else allFolders.firstOrNull { it.id !in personal && FolderIcon.guessFrom(it.name) == hint }
        }
        val firstSchoolFolder = allFolders.firstOrNull { it.id !in personal }

        _uiState.update {
          it.copy(
            step = ImportStep.REVIEW,
            candidates = all,
            // I doppioni partono esclusi: reimportare due volte lo stesso PDF e' quasi sempre un errore.
            // Non nel percorso corto, che non ha un interruttore per riammetterli: li' si avvisa e si
            // lascia decidere con il tasto, perche' una nota Samsung ricondivisa dopo una modifica e'
            // un caso normale, non un errore.
            excluded = if (samsung != null) emptySet() else all.filter { candidate -> candidate.isDuplicate }.map { candidate -> candidate.id }.toSet(),
            folders = allFolders,
            folderPaths = paths,
            personalFolderIds = personal,
            preferPersonal = effectivePreferPersonal,
            hidePersonal = hideNow,
            lockedPersonalTarget = hideNow && fixedTargetIsPersonal,
            // Di ripiego la prima materia, non la prima cartella qualsiasi: una lezione finita per
            // caso in Registrazioni sparirebbe dalla home e dalle statistiche della scuola. Dalla
            // scheda Registrazioni il contrario: la prima di Registrazioni, solo se sbloccata.
            selectedFolderId = when {
              all.any { it.bundle != null } -> startFolder
              targetNoteId != null -> null
              startFolder != null -> startFolder
              effectivePreferPersonal -> (allFolders.filter { it.parentId == null && it.id in personal }.minByOrNull { it.sortOrder }
                ?: allFolders.firstOrNull { it.id in personal } ?: firstSchoolFolder)?.id
              // Se la richiesta nasce da Registrazioni o con destinazione personale fissa ma la sezione
              // e' bloccata, NON preselezionare silenziosamente una materia scolastica (cosi' allo
              // sblocco si ripristina `fixedFolderId` senza interferenze).
              (preferPersonal || fixedTargetIsPersonal) && hideNow -> null
              hideNow -> (guessedFolder ?: firstSchoolFolder)?.id
              else -> (guessedFolder ?: firstSchoolFolder ?: allFolders.firstOrNull())?.id
            },
            newNoteTitle = defaultTitle,
          ).withCompatibleBundleDestination()
        }
        if (targetNoteId != null && !(hideNow && fixedTargetIsPersonal)) loadSessions(targetNoteId)
        val chosen = _uiState.value.selectedFolderId
        if (targetNoteId == null && chosen != null && (startFolder != null || effectivePreferPersonal) && !(hideNow && chosen in personal)) {
          val inFolder = notes.byFolder(chosen)
          if (!isHidePersonalNow() || chosen !in personal) {
            _uiState.update { it.copy(notesInFolder = inFolder) }
          }
        }
      } catch (error: Exception) {
        if (error is kotlinx.coroutines.CancellationException) throw error
        android.util.Log.w("PampaNotes", "Import preparation failed", error)
        _uiState.update { it.copy(step = ImportStep.DONE, error = null, errorRes = ImportFailure.of(error).messageRes(),
          errorDiagnostic = ImportDiagnostics.code(error, ImportDiagnosticStage.PREPARE)) }
      }
    }
  }

  /** B1 · Il gruppo che questo wizard tiene, e dove va. */
  private data class KeptBatch(val kept: List<ImportCandidate>, val intoNoteId: String?, val intoFolderId: String?)

  /**
   * B1 · Divide un lotto misto ([ImportFileKinds.splitForWizard], lo stesso classificatore del foglio di
   * condivisione): un pacchetto `.pn` insieme ad altri file bloccava il wizard ([ImportUiState.blocked]) e
   * un `.sdocx` in un gruppo perdeva «Aggiorna» ([ImportUiState.samsungNote] vale per una nota sola).
   *
   * Il primo gruppo resta in questo wizard; gli altri tornano in coda ([ImportRequestHolder.offer]) come
   * richieste loro, con la stessa destinazione — un pacchetto senza nota fissa, nella cartella di quella nota.
   * Le copie dell'ispezione dei gruppi rimandati si buttano (il wizard dopo rifa' la sua). I file di un
   * passaggio dal foglio di condivisione si **spostano** in un passaggio nuovo prima che questo wizard possa
   * cancellare la sua cartella ([ShareInSaver.stageSplitHandoff]), e la richiesta in corso si restringe a
   * quello che tiene ([ImportRequestHolder.narrowInFlight]): una rotazione o un cambio di pannello non
   * rimandano due volte gli stessi file.
   */
  private suspend fun splitBatch(
    all: List<ImportCandidate>,
    intoNoteId: String?,
    intoFolderId: String?,
    preferPersonal: Boolean,
  ): KeptBatch {
    val groups = ImportFileKinds.splitForWizard(all) { ImportFileKinds.of(it) }
    val noteFolder: suspend () -> String? = { intoNoteId?.let { notes.get(it)?.folderId } }
    suspend fun targetOf(group: List<ImportCandidate>): Pair<String?, String?> =
      if (intoNoteId != null && group.any { it.bundle != null }) null to (intoFolderId ?: noteFolder()) else intoNoteId to intoFolderId
    val kept = groups.firstOrNull() ?: return KeptBatch(all, intoNoteId, intoFolderId)
    val (keptNote, keptFolder) = targetOf(kept)
    if (groups.size == 1) return KeptBatch(kept, keptNote, keptFolder)

    val owned = ownedRequest
    val handoffDir = owned?.request?.cleanupDirPath?.let { java.io.File(it).canonicalFile }
    val extraRequests = ArrayList<ImportRequest>()
    val stagedCleanupDirs = ArrayList<java.io.File>()
    val movedOriginals = ArrayList<java.io.File>()
    try {
      for (group in groups.drop(1)) {
        val (groupNote, groupFolder) = targetOf(group)
        val uris = group.mapNotNull { it.uri }
        if (uris.isEmpty()) continue
        val inHandoff = handoffDir?.let { dir -> uris.mapNotNull { uri -> fileInside(uri, dir) } }.orEmpty()
        val request = if (handoffDir != null && inHandoff.size == uris.size) {
          val staged = ShareInSaver.stageSplitHandoff(context, inHandoff, groupNote, groupFolder, splitFromDir = handoffDir.name)
          staged.cleanupDirPath?.let { stagedCleanupDirs += java.io.File(it) }
          movedOriginals += inHandoff
          staged
        } else {
          ImportRequest(uris = uris, intoNoteId = groupNote, intoFolderId = groupFolder, preferPersonal = preferPersonal)
        }
        extraRequests += request
      }
      if (owned != null) {
        val narrowed = requests.splitInFlight(owned, kept.mapNotNull { it.uri }, keptNote, keptFolder, extraRequests)
        if (narrowed == null) {
          // Un cambio di pannello ha gia' trasferito la richiesta intera altrove: pulisce le copie
          // appena preparate e lascia intatto il passaggio originale per il nuovo ViewModel.
          stagedCleanupDirs.forEach { runCatching { it.deleteRecursively() } }
          groups.drop(1).forEach { group -> group.forEach { it.file?.delete() } }
          return KeptBatch(kept, keptNote, keptFolder)
        }
        ownedRequest = narrowed
      } else {
        extraRequests.forEach { requests.offer(it) }
      }
    } catch (error: Exception) {
      stagedCleanupDirs.forEach { runCatching { it.deleteRecursively() } }
      throw error
    }
    // Fuori dal catch di rollback: le richieste divise sono gia' in coda (e marcate con `splitFromDir`
    // per deduplicare un eventuale crash), quindi un errore nella riscrittura del padre non deve mai
    // cancellare le cartelle appena accodate.
    if (handoffDir != null && movedOriginals.isNotEmpty()) {
      val keptFiles = kept.mapNotNull { candidate -> candidate.uri?.let { fileInside(it, handoffDir) } }
      runCatching { ShareInSaver.rewritePendingManifestAndPrune(handoffDir, keptFiles, movedOriginals, keptNote, keptFolder) }
    }
    groups.drop(1).forEach { group -> group.forEach { it.file?.delete() } }
    return KeptBatch(kept, keptNote, keptFolder)
  }

  /** Il file di un URI `file://` che sta dentro [dir]; null per tutto il resto. */
  private fun fileInside(uri: Uri, dir: java.io.File): java.io.File? {
    if (uri.scheme != "file") return null
    val file = uri.path?.let { java.io.File(it).canonicalFile } ?: return null
    return file.takeIf { it.isFile && generateSequence(it.parentFile) { parent -> parent.parentFile }.any { parent -> parent == dir } }
  }

  fun toggleCandidate(id: String) {
    _uiState.update { state ->
      state.copy(excluded = if (id in state.excluded) state.excluded - id else state.excluded + id)
    }
  }

  fun selectFolder(folderId: String) {
    val cur = _uiState.value
    if ((cur.hidePersonal || (lockRecordingsEnabled && !recordingsLock.isEffectivelyUnlocked())) && folderId in cur.personalFolderIds) {
      return
    }
    stashedPersonalFolderId = null
    userSelectedFolderExplicitly = true
    if (cur.bundleCandidate != null) {
      _uiState.update { it.copy(selectedFolderId = folderId.takeUnless { id -> id == it.selectedFolderId }).withCompatibleBundleDestination() }
      return
    }
    // Le sessioni erano quelle della nota scelta prima: con una nota nuova non c'e' dove accodare,
    // e un «accoda alla lezione di oggi» rimasto indietro metterebbe l'audio nella nota sbagliata.
    _uiState.update { it.copy(selectedFolderId = folderId, selectedNoteId = null, existingSessions = emptyList(), appendToSessionId = null) }
    viewModelScope.launch {
      val hide = isHidePersonalNow()
      if (hide && PersonalScope.isPersonal(folderId, folders.all())) return@launch
      val inFolder = notes.byFolder(folderId)
      if (isHidePersonalNow() && PersonalScope.isPersonal(folderId, folders.all())) return@launch
      _uiState.update { state ->
        if (state.selectedFolderId == folderId) state.copy(notesInFolder = inFolder) else state
      }
    }
  }

  fun selectNote(noteId: String?) {
    if (noteId == null) {
      _uiState.update { it.copy(selectedNoteId = null, existingSessions = emptyList(), appendToSessionId = null) }
      return
    }
    val cur = _uiState.value
    if (cur.hidePersonal && cur.selectedFolderId != null && cur.selectedFolderId in cur.personalFolderIds) return
    _uiState.update { it.copy(selectedNoteId = noteId, existingSessions = emptyList(), appendToSessionId = null) }
    loadSessions(noteId)
  }

  fun setNewNoteTitle(title: String) = _uiState.update { it.copy(newNoteTitle = title) }

  fun setUpdateExisting(update: Boolean) = _uiState.update { it.copy(updateExisting = update).withCompatibleBundleDestination() }

  fun setAppendToSession(sessionId: String?) = _uiState.update { it.copy(appendToSessionId = sessionId) }

  /** Null torna alla data delle registrazioni. Una data che non si legge non si prende. */
  fun setSessionDate(date: String?) {
    if (date != null && Dates.parseOrNull(date) == null) return
    _uiState.update { it.copy(sessionDate = date) }
  }

  fun toggleGroupStart(candidateId: String) = updateGrouping { it.toggle(candidateId) }
  fun splitAllGroups() = updateGrouping { it.splitAll() }
  fun joinAllGroups() = updateGrouping { it.joinAll() }
  fun setGroupTitle(firstId: String, title: String) = updateGrouping { it.withTitle(firstId, title) }
  fun setGroupsAsNotes(asNotes: Boolean) = updateGrouping { it.copy(asNotes = asNotes) }

  private fun updateGrouping(transform: (AudioGrouping) -> AudioGrouping) = _uiState.update { state ->
    state.copy(grouping = transform(state.grouping ?: AudioGrouping(state.audioInOrder.map { it.id })))
  }

  /**
   * «Nuova cartella» nel wizard: di Registrazioni se si e' partiti da li', o se la cartella scelta
   * adesso e' di Registrazioni — chi sta mettendo un audio lungo fra le sue registrazioni e ne vuole
   * un'altra non vuole una materia nuova.
   */
  fun createFolder(name: String, tone: String?, icon: String?) {
    val state = _uiState.value
    val personal = !state.hidePersonal && !(lockRecordingsEnabled && !recordingsLock.isEffectivelyUnlocked()) &&
      (state.preferPersonal || state.toPersonal)
    viewModelScope.launch {
      val effectivePersonal = personal && !isHidePersonalNow()
      val folder = folders.create(
        name,
        tone = tone,
        icon = icon,
        untitled = context.getString(dev.pampa.pampanotes.R.string.import_folder),
        kind = if (effectivePersonal) FolderEntity.KIND_PERSONAL else FolderEntity.KIND_SCHOOL,
      )
      val allFolders = folders.all()
      val paths = allFolders.associate { it.id to folders.parentPathString(it.id) }
      _uiState.update {
        it.copy(
          folders = allFolders,
          folderPaths = paths,
          personalFolderIds = PersonalScope.folderIds(allFolders),
          selectedFolderId = folder.id,
          notesInFolder = emptyList(),
        )
      }
    }
  }

  /** Avanti di un passo, saltando quelli che non hanno niente da chiedere. */
  fun next() {
    val state = _uiState.value
    // Un secondo tocco prima che la schermata cambi faceva partire un secondo import degli stessi file.
    if (state.step == ImportStep.RUNNING || state.step == ImportStep.DONE || state.blocked) return
    if (state.bundleCandidate != null) {
      _uiState.update { it.copy(step = ImportStep.RUNNING) }
      runBundle(state)
      return
    }
    when (state.step) {
      ImportStep.REVIEW -> _uiState.update {
        it.copy(
          step = when {
            it.targetIsFixed -> if (it.hasAudio) ImportStep.AUDIO else ImportStep.RUNNING
            // La versione nuova di una nota che c'e' gia': non c'e' niente da chiedere.
            it.samsungNote?.canUpdate == true && it.updateExisting -> ImportStep.RUNNING
            // Il percorso corto: la nota Samsung ha gia' scelto titolo e cartella nella prima
            // schermata, e le sue registrazioni vanno in una sessione loro. Non c'e' altro da chiedere.
            it.samsungNote != null && it.selectedFolderId != null -> ImportStep.RUNNING
            else -> ImportStep.DESTINATION
          },
        )
      }
      ImportStep.DESTINATION -> _uiState.update {
        it.copy(step = if (it.hasAudio) ImportStep.AUDIO else ImportStep.RUNNING)
      }
      ImportStep.AUDIO -> _uiState.update { it.copy(step = ImportStep.RUNNING) }
      else -> Unit
    }
    if (_uiState.value.step == ImportStep.AUDIO) {
      // La divisione segue l'elenco: chi torna al primo passo e spegne un file non perde gli
      // stacchi messi davanti agli altri.
      _uiState.update { state ->
        val order = state.audioInOrder.map { it.id }
        state.copy(grouping = state.grouping?.withOrder(order) ?: AudioGrouping(order))
      }
    }
    if (_uiState.value.step == ImportStep.RUNNING) run()
  }

  fun back() {
    _uiState.update { state ->
      val previous = when (state.step) {
        ImportStep.AUDIO -> if (state.targetIsFixed) ImportStep.REVIEW else ImportStep.DESTINATION
        ImportStep.DESTINATION -> ImportStep.REVIEW
        else -> state.step
      }
      state.copy(step = previous)
    }
  }

  private fun loadSessions(noteId: String) {
    viewModelScope.launch {
      if (isHidePersonalNow() && isPersonalNote(noteId)) {
        _uiState.update { state ->
          if (state.selectedNoteId == noteId && !state.targetIsFixed) {
            state.copy(selectedNoteId = null, existingSessions = emptyList(), appendToSessionId = null)
          } else {
            state.copy(existingSessions = emptyList(), appendToSessionId = null)
          }
        }
        return@launch
      }
      val list = sessions.byNote(noteId).map { it.session }
      if (isHidePersonalNow() && isPersonalNote(noteId)) return@launch
      _uiState.update { state ->
        // Due tocchi veloci su due note: arriva per ultima la risposta della prima, e non vale piu'.
        if (state.selectedNoteId != noteId) return@update state
        // Il default: se la nota ha gia' una sessione del giorno della registrazione, il nuovo
        // audio ci va dentro. E' il caso della registrazione staccata per sbaglio e ripresa
        // subito. Il giorno della registrazione, non quello dell'import: la seconda meta' della
        // lezione di ieri, importata oggi, va nella lezione di ieri. Con registrazioni di piu'
        // giorni non si accoda niente: sono lezioni diverse.
        val day = state.recordedDays.singleOrNull()?.toString() ?: Dates.today().takeIf { state.recordedDays.isEmpty() }
        state.copy(
          existingSessions = list,
          appendToSessionId = day?.let { d -> list.lastOrNull { it.date == d }?.id },
        )
      }
    }
  }

  private fun runBundle(state: ImportUiState) {
    val candidate = state.bundleCandidate ?: return
    viewModelScope.launch {
      val targetPersonal = state.selectedFolderId != null && PersonalScope.isPersonal(state.selectedFolderId, folders.all())
      if (isHidePersonalNow() && targetPersonal) {
        _uiState.update { it.copy(step = ImportStep.REVIEW, selectedFolderId = null, errorRes = dev.pampa.pampanotes.R.string.import_error_no_target) }
        return@launch
      }
      runningTargetPersonal = targetPersonal
      val owned = ownedRequest
      if (owned != null) {
        if (!requests.markRunning(owned)) return@launch
        paneHoldToken = owned.token
      }
      try {
        val result = bundleImporter.import(
          file = requireNotNull(candidate.file),
          updateExisting = state.updateExisting,
          intoFolderId = state.selectedFolderId,
          forbidPersonal = { isHidePersonalNow() },
        ) { progress, label ->
          _uiState.update { it.copy(progress = progress, progressLabel = bundleProgressLabel(label)) }
        }
        val imported = result.noteIds.mapNotNull { id -> notes.get(id)?.let { CreatedNote(id, it.title, 0) } }
        val hideAfter = isHidePersonalNow()
        val touchedPersonal = imported.any { isPersonalNote(it.id) }
        _uiState.update {
          it.copy(
            step = ImportStep.DONE,
            bundleResult = result,
            createdNotes = imported,
            progress = 1f,
            lockedPersonalTarget = it.lockedPersonalTarget || (hideAfter && touchedPersonal),
          )
        }
        cleanHandoffDir()
        // The transaction has succeeded. A later scheduling failure must not claim it failed.
        runCatching {
          val settings = settingsStore.current()
          if (settings.archiveEnabled) scheduler.archiveNow(settings.archiveOnlyUnmetered)
          if (settings.syncEnabled) scheduler.syncNow()
        }.onFailure { if (it is kotlinx.coroutines.CancellationException) throw it else android.util.Log.w("PampaNotes", "Post-import scheduling failed", it) }
      } catch (error: Exception) {
        if (error is kotlinx.coroutines.CancellationException) throw error
        android.util.Log.w("PampaNotes", "Bundle import failed", error)
        _uiState.update { it.copy(step = ImportStep.DONE, error = null, errorRes = ImportFailure.of(error).messageRes(),
          errorDiagnostic = ImportDiagnostics.code(error, ImportDiagnosticStage.PERSIST)) }
      } finally {
        candidate.file?.delete()
      }
    }
  }

  private fun bundleProgressLabel(progress: PampaBundleProgress): String = when (progress.phase) {
    PampaBundlePhase.VALIDATING -> context.getString(dev.pampa.pampanotes.R.string.import_bundle_validating)
    PampaBundlePhase.STAGING_ATTACHMENTS -> context.getString(dev.pampa.pampanotes.R.string.import_bundle_staging)
    PampaBundlePhase.IMPORTING_NOTES -> progress.noteTitle?.takeIf { it.isNotBlank() }?.let {
      context.getString(dev.pampa.pampanotes.R.string.import_bundle_importing_note, it)
    } ?: context.getString(dev.pampa.pampanotes.R.string.import_bundle_importing_notes)
  }

  /** Chiusura esplicita del wizard da parte dell'utente: elimina la copia persistente e sblocca i pannelli. */
  fun cancelAndClean() {
    cleanHandoffDir()
    paneHoldToken?.let { requests.releasePaneHold(it) }
    paneHoldToken = null
  }

  private fun cleanHandoffDir() {
    val owned = ownedRequest
    ownedRequest = null
    val stillOwner = owned == null || requests.markFinished(owned)
    val dir = handoffCleanupDir
    handoffCleanupDir = null
    if (stillOwner && dir != null) {
      runCatching { dir.deleteRecursively() }
    }
  }

  override fun onCleared() {
    _uiState.value.candidates.forEach { it.file?.delete() }
    paneHoldToken?.let { requests.releasePaneHold(it) }
    paneHoldToken = null
    val owned = ownedRequest
    ownedRequest = null
    if (owned != null && requests.onViewModelCleared(owned)) {
      // Il wizard e' stato abbandonato senza passare da `syncPanes` (es. tocco su una materia dalla
      // barra laterale del tablet): puliamo la cartella temporanea e NON rimettiamo in coda.
      handoffCleanupDir?.let { runCatching { it.deleteRecursively() } }
    }
    handoffCleanupDir = null
    super.onCleared()
  }

  private fun run() {
    val state = _uiState.value
    val items = state.included
    if (items.isEmpty()) {
      _uiState.update { it.copy(step = ImportStep.DONE) }
      return
    }
    // [ImportUiState.samsungNote] e' gia' null quando la nota e' fissata: lo si aggiorna solo
    // dal percorso corto, mai da «Importa qui».
    val updating = state.samsungNote?.takeIf { it.canUpdate && state.updateExisting }
    val target = when {
      updating != null -> ImportTarget.UpdateNote(updating.updateOfNoteId!!)
      state.selectedNoteId != null -> ImportTarget.ExistingNote(state.selectedNoteId)
      state.selectedFolderId != null -> ImportTarget.NewNote(state.selectedFolderId, state.newNoteTitle)
      else -> null
    }
    if (target == null) {
      _uiState.update { it.copy(step = ImportStep.REVIEW, errorRes = dev.pampa.pampanotes.R.string.import_error_no_target, errorDiagnostic = null) }
      return
    }
    val placement = state.appendToSessionId
      ?.let { AudioPlacement.Append(it) }
      ?: AudioPlacement.NewSession(date = state.sessionDate)

    val groups = state.groupsView.takeIf { state.canGroup && it.size > 1 }
    viewModelScope.launch {
      val targetPersonal = isTargetPersonal(target)
      if (isHidePersonalNow() && targetPersonal) {
        if (state.selectedFolderId != null && state.selectedFolderId in state.personalFolderIds) {
          stashedPersonalFolderId = state.selectedFolderId
        }
        _uiState.update {
          it.copy(
            step = ImportStep.REVIEW,
            selectedFolderId = null,
            notesInFolder = emptyList(),
            existingSessions = emptyList(),
            appendToSessionId = null,
            errorRes = dev.pampa.pampanotes.R.string.import_error_no_target,
            errorDiagnostic = null,
          )
        }
        return@launch
      }
      runningTargetPersonal = targetPersonal
      val owned = ownedRequest
      if (owned != null) {
        if (!requests.markRunning(owned)) return@launch
        paneHoldToken = owned.token
      }
      runCatching {
        if (groups == null) {
          val outcome = coordinator.importAll(items, target, placement) { done, total, label -> publish(done, total, label) }
          listOf(outcome to CreatedNote(outcome.noteId, updating?.updateOfNoteTitle ?: state.newNoteTitle, state.audioInOrder.size))
        } else {
          runGrouped(groups, target, state)
        }
      }.onSuccess { results ->
        val outcomes = results.map { it.first }
        val hideAfter = isHidePersonalNow()
        val touchedPersonal = outcomes.any { isPersonalNote(it.noteId) }
        _uiState.update {
          it.copy(
            step = ImportStep.DONE,
            // Un esito solo, con dentro tutto: la schermata finale elenca i file, non le note.
            outcome = ImportOutcome(noteId = outcomes.first().noteId, imported = outcomes.flatMap { o -> o.imported }),
            createdNotes = results.map { r -> r.second }.distinctBy { n -> n.id },
            progress = 1f,
            lockedPersonalTarget = it.lockedPersonalTarget || (hideAfter && touchedPersonal),
          )
        }
        cleanHandoffDir()
        outcomes.map { it.noteId }.distinct().forEach { transcribeIfAsked(it) }
      }.onFailure { error ->
        if (error is kotlinx.coroutines.CancellationException) throw error
        android.util.Log.w("PampaNotes", "Import failed", error)
        _uiState.update { it.copy(step = ImportStep.DONE, error = null, errorRes = dev.pampa.pampanotes.R.string.import_error_failed,
          errorDiagnostic = ImportDiagnostics.code(error, ImportDiagnosticStage.PERSIST)) }
      }
    }
  }

  /**
   * Un import per gruppo, in fila.
   *
   * Tre forme, decise da dove si e' scelto di andare. In una nota che c'e' gia', ogni gruppo e'
   * una lezione nuova di quella nota. In una nota nuova, o ogni gruppo e' una nota per conto suo
   * (il caso «cinque lezioni, cinque note»), oppure la prima crea la nota e le altre ci entrano
   * come lezioni. I documenti, se ce ne sono, vanno con il primo gruppo: sono l'eccezione, e
   * un'eccezione non merita una domanda in piu'.
   */
  private suspend fun runGrouped(
    groups: List<AudioGroupView>,
    target: ImportTarget,
    state: ImportUiState,
  ): List<Pair<ImportOutcome, CreatedNote>> {
    val documents = state.included.filterNot { it.isAudio }
    val total = state.included.size
    var done = 0
    val results = mutableListOf<Pair<ImportOutcome, CreatedNote>>()
    var sharedNoteId: String? = (target as? ImportTarget.ExistingNote)?.noteId
    val asNotes = target is ImportTarget.NewNote && state.grouping?.asNotes != false

    groups.forEach { group ->
      val items = if (group.index == 0) group.items + documents else group.items
      val groupTarget: ImportTarget
      val placement: AudioPlacement
      val noteTitle: String
      when {
        asNotes -> {
          groupTarget = ImportTarget.NewNote((target as ImportTarget.NewNote).folderId, group.effectiveTitle)
          placement = AudioPlacement.NewSession(date = state.sessionDate)
          noteTitle = group.effectiveTitle
        }
        sharedNoteId == null -> {
          groupTarget = ImportTarget.NewNote((target as ImportTarget.NewNote).folderId, state.newNoteTitle)
          placement = AudioPlacement.NewSession(date = state.sessionDate, title = group.effectiveTitle)
          noteTitle = state.newNoteTitle
        }
        else -> {
          groupTarget = ImportTarget.ExistingNote(sharedNoteId)
          placement = AudioPlacement.NewSession(date = state.sessionDate, title = group.effectiveTitle)
          noteTitle = state.newNoteTitle
        }
      }
      val offset = done
      val outcome = coordinator.importAll(items, groupTarget, placement) { groupDone, _, label ->
        publish(offset + groupDone, total, label)
      }
      done += items.size
      if (!asNotes) sharedNoteId = outcome.noteId
      results += outcome to CreatedNote(outcome.noteId, noteTitle, group.items.size)
    }
    return results
  }

  private fun publish(done: Int, total: Int, label: String) {
    _uiState.update { it.copy(progress = if (total == 0) 0f else done.toFloat() / total, progressLabel = label) }
  }

  /**
   * Mette in coda la trascrizione di quello che e' appena arrivato, se l'impostazione lo chiede.
   *
   * L'impostazione «Trascrivi appena importi» esisteva, era accesa di default, e non la applicava
   * nessuno. Qui si guardano le sessioni della nota rimaste senza trascrizione — quelle appena
   * create, ma anche una vecchia mai trascritta — e si mettono in coda una per una.
   */
  private suspend fun transcribeIfAsked(noteId: String) {
    val settings = settingsStore.current()
    // Quello che e' appena entrato e' anche quello che vale di piu' avere fuori dal dispositivo.
    if (settings.archiveEnabled) scheduler.archiveNow(settings.archiveOnlyUnmetered)
    if (settings.syncEnabled) scheduler.syncNow()
    if (!settings.autoTranscribeOnImport) return
    // Una registrazione di Registrazioni parte da sola solo verso il computer di casa: diciannove ore
    // di audio privato non devono finire nel cloud di Groq senza che nessuno l'abbia chiesto. Resta
    // «Da trascrivere», e la si manda a mano (con la conferma di «Trascrivi tutte»).
    if (settings.transcriptionProvider != TranscriptionProviderId.CUSTOM && isPersonalNote(noteId)) return
    val pending = sessions.byNote(noteId).filter { it.parts.isNotEmpty() && it.session.activeTranscriptId == null }
    if (pending.isEmpty()) return
    pending.forEach { transcription.enqueue(it.session.id, settings.transcriptionProvider) }
    scheduler.kick(settings.transcriptionProvider.id)
  }

  /** La nota sta in Registrazioni adesso: si guarda la sua cartella, non quella scelta nel wizard. */
  private suspend fun isPersonalNote(noteId: String, knownPersonalFolderIds: Set<String>? = null): Boolean {
    val folderId = notes.get(noteId)?.folderId ?: return false
    val personalIds = knownPersonalFolderIds ?: PersonalScope.folderIds(folders.all())
    return folderId in personalIds
  }

  private suspend fun isTargetPersonal(target: ImportTarget): Boolean = when (target) {
    is ImportTarget.NewNote -> PersonalScope.isPersonal(target.folderId, folders.all())
    is ImportTarget.ExistingNote -> isPersonalNote(target.noteId)
    is ImportTarget.UpdateNote -> isPersonalNote(target.noteId)
  }

  private suspend fun isHidePersonalNow(): Boolean {
    val lockEnabled = runCatching { settingsStore.current().lockRecordingsSection }.getOrDefault(lockRecordingsEnabled)
    lockRecordingsEnabled = lockEnabled
    return lockEnabled && !recordingsLock.isEffectivelyUnlocked()
  }

  private suspend fun sanitizeCandidates(
    raw: List<ImportCandidate>,
    personalFolderIds: Set<String>,
    hidePersonal: Boolean,
  ): List<ImportCandidate> {
    if (!hidePersonal || personalFolderIds.isEmpty()) return raw
    return raw.map { c ->
      val dupPersonal = c.duplicateOfNoteId?.let { isPersonalNote(it, personalFolderIds) } == true
      val updPersonal = c.updateOfNoteId?.let { isPersonalNote(it, personalFolderIds) } == true
      if (!dupPersonal && !updPersonal) {
        c
      } else {
        c.copy(
          duplicateOfNoteId = if (dupPersonal) null else c.duplicateOfNoteId,
          duplicateOfNoteTitle = if (dupPersonal) null else c.duplicateOfNoteTitle,
          updateOfNoteId = if (updPersonal) null else c.updateOfNoteId,
          updateOfNoteTitle = if (updPersonal) null else c.updateOfNoteTitle,
          updateOfSourceId = if (updPersonal) null else c.updateOfSourceId,
        )
      }
    }
  }

  private suspend fun applyPersonalVisibility(hide: Boolean, livePersonalFolderIds: Set<String>) {
    val cur = _uiState.value
    val personal = livePersonalFolderIds
    val fixedPersonal = (fixedNoteId != null && isPersonalNote(fixedNoteId!!, personal)) ||
      (fixedFolderId != null && fixedFolderId in personal) ||
      (cur.step == ImportStep.RUNNING && runningTargetPersonal) ||
      (cur.step == ImportStep.DONE && cur.createdNotes.any { isPersonalNote(it.id, personal) })
    val sanitized = if (rawCandidates.isEmpty()) cur.candidates else sanitizeCandidates(rawCandidates, personal, hide)
    val selectedFolderPersonal = cur.selectedFolderId != null && cur.selectedFolderId in personal
    val selectedNotePersonal = !cur.targetIsFixed && cur.selectedNoteId != null && isPersonalNote(cur.selectedNoteId, personal)

    if (hide && selectedFolderPersonal) {
      stashedPersonalFolderId = cur.selectedFolderId
    }
    var restoredFolderId: String? = null
    _uiState.update { state ->
      val nextFolderId = when {
        // Mai sostituire silenziosamente una cartella personale con una materia scolastica:
        // si azzera la scelta (richiede scelta esplicita) e si ripristina allo sblocco.
        hide && selectedFolderPersonal -> null
        !hide && state.selectedFolderId == null && stashedPersonalFolderId != null &&
          state.folders.any { it.id == stashedPersonalFolderId } -> stashedPersonalFolderId.also { restoredFolderId = it }
        !hide && state.selectedFolderId == null && stashedPersonalFolderId == null &&
          requestedPreferPersonal && state.bundleCandidate == null && !state.targetIsFixed ->
          (state.folders.filter { it.parentId == null && it.id in personal }.minByOrNull { it.sortOrder }
            ?: state.folders.firstOrNull { it.id in personal })?.id?.also { restoredFolderId = it }
        else -> state.selectedFolderId
      }
      val clearFolderDetails = hide && (selectedFolderPersonal || selectedNotePersonal)
      val nextStep = if (hide && selectedFolderPersonal && state.step == ImportStep.AUDIO) {
        ImportStep.DESTINATION
      } else {
        state.step
      }
      state.copy(
        step = nextStep,
        candidates = sanitized,
        personalFolderIds = personal,
        hidePersonal = hide,
        lockedPersonalTarget = hide && fixedPersonal,
        preferPersonal = requestedPreferPersonal && !hide,
        selectedFolderId = nextFolderId,
        notesInFolder = if (clearFolderDetails) emptyList() else state.notesInFolder,
        selectedNoteId = if (hide && selectedNotePersonal) null else state.selectedNoteId,
        existingSessions = if (clearFolderDetails || (hide && fixedPersonal)) emptyList() else state.existingSessions,
        appendToSessionId = if (clearFolderDetails || (hide && fixedPersonal)) null else state.appendToSessionId,
      ).withCompatibleBundleDestination()
    }
    restoredFolderId?.let { folderId ->
      stashedPersonalFolderId = null
      val inFolder = runCatching { notes.byFolder(folderId) }.getOrDefault(emptyList())
      _uiState.update { state ->
        if (!state.hidePersonal && state.selectedFolderId == folderId) state.copy(notesInFolder = inFolder) else state
      }
    }
    if (!hide && fixedPersonal && cur.lockedPersonalTarget) {
      fixedNoteId?.let { loadSessions(it) }
      val folderToLoad = fixedFolderId?.takeIf { fixedNoteId == null && restoredFolderId == null && !userSelectedFolderExplicitly }
      if (folderToLoad != null && _uiState.value.selectedFolderId == null) {
        val inFolder = runCatching { notes.byFolder(folderToLoad) }.getOrDefault(emptyList())
        _uiState.update { state ->
          if (!state.hidePersonal && state.selectedFolderId == null && !userSelectedFolderExplicitly) {
            val restored = state.copy(selectedFolderId = folderToLoad, notesInFolder = inFolder)
              .withCompatibleBundleDestination()
            if (restored.selectedFolderId == folderToLoad) restored else restored.copy(notesInFolder = emptyList())
          } else {
            state
          }
        }
      }
    }
  }

  /**
   * Il nome di un testo incollato o condiviso.
   *
   * La prima frase, non la prima riga: un testo condiviso spesso e' un paragrafo intero su una riga
   * sola, e prenderla tutta produceva un titolo lungo quanto la nota, tagliato a meta' parola nella
   * barra e inutile in un elenco. Se la prima frase e' comunque lunga si taglia a una parola intera.
   */
  private fun defaultTextName(text: String): String {
    val pasted = context.getString(dev.pampa.pampanotes.R.string.import_pasted_text)
    val firstLine = text.lineSequence().firstOrNull { it.isNotBlank() }?.trim()?.removePrefix("#")?.trim()
      ?: return pasted
    val firstSentence = firstLine.split(SentenceEnd).firstOrNull()?.trim().orEmpty().ifEmpty { firstLine }
    val candidate = firstSentence.trimEnd('.', '!', '?', ';', ':')
    if (candidate.length <= MAX_TITLE_CHARS) return candidate.ifEmpty { pasted }
    return candidate.take(MAX_TITLE_CHARS).substringBeforeLast(' ').trimEnd(',', ';', '-').ifEmpty { candidate.take(MAX_TITLE_CHARS) } + "…"
  }

  private companion object {
    /** Quanto sta nel titolo di una riga di elenco su un telefono, su due righe. */
    const val MAX_TITLE_CHARS = 48

    /** La fine di una frase: un segno di punteggiatura seguito da spazio. */
    val SentenceEnd = Regex("(?<=[.!?;:])\\s+")
  }
}
