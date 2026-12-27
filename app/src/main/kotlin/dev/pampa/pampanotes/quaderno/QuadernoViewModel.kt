package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.content.ComponentCallbacks2
import android.content.ContentResolver
import android.content.res.Configuration
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.RectF
import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import dev.antigravity.fluidengine.scan.FluidScanResult
import dev.antigravity.fluidengine.viewer.FluidViewerException
import dev.antigravity.fluidengine.viewer.FluidViewerFailure
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.backup.BackupCatalog
import dev.pampa.pampanotes.core.quaderno.conversion.SamsungImport
import dev.pampa.pampanotes.core.quaderno.editing.LocalChanges
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.editing.PhotoCursor
import dev.pampa.pampanotes.core.quaderno.library.FolderPlan
import dev.pampa.pampanotes.core.quaderno.library.label
import dev.pampa.pampanotes.core.quaderno.library.planFolders
import dev.pampa.pampanotes.core.quaderno.library.withFolders
import dev.pampa.pampanotes.core.quaderno.library.AutoTitle
import dev.pampa.pampanotes.core.quaderno.library.LibraryOrder
import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.library.TrashClock
import dev.pampa.pampanotes.core.quaderno.editing.SaveState
import dev.pampa.pampanotes.core.quaderno.editing.textMatchAt
import dev.pampa.pampanotes.core.quaderno.text.TextCaret
import dev.pampa.pampanotes.core.quaderno.text.pagesOfText
import dev.pampa.pampanotes.core.quaderno.word.FigureOutsidePage
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.search.NotebookSearchIndex
import dev.pampa.pampanotes.core.quaderno.search.SearchResponse
import dev.pampa.pampanotes.core.quaderno.storage.MissingMedia
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.InkRecoveryReport
import dev.pampa.pampanotes.core.quaderno.storage.InkRecoveryPending
import dev.pampa.pampanotes.core.quaderno.storage.SeparateInk
import dev.pampa.pampanotes.core.quaderno.storage.NotebookCatalog
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.storage.NotebookTranscriptions
import dev.pampa.pampanotes.core.quaderno.storage.ChangedTranscriptionRoute
import dev.pampa.pampanotes.core.quaderno.storage.SamsungAlreadyImported
import dev.pampa.pampanotes.core.quaderno.storage.SamsungCheckUnavailable
import dev.pampa.pampanotes.core.quaderno.storage.SamsungTarget
import dev.pampa.pampanotes.core.quaderno.storage.SamsungUpdate
import dev.pampa.pampanotes.core.quaderno.storage.samsungTargets
import dev.pampa.pampanotes.core.quaderno.storage.ImportAwaitingConfirmation
import dev.pampa.pampanotes.core.quaderno.storage.TranscriptionPreferences
import dev.pampa.pampanotes.core.quaderno.storage.TranscriptionReview
import dev.pampa.pampanotes.core.quaderno.storage.BatchAction
import dev.pampa.pampanotes.core.quaderno.storage.ChangedTranscriptionReview
import dev.pampa.pampanotes.core.quaderno.storage.ConflictDiffSummary
import dev.pampa.pampanotes.core.quaderno.storage.ConflictSideStats
import dev.pampa.pampanotes.core.quaderno.storage.RecordingQueueState
import dev.pampa.pampanotes.core.quaderno.storage.RecordingInBoth
import dev.pampa.pampanotes.core.quaderno.storage.RecordingToRecover
import dev.pampa.pampanotes.core.quaderno.storage.StaleRevision
import dev.pampa.pampanotes.core.quaderno.storage.UnconfirmedPublication
import dev.pampa.pampanotes.core.quaderno.storage.UnsupportedDocument
import dev.pampa.pampanotes.core.quaderno.storage.toConflictSideStats
import dev.pampa.pampanotes.core.quaderno.transcription.ComputerState
import dev.pampa.pampanotes.core.quaderno.transcription.HeardWords
import dev.pampa.pampanotes.core.quaderno.transcription.OpenNote
import dev.pampa.pampanotes.core.quaderno.transcription.TranscriptionLedger
import dev.pampa.pampanotes.core.quaderno.transcription.TranscriptionOwner
import dev.pampa.pampanotes.core.quaderno.voice.TranscriptExportFormat
import dev.pampa.pampanotes.core.quaderno.voice.CaptureDraft
import dev.pampa.pampanotes.quaderno.playback.ListeningLead
import dev.pampa.pampanotes.quaderno.playback.ListeningPlace
import dev.pampa.pampanotes.quaderno.playback.ListeningPlaces
import dev.pampa.pampanotes.quaderno.editor.isOnlyAVoice
import dev.pampa.pampanotes.quaderno.oldlibrary.OldLibraryImport
import dev.pampa.pampanotes.quaderno.oldlibrary.OldLibraryResult
import dev.pampa.pampanotes.quaderno.oldlibrary.OldLibraryReview
import dev.pampa.pampanotes.quaderno.library.canonicalTagKey
import dev.pampa.pampanotes.quaderno.library.rememberNotebookPaper
import dev.pampa.pampanotes.quaderno.library.LibraryAction
import dev.pampa.pampanotes.quaderno.library.LibraryNavigation
import dev.pampa.pampanotes.quaderno.library.forDisplay
import dev.pampa.pampanotes.quaderno.library.localizedTemplateCopy
import dev.pampa.pampanotes.quaderno.editor.folderPaths
import dev.pampa.pampanotes.quaderno.editor.EditorDrafts
import dev.pampa.pampanotes.quaderno.editor.TableDraft
import dev.pampa.pampanotes.quaderno.editor.sanitizeTableRows
import dev.pampa.pampanotes.quaderno.editor.writeTable
import dev.pampa.pampanotes.quaderno.editor.EditorPlace
import dev.pampa.pampanotes.quaderno.editor.LocalQueueBadge
import dev.pampa.pampanotes.quaderno.editor.ThumbnailCache
import dev.pampa.pampanotes.quaderno.editor.VoiceEditing
import dev.pampa.pampanotes.quaderno.editor.pageFormatChoices
import dev.pampa.pampanotes.quaderno.text.TextTableRenderer
import dev.pampa.pampanotes.quaderno.aria.AriaFocus
import dev.pampa.pampanotes.quaderno.aria.NotebookAria
import dev.pampa.pampanotes.quaderno.diagnostics.QuadernoMetrics
import dev.pampa.pampanotes.quaderno.diagnostics.QuadernoSelfCheck
import dev.pampa.pampanotes.quaderno.diagnostics.SearchIndexRebuildResult
import dev.pampa.pampanotes.quaderno.diagnostics.SelfCheckReport
import dev.pampa.pampanotes.quaderno.library.libraryPreferences
import dev.pampa.pampanotes.quaderno.media.LockedPdf
import dev.pampa.pampanotes.quaderno.media.NotebookImages
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.media.NotebookPdf
import dev.pampa.pampanotes.quaderno.media.IncomingPhoto
import dev.pampa.pampanotes.quaderno.media.QuadernoScanFormat
import dev.pampa.pampanotes.quaderno.output.AriaGraphic
import dev.pampa.pampanotes.quaderno.output.AssistantExport
import dev.pampa.pampanotes.quaderno.output.ExportPreflight
import dev.pampa.pampanotes.quaderno.output.ExportPreflightAnalyzer
import dev.pampa.pampanotes.quaderno.output.NotebookShare
import dev.pampa.pampanotes.quaderno.output.OversizedPolicy
import dev.pampa.pampanotes.quaderno.output.PendingPrint
import dev.pampa.pampanotes.quaderno.output.PreparedShare
import dev.pampa.pampanotes.quaderno.output.PrintPageLimit
import dev.pampa.pampanotes.quaderno.text.textEnd
import dev.pampa.pampanotes.quaderno.text.withFlowingText
import dev.pampa.pampanotes.quaderno.voiceexport.AudioWaveform
import dev.pampa.pampanotes.quaderno.voiceexport.WaveformCache
import dev.pampa.pampanotes.quaderno.voiceexport.WaveformDraft
import dev.pampa.pampanotes.quaderno.voiceexport.audioDigests
import dev.pampa.pampanotes.quaderno.capture.NotebookCapture
import dev.pampa.pampanotes.quaderno.capture.MicPhase
import dev.pampa.pampanotes.quaderno.computer.ComputerLink
import dev.pampa.pampanotes.quaderno.computer.ComputerWork
import dev.pampa.pampanotes.quaderno.playback.NotebookListeningService
import dev.pampa.pampanotes.quaderno.playback.NotebookPlayer
import dev.pampa.pampanotes.quaderno.text.fitTextPhoto
import dev.pampa.pampanotes.quaderno.text.layoutFigures
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** What is only a confirmation: during a lesson nobody stops writing to answer it. */
private val IN_PASSING = setOf(
  R.string.qlottoe_page_bookmarked_notice, R.string.qlottoe_page_bookmark_removed_notice, R.string.qlottoc_bookmark_added,
  R.string.qlottoe_page_apply_paper_all_done, R.string.qlottoe_insert_space_done, R.string.qlottoe_saved_now, R.string.qn_pdf_copied,
  R.string.qlottocr_arrived, R.string.qlottocr_arrived_beside,
  R.string.qlottodo_zoom_kept, R.string.qn_ink_copy_done, R.string.qlock_locked_done, R.string.qlock_unlocked_done, R.string.qnav_settings_clear_recents_done,
)

internal class QuadernoViewModel @JvmOverloads constructor(
  application: Application,
  private val saved: SavedStateHandle,
  private val printWriter: (suspend (NotebookDocument, File) -> Unit)? = null,
  private val transcriptions: NotebookTranscriptions? = null,
  openPdf: (suspend (android.content.Context, File) -> NotebookPdf)? = null,
  /** L'orologio del dispositivo: le prove lo spostano per controllare il cestino (D52). */
  private val now: () -> Long = System::currentTimeMillis,
  /** Al posto della manutenzione del cestino all'avvio, solo nelle prove: simula un guasto. */
  private val trashUpkeep: (suspend () -> Unit)? = null,
  /** Nelle prove interrompe la conferma anche dopo l'installazione del file. */
  private val saveNote: ((NotebookDocument, Map<String, File>, (Long) -> Unit) -> NotebookDocument)? = null,
  computer: ComputerLink? = null,
  /** Monotonic clock for periodic resume upkeep; overridable in tests. */
  private val elapsed: () -> Long = SystemClock::elapsedRealtime,
) : AndroidViewModel(application) {
  internal fun currentTimeMillis(): Long = now()
  /** D55 · Aperture e anteprime di questo dispositivo: «Tutte le note», le recenti, la pillola dei tipi, Q7 e SAF. */
  val device = DevicePreferences(application.getSharedPreferences("quaderno.device", Application.MODE_PRIVATE))
  /** Lotto CR · The computer which turns the recordings into words, when there is one. */
  val computerLink = computer ?: ComputerLink(application)
  /** Lotto F (Q7) · Registro durevole locale (fuori backup, 0 rete) sempre cablato; usa `scoped = false` in produzione. */
  private val activeTranscriptions: NotebookTranscriptions = transcriptions ?: NotebookTranscriptions(
    ledger = TranscriptionLedger(
      File(application.noBackupFilesDir, "quaderno-transcriptions"),
      TranscriptionOwner("local-device", "quaderno"),
    ),
    // With a computer the choice is only whether every recording is asked for by itself.
    preferences = { device.transcriptionPreferences(paired = computerLink.isLinked).let { if (it.paired) it.copy(pc = true) else it } },
    authorized = { info -> !info.locked && info.trashedAt == null },
  ).also { it.automatic = { !computerLink.isLinked || device.transcriptionPreferences().pc } }
  private val libraryDirectory = File(application.filesDir, "quaderno")
  val store = libraryDirectory.let { location ->
    if (transcriptions == null) NotebookStore(location, activeTranscriptions, scoped = false)
    else NotebookStore(location, transcriptions)
  }
  /** H1 / H3 · Dispatcher ordinato singolo-thread per le mutazioni dell'indice di ricerca (zero race D54 e debounce I/O). */
  @OptIn(ExperimentalCoroutinesApi::class)
  private val searchIndexDispatcher = Dispatchers.IO.limitedParallelism(1)
  private var searchFlushJob: Job? = null

  /** What the last saves still have to write in the index. A sync waits for them, or one of them could undo it. */
  private val indexWork = hashSetOf<Job>()

  /** One sync at a time, from the folders it reads to what it writes: an old answer never comes after a new one. */
  private val indexSync = Mutex()

  /** In order, one at a time. [block] never needs the main thread: who waits for it may be holding it. */
  private fun changeIndex(block: suspend () -> Unit) {
    val work = viewModelScope.launch(searchIndexDispatcher, start = CoroutineStart.LAZY) { block() }
    synchronized(indexWork) { indexWork += work }
    work.invokeOnCompletion { synchronized(indexWork) { indexWork -= work } }
    work.start()
  }

  private fun scheduleSearchFlush() {
    searchFlushJob?.cancel()
    searchFlushJob = viewModelScope.launch(searchIndexDispatcher) {
      delay(SEARCH_FLUSH_DEBOUNCE_MS)
      searchIndex.flush()
    }
  }

  private fun flushSearchIndexNowAsync() {
    viewModelScope.launch(searchIndexDispatcher) {
      searchFlushJob?.cancel()
      searchFlushJob = null
      searchIndex.flush()
    }
  }

  /** N5 · Indice di ricerca locale veloce, persistito fuori dal backup e aggiornato al salvataggio. */
  val searchIndex: NotebookSearchIndex = NotebookSearchIndex(File(application.noBackupFilesDir, "quaderno-search")).also { idx ->
    store.onNoteChanged = { doc ->
      // D54 · Sul thread IO del salvataggio, fuori dal monitor e prima che flush() ritorni.
      // Include copie, duplicazioni e la destinazione dello spostamento anche se la sorgente fallisce.
      if (doc.info.locked) {
        runCatching { WaveformCache.forget(doc.audioDigests()) }
      }
      if (doc.info.locked || doc.info.trashedAt != null) ThumbnailCache.forget(doc.info.id)
      if (doc.recordings.any { it.currentVersion == null }) computerWork.look()
      // H1 / H3 / M5 · Mutazioni serializzate in ordine: nessuna revisione stantia può mai resuscitare una nota D54,
      // e i salvataggi ordinari accodano il flush su disco con debounce (rimozioni/D54 invece persistono subito).
      changeIndex {
        val folders = context.notebookFolders()
        val allowed = DocumentKind.isSupported(doc.info.kind) && doc.info.trashedAt == null && !doc.info.locked &&
          doc.info.id != access.protectedId && folders.classified(doc.info.folderId) && !folders.inTrash(doc.info.folderId)
        if (allowed) {
          idx.upsert(doc, persist = false)
          pdfSearch.offer(idx.pendingPdfPages(doc))
          scheduleSearchFlush()
        } else {
          searchFlushJob?.cancel()
          idx.remove(doc.info.id, persist = true, minRevision = doc.revision)
        }
        viewModelScope.launch(Dispatchers.Main.immediate) {
          if (!allowed) pdfSearch.revoke(doc.info.id)
          searchRevision++
        }
      }
    }
    // A note which went to the trash, or in a folder which is not shown, leaves the search at once. For the others the
    // words are the same: the sync which follows every one of these actions reads the new card.
    store.onInfoChanged = { info, revision ->
      if (info.trashedAt != null) ThumbnailCache.forget(info.id)
      changeIndex {
        val folders = context.notebookFolders()
        if (info.trashedAt != null || !folders.classified(info.folderId) || folders.inTrash(info.folderId)) {
          searchFlushJob?.cancel()
          idx.remove(info.id, persist = true, minRevision = revision)
          viewModelScope.launch(Dispatchers.Main.immediate) {
            pdfSearch.revoke(info.id)
            searchRevision++
          }
        }
      }
    }
    store.onNotePurged = { id ->
      ThumbnailCache.forget(id)
      viewModelScope.launch(Dispatchers.Main.immediate) { heldTables.remove(id) }
      InkClipboard.noteGone(context, id)
      viewModelScope.launch(Dispatchers.Main.immediate) { pdfSearch.revoke(id) }
      changeIndex {
        searchFlushJob?.cancel()
        idx.remove(id, persist = true, minRevision = Long.MAX_VALUE)
        viewModelScope.launch(Dispatchers.Main.immediate) { searchRevision++ }
      }
    }
    store.onBatchPublished = { _ ->
      viewModelScope.launch(Dispatchers.Main.immediate) { syncSearchIndexAsync() }
    }
  }
  val media = if (openPdf == null) NotebookMedia(application, store) else NotebookMedia(application, store, openPdf)
  val reading = ReadingPositions(application.getSharedPreferences("quaderno.reading", Application.MODE_PRIVATE))
  /** Lotto CW · Where each voice was left. */
  val listeningPlaces = ListeningPlaces(application.getSharedPreferences("quaderno.reading", Application.MODE_PRIVATE))
  val files = NotebookFiles(application, store, media, printWriter)
  /** N6 + Lotto F · Condivisione verso altre app (PDF, PNG, audio pulito, trascrizione), vietata sulle note bloccate. */
  val share = NotebookShare(application, media, pdfWriter = printWriter, store = store)
  val player = NotebookPlayer(application, store)
  var voiceEdits by mutableStateOf(VoiceEditing(::editorInput))
    private set
  /** H2 · Bozze in memoria per tabelle e ricerca: sopravvivono alla rotazione senza mai finire nel Bundle IPC. */
  val editorDrafts = EditorDrafts { active ->
    if (session === active && !relocked) suggestTitle(active)
  }
  /** Lettura e cursore della nota aperta: in memoria per le rotazioni, nello stato salvato per un nuovo processo. */
  var editorPlace = EditorPlace()
    private set
  private var waitingPlace: Bundle? = saved["place"]
  var referenceTapes: Map<String, Set<String>> = emptyMap()
    private set
  private var waitingReferenceTapes: Bundle? = saved["referenceTapes"]

  fun keepReferenceTapes(noteId: String, tapes: Map<String, Set<String>>) {
    if (noteId != (referenceDoc?.info?.id ?: session?.noteId.takeIf { ownPlaces != null })) return
    referenceTapes = EditorPlace.capTapes(tapes)
  }

  init {
    // Si decide mentre Android salva: una nota protetta, anche altrove o da un istante, non lascia niente (D54).
    saved.setSavedStateProvider("place") {
      val state = session?.state?.value
      val waiting = waitingPlace
      fun locked(id: String?) = catalog.notes.any { it.id == id && it.locked }
      when {
        state == null -> waiting?.takeUnless { locked(EditorPlace.noteOf(it)) } ?: Bundle.EMPTY
        activeLocked || state.document.info.locked || locked(state.document.info.id) -> Bundle.EMPTY
        else -> editorPlace.save(state.document, state.index)
      }
    }
    saved.setSavedStateProvider("referenceTapes") {
      val ref = referenceDoc
      val waiting = waitingReferenceTapes
      fun locked(id: String?) = catalog.notes.any { it.id == id && it.locked }
      when {
        ref == null -> waiting?.takeUnless { locked(EditorPlace.noteOf(it)) } ?: Bundle.EMPTY
        ref.info.locked || locked(ref.info.id) -> Bundle.EMPTY
        else -> EditorPlace.saveReferenceTapes(ref, referenceTapes)
      }
    }
  }
  val libraryNavigation = LibraryNavigation()
  val aria = NotebookAria(viewModelScope, store, searchIndex, AriaGraphic(store, media)) { ariaAccess() }
  private val recording = NotebookRecording(application, store, makeRoom = { NotebookShare.clearOld(application, pendingShare) })

  // Q8 · Stato pre-esportazione unificato (formato, separato/unito, tagli manuali A4, policy elementi > A4).
  var exportFormat by mutableStateOf(NotebookFormat.PDF)
    private set
  var exportSeparate by mutableStateOf(false)
    private set
  var exportPageBreaks by mutableStateOf<Map<String, List<Float>>>(emptyMap())
    private set
  var exportOversizedPolicy by mutableStateOf(OversizedPolicy.SPLIT)
    private set
  var exportPreflight by mutableStateOf<ExportPreflight?>(null)
    private set
  var exportPreflightLoading by mutableStateOf(false)
    private set
  var exportPreflightError by mutableStateOf<String?>(null)
    private set
  private var exportPreflightJob: Job? = null
  private var exportPreflightGen = 0L
  private val pendingPrint = PendingPrint(saved)
  private var verifiedBreaks: Map<String, List<Float>> = emptyMap()

  // Q9c + Lotto F · Backup locale cifrato SAF persistito + selettore generazioni + confronto conflitto.
  var pendingBackupFolderPicker by mutableStateOf(false)
    private set
  var activeBackupTreeUri by mutableStateOf<Uri?>(null)
    private set
  var backupCatalog by mutableStateOf<BackupCatalog?>(null)
    private set
  var selectedBackupGenerationId by mutableStateOf<UUID?>(null)
    private set
  var conflictPromptOpen by mutableStateOf(false)
    private set
  var conflictDiff by mutableStateOf<ConflictDiffSummary?>(null)
    private set
  var conflictDiffLoading by mutableStateOf(false)
    private set
  private var conflictDiffJob: Job? = null

  var catalog by mutableStateOf(NotebookCatalog(emptyList(), 0))
    private set
  /** [catalog] is what is on the disk, or could not be read: before, it says nothing. */
  var libraryRead by mutableStateOf(false)
    private set
  /** D51 · Le note con registrazioni e niente di scritto: la sezione Registrazioni del cassetto. */
  var recordingsOnly by mutableStateOf(emptySet<String>())
    private set
  /** Notes with recovered strokes waiting to be saved into a separate note; refreshed off the UI thread. */
  var waitingInkNotes by mutableStateOf(emptySet<String>())
    private set
  private var startupUpkeepFinished = false
  private var lastTrashUpkeepElapsedMs: Long? = null
  private val recordingChecks = mutableMapOf<String, Pair<Long, Boolean>>()
  private var recordingScan: Job? = null
  /** Impostazioni (D55): una pagina sopra la biblioteca, come la nota. */
  var settingsOpen by mutableStateOf(saved.get<Boolean>("settings") == true)
    private set
  /** «Annulla» subito dopo un'eliminazione (N3): lo mostra la shell, l'azione la fa questo modello. */
  var undo by mutableStateOf<UndoOffer?>(null)
    private set
  private var shownSession by mutableStateOf<NotebookSession?>(null)
  var session: NotebookSession?
    get() = shownSession
    private set(value) {
      openNow = value?.noteId
      shownSession = value
    }
  /** [session] and [busy] for whoever writes the library from another thread. */
  @Volatile private var openNow: String? = null
  @Volatile private var busyNow = false
  var closing by mutableStateOf<NotebookSession?>(null)
    private set
  /** NUCLEO §1.7 · Seconda nota affiancata in sola lettura accanto all'editor attivo sul tablet. */
  var referenceDoc by mutableStateOf<NotebookDocument?>(null)
    private set
  /** At the side there is the open note itself, somewhere else: where it is being read there. Null: it is not at its own side. */
  var ownPlaces by mutableStateOf<ReadingPositions?>(null)
    private set
  /** Scelta a mano nel pannello (null = il tema): vale finché il pannello resta aperto, anche con ⇄ o sotto i 720 dp. */
  var referenceDark by mutableStateOf(saved.get<Boolean>("referenceDark"))
    private set
  fun chooseReferenceDark(dark: Boolean) {
    referenceDark = dark
    saved["referenceDark"] = dark
  }
  /** D54 · Nello stato salvato va solo l'id, e mai quello di una nota protetta: dopo la morte del processo resta chiusa. */
  private fun showReference(doc: NotebookDocument?, tapes: Map<String, Set<String>> = emptyMap()) {
    val previous = referenceDoc
    referenceDoc = doc
    if (doc != null) ownPlaces = null
    if (doc == null || doc.info.id != previous?.info?.id || tapes.isNotEmpty()) {
      referenceTapes = if (doc == null) emptyMap() else EditorPlace.capTapes(tapes)
    }
    if (doc == null || doc.info.locked) saved.remove<String>("reference") else saved["reference"] = doc.info.id
  }
  /** Schermo intero della nota aperta: appartiene alla finestra, quindi ⇄ lo lascia com'è. */
  var fullScreen by mutableStateOf(false)
    private set
  fun showFullScreen(active: NotebookSession, on: Boolean) {
    if (session !== active) return
    fullScreen = on
    saved["fullScreen"] = on
  }
  /** Lotto E (`ESPERIENZA.md:26`) · Scheda proprietà e statistiche della nota selezionata o aperta. */
  var noteDetails by mutableStateOf<Pair<dev.pampa.pampanotes.core.quaderno.storage.NoteDetailsSummary, String>?>(null)
    private set
  /** BLOCKER-2 / D54 · Difesa in profondità: mai esporre contatori/tag in chiaro di una nota bloccata non sbloccata. */
  val visibleNoteDetails: Pair<dev.pampa.pampanotes.core.quaderno.storage.NoteDetailsSummary, String>?
    get() = noteDetails?.takeIf { (summary, _) ->
      !summary.info.locked || summary.contentProtected ||
        summary.info.id in unlockedNoteIds ||
        (session?.noteId == summary.info.id && !relocked)
    }
  fun dismissNoteDetails() {
    noteDetails = null
  }
  /** Lotto E · Elenco dei tag attivi su note non bloccate e classificate (fuori cestino) per `NotebookTags`. */
  fun allUnlockedTags(folders: LibraryPreferences? = null): List<String> {
    val seen = LinkedHashMap<String, String>()
    for (info in catalog.notes) {
      if (info.locked || info.trashedAt != null) continue
      if (folders != null && (!folders.classified(info.folderId) || folders.inTrash(info.folderId))) continue
      for (tag in info.tags) {
        val label = java.text.Normalizer.normalize(tag.trim(), java.text.Normalizer.Form.NFC)
        val key = label.lowercase(java.util.Locale.ROOT)
        if (key.isNotEmpty() && key !in seen) seen[key] = label
      }
    }
    return seen.values.sortedBy { it.lowercase(java.util.Locale.ROOT) }
  }
  /** BLOCKER-1 / D54 · Difesa in profondità sul confine di resa: mai esporre una nota affiancata bloccata non sbloccata. */
  val visibleReferenceDoc: NotebookDocument?
    get() = referenceDoc?.takeIf { !it.info.locked || it.info.id in unlockedNoteIds }
  /** NUCLEO §5.1 / §5.4 · Documento di tipo o versione futuri aperto in sola lettura sulla rotta `editor:<id>`. */
  var unsupportedOpen by mutableStateOf<UnsupportedDocumentView?>(null)
    private set
  var closingUnsupported by mutableStateOf<UnsupportedDocumentView?>(null)
    private set
  /** BLOCKER #1 / D54 · Vero se un documento futuro bloccato va coperto dietro FluidLockedContent. */
  val unsupportedRelocked get() = unsupportedOpen?.info?.let { it.locked && it.id !in unlockedNoteIds } == true
  private var shownBusy by mutableStateOf(false)
  var busy: Boolean
    get() = shownBusy
    private set(value) {
      busyNow = value
      shownBusy = value
    }
  /** Said in passing, about something which has been done and can be seen: it goes away by itself, and nobody has to answer. */
  class Passing(val text: String, val number: Long)
  var passing by mutableStateOf<Passing?>(null)
    private set
  private var passed = 0L
    private set
  fun forgetPassing(said: Passing) { if (passing === said) passing = null }
  fun say(text: Int) = context.getString(text).let { if (text in IN_PASSING) pass(it) else message = it }

  /** Only to who is there: not over the cover of a note, nor to who comes back when it is old. */
  private fun pass(text: String) {
    if (foregroundGeneration.value != null && !relocked) passing = Passing(text, ++passed)
  }

  private var said by mutableStateOf<String?>(null)
  /** Ink which could not be put back. It is said after every other message, and none of them takes its place: that a voice has come back
   * does not say that the page has. */
  private var loss by mutableStateOf<String?>(null)
  var message: String?
    get() = said ?: loss
    set(value) { said = value }
  var preview by mutableStateOf<ImportPreview?>(null)
    private set
  var samsungReview by mutableStateOf<SamsungReview?>(null)
    private set
  private var samsungTargets = emptyList<SamsungTarget>()
  private var samsungUpdate: SamsungUpdate? = null
  var comparing by mutableStateOf(false)
    private set
  var batch by mutableStateOf<BatchReview?>(null)
    private set
  var importProgress by mutableStateOf<Pair<Int, Int>?>(null)
    private set
  /** Lotto CU · A backup of the app which came before, open to be looked at. */
  var oldLibrary by mutableStateOf<Pair<OldLibraryImport, OldLibraryReview>?>(null)
    private set
  /** Its notes are coming: until then whoever looks at the screen waits for them. */
  var bringing by mutableStateOf(false)
    private set
  var oldLibraryResult by mutableStateOf<OldLibraryResult?>(null)
    private set
  private var preparing: Job? = null
  val transcriptionRoute: TranscriptionPreferences?
    get() {
      if (transcriptions == null) {
        // Legge gli stati Compose sul main thread per mantenere reattivo `canTranscribe` mentre i thread IO leggono lo snapshot atomico.
        device.transcribeLocalMode
        device.transcribeOnPc
        computerLink.linked
      }
      return activeTranscriptions.route?.takeUnless { catalog.transcriptionUnavailable }
    }
  val canTranscribe get() = transcriptionRoute != null
  var transcriptionQueueVersion by mutableLongStateOf(0L)
    private set
  var transcriptionReview by mutableStateOf<TranscriptionReview?>(null)
    private set

  /** The words of a note which is on the screen, or which is being opened, are put there by whoever has it. */
  private val openNote = object : OpenNote {
    override fun isOpen(noteId: String) = busyNow || openNow == noteId

    override suspend fun receive(
      noteId: String, recordingId: String, parts: List<RecordingPart>, version: RecordingVersion, wanted: () -> Boolean,
    ): NotebookSession.Reception? {
      // One which has just been closed may still be on its way to the disk.
      ClosingNotebooks.await(libraryDirectory)
      return withContext(Dispatchers.Main.immediate) {
        val active = session
        // Something is moving notes or recordings, or this one is covered: later.
        fun free() = !busy && !activeLocked && !relocked && session === active
        if (busy) NotebookSession.Reception.LATER
        else if (active?.noteId != noteId) null
        else active.receiveTranscript(recordingId, parts, version, allowed = ::free, wanted = wanted).let { if (active.flush()) it else NotebookSession.Reception.LATER }
      }
    }
  }
  val computerWork = ComputerWork(viewModelScope, application, store, activeTranscriptions, computerLink, openNote, ::wordsHaveCome)
  var computerShown by mutableStateOf(false)
    private set
  fun showComputer(shown: Boolean) { computerShown = shown }

  private fun wordsHaveCome(words: HeardWords) {
    viewModelScope.launch {
      transcriptionQueueVersion++
      try { refresh() } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { /* The next read of the library shows them. */ }
      say(if (words.compare) R.string.qlottocr_arrived_beside else R.string.qlottocr_arrived)
    }
  }
  var savingIds by mutableStateOf<List<String>?>(null)
  var printPreview by mutableStateOf<PrintPreview?>(null)
    private set
  var retryDelivery by mutableStateOf<List<String>?>(null)
    private set
  /** N4b · Foto e testo ricevuti da «Condividi» in attesa che l'utente scelga la nota di destinazione. */
  var incomingShare by mutableStateOf<IncomingPhotoShare?>(null)
    private set
  /** N6 · Destinazione attiva dello scanner documenti (`engine-scan`). */
  sealed interface ScanTarget {
    /** [photo]: one picture as it is seen, instead of sheets to be cut out. */
    data class IntoOpenNote(val noteId: String, val pageId: String, val center: SheetPoint, val photo: Boolean = false) : ScanTarget
    data class NewNoteInFolder(val folderId: String) : ScanTarget
  }
  var scanTarget by mutableStateOf<ScanTarget?>(null)
    private set
  /** L5 · Scelta Foto vs PDF su scansione multipagina tenuta nel ViewModel per sopravvivere alle rotazioni. */
  var pendingScanChoice by mutableStateOf<FluidScanResult?>(null)
    private set
  /** N6 · File pronto per essere consegnato a `ACTION_SEND` (consumato da `QuadernoApp`). */
  var pendingShare by mutableStateOf<PreparedShare?>(null)
    private set
  /** N5 · Incrementa quando l'indice o il testo PDF in background si aggiorna, così la ricerca aperta si rinfresca. */
  var searchRevision by mutableIntStateOf(0)
    private set
  /** N5 · Salto pendente verso pagina e parola trovata da consumare all'apertura dell'editor. */
  var pendingSearchJump by mutableStateOf<SearchJump?>(null)
    private set
  /** N5 · Query inviata da «Cerca in tutte le note» dentro l'editor verso la barra di ricerca della biblioteca. */
  var pendingLibrarySearch by mutableStateOf<String?>(null)
    private set
  var pendingSearchReading by mutableStateOf(false)
    private set
  private var currentAccess by mutableStateOf(NoteAccess())
  /** D54/D74 · Whatever covers the note, its voice stops there: the headphones and the end of a call find nobody. */
  private var access
    get() = currentAccess
    set(value) {
      currentAccess = value
      if (value.covered) {
        NotebookListeningService.letGo(player)
        player.pause()
      }
    }
  private val unlockedNoteIds get() = access.grants
  private val backgroundGeneration get() = access.generation
  val activeLocked get() = access.protectedId != null
  val relocked get() = access.covered
  var authenticating by mutableStateOf(false)
    private set
  // null durante lo sfondo. Il numero distingue anche uno stop/resume avvenuto interamente su IO.
  private val foregroundGeneration = MutableStateFlow<Long?>(0L)

  // Revoke synchronous access to decoded page objects without waiting for a ZIP operation.
  @Volatile private var inkWindow = Any()
  private fun dropInkWindow() {
    inkWindow = Any()
    store.clearInkMemory()
  }

  @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
  private val memoryCallbacks = object : ComponentCallbacks2 {
    override fun onConfigurationChanged(config: Configuration) = Unit
    override fun onTrimMemory(level: Int) {
      dropInkWindow()
      // Another app for a moment is not a reason to draw the library again.
      if (level != ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) ThumbnailCache.clear()
    }
    override fun onLowMemory() {
      dropInkWindow()
      ThumbnailCache.clear()
    }
  }

  var closingLocked by mutableStateOf(false)
    private set
  val secureScreen: Boolean
    get() = activeLocked || closingLocked ||
      referenceDoc?.info?.locked == true ||
      (noteDetails?.first?.info?.locked == true && noteDetails?.first?.contentProtected == false) ||
      unsupportedOpen?.info?.locked == true || closingUnsupported?.info?.locked == true
  /** H13 · Versione del catalogo già sincronizzata con `searchIndex` (evita `store.catalog()` a ogni tasto). */
  @Volatile private var catalogVersion = 0L
  @Volatile private var syncedCatalogVersion = -1L
  @Volatile private var lastSyncUnreadable = 0
  private var indexSyncJob: Job? = null
  internal val pdfSearch: PdfSearchQueue = PdfSearchQueue(viewModelScope, context, store, searchIndex, media,
    permitted = { it != access.protectedId && it !in catalog.unsupported },
    changed = { searchRevision++ },
  )
  var importFolder: String
    get() = saved["folder"] ?: NoteInfo.ROOT
    set(value) { saved["folder"] = value }
  private val deferredActions = ArrayDeque<() -> Unit>()
  private var pageObserver: Job? = null
  private var openedWithoutTitle: Boolean
    get() = saved.get<Boolean>("openedUntitled") == true
    set(value) { saved["openedUntitled"] = value }
  private var openedFirstLine: String
    get() = saved.get<String>("openedFirstLine").orEmpty()
    set(value) { saved["openedFirstLine"] = value }
  private var titleExplicitlyEdited: Boolean
    get() = saved.get<Boolean>("titleEdited") == true
    set(value) { saved["titleEdited"] = value }

  fun expectImage(point: SheetPoint) {
    val current = session?.state?.value ?: return
    saved["imagePoint"] = doubleArrayOf(point.x, point.y)
    saved["imagePage"] = current.page.id
    saved["imageNote"] = current.document.info.id
  }

  /** [after] is the page of the open note which the PDF goes after. Null: it is a note of its own. */
  private data class PdfRequest(val source: String, val folder: String, val revision: Long, val uri: Uri, val after: String? = null)
  private var pdfRetry: PdfRequest? = null
  val canRetryPdf get() = pdfRetry != null
  private var inputSequence = 0L
  var addedPdf by mutableStateOf<String?>(null)
    private set

  fun editorInput() {
    inputSequence++
    pendingSearchJump = null
    editorDrafts.libraryVisit = null
  }
  fun clearPdfNotice(id: String) { if (addedPdf == id) addedPdf = null }

  /** With [here], the pages will go in the open note after the one which is shown now, and not in a new note. */
  suspend fun expectPdf(here: Boolean = false): Boolean {
    val active = session ?: return false
    if (busy || saved.get<String>("pdfNote") != null) return false
    // The external picker can outlive our process. Do not leave unsaved edits behind.
    editorDrafts.finishInput(active)
    val before = inputSequence
    if (!active.flush()) {
      if (session === active && active.state.value.save == SaveState.FAILED) message = context.getString(R.string.qn_failed)
      return false
    }
    if (busy || session !== active || before != inputSequence || saved.get<String>("pdfNote") != null) return false
    saved["pdfNote"] = active.noteId
    saved["pdfFolder"] = active.state.value.document.info.folderId
    saved["pdfRevision"] = active.state.value.document.revision
    if (here && active.state.value.document.paginated) saved["pdfAfter"] = active.state.value.page.id else saved.remove<String>("pdfAfter")
    return true
  }

  fun addPdf(uri: Uri?) = whenReady {
    val noteId = saved.remove<String>("pdfNote") ?: return@whenReady
    val folder = saved.remove<String>("pdfFolder") ?: return@whenReady
    val revision = saved.remove<Long>("pdfRevision") ?: return@whenReady
    val after = saved.remove<String>("pdfAfter")
    uri ?: return@whenReady
    importPdf(PdfRequest(noteId, folder, revision, uri, after))
  }

  fun retryPdf() {
    val request = pdfRetry ?: return
    dismissMessage()
    importPdf(request)
  }

  private fun importPdf(request: PdfRequest) {
    if (request.after != null) return whenUncovered { insertPdf(request, request.after) }
    val (noteId, folder, sourceRevision, uri) = request
    val input = inputSequence
    operation(R.string.qn_import_failed) {
      val active = requireNotNull(session)
      check(active.noteId == noteId && active.state.value.document.info.folderId == folder)
      context.notebookFolders().requireFolder(folder)
      if (!active.flush()) {
        message = context.getString(R.string.qn_failed)
        return@operation
      }
      val imported = try { withContext(Dispatchers.IO) {
        val source = File.createTempFile("qn-pdf-import-", ".tmp", context.cacheDir)
        try {
          files.receive(uri, source, 512L shl 20)
          val fresh = media.pdfNote(source, files.title(uri), folder)
          context.notebookFolders().requireFolder(folder)
          ensureActive()
          store.save(fresh, mapOf(fresh.assets().single().sha256 to source))
        } finally { source.delete() }
      } } catch (failure: FluidViewerException) {
        if (failure.failure != FluidViewerFailure.Unsupported || failure.cause != null ||
          failure.notice != null) throw failure
        // The isolated engine failed to start before publication. Keep the temporary
        // picker grant in memory only. A retry can never repeat a completed save.
        pdfRetry = request
        message = context.getString(R.string.qn_pdf_service_wait)
        return@operation
      }
      // Saving the new file and leaving the old editor have separate outcomes. A recording
      // or further changes on the original always take precedence over switching the screen.
      refresh()
      if (session !== active || input != inputSequence || voiceEdits.source != null || saved.get<String>("micNote") == noteId ||
        !active.finishEditorIfSaved(sourceRevision)) {
        // Do not steal focus or interrupt a stroke with a modal dialog.
        addedPdf = imported.info.id
        return@operation
      }
      player.stop()
      val path = previousNotes
      leaveEditor(active)
      // L1 · Il PDF nasce dalla nota aperta: Indietro ci torna.
      activate(imported, returnTo = path + noteId)
    }
  }

  /** The pages of a PDF inside the open note: a step like the others, also while a lesson is recorded. */
  private fun insertPdf(request: PdfRequest, after: String) = operation(R.string.qn_import_failed) {
    val active = requireNotNull(session)
    check(active.noteId == request.source)
    // Here until the note on the disk has it. If the app dies before, the next opening of the note has neither the pages nor this.
    val file = withContext(Dispatchers.IO) { File.createTempFile("qn-pdf-import-", ".tmp", context.cacheDir) }
    var kept = false
    try {
      val pages = withContext(Dispatchers.IO) {
        files.receive(request.uri, file, 512L shl 20)
        media.pdfNote(file, "", request.folder).pages
      }
      check(session === active && !relocked)
      kept = active.insertPdf(after, pages, file) { CoroutineScope(Dispatchers.IO).launch { file.delete() } }
      if (!kept) message = context.resources.getQuantityString(R.plurals.qlottocc_pdf_too_many, pages.size, pages.size)
      // Its words are read from the note on the disk: what opens now must find them there.
      else if (!active.flush()) message = context.getString(R.string.qn_failed)
    } catch (failure: FluidViewerException) {
      if (failure.failure != FluidViewerFailure.Unsupported || failure.cause != null || failure.notice != null) throw failure
      pdfRetry = request
      message = context.getString(R.string.qn_pdf_service_wait)
    } finally {
      if (!kept) withContext(NonCancellable + Dispatchers.IO) { file.delete() }
    }
  }

  /** What was chosen for a protected note, which the system's picker has covered meanwhile. It goes in when the note is opened again. */
  private var chosenBefore: Pair<NotebookSession, () -> Unit>? = null

  private fun whenUncovered(action: () -> Unit) {
    val active = session
    if (active != null && relocked) chosenBefore = active to action else action()
  }

  private fun uncovered(active: NotebookSession) {
    val (owner, action) = chosenBefore ?: return
    chosenBefore = null
    if (owner === active) whenReady { if (session === active) whenUncovered(action) }
  }

  private fun whenReady(action: () -> Unit) {
    if (busy) deferredActions.addLast(action) else action()
  }

  private val context get() = getApplication<Application>()

  private var inkWarningShown = false
  var separateInk by mutableStateOf<SeparateInk?>(null)
    private set

  fun postponeInk() {
    separateInk?.postpone()
    separateInk = null
  }

  fun keepInk() = operation(R.string.qn_write_failed) {
    val offer = separateInk ?: return@operation
    val current = session ?: return@operation
    if (relocked || activeLocked) return@operation
    val generation = backgroundGeneration
    val name = context.getString(R.string.qn_ink_copy_title)
    withContext(Dispatchers.IO) {
      context.libraryPreferences.updateData { folders ->
        store.keepInk(offer, name) { info ->
          ensureActive()
          session === current && backgroundGeneration == generation && !activeLocked && !relocked &&
            folders.classified(info.folderId) && !folders.inTrash(info.folderId)
        }
        folders
      }
    }
    separateInk = null
    refresh()
    if (session === current && backgroundGeneration == generation) {
      say(R.string.qn_ink_copy_done)
    }
  }

  private fun warnInkUnavailable() {
    if (!inkWarningShown && message == null) {
      inkWarningShown = true
      message = context.getString(R.string.qn_ink_unavailable)
    }
  }

  private suspend fun restoreInk(id: String? = null): InkRecoveryReport = withContext(Dispatchers.IO) {
    var report = InkRecoveryReport(unavailable = true)
    try {
      // Exclude folder moves and changes of classification for the entire check and publication.
      context.libraryPreferences.updateData { folders ->
        val allowed: (NoteInfo) -> Boolean = { info ->
          ensureActive()
          folders.classified(info.folderId) && !folders.inTrash(info.folderId)
        }
        report = if (id == null) store.recoverInk(File(context.noBackupFilesDir, "quaderno-ink"), allowed)
          else store.retryInk(id, allowed)
        folders
      }
    } catch (_: java.io.IOException) {
      // The main PN save and recording recovery still work without this extra safeguard.
    }
    report
  }

  private fun afterwards(text: String) { loss = listOfNotNull(loss, text).distinct().joinToString("\n\n") }

  private fun showInkReport(ink: InkRecoveryReport) {
    // What the open note has set aside is offered on its own, and the prompt says it better. The rest has gone.
    val gone = if (separateInk == null) ink.interrupted else ink.interrupted - ink.aside
    when {
      gone > 0 -> afterwards(context.getString(R.string.qn_ink_interrupted))
      ink.unavailable && !inkWarningShown -> {
        inkWarningShown = true
        afterwards(context.getString(R.string.qn_ink_unavailable))
      }
      ink.restoredStrokes > 0 && message == null && separateInk == null -> message = context.getString(R.string.qn_ink_recovered)
    }
  }

  init {
    context.registerComponentCallbacks(memoryCallbacks)
    store.onInkUnavailable = { viewModelScope.launch { warnInkUnavailable() } }
    operation(R.string.qn_open_failed) {
      // Con il disco già pronto nessuna attesa sospende davvero, e la ripresa userebbe proprietà che il costruttore
      // non ha ancora creato. Il resto comincia quando il costruttore è finito.
      yield()
      ClosingNotebooks.await(libraryDirectory)
      media.cleanAbandonedCopies()
      InkClipboard.sweepOnce(context)
      NoteTextClipboard.onCopied = InkClipboard::copiedText
      withContext(Dispatchers.IO) {
        deleteShareTree(File(context.cacheDir, SHARE_DIR))
        deleteShareTree(File(context.cacheDir, SCAN_STAGING_DIR))
        deleteShareTree(File(context.cacheDir, FLUID_SCAN_DIR))
        NotebookShare.sweepOnce(context)
        AssistantExport.sweepOnce(context)
        LocalBackupManager.cleanAbandonedStaging(context)
        QuadernoSelfCheck.sweepAbandoned(context)
        if (!runCatching { AudioWaveform.sweepAbandoned(context.cacheDir) }.getOrDefault(false)) {
          android.util.Log.w("QuadernoWaveform", "Pulizia incompleta, nuovo tentativo al prossimo avvio")
        }
      }
      val ink = restoreInk()
      withContext(Dispatchers.IO) {
        try { ArrivingFolders(context).sweep(::foldersInUse) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { /* The next time. */ }
      }
      refresh()
      // M3 · Prima la registrazione interrotta e la nota da riprendere; il cestino viene dopo, e un suo guasto non le
      // ferma mai.
      var failure: Exception? = null
      try {
        recoverAndResume()
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (error: Exception) {
        failure = error
      }
      upkeepTrash()
      startupUpkeepFinished = true
      InkClipboard.sweepCuts(context, store::hasStoredFile)
      // Also when the note does not open: what has been lost is not said twice.
      showInkReport(ink)
      failure?.let {
        // What has been said of the voice is not said again: the error comes first, and does not take its place.
        said?.let(::afterwards)
        throw it
      }
    }
    viewModelScope.launch {
      // Also if the disk refuses: then what there is to say is the error.
      snapshotFlow { busy }.first { !it }
      libraryRead = true
    }
    player.permit = ::mayListen
    viewModelScope.launch {
      player.state.collect { playback ->
        // A cut which is being tried is not a lesson which is being heard.
        if (playback.partId == null || playback.preview) listeningPlaces.flush()
        else session?.let { listeningPlaces.follow(it.state.value.document, playback) }
      }
    }
    // Lotto CX · A disk can say no once. What it has refused is offered again by itself, once; then it is of whoever is there, or of the
    // next time they come back.
    viewModelScope.launch {
      snapshotFlow { session }.collectLatest { active ->
        var offered: NotebookDocument? = null
        active?.state?.map { state -> state.document.takeIf { state.save == SaveState.FAILED } }?.distinctUntilChanged { old, new -> old === new }
          ?.collectLatest { refused ->
            if (refused != null && refused !== offered) {
              offered = refused
              delay(RETRY_MS)
              active.retry()
            }
          }
      }
    }
    // A note which has been closed, an import or a request which has just ended, another computer.
    viewModelScope.launch {
      snapshotFlow { Triple(session?.noteId, busy, computerLink.linked) }.collect { (_, waiting, _) -> if (!waiting) computerWork.look() }
    }
    viewModelScope.launch {
      computerWork.state.map { it::class to (it as? ComputerState.Working)?.hearing?.recordingId }.distinctUntilChanged().collect { transcriptionQueueVersion++ }
    }
    viewModelScope.launch {
      NotebookCapture.state.collect { state ->
        val part = state.partId ?: return@collect
        if (state.terminal) whenReady {
          if (session?.state?.value?.document?.draft?.partId == part) recoverRecording()
        }
      }
    }
  }

  /** The voices which wait in their drafts go into their notes, when they fit. */
  private suspend fun recoverDrafts(folders: LibraryPreferences): NotebookRecording.Recovery {
    val known = catalog.notes.filter { folders.classified(it.folderId) }.mapTo(hashSetOf()) { it.id }
    val recovery = recording.recover(catalog.copy(
      recordingDrafts = catalog.recordingDrafts.intersect(known),
      durations = catalog.durations.filterKeys { it in known },
      unreadable = catalog.unreadable + catalog.notes.size - known.size,
    ))
    if (recovery.notice != null) {
      message = context.getString(recovery.notice)
      refresh()
    }
    return recovery
  }

  /**
   * Lotto CX · What was left half done for want of room, or for an error which has passed: whoever comes back has perhaps just thrown away a film.
   * Nothing is said when it does not work yet, and nothing is touched under a pen.
   */
  private fun takeUpAgain() {
    val active = session
    if (busy || relocked) return
    if (active != null && active.state.value.save == SaveState.FAILED) active.retry()
    viewModelScope.launch {
      if (active != null) {
        val part = active.state.value.document.draft?.partId ?: return@launch
        if (!recording.canRecover(part)) return@launch
        if (session === active && !busy && !relocked && !editorDrafts.marking(active) && active.state.value.document.draft?.partId == part) recoverRecording()
      } else if (catalog.recordingDrafts.isNotEmpty()) {
        val folders = context.notebookFolders()
        val waiting = catalog.notes.filter { it.id in catalog.recordingDrafts && folders.classified(it.folderId) }.mapTo(hashSetOf()) { it.id }
        if (recording.canRecover(waiting) && session == null && !busy) operation(R.string.qn_record_incomplete) { recoverDrafts(folders) }
      }
    }
  }

  private suspend fun recoverAndResume() {
    val folders = context.notebookFolders()
    device.retainCollapsed(folders.folders.keys)
    val recovery = recoverDrafts(folders)
    // Android can end the process again while the note is still being read. What says where it was stays until it is back.
    val previous = saved.get<String>("note")
    val previousPage = saved.get<String>("page")
    val previousUnsupported = saved.get<String>("unsupported")
    val previousReference = saved.get<String>("reference")
    val previousFullScreen = saved.get<Boolean>("fullScreen") == true
    val resume = recovery.active ?: previous
    val place = waitingPlace.takeIf { previous == resume }
    if (resume != null) {
      try {
        val opening = prepareEditor(resume)
        val page = previousPage?.takeIf { id -> previous == resume && opening.document.pages.any { it.id == id } }
          ?: EditorPlace.pageNear(place, opening.document)
        // Dopo la morte del processo la pila delle note di prima resta: Indietro torna dove si era.
        activate(opening.document, page, returnTo = if (resume == previous) previousNotes else emptyList(), opening,
          EditorPlace.restore(place, opening.document))
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (gone: Exception) {
        for (key in listOf("note", "page", "unsupported", "reference")) saved.remove<Any>(key)
        waitingPlace = null
        waitingReferenceTapes = null
        throw gone
      }
      waitingPlace = null
      saved.remove<String>("unsupported")
      if (resume == previous) {
        session?.let { showFullScreen(it, previousFullScreen) }
        if (previousReference != null) restoreReference(previousReference)
      }
      waitingReferenceTapes = null
      if (referenceDoc == null && ownPlaces == null) {
        saved.remove<String>("reference")
        saved.remove<Boolean>("referenceDark")
        referenceDark = null
      }
    } else {
      saved.remove<String>("page")
      saved.remove<String>("reference")
      waitingPlace = null
      waitingReferenceTapes = null
      if (previousUnsupported == null) return
      val inspection = runCatching { withContext(Dispatchers.IO) { store.inspect(previousUnsupported) } }.getOrNull()
      if (inspection != null && !inspection.supported && inspection.info.trashedAt == null &&
        folders.classified(inspection.info.folderId) && !folders.inTrash(inspection.info.folderId)
      ) {
        unsupportedOpen = UnsupportedDocumentView(inspection.info, inspection.containerVersion)
      } else saved.remove<String>("unsupported")
    }
  }

  /** Riapre la nota affiancata. Senza un'autenticazione una nota protetta non torna, e un guasto non ferma l'avvio. */
  private suspend fun restoreReference(id: String) {
    val active = session ?: return
    if (id == active.noteId) {
      if (!activeLocked) showBesideItself(active)
      return
    }
    val doc = try {
      val inspection = withContext(Dispatchers.IO) { store.inspect(id) }
      if (!inspection.supported || inspection.info.locked) return
      loadVisible(id)
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      return
    }
    if (doc.info.locked || session !== active || active.noteId == id || referenceDoc != null) return
    showReference(doc, EditorPlace.restoreReferenceTapes(waitingReferenceTapes, doc))
  }

  /** D52 · All'avvio, dopo tutto il resto: una prova la sostituisce per simulare un guasto. */
  private suspend fun upkeepTrash() {
    try {
      finishFolders()
      val upkeep = trashUpkeep
      if (upkeep != null) upkeep() else expireTrash()
      lastTrashUpkeepElapsedMs = elapsed()
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      // L'albero o il disco non rispondono: il cestino aspetta la prossima apertura, senza togliere niente.
    }
  }

  fun requestRecordingPermission(appendToRecordingId: String? = null) {
    editorInput()
    saved.remove<String>("micCreateFolder")
    saved["micNote"] = session?.state?.value?.document?.info?.id
    if (appendToRecordingId != null) saved["micAppendRecording"] = appendToRecordingId
    else saved.remove<String>("micAppendRecording")
  }

  /** Q7 · Richiede permesso microfono per creare una nuova nota vocale dalla biblioteca (senza creare note vuote se negato). */
  fun requestNewVoiceNote(folderId: String): Boolean {
    if (busy || session != null) return false
    saved.remove<String>("micNote")
    saved.remove<String>("micAppendRecording")
    saved["micCreateFolder"] = folderId
    return true
  }

  fun permissionResult(granted: Boolean) = whenReady {
    val createFolder = saved.remove<String>("micCreateFolder")
    if (createFolder != null) {
      if (!granted) {
        message = context.getString(R.string.qn_permission_mic)
        return@whenReady
      }
      if (session != null) return@whenReady
      operation(R.string.qn_cannot_record) {
        val folders = context.notebookFolders()
        folders.requireFolder(createFolder)
        if (folders.inTrash(createFolder)) throw UnclassifiedFolder()
        val paper = folders.paper(createFolder, device.defaultPaper)
        val spacing = folders.spacing(createFolder, device.defaultSpacing)
        val first = NotePage(paper = paper)
          .withPaperSpacing(spacing)
          .withPaperTint(folders.tint(createFolder))
          .withPaperTemplate(folders.template(createFolder))
        val fresh = NotebookDocument(info = NoteInfo(folderId = createFolder), pages = listOf(first), paginated = false)
        val created = withContext(Dispatchers.IO) { store.save(fresh) }
        activate(created)
        bornBlank = session?.state?.value?.document
        refresh()
        val current = session ?: return@operation
        player.stop()
        if (!recording.begin(current, quiet = player::stop)) {
          message = context.getString(R.string.qn_cannot_record)
          if (current.state.value.document.draft != null) whenReady { recoverRecording() }
        }
      }
      return@whenReady
    }
    val id = saved.remove<String>("micNote") ?: return@whenReady
    val appendId = saved.remove<String>("micAppendRecording")
    val current = session ?: return@whenReady
    // H4 / D54 · Non avvia mai la registrazione su una nota ribloccata dopo lo sfondo durante il dialogo di permesso.
    if (relocked || current.state.value.document.info.id != id) return@whenReady
    if (!granted) {
      message = context.getString(R.string.qn_permission_mic)
      return@whenReady
    }
    operation(R.string.qn_cannot_record) {
      if (relocked || session !== current) return@operation
      player.stop()
      if (!recording.begin(current, appendToRecordingId = appendId, quiet = player::stop)) {
        message = context.getString(R.string.qn_cannot_record)
        if (current.state.value.document.draft != null) whenReady { recoverRecording() }
      }
    }
  }

  /** Q7 · Elenco note compatibili per «Sposta registrazione» (esclude cestino, future, sorgente e downgrade D54). */
  suspend fun moveRecordingCandidates(sourceId: String, sourceLocked: Boolean): List<NoteInfo> {
    val folders = context.notebookFolders()
    val unsupportedIds = catalog.unsupported
    val waiting = catalog.recordingDrafts.toSet()
    return catalog.notes.filter { info ->
      info.id != sourceId &&
        info.id !in unsupportedIds &&
        // A note which still waits for its own voice cannot take another one.
        info.id !in waiting &&
        DocumentKind.isSupported(info.kind) &&
        info.trashedAt == null &&
        folders.classified(info.folderId) &&
        !folders.inTrash(info.folderId) &&
        (!sourceLocked || info.locked)
    }.sortedByDescending { it.updatedAt }
  }

  /** Q7 · Sposta una registrazione completa in un'altra nota (commit atomico target-prima, guardie D54, riapertura sicura). */
  fun moveRecording(
    recordingId: String,
    targetNoteId: String,
    authenticator: NoteAuthenticator? = null,
  ) = operation(R.string.qlottoc_voice_move_failed) {
    val active = session ?: return@operation
    if (relocked) return@operation
    val sourceId = active.noteId
    if (sourceId == targetNoteId) return@operation
    if (active.state.value.document.draft != null || isActiveRecording()) {
      message = recordingBlock()
      return@operation
    }
    var bgBefore = backgroundGeneration
    player.stop()
    if (!active.flush()) {
      message = context.getString(R.string.qn_failed)
      return@operation
    }
    if (relocked || backgroundGeneration != bgBefore || session !== active) return@operation
    val sourceRev = active.state.value.document.revision
    val folders = context.notebookFolders()
    val allowedNote: (NoteInfo) -> Boolean = { info ->
      DocumentKind.isSupported(info.kind) &&
        info.id !in catalog.unsupported &&
        info.trashedAt == null &&
        folders.classified(info.folderId) &&
        !folders.inTrash(info.folderId)
    }
    val targetInspect = withContext(Dispatchers.IO) { store.inspect(targetNoteId) }
    if (relocked || backgroundGeneration != bgBefore || session !== active) return@operation
    if (!targetInspect.supported || !allowedNote(targetInspect.info)) {
      throw UnclassifiedFolder()
    }
    val sourceLocked = active.state.value.document.info.locked
    if (sourceLocked && !targetInspect.info.locked) {
      throw LockedNoteActionBlocked()
    }
    // H4 / D54 · Autentica anche la nota destinazione se è bloccata e non ancora sbloccata in sessione.
    var unlockedTarget = false
    if (targetInspect.info.locked && targetNoteId !in unlockedNoteIds) {
      if (!authenticateLock(authenticator, R.string.qlock_prompt_open, targetInspect.info.title, targetNoteId = targetNoteId)) {
        return@operation
      }
      if (relocked || session !== active) return@operation
      // Se la sorgente è bloccata, uno sfondo durante l'auth ha già revocato lo sblocco; se è sbloccata,
      // il fallback PIN di sistema (`ON_STOP`) è atteso e aggiorniamo `bgBefore` dopo il successo.
      if (sourceLocked && backgroundGeneration != bgBefore) return@operation
      if (!sourceLocked) bgBefore = backgroundGeneration
      access = access.grant(targetNoteId)
      unlockedTarget = true
    }
    var leftEditor = false
    var stillUnlocked = false
    val prevPath = previousNotes
    try {
      if (relocked || backgroundGeneration != bgBefore || session !== active) return@operation
      if (!active.finishEditorIfSaved(sourceRev)) {
        message = context.getString(R.string.qn_wait)
        return@operation
      }
      // A word tapped while the note was being saved: its recording is about to leave.
      player.stop()
      stillUnlocked = !relocked && sourceId in unlockedNoteIds && backgroundGeneration == bgBefore
      clearReference()
      leaveEditor(active)
      leftEditor = true
      val moving = active.state.value.document.recordings.firstOrNull { it.id == recordingId }
      val moved = withContext(Dispatchers.IO) {
        store.moveRecording(sourceId, targetNoteId, recordingId, allowedNote)
      }
      if (moving != null) listeningPlaces.moved(moving, moved.target, moved.recordingId)
      message = context.getString(R.string.qlottoc_voice_moved)
    } finally {
      if (unlockedTarget && targetNoteId != sourceId) {
        access = access.revoke(targetNoteId)
      }
      if (leftEditor && currentCoroutineContext().isActive) {
        refresh()
        // H4 · Mantiene `closingLocked` attivo durante tutto il reload su disco (zero cadute di `FLAG_SECURE`
        // e zero `BiometricPrompt` in background); ripristina lo sblocco solo in modo sincrono prima di `activate`.
        val reloaded = runCatching { prepareEditor(sourceId) }.getOrNull()
        if (reloaded != null) {
          if (stillUnlocked && backgroundGeneration == bgBefore) {
            access = access.grant(sourceId)
          }
          closing = null
          closingLocked = false
          activate(reloaded, returnTo = prevPath)
        } else {
          closing = null
          closingLocked = false
        }
      }
    }
  }

  /** Q6 · Riprova in modo non distruttivo la conversione Samsung estraendo il `.sdocx` privato in staging. */
  fun retrySamsungConversion() = operation(R.string.qn_import_failed) {
    val active = session ?: return@operation
    if (relocked) return@operation
    if (preview != null || batch != null) {
      message = context.getString(R.string.qn_wait)
      return@operation
    }
    val docBefore = active.state.value.document
    if (docBefore.info.locked) throw LockedNoteActionBlocked()
    if (docBefore.draft != null || isActiveRecording()) {
      message = recordingBlock()
      return@operation
    }
    val sdocxAsset = docBefore.originals.firstOrNull {
      it.mime == "application/sdocx" && it.sha256 !in docBefore.missingMedia
    }
    if (sdocxAsset == null) {
      message = context.getString(R.string.qlottoc_samsung_retry_unavailable)
      return@operation
    }
    val bgBefore = backgroundGeneration
    if (!active.flush()) {
      message = context.getString(R.string.qn_failed)
      return@operation
    }
    if (relocked || backgroundGeneration != bgBefore || session !== active) return@operation
    val doc = active.state.value.document
    val folder = doc.info.folderId
    val folders = context.notebookFolders()
    folders.requireFolder(folder)
    if (folders.inTrash(folder)) throw UnclassifiedFolder()
    val tempDirRef = java.util.concurrent.atomic.AtomicReference<File?>(null)
    try {
      val prepared = withContext(Dispatchers.IO) {
        val task = currentCoroutineContext()
        // M3 · Prefisso `quaderno-import-` coperto dallo sweep automatico all'avvio di `NotebookMedia`.
        val dir = Files.createTempDirectory(context.cacheDir.toPath(), "quaderno-import-").toFile()
        tempDirRef.set(dir)
        val sourceFile = File(dir, "source.sdocx")
        val scratch = File(dir, "staging").also { check(it.mkdir()) }
        store.extractOriginalAsset(doc.info.id, sdocxAsset, sourceFile) { info ->
          !info.locked && info.trashedAt == null &&
            folders.classified(info.folderId) && !folders.inTrash(info.folderId)
        }
        val converted = SamsungImport.prepare(sourceFile, scratch) { task.ensureActive() }
        sourceFile.delete()
        ImportPreview(
          directory = dir,
          folder = folder,
          documents = listOf(converted.document.withFlowingText(context, imported = true)),
          files = converted.assets,
          kind = IncomingKind.SAMSUNG,
          samsungCheckFailed = false,
          samsung = null,
          allowRetryDuplicate = true,
        )
      }
      if (!flushAndCloseActive()) {
        withContext(NonCancellable + Dispatchers.IO) { prepared.directory.deleteRecursively() }
        tempDirRef.set(null)
        return@operation
      }
      preview = prepared
      tempDirRef.set(null)
    } finally {
      tempDirRef.getAndSet(null)?.let { dir ->
        withContext(NonCancellable + Dispatchers.IO) { dir.deleteRecursively() }
      }
    }
  }

  fun recoverRecording() = operation(R.string.qn_record_incomplete) {
    val current = session ?: return@operation
    val live = NotebookCapture.state.value
    val draft = current.state.value.document.draft
    val id = draft?.partId ?: live.partId ?: return@operation
    if (live.partId == id && !live.terminal) return@operation
    val recorded = recording.commit(current, id)
    if (recorded && live.phase == MicPhase.FAILED) {
      message = context.getString(R.string.qn_record_ended)
    }
    if (!recorded && message == null) message = context.getString(R.string.qn_record_empty)
    refresh()
  }

  override fun onCleared() {
    context.unregisterComponentCallbacks(memoryCallbacks)
    listeningPlaces.flush()
    foregroundGeneration.value = null
    dropInkWindow()
    access.protectedId?.let(::revokeClipboard)
    clearReference()
    indexSyncJob?.cancel()
    pdfSearch.cancel()
    store.onInkUnavailable = null
    closeOldLibrary()
    session?.let {
      editorDrafts.finishInput(it)
      editorDrafts.retireInput(it)
      ClosingNotebooks.release(libraryDirectory, it)
    }
    store.onNoteChanged = null
    store.onNotePurged = null
    store.onInfoChanged = null
    store.onBatchPublished = null
    // HIGH-2 / MEDIUM-2 · Flush e close dell'indice sempre sul dispatcher seriale I/O (mai sul main thread, zero race su searchFlushJob).
    // Whoever opens the app again waits for it: an index written late would bring back a note protected in the meantime.
    val idx = searchIndex
    ClosingNotebooks.release(libraryDirectory) {
      withContext(searchIndexDispatcher) {
        searchFlushJob?.cancel()
        searchFlushJob = null
        idx.flush()
        idx.close()
      }
    }
    editorDrafts.clear()
    editorPlace.clearObjects()
    editorPlace = EditorPlace()
    voiceEdits.clearSensitiveDrafts()
    activeBackupTreeUri = null
    exportPreflightJob?.cancel()
    TextTableRenderer.clearCache()
    aria.dismiss()
    printPreview?.file?.delete()
    val pendingFile = pendingShare
    pendingShare = null
    scanTarget = null
    pendingScanChoice = null
    referenceDoc = null
    referenceTapes = emptyMap()
    if (pendingFile != null) CoroutineScope(Dispatchers.IO).launch { pendingFile.delete() }
    val group = batch?.pending
    val single = preview?.directory
    val sharedDir = incomingShare?.batchDir
    incomingShare = null
    if (group != null || single != null || sharedDir != null) CoroutineScope(Dispatchers.IO).launch {
      group?.close()
      single?.let(::deleteShareTree)
      sharedDir?.let(::deleteShareTree)
    }
    player.close()
    super.onCleared()
  }

  private fun operation(failure: Int, block: suspend () -> Unit) {
    if (busy) {
      message = context.getString(R.string.qn_wait)
      return
    }
    busy = true
    viewModelScope.launch {
      try {
        block()
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (error: Exception) {
        val group = batch != null
        if (error is SamsungCheckUnavailable && !group) preview = preview?.copy(samsungCheckFailed = true)
        if (error is ImportAwaitingConfirmation || error is SamsungAlreadyImported) {
          cancelBatch()
          cancelImport()
          try {
            refresh()
          } catch (cancelled: CancellationException) {
            throw cancelled
          } catch (_: Exception) {
            // A later catalog read can finish recovery.
          }
        }
        val label = when {
          error is InkRecoveryPending -> R.string.qn_ink_pending
          error is LockedNoteActionBlocked -> R.string.qlock_action_blocked
          error is UnsupportedDocument -> if (failure == R.string.qn_import_failed)
            R.string.qmulti_unsupported_import else R.string.qmulti_unsupported_action
          error is FigureOutsidePage -> R.string.qn_photo_overflow
          error is UnclassifiedFolder -> R.string.qlibrary_unclassified
          error is ImportAwaitingConfirmation -> R.string.qn_import_already_saved
          error is SamsungAlreadyImported -> if (group) R.string.qn_samsung_conflict else R.string.qn_samsung_known
          error is SamsungCheckUnavailable -> if (group) R.string.qn_samsung_retry else R.string.qn_source_unknown
          importProblem(error) != null -> requireNotNull(importProblem(error))
          error is ChangedTranscriptionReview -> R.string.qn_orders_changed
          error is ChangedTranscriptionRoute -> if (failure == R.string.qn_transcription_failed)
            R.string.qn_orders_changed else R.string.qn_import_route_changed
          error is NoImportSpace -> R.string.qn_import_space
          (failure == R.string.qn_import_failed || failure == R.string.qn_samsung_mismatch) && error.isNoSpace() -> R.string.qn_import_space
          error is NoRecordingSpace -> R.string.qn_record_space
          error is UnavailableAudio -> R.string.qn_save_error_audio
          error is MissingMedia -> R.string.qlottocu_share_missing
          error is RecordingInBoth -> R.string.qlottodc_in_both
          error is StaleRevision && failure == R.string.qn_samsung_mismatch -> failure
          error is StaleRevision -> R.string.qn_export_changed
          error is SecurityException && failure == R.string.qn_import_failed -> R.string.qn_import_secure
          else -> failure
        }
        message = context.getString(label)
      } finally {
        busy = false
        // Whoever cancels this work still wants what came in the meantime, now and not on top of the next thing.
        while (viewModelScope.isActive && !busy && deferredActions.isNotEmpty()) deferredActions.removeFirst().invoke()
      }
    }
  }

  private suspend fun refresh() {
    val before = catalog.notes.mapNotNullTo(hashSetOf()) { info -> info.id.takeIf { info.locked } }
    val (nextCatalog, waitingInk) = withContext(Dispatchers.IO) {
      store.catalog() to store.notesWithWaitingInk()
    }
    catalog = nextCatalog
    libraryRead = true
    waitingInkNotes = waitingInk
    val (locked, open) = catalog.notes.partition { it.locked }
    // Protected from somewhere else: nobody has said what is recorded in it. Of the open one it is known, and the others keep their own.
    val protectedNow = locked.filter { it.id !in before }
    val heard = session?.state?.value?.document
    if (protectedNow.any { it.id != heard?.info?.id }) WaveformCache.clear()
    else if (protectedNow.isNotEmpty()) heard?.let { WaveformCache.forget(it.audioDigests()) }
    reading.protect(locked.mapTo(hashSetOf()) { it.id }, open.mapTo(hashSetOf()) { it.id })
    listeningPlaces.protect(locked.mapTo(hashSetOf()) { it.id }, open.mapTo(hashSetOf()) { it.id })
    // D54 · The pane still holds the copy read before the note was protected.
    referenceDoc?.info?.let { shown -> if (!shown.locked && locked.any { it.id == shown.id }) clearReference() }
    // And the saved state still holds the first line of the open one.
    if (session != null && locked.any { it.id == session?.noteId }) {
      forgetOpenedTitle()
      if (ownPlaces != null) saved.remove<String>("reference")
    }
    catalogVersion++
    scanRecordings()
    trackTrash()
    syncSearchIndexAsync()
    computerWork.look()
  }

  /** H13 · Mantiene l'indice locale allineato al catalogo in background senza mai rileggere tutti gli ZIP a ogni tasto. */
  private fun syncSearchIndexAsync() {
    indexSyncJob?.cancel()
    indexSyncJob = viewModelScope.launch(Dispatchers.IO) {
      try {
        syncSearchIndex()
        withContext(Dispatchers.Main.immediate) { searchRevision++ }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        // Alla prossima ricerca `searchDetailed` sincronizzerà se necessario.
      }
    }
  }

  private suspend fun syncSearchIndex() = indexSync.withLock {
    val version = catalogVersion
    synchronized(indexWork) { indexWork.toList() }.joinAll()
    val task = currentCoroutineContext()
    val report = searchIndex.sync(store, searchable(context.notebookFolders())) { task.ensureActive() }
    lastSyncUnreadable = report.unreadable
    syncedCatalogVersion = version
    pdfSearch.offer(report.pendingPdfPages)
    report
  }

  /** What the search may know: never a protected note (D54), nor what is in the trash. */
  private fun searchable(folders: LibraryPreferences): (NoteInfo) -> Boolean {
    val unsupported = catalog.unsupported
    return { info ->
      info.id !in unsupported && DocumentKind.isSupported(info.kind) && info.trashedAt == null && !info.locked &&
        info.id != access.protectedId && folders.classified(info.folderId) && !folders.inTrash(info.folderId)
    }
  }

  /**
   * M1 · Il tempo del cestino avanza a ogni lettura del catalogo, al massimo di qualche giorno per volta, e ogni
   * elemento nel cestino comincia a contare quando questo dispositivo lo vede lì.
   */
  private suspend fun trackTrash() {
    val folders = context.notebookFolders()
    val keys = catalog.notes.mapNotNullTo(hashSetOf()) { note -> note.trashedAt?.let { TrashClock.noteKey(note.id, it) } }
    for (id in folders.trashedRoots()) folders.folders[id]?.trashedAt?.let { keys += TrashClock.folderKey(id, it) }
    device.updateTrash(device.trashClock.observe(now()).track(keys))
  }

  /** I giorni che restano a ogni nota nel cestino, sul tempo di questo dispositivo. */
  val trashDaysLeft: Map<String, Int>
    get() {
      val clock = device.trashClock
      return catalog.notes.mapNotNull { note ->
        note.trashedAt?.let { note.id to clock.daysLeft(TrashClock.noteKey(note.id, it)) }
      }.toMap()
    }

  /** D51 · Si guarda solo il corpo delle note con audio cambiate dall'ultima volta: le altre restano in memoria. */
  private fun scanRecordings() {
    val current = catalog
    recordingScan?.cancel()
    recordingScan = viewModelScope.launch {
      val candidates = current.durations.keys
      recordingChecks.keys.retainAll(candidates)
      val stale = candidates.filter { recordingChecks[it]?.first != current.revisions[it] }
      if (stale.isNotEmpty()) {
        val found = withContext(Dispatchers.IO) {
          val folders = context.notebookFolders()
          val task = currentCoroutineContext()
          // M2 · Esclude sempre le note bloccate (D54) dalla scansione Registrazioni.
          store.recordingsOnly(stale, { !it.locked && folders.classified(it.folderId) }) { task.ensureActive() }
        }
        for (id in stale) recordingChecks[id] = (current.revisions[id] ?: -1L) to (id in found)
      }
      recordingsOnly = recordingChecks.filterValues { it.second }.keys.toSet()
    }
  }

  private suspend fun recoverBeforeChanges(ids: Collection<String>) {
    var restored = 0
    var interrupted = 0
    var aside = 0
    var looked = false
    try {
      for (id in ids) {
        if (!store.waitingForInk(id)) continue
        looked = true
        val report = restoreInk(id)
        if ((report.interrupted > 0 || report.unavailable) && store.waitingForInk(id)) throw InkRecoveryPending()
        restored += report.restoredStrokes
        interrupted += report.interrupted
        aside += report.aside
      }
      if (restored > 0) refresh()
    } finally {
      // Also when there was nothing in it: the library must not go on saying that there is.
      if (looked) waitingInkNotes = store.notesWithWaitingInk()
      // A damaged run has already been isolated. This may be the only chance to report it, also when the note after it stops all.
      if (restored > 0 || interrupted > 0) showInkReport(InkRecoveryReport(restored, interrupted, aside = aside))
    }
  }

  private suspend fun loadVisible(id: String): NotebookDocument {
    recoverBeforeChanges(listOf(id))
    context.noteRevisions(store, listOf(id))
    val note = withContext(Dispatchers.IO) { store.load(id) }
    // Whatever comes of it: it can have been protected by somebody else since its voice was drawn.
    if (note.info.locked) WaveformCache.forget(note.audioDigests())
    val folders = context.notebookFolders()
    folders.requireFolder(note.info.folderId)
    if (folders.inTrash(note.info.folderId) || note.info.trashedAt != null) throw UnclassifiedFolder()
    return note
  }

  /**
   * [shown] as [loadVisible] would give it now. As long as the file has not changed it is the document already in memory:
   * only its header is read again, for the protection, the trash and the folder. Null if it must not be shown any more.
   * A file which cannot be read now fails instead: it says nothing about where the note is.
   */
  private suspend fun visibleCopy(shown: NotebookDocument): NotebookDocument? {
    var disk: NoteInfo? = null
    return try {
      val inspection = withContext(Dispatchers.IO) { store.inspect(shown.info.id) }
      disk = inspection.info
      val folders = context.notebookFolders()
      folders.requireFolder(disk.folderId)
      when {
        !inspection.supported || disk.trashedAt != null || folders.inTrash(disk.folderId) -> null
        inspection.revision == shown.revision -> shown
        else -> loadVisible(shown.info.id)
      }
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (error: Exception) {
      if (gone(shown.info, disk, error)) null else throw error
    }
  }

  /** After [error]: [shown] may not stay on screen, or (D54) its header already says that it is protected now. */
  private suspend fun gone(shown: NoteInfo, disk: NoteInfo?, error: Exception): Boolean =
    error is UnclassifiedFolder || error is UnsupportedDocument || disk?.locked == true && !shown.locked ||
      withContext(Dispatchers.IO) {
        // Whatever stops the note from being read may stop this too, and then it is not a missing file.
        try { store.fileSize(shown.id) == 0L } catch (_: Exception) { false }
      }

  /** ⇄ gives up, the open note stays. The pane closes only if its note may not be shown any more. */
  private suspend fun refuseSwap(gone: Boolean) {
    if (gone) clearReference()
    refresh()
    message = context.getString(if (gone) R.string.qn_beside_gone else R.string.qn_beside_unreadable)
  }

  /** Keep a tentative destination out of the editor's reusable window until activate succeeds. */
  private suspend fun prepareEditor(id: String): NotebookStore.EditorOpening {
    val ticket = inkWindow
    val generation = foregroundGeneration.value
    recoverBeforeChanges(listOf(id))
    val opening = withContext(Dispatchers.IO) {
      val current = context.notebookFolders()
      store.prepareForEditing(id, allowed = { info ->
        current.requireFolder(info.folderId)
        if (current.inTrash(info.folderId) || info.trashedAt != null) throw UnclassifiedFolder()
        true
      }, retain = {
        generation != null && generation == foregroundGeneration.value && inkWindow === ticket
      }) { ensureActive() }
    }
    if (opening.document.info.locked) WaveformCache.forget(opening.document.audioDigests())
    val folders = context.notebookFolders()
    val info = opening.document.info
    folders.requireFolder(info.folderId)
    if (folders.inTrash(info.folderId) || info.trashedAt != null) throw UnclassifiedFolder()
    return opening
  }

  private suspend fun ariaAccess(): (NoteInfo) -> Boolean {
    val library = context.libraryPreferences.data.first()
    val unsupportedIds = catalog.unsupported
    return { info ->
      // D54 / NUCLEO §5.1 · Aria non accede mai a note bloccate, cestino, cartelle non classificate o tipi futuri.
      DocumentKind.isSupported(info.kind) && info.id !in unsupportedIds &&
        info.trashedAt == null && !info.locked && info.id != access.protectedId && library.classified(info.folderId) && !library.inTrash(info.folderId)
    }
  }

  fun ariaFromLibrary(ids: List<String>) {
    if (busy || session != null) return
    aria.show(ids)
  }

  fun ariaFromPage(focus: AriaFocus) {
    val active = session ?: return
    if (busy) return
    aria.show(listOf(active.state.value.document.info.id), focus, active)
  }

  fun openAriaResult(id: String) {
    val allowedInAria = aria.state.value?.let { st ->
      st.results.any { it.id == id } ||
        st.grammarNotes.any { it.noteId == id } ||
        st.structuredSummary?.headings?.any { it.noteId == id } == true
    } == true
    if (!allowedInAria || busy) return
    aria.dismiss()
    if (session?.state?.value?.document?.info?.id == id) return
    // M4 · Dalla nota il risultato si apre al posto suo, e Indietro torna lì (non alla nota di prima).
    if (session != null) {
      closeNote(next = id) { note -> ariaAccess()(note.info) && note.draft == null }
      return
    }
    whenReady {
      if (session != null) return@whenReady
      operation(R.string.qn_open_failed) {
        val opening = prepareEditor(id)
        check(ariaAccess()(opening.document.info) && opening.document.draft == null)
        activate(opening)
      }
    }
  }

  /**
   * Apre una nota. [returnTo] è il percorso di Indietro (D55, L1): vuoto per ogni apertura che non passa da ⇄, così
   * una pila rimasta da prima non riporta a note che non c'entrano.
   */
  private fun activate(
    opening: NotebookStore.EditorOpening, restorePage: String? = null, returnTo: List<String> = emptyList(),
    place: EditorPlace? = null,
  ) = activate(opening.document, restorePage, returnTo, opening, place)

  private fun activate(
    document: NotebookDocument, restorePage: String? = null, returnTo: List<String> = emptyList(),
    opening: NotebookStore.EditorOpening? = null, place: EditorPlace? = null,
  ) {
    check(document.info.trashedAt == null && session == null)
    unsupportedOpen?.let { current ->
      closingUnsupported = current
      if (current.info.locked) access = access.revoke(current.info.id)
    }
    unsupportedOpen = null
    templateFolder = null
    // HIGH-1 · Rimuove solo il riferimento senza revocare `unlockedNoteIds` della nota che sta diventando `session`.
    if (referenceDoc?.info?.id == document.info.id) showReference(null)
    fullScreen = false
    saved["fullScreen"] = false
    saved.remove<String>("unsupported")
    previousNotes = returnTo
    // M5-a / H9 · Chiave dedicata (`autoTitleNote`); mai estrarre o salvare la prima riga di una nota bloccata in SavedStateHandle.
    if (document.info.locked) forgetOpenedTitle()
    else if (saved.get<String>("autoTitleNote") != document.info.id) {
      saved["autoTitleNote"] = document.info.id
      openedWithoutTitle = document.info.title.isBlank()
      openedFirstLine = AutoTitle.derive(document)
      titleExplicitlyEdited = document.info.title.isNotBlank()
    }
    val layout: (NotePage, Boolean) -> NotePage = { page, paginated -> page.layoutFigures(context, paginated) }
    val active = if (saveNote == null) store.editSession(
      document, layout, QuadernoMetrics::recordAttempt, QuadernoMetrics.inkJournal,
      opening = opening, retainInk = foregroundGeneration.value != null,
    )
      else NotebookSession(document, layout, saveNote, QuadernoMetrics::recordAttempt)
    val resume = restorePage?.takeIf { id -> document.pages.any { it.id == id } } ?: reading.lastPage(document)
    if (resume != null) active.showPage(document.pages.indexOfFirst { it.id == resume })
    editorPlace = place ?: EditorPlace()
    session = active
    access = access.open(document.info.id, document.info.locked)
    separateInk = if (activeLocked || relocked) null else store.separateInk(document)
    // D54 · Se una nota bloccata viene riaperta da recupero/morte processo senza autenticazione in memoria, parte coperta.
    if (relocked) QuadernoMetrics.cancelOpen(document.info.id)
    saved["note"] = document.info.id
    restoreCut()
    if (!relocked) bringTableBack(active)
    device.open(document.info.id, now())
    pageObserver?.cancel()
    pageObserver = viewModelScope.launch {
      active.state.collect { state ->
        editorPlace.follow(state.page)
        if (saved.get<String>("page") != state.page.id) saved["page"] = state.page.id
        if (active.titleEdited && !titleExplicitlyEdited) titleExplicitlyEdited = true
      }
    }
  }

  private fun forgetOpenedTitle() {
    saved.remove<String>("autoTitleNote")
    openedWithoutTitle = false
    openedFirstLine = ""
    titleExplicitlyEdited = true
  }

  fun create(folder: String, paper: Paper) = newNote(folder, paper, paginated = false, size = null)

  /** From a view which is not a folder: with the star or the tag of that view, among the notes without a folder. */
  fun createWith(pinned: Boolean, tag: String?) = newNote(NoteInfo.ROOT, null, paginated = false, size = null) {
    copy(pinned = pinned, tags = listOfNotNull(tag).toSet())
  }

  /** The name of a note which is not open. Of a protected one (D54) only its editor can change it. */
  fun renameNote(id: String, title: String) = whenReady {
    val name = title.trim().replace('\n', ' ')
    if (name.isEmpty() || session?.noteId == id) return@whenReady
    operation(R.string.qn_write_failed) {
      if (incompatibleSelection(listOf(id))) return@operation
      recoverBeforeChanges(listOf(id))
      val folders = context.notebookFolders()
      try {
        withContext(Dispatchers.IO) {
          store.updateInfo(id) { info ->
            folders.requireFolder(info.folderId)
            if (info.locked) throw LockedNoteActionBlocked()
            check(info.trashedAt == null)
            if (info.title == name) null else info.copy(title = name, updatedAt = now())
          }
        }
      } catch (waiting: RecordingToRecover) {
        message = waitingVoice(waiting.info)
      }
      refresh()
    }
  }

  /** N2a · Una nota a pagine nasce del formato scelto; A4 verticale è la pagina di sempre. */
  fun createPaged(folder: String, paper: Paper, size: PageSize = pageSize(PageFormat.A4, PageOrientation.PORTRAIT)) =
    newNote(folder, paper, paginated = true, size = size)

  /** «Nuova nota a pagine» dalla biblioteca: prima si sceglie il formato (N2a). */
  var pagedRequest by mutableStateOf<Pair<String, Paper>?>(null)
    private set

  /** Lotto 5 (NUCLEO §1.10) · Cartella bersaglio della galleria «Modelli di nota». */
  var templateFolder by mutableStateOf<String?>(null)
    private set

  /** The library still takes taps while a note opens, and while it leaves the screen: only the first one counts. */
  private var arriving = false
  private val leftLibrary get() = arriving || session != null || unsupportedOpen != null

  private fun fromLibrary(failure: Int, block: suspend () -> Unit) {
    if (leftLibrary) return
    arriving = !busy
    operation(failure) { try { block() } finally { arriving = false } }
  }

  fun requestPaged(folder: String, paper: Paper) {
    if (leftLibrary) return
    pagedRequest = folder to paper
  }

  fun choosePagedFormat(size: PageSize?) {
    val (folder, paper) = pagedRequest ?: return
    pagedRequest = null
    if (size != null) {
      pageFormatChoices.firstOrNull { (format, orientation, _) -> pageSize(format, orientation) == size }
        ?.let { (format, orientation, _) -> device.rememberPagedFormat(format, orientation) }
      createPaged(folder, paper, size)
    }
  }

  fun requestTemplate(folder: String) {
    if (leftLibrary) return
    templateFolder = folder
  }

  fun dismissTemplate() {
    templateFolder = null
  }

  fun chooseTemplate(templateId: NoteTemplateId) {
    if (busy) {
      message = context.getString(R.string.qn_wait)
      return
    }
    val folder = templateFolder ?: return
    templateFolder = null
    createFromTemplate(folder, templateId)
  }

  fun createFromTemplate(folder: String, templateId: NoteTemplateId) =
    fromLibrary(R.string.qn_write_failed) {
      check(session == null)
      val folders = context.notebookFolders()
      folders.requireFolder(folder)
      if (folders.inTrash(folder)) throw UnclassifiedFolder()
      val spacing = folders.spacing(folder, device.defaultSpacing)
      val copy = localizedTemplateCopy(context.resources, templateId)
      val note = buildTemplateNote(templateId, folder, copy, spacing = spacing, now = now())
      activate(withContext(Dispatchers.IO) { store.save(note) })
      refresh()
    }

  private fun newNote(folder: String, chosen: Paper?, paginated: Boolean, size: PageSize?, info: NoteInfo.() -> NoteInfo = { this }) =
    fromLibrary(R.string.qn_write_failed) {
      val folders = context.notebookFolders()
      folders.requireFolder(folder)
      // N2a / M8 · Il passo delle righe ricordato per la cartella (o quello di serie dalle Impostazioni).
      // Un formato orizzontale misura le righe dal lato corto, come la sua verticale.
      val spacing = folders.spacing(folder, device.defaultSpacing)
      val paper = chosen ?: folders.paper(folder, device.defaultPaper)
      val first = (if (size == null) NotePage(paper = paper) else NotePage(width = size.width, height = size.height,
        paper = paper).withShortSideRuling())
        .withPaperSpacing(spacing)
        .withPaperTint(folders.tint(folder))
        .withPaperTemplate(folders.template(folder))
      val note = NotebookDocument(info = NoteInfo(folderId = folder).info(), pages = listOf(first), paginated = paginated)
      activate(withContext(Dispatchers.IO) { store.save(note) })
      bornBlank = session?.state?.value?.document
    }

  suspend fun search(query: String): Set<String> = withContext(Dispatchers.IO) {
    val task = currentCoroutineContext()
    val folders = context.notebookFolders()
    val unsupportedIds = catalog.unsupported
    searchIndex.searchSyncedIds(
      store = store,
      query = query,
      allowed = { info ->
        info.id !in unsupportedIds && DocumentKind.isSupported(info.kind) &&
          !info.locked && info.id != access.protectedId && folders.classified(info.folderId) && !folders.inTrash(info.folderId)
      },
      checkCancelled = { task.ensureActive() },
    )
  }

  /**
   * N5 / H13 · Ricerca locale veloce sull'indice incrementale con estratti evidenziati, testo PDF, filtro per cartella e
   * risultati delle trascrizioni separati. Usa il percorso in memoria (< 15 ms, 0 letture ZIP) quando l'indice è già
   * allineato al catalogo; sincronizza una sola volta se stantio. Note nel cestino, non classificate e bloccate (D54)
   * sono sempre escluse.
   */
  suspend fun searchDetailed(query: String, folderScope: Set<String>? = null): SearchResponse =
    searchDetailedFiltered(query, folderScope, null)

  /** Lotto E · Ricerca locale sull'indice incrementale con filtro facoltativo sui tipi di campo (`SearchFieldKind`). */
  suspend fun searchDetailedFiltered(
    query: String,
    folderScope: Set<String>? = null,
    fields: Set<dev.pampa.pampanotes.core.quaderno.search.SearchFieldKind>? = null,
    matchingIds: Set<String>? = null,
  ): SearchResponse =
    withContext(Dispatchers.IO) {
      val task = currentCoroutineContext()
      if (query.isBlank()) return@withContext SearchResponse()
      val needsSync = syncedCatalogVersion != catalogVersion || searchIndex.indexedCount() == 0 && catalog.notes.isNotEmpty()
      val eligibleIds: Set<String>
      val unreadable: Int
      if (needsSync) {
        val report = syncSearchIndex()
        eligibleIds = report.eligibleIds
        unreadable = report.unreadable
      } else {
        eligibleIds = catalog.notes.asSequence().filter(searchable(context.notebookFolders())).mapTo(hashSetOf()) { it.id }
        unreadable = maxOf(lastSyncUnreadable, catalog.unreadable)
      }
      searchIndex.search(
        query = query,
        allowedNote = { it != access.protectedId && it in eligibleIds && (matchingIds == null || it in matchingIds) },
        folderScope = folderScope,
        incomplete = unreadable > 0,
        checkCancelled = { task.ensureActive() },
        fields = fields,
      )
    }

  /** Lotto E (`ESPERIENZA.md:26`) · Carica la scheda «Dettagli nota» con difesa D54 fail-closed contro race di background/relock. */
  fun openNoteDetails(id: String) = operation(R.string.qn_open_failed) {
    val bgBefore = backgroundGeneration
    val active = session
    if (active != null && active.noteId == id) active.flush()
    val includeProtected = backgroundGeneration == bgBefore &&
      (id in unlockedNoteIds || (active != null && active.noteId == id && !relocked))
    val folders = context.notebookFolders()
    val allowed: (NoteInfo) -> Boolean = { info ->
      info.trashedAt == null && folders.classified(info.folderId) && !folders.inTrash(info.folderId)
    }
    val summary = withContext(Dispatchers.IO) {
      store.inspectDetails(id, includeProtectedContent = includeProtected, allowed = allowed)
    } ?: return@operation
    val stillUnlocked = backgroundGeneration == bgBefore &&
      (id in unlockedNoteIds || (session?.noteId == id && !relocked))
    val safeSummary = if (summary.info.locked && !summary.contentProtected && !stillUnlocked) {
      summary.copy(
        info = summary.info.copy(tags = emptySet()),
        paginated = false,
        pageCount = 0,
        wordCount = 0,
        strokeCount = 0,
        tapeCount = 0,
        imageCount = 0,
        recordingCount = 0,
        recordingDurationMs = 0L,
        hasPdf = false,
        missingMediaCount = 0,
        contentProtected = true,
      )
    } else summary
    val folderName = folders.folders[safeSummary.info.folderId]?.name?.takeIf { it.isNotBlank() }
      ?: context.getString(R.string.qlibrary_root)
    noteDetails = safeSummary to folderName
  }

  /** Lotto E · Aggiorna i tag in lotto su più note non bloccate e classificate (D54-safe) e aggiorna il catalogo. */
  fun batchUpdateTags(ids: List<String>, add: List<String>, remove: List<String>) = operation(R.string.qn_write_failed) {
    if (incompatibleSelection(ids)) return@operation
    recoverBeforeChanges(ids)
    val folders = context.notebookFolders()
    val unsupportedIds = catalog.unsupported
    val allowed: (NoteInfo) -> Boolean = { info ->
      info.id !in unsupportedIds && DocumentKind.isSupported(info.kind) &&
        info.trashedAt == null && !info.locked && info.id != access.protectedId && folders.classified(info.folderId) && !folders.inTrash(info.folderId)
    }
    val failed = linkedSetOf<String>()
    val count = withContext(Dispatchers.IO) { store.batchUpdateTags(ids, add, remove, failed, allowed) }
    // One which is protected would not take the tag in any case: there is nothing to try again.
    catalog.notes.forEach { if (it.locked) failed -= it.id }
    val names = titled(failed)
    if (count > 0) refresh()
    tagged(R.plurals.qlottoe_batch_tags_updated, count, failed.size, names)
  }

  /** The first of these notes by name, as they are in the library now: a note which cannot be written may not be read either in a moment. */
  private fun titled(ids: Set<String>): String {
    val named = catalog.notes.filter { it.id in ids && !it.locked }.take(3)
    val lines = listOfNotNull(named.joinToString(", ") { "«${it.title.ifBlank { context.getString(R.string.note_untitled) }}»" }.takeIf { named.isNotEmpty() },
      if (named.isEmpty() || named.size == ids.size) null else context.getString(R.string.qn_more_files, ids.size - named.size))
    return lines.joinToString("\n")
  }

  /** How it went: which notes have to be tried again, and not only how many have changed. */
  private fun tagged(done: Int, count: Int, failed: Int, names: String) {
    val said = if (count > 0) context.resources.getQuantityString(done, count, count) else context.getString(R.string.qlottocf_tags_same)
    if (failed == 0) pass(said)
    else message = listOfNotNull(said.takeIf { count > 0 }, context.resources.getQuantityString(R.plurals.qlottocf_tags_failed, failed, failed),
      names.takeIf { it.isNotEmpty() }).joinToString("\n\n")
  }

  private suspend fun recoverBeforeTagChange(tag: String) {
    fun key(text: String) = java.text.Normalizer.normalize(text.trim(), java.text.Normalizer.Form.NFC)
    val from = key(tag)
    val affected = catalog.notes.filter { note ->
      store.waitingForInk(note.id) && !note.locked && note.trashedAt == null &&
        note.tags.any { key(it).equals(from, ignoreCase = true) }
    }
    recoverBeforeChanges(affected.map { it.id })
  }

  /** Lotto E · Rinomina un tag globalmente su tutte le note non bloccate e classificate (D54-safe). */
  fun renameTagGlobally(from: String, to: String, onCompleted: (Int) -> Unit = {}) = operation(R.string.qn_write_failed) {
    recoverBeforeTagChange(from)
    val folders = context.notebookFolders()
    val unsupportedIds = catalog.unsupported
    val allowed: (NoteInfo) -> Boolean = { info ->
      info.id !in unsupportedIds && DocumentKind.isSupported(info.kind) &&
        info.trashedAt == null && !info.locked && info.id != access.protectedId && folders.classified(info.folderId) && !folders.inTrash(info.folderId)
    }
    val failed = linkedSetOf<String>()
    val count = withContext(Dispatchers.IO) { store.renameTagGlobally(from, to, failed, allowed) }
    val names = titled(failed)
    if (count > 0) refresh()
    if (count > 0 || failed.isNotEmpty()) tagged(R.plurals.qlottoe_tag_global_updated, count, failed.size, names)
    onCompleted(count)
  }

  /** Lotto E · Elimina un tag globalmente da tutte le note non bloccate e classificate (D54-safe). */
  fun deleteTagGlobally(tag: String, onCompleted: (Int) -> Unit = {}) = operation(R.string.qn_write_failed) {
    recoverBeforeTagChange(tag)
    val folders = context.notebookFolders()
    val unsupportedIds = catalog.unsupported
    val allowed: (NoteInfo) -> Boolean = { info ->
      info.id !in unsupportedIds && DocumentKind.isSupported(info.kind) &&
        info.trashedAt == null && !info.locked && info.id != access.protectedId && folders.classified(info.folderId) && !folders.inTrash(info.folderId)
    }
    val failed = linkedSetOf<String>()
    val count = withContext(Dispatchers.IO) { store.deleteTagGlobally(tag, failed, allowed) }
    val names = titled(failed)
    if (count > 0) refresh()
    if (count > 0 || failed.isNotEmpty()) tagged(R.plurals.qlottoe_tag_global_updated, count, failed.size, names)
    onCompleted(count)
  }

  /** N5 / L5 · Apre la nota sulla pagina/punto trovati, impostando `pendingSearchJump` solo se l'apertura riesce davvero. */
  fun openFromSearch(jump: SearchJump, authenticator: NoteAuthenticator? = null) {
    // A row can still receive a second tap while the library is leaving the screen.
    if (busy || session != null) return
    open(jump.noteId, authenticator = authenticator, restorePage = jump.pageId, jump = jump)
  }

  fun canVisit(active: NotebookSession, jump: SearchJump): Boolean =
    pendingSearchJump === jump && session === active && !activeLocked && active.noteId == jump.noteId

  fun consumeSearchJump(jump: SearchJump) {
    if (pendingSearchJump === jump) pendingSearchJump = null
  }

  /** N5 · «Cerca in tutte le note» dall'editor: chiude in sicurezza la nota e apre la ricerca globale in biblioteca. */
  fun searchAllNotesFromEditor(initialQuery: String = "", readingOnly: Boolean = false) {
    if (session == null) {
      pendingSearchReading = readingOnly
      pendingLibrarySearch = initialQuery
      return
    }
    operation(R.string.qn_write_failed) {
      if (!flushAndCloseActive()) return@operation
      pendingSearchReading = readingOnly
      pendingLibrarySearch = initialQuery
    }
  }

  fun consumeLibrarySearch(): String? = pendingLibrarySearch.also {
    pendingLibrarySearch = null
    pendingSearchReading = false
  }

  private fun incompatibleSelection(ids: Collection<String>): Boolean {
    val snapshot = catalog
    val selected = ids.toHashSet()
    if (selected.none { it in snapshot.unsupported } &&
      snapshot.notes.none { it.id in selected && !DocumentKind.isSupported(it.kind) }
    ) return false
    message = context.getString(R.string.qmulti_unsupported_action)
    return true
  }

  /** [authenticator] is only for the actions on the protection itself. */
  fun manage(ids: List<String>, action: LibraryAction, authenticator: NoteAuthenticator? = null): Unit =
    whenReady { applyManagement(ids, action, authenticator) }

  private fun applyManagement(ids: List<String>, action: LibraryAction, authenticator: NoteAuthenticator?): Unit = operation(R.string.qn_write_failed) {
    // L4 · Ripristinare non tocca la nota aperta (una nota nel cestino non si apre): «Annulla» vale anche con una nota su.
    check(session == null || action == LibraryAction.Restore)
    if (incompatibleSelection(ids)) return@operation
    var seen = emptyMap<String, Long>()
    val selected = if (action !is LibraryAction.Protect) ids.distinct() else {
      // Only the ones which change, or a mixed choice would ask for a fingerprint to do nothing.
      val changing = ids.toHashSet().let { chosen -> catalog.notes.filter { it.id in chosen && it.locked != action.locked } }
      if (changing.isEmpty()) return@operation
      // Before asking: what waits to be put back would make it another revision.
      recoverBeforeChanges(changing.map { it.id })
      seen = catalog.revisions
      val name = changing.singleOrNull()?.title
        ?: context.resources.getQuantityString(R.plurals.qlottocb_count, changing.size, changing.size)
      val prompt = if (action.locked) R.string.qlock_prompt_lock else R.string.qlock_prompt_unlock
      if (!authenticateLock(authenticator, prompt, name, changing.first().id)) return@operation
      changing.map { it.id }
    }
    recoverBeforeChanges(selected)
    val folders = context.notebookFolders()
    if (action is LibraryAction.Move) folders.requireFolder(action.folderId)
    val voices = arrayListOf<NoteInfo>()
    val (refused, lockedBlocked, unsupportedBlocked) = withContext(Dispatchers.IO) {
      var failures = 0
      var lockedHits = 0
      var unsupportedHits = 0
      for (id in selected) {
        ensureActive()
        try {
          fun verify(info: NoteInfo) {
            folders.requireFolder(info.folderId)
            val fromTrash = action == LibraryAction.Restore || action == LibraryAction.Purge
            check((info.trashedAt != null) == fromTrash)
            // The protection does not go away for what is no longer in sight.
            if (action is LibraryAction.Protect && folders.inTrash(info.folderId)) throw UnclassifiedFolder()
            // D54 · Dalla biblioteca non si duplicano, cestinano o eliminano note bloccate senza prima sbloccarle.
            if (info.locked && (action == LibraryAction.Duplicate || action == LibraryAction.Trash || action == LibraryAction.Purge)) {
              throw LockedNoteActionBlocked()
            }
          }
          // The store looks for an open recording itself. Nothing of the pages is read, however many they are.
          when (action) {
            LibraryAction.Purge -> {
              val listed = store.inspect(id)
              if (!listed.supported) throw UnsupportedDocument(listed.info, listed.containerVersion)
              verify(listed.info)
              store.purge(id, listed.revision, now()) { folders.classified(it.folderId) }
            }
            LibraryAction.Duplicate -> {
              val document = store.load(id)
              val info = document.info
              verify(info)
              if (document.draft != null) throw RecordingToRecover(info)
              val label = info.title.ifBlank { context.getString(R.string.note_untitled) }.take(2000).trimEnd { it.isHighSurrogate() }
              store.duplicate(id, context.getString(R.string.qn_duplicate_title, label))
            }
            is LibraryAction.Protect -> protect(id, action.locked, seen[id], ::verify)
            else -> store.updateInfo(id) { info ->
              verify(info)
              when (action) {
                is LibraryAction.Pin -> info.copy(pinned = action.enabled)
                is LibraryAction.Move -> info.copy(folderId = action.folderId)
                LibraryAction.Trash -> info.copy(trashedAt = now())
                else -> info.copy(trashedAt = null)
              }
            }
          }
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (_: LockedNoteActionBlocked) {
          failures++
          lockedHits++
        } catch (_: UnsupportedDocument) {
          failures++
          unsupportedHits++
        } catch (waiting: RecordingToRecover) {
          failures++
          voices += waiting.info
        } catch (_: Exception) {
          failures++
        } catch (_: OutOfMemoryError) {
          failures++
        }
      }
      Triple(failures, lockedHits, unsupportedHits)
    }
    refresh()
    // Of the protection it is said what the files say now, also when a writing has not known how it ended.
    val failed = if (action !is LibraryAction.Protect) refused
      else selected.size - catalog.notes.count { it.id in selected && it.locked == action.locked }
    when (action) {
      // Una nota ripristinata torna nella sua cartella, anche se la cartella era nel cestino.
      LibraryAction.Restore -> {
        reviveFolders(selected)
        // Until now its folder was in the trash too, and the search had left the note out.
        catalogVersion++
        syncSearchIndexAsync()
      }
      LibraryAction.Trash -> {
        val trashed = catalog.notes.filter { it.id in selected && it.trashedAt != null }.map { it.id }
        if (trashed.isNotEmpty()) offerUndo(context.getString(R.string.qnav_notes_trashed)) {
          manage(trashed, LibraryAction.Restore)
        }
      }
      LibraryAction.Purge -> forgetMissing()
      is LibraryAction.Protect -> if (failed == 0) message = context.resources.getQuantityString(
        if (action.locked) R.plurals.qlottocb_locked else R.plurals.qlottocb_unlocked, selected.size, selected.size)
      else -> Unit
    }
    if (failed > 0) {
      message = when {
        lockedBlocked == failed -> context.getString(R.string.qlock_action_blocked)
        unsupportedBlocked == failed -> context.getString(R.string.qmulti_unsupported_action)
        // Who believes that these are protected must know how many are not.
        action is LibraryAction.Protect && failed > 1 && voices.isNotEmpty() ->
          context.getString(R.string.qn_manage_failed, failed, selected.size) + "\n" + waitingVoice(voices.first())
        // Also among other reasons: trying again says the next one.
        voices.isNotEmpty() -> waitingVoice(voices.first())
        else -> context.getString(R.string.qn_manage_failed, failed, selected.size)
      }
    }
  }

  /** D54 · What is still shown or kept of [id] outside of its file. Before it is protected. */
  private fun letGoOf(id: String) {
    reading.protect(setOf(id), emptySet())
    listeningPlaces.protect(setOf(id), emptySet())
    revokeClipboard(id)
    forgetOpenedTitle()
    aria.dismiss()
    noteDetails = null
    pendingSearchJump = null
    TextTableRenderer.clearCache()
    val pendingFile = pendingShare
    pendingShare = null
    if (pendingFile != null) CoroutineScope(Dispatchers.IO).launch { pendingFile.delete() }
    NotebookShare.clearAllAsync(context)
  }

  /** D54 · Its words leave the index before the note is protected on the disk: if the app dies in between, nothing of a protected note
   * is left behind. False when the disk does not even let them be deleted: then the note stays as it was. */
  private suspend fun forgetWords(id: String, revision: () -> Long): Boolean = withContext(searchIndexDispatcher) {
    searchFlushJob?.cancel()
    searchIndex.forget(id, revision())
  }

  /**
   * D54 · As [toggleActiveNoteLock], for a note which is not open: meanwhile no search and no PDF reader can know it, and what counts is
   * what the file says at the end, not how the writing ended. Written whole and not only in its card: the generation of before must not
   * stay beside it. [seen] is the revision which was there when the fingerprint was asked for.
   */
  private suspend fun protect(id: String, locked: Boolean, seen: Long?, verify: (NoteInfo) -> Unit) {
    val document = store.load(id)
    verify(document.info)
    if (document.info.locked == locked) return
    if (document.revision != seen) throw IOException("Another note than the one confirmed")
    if (document.draft != null) throw RecordingToRecover(document.info)
    try {
      withContext(Dispatchers.Main.immediate) {
        access = access.beginChange(id)
        pdfSearch.revoke(id)
        if (locked) letGoOf(id)
      }
      if (locked) {
        // Here nobody waits for the screen: what was shared goes before, and not a little after.
        NotebookShare.clearAll(context)
        if (!forgetWords(id) { document.revision }) throw IOException("The search still has it")
      }
      val problem = try {
        store.save(document.copy(info = document.info.copy(locked = locked)))
        null
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (error: Exception) {
        error
      }
      val now = runCatching { store.inspect(id) }.getOrNull()
      // The next ones can take long: this card must not go on showing its page. When nobody knows, it is protected.
      val card = now?.info ?: document.info.copy(locked = true)
      withContext(Dispatchers.Main.immediate) {
        catalog = catalog.copy(notes = catalog.notes.map { if (it.id == id) card else it })
        if (card.locked) {
          reading.protect(setOf(id), emptySet())
          listeningPlaces.protect(setOf(id), emptySet())
        }
      }
      if (card.locked) {
        WaveformCache.forget(document.audioDigests())
        ThumbnailCache.forget(id)
        withContext(searchIndexDispatcher) {
          searchFlushJob?.cancel()
          searchIndex.remove(id, persist = true, minRevision = now?.revision ?: document.revision + 1)
        }
      }
      // One note at a time in memory: also the ones which the search is still reading.
      synchronized(indexWork) { indexWork.toList() }.joinAll()
      if (now?.info?.locked != locked) throw problem ?: IOException("The protection has not changed")
    } finally {
      withContext(NonCancellable + Dispatchers.Main.immediate) { access = access.close(id) }
    }
  }

  /** Lot AY · The voice of [note] is still outside its file: what to do first. D54: a protected note has no name here. */
  private fun waitingVoice(note: NoteInfo): String = if (note.locked) context.getString(R.string.qn_record_first_locked)
    else context.getString(R.string.qn_record_first, note.title.ifBlank { context.getString(R.string.note_untitled) })

  private suspend fun reviveFolders(ids: List<String>) {
    val restored = catalog.notes.filter { it.id in ids && it.trashedAt == null }.map { it.folderId }
    if (restored.isEmpty()) return
    updateFolders { library -> restored.fold(library) { tree, folder -> tree.reviveAncestors(folder) } }
  }

  /** Sull'albero salvato, senza la ricostruzione di lettura: un cambiamento che non cambia niente non scrive. */
  private suspend fun updateFolders(change: (LibraryPreferences) -> LibraryPreferences) {
    context.libraryPreferences.updateData(change)
  }

  private fun forgetMissing() {
    // One which cannot be read today is not one which has gone.
    if (catalog.unreadable > 0) return
    val here = catalog.notes.mapTo(hashSetOf()) { it.id }
    device.keepOnly(here)
    listeningPlaces.keepOnly(here)
  }

  private fun offerUndo(title: String, action: () -> Unit) {
    undo = UndoOffer(title, action)
  }

  /** Chiamata dalla shell quando la notifica se ne va, scaduta o toccata. */
  fun settleUndo(offer: UndoOffer, perform: Boolean) {
    if (undo !== offer) return
    undo = null
    if (perform) offer.action()
  }

  /**
   * N3 · Una cartella va nel cestino con le sottocartelle e tutte le note che contengono, nello stesso momento. Prima
   * le note: se una non si sposta (una registrazione aperta), la cartella resta dov'è e lo si dice.
   */
  fun deleteFolder(id: String): Unit = whenReady {
    operation(R.string.qn_write_failed) {
      check(session == null)
      val folders = context.notebookFolders()
      folders.requireFolder(id)
      require(id != NoteInfo.ROOT && !folders.inTrash(id))
      val scope = folders.subtree(id)
      val listed = withContext(Dispatchers.IO) { store.catalog() }
      // It is by this moment that they come back together: what was thrown away alone keeps its own.
      val moment = listed.notes.mapNotNullTo(hashSetOf()) { it.trashedAt }.let { others -> generateSequence(now()) { it + 1 }.first { it !in others } }
      // M2 · Una nota che adesso non si legge potrebbe stare qui dentro e restarci, viva, in una cartella eliminata.
      if (listed.unreadable > 0) {
        refresh()
        message = context.getString(R.string.qnav_unreadable_folder)
        return@operation
      }
      val targets = listed.notes.filter { it.folderId in scope && it.trashedAt == null }
      val voice = targets.firstOrNull { it.id in listed.recordingDrafts }
      recoverBeforeChanges(targets.map { it.id })
      val moving = MovingFolders(context)
      val move = MovingFolders.Move(id, moment)
      val (failed, total) = withContext(Dispatchers.IO) {
        // D54 · Non si sposta nel cestino una cartella che contiene una nota bloccata.
        if (targets.any { it.locked }) return@withContext -1 to targets.size
        // NUCLEO §5.1 · Non si sposta nel cestino una cartella che contiene documenti di versioni più nuove.
        if (targets.any { it.id in listed.unsupported || !DocumentKind.isSupported(it.kind) }) {
          return@withContext -2 to targets.size
        }
        // Known before the first note moves: the folder stays whole instead of being half emptied.
        if (voice != null) return@withContext -3 to targets.size
        moving.begin(move)
        targets.count { info ->
          ensureActive()
          try {
            store.updateInfo(info.id) { listed ->
              // L2 · Ricontrolla anche su disco che la nota non sia stata bloccata nel frattempo.
              check(listed.trashedAt == null && !listed.locked && listed.folderId in scope)
              listed.copy(trashedAt = moment)
            }
            false
          } catch (cancelled: CancellationException) {
            throw cancelled
          } catch (_: Exception) {
            true
          }
        } to targets.size
      }
      refresh()
      if (failed == -1) {
        message = context.getString(R.string.qlock_folder_blocked)
        return@operation
      }
      if (failed == -2) {
        message = context.getString(R.string.qmulti_folder_blocked)
        return@operation
      }
      if (failed == -3 && voice != null) {
        message = waitingVoice(voice)
        return@operation
      }
      if (failed > 0) {
        // Whole or not at all: the ones which had already gone come back.
        if (bringBack(scope, moment).over) withContext(Dispatchers.IO) { moving.done(move) }
        refresh()
        message = context.getString(R.string.qlottodc_folder_stays, failed, total)
        return@operation
      }
      updateFolders { it.trashFolder(id, moment) }
      withContext(Dispatchers.IO) { moving.done(move) }
      val name = folders.folders.getValue(id).name
      offerUndo(context.getString(R.string.qnav_folder_deleted, name)) { restoreFolder(id) }
    }
  }

  /** N3 · Dal cestino: la cartella, le sottocartelle e le note eliminate insieme a lei tornano dov'erano. */
  fun restoreFolder(id: String): Unit = whenReady {
    operation(R.string.qn_write_failed) {
      val folders = context.notebookFolders()
      folders.requireFolder(id)
      val moment = folders.folders.getValue(id).trashedAt ?: return@operation
      val scope = folders.subtree(id)
      val moving = MovingFolders(context)
      val move = MovingFolders.Move(id, moment)
      withContext(Dispatchers.IO) { moving.begin(move) }
      updateFolders { it.restoreFolder(id) }
      recoverBeforeChanges(catalog.notes.filter { it.folderId in scope && it.trashedAt == moment }.map { it.id })
      val back = bringBack(scope, moment)
      if (back.over) withContext(Dispatchers.IO) { moving.done(move) }
      refresh()
      if (back.failed > 0) message = context.getString(R.string.qlottodc_folder_later, back.failed, back.total)
    }
  }

  /** [unread]: some note cannot be read now, and could be one of them. */
  private class CameBack(val failed: Int, val total: Int, unread: Boolean) { val over = failed == 0 && !unread }

  /** The notes of [scope] which went to the trash together at [moment] come out of it. */
  private suspend fun bringBack(scope: Set<String>, moment: Long): CameBack = withContext(Dispatchers.IO) {
    val listed = store.catalog()
    val targets = listed.notes.filter { it.folderId in scope && it.trashedAt == moment }
    val failed = targets.count { info ->
      ensureActive()
      try {
        store.updateInfo(info.id) { now ->
          check(now.trashedAt == moment)
          now.copy(trashedAt = null)
        }
        false
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        true
      }
    }
    CameBack(failed, targets.size, listed.unreadable > 0)
  }

  /** Lotto DB · A folder which was going to the trash, or coming back, when the app ended. Before anything in the trash expires. */
  private suspend fun finishFolders() {
    val moving = MovingFolders(context)
    for (move in withContext(Dispatchers.IO) { moving.waiting }) {
      val folders = context.notebookFolders()
      // In the trash as a whole, or not there any more: nothing is halfway. Thrown away again since, with what is above it: what was left behind goes with it.
      val over = !folders.classified(move.folder) || folders.inTrash(move.folder) || bringBack(folders.subtree(move.folder), move.at).over
      if (over) withContext(Dispatchers.IO) { moving.done(move) }
    }
    refresh()
    // Nobody throws away a folder and leaves a note in it: it came back alone, and here it would be neither in the library nor in the trash.
    val folders = context.notebookFolders()
    val nowhere = catalog.notes.filter { it.trashedAt == null && folders.classified(it.folderId) && folders.inTrash(it.folderId) }.map { it.id }
    if (nowhere.isNotEmpty()) {
      reviveFolders(nowhere)
      refresh()
    }
  }

  /**
   * D52, L2 · «Svuota cestino»: se ne vanno le note che il cestino mostra ([ids], già filtrate per tipo; null tutte),
   * poi le cartelle eliminate rimaste vuote.
   */
  fun emptyTrash(ids: Collection<String>? = null): Unit = whenReady {
    operation(R.string.qn_write_failed) {
      check(session == null)
      val chosen = ids?.toSet()
      purgeTrash(manual = true, notes = { chosen == null || it.id in chosen }) { _, _ -> true }
    }
  }

  /** M1 · Scade quello che questo dispositivo ha visto nel cestino da trenta giorni del suo tempo, non dell'orologio. */
  private suspend fun expireTrash() {
    trackTrash()
    val clock = device.trashClock
    purgeTrash(manual = false, notes = { note ->
      note.trashedAt?.let { clock.expired(TrashClock.noteKey(note.id, it)) } == true
    }) { id, at -> clock.expired(TrashClock.folderKey(id, at)) }
  }

  /** Solo le note di cartelle classificate: quello che il cestino non mostra non si elimina (D54, SYNC). */
  private suspend fun purgeTrash(
    manual: Boolean,
    notes: (NoteInfo) -> Boolean,
    folderExpired: (String, Long) -> Boolean,
  ) {
    val folders = context.notebookFolders()
    val moment = now()
    val (failed, unreadable) = withContext(Dispatchers.IO) {
      val listed = store.catalog()
      // They are in the trash only because they could not come out of it yet: somebody wanted them back.
      val coming = MovingFolders(context).waiting.filter { it.folder in folders.folders }.associate { it.at to folders.subtree(it.folder) }
      listed.notes.count { info ->
        if (coming[info.trashedAt]?.contains(info.folderId) == true) return@count false
        // M3 / NUCLEO §5.1 · Note bloccate (D54) e documenti di tipi/versioni futuri non si purgano mai senza supporto.
        if (info.trashedAt == null || info.locked || info.id in listed.unsupported || !DocumentKind.isSupported(info.kind) ||
          !notes(info) || !folders.classified(info.folderId)
        ) return@count false
        ensureActive()
        try {
          store.purge(info.id, listed.revisions.getValue(info.id), moment) { !it.locked && folders.classified(it.folderId) }
          false
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (_: Exception) {
          true
        }
      } to listed.unreadable
    }
    refresh()
    // M2 · Una nota che adesso non si legge non è nell'elenco: la sua cartella eliminata non si toglie dall'albero.
    if (unreadable == 0 && catalog.unreadable == 0) {
      updateFolders { it.purgeFolders(catalog.notes, folderExpired) }
    } else if (manual) {
      message = context.getString(R.string.qnav_unreadable_trash)
    }
    forgetMissing()
    if (failed > 0) message = context.resources.getQuantityString(R.plurals.qnav_purge_failed, failed, failed)
  }

  fun openSettings() {
    if (session != null || unsupportedOpen != null) return
    settingsOpen = true
    saved["settings"] = true
  }

  fun closeSettings() {
    settingsOpen = false
    saved.remove<Boolean>("settings")
  }

  fun closeUnsupported() {
    val current = unsupportedOpen ?: return
    if (current.info.locked) access = access.revoke(current.info.id)
    closingUnsupported = current
    unsupportedOpen = null
    templateFolder = null
    saved.remove<String>("unsupported")
  }

  /** BLOCKER #1 / D54 · Sblocca un documento futuro bloccato dopo rientro dallo sfondo o riavvio del processo. */
  fun unlockUnsupportedDocument(authenticator: NoteAuthenticator) {
    val current = unsupportedOpen ?: return
    val info = current.info
    if (!info.locked || !unsupportedRelocked || authenticating) return
    viewModelScope.launch {
      if (authenticateLock(authenticator, R.string.qlock_prompt_open, info.title, targetNoteId = info.id)) {
        if (unsupportedOpen === current) access = access.grant(info.id)
      }
    }
  }

  /** Dalla biblioteca (o da ricerca N5): verifica il tipo (NUCLEO §5.1/§5.4) e il blocco D54 prima di aprire. */
  fun open(
    id: String,
    authenticator: NoteAuthenticator? = null,
    restorePage: String? = null,
    jump: SearchJump? = null,
  ) = fromLibrary(R.string.qn_open_failed) {
    openWithinOperation(id, authenticator, restorePage, jump)
  }

  /** The voice which was left in the middle, among the notes which are [shown]. Not one of a long time ago. */
  fun leftListening(since: Long, shown: Map<String, NoteInfo>): Pair<NoteInfo, ListeningPlace>? {
    listeningPlaces.version
    return listeningPlaces.newest().firstNotNullOfOrNull { place ->
      shown[place.noteId]?.takeIf { !it.locked && it.trashedAt == null && place.at >= since && !place.away && it.id in catalog.durations && it.id !in catalog.unsupported && DocumentKind.isSupported(it.kind) }
        ?.let { it to place }
    }
  }

  /** It opens the note, and the voice goes on from where it was. */
  fun resumeListening(place: ListeningPlace, authenticator: NoteAuthenticator? = null) = fromLibrary(R.string.qn_open_failed) {
    openWithinOperation(place.noteId, authenticator, quietly = true)
    val note = session?.takeIf { it.noteId == place.noteId }?.state?.value?.document ?: return@fromLibrary
    if (note.draft != null || isActiveRecording()) {
      message = recordingBlock()
      return@fromLibrary
    }
    val left = note.recordings.firstOrNull { it.id == place.recordingId }?.let { listeningPlaces.of(note, it) }
    val part = left?.let { l -> note.recordings.firstOrNull { it.id == l.recordingId }?.parts?.firstOrNull { it.id == l.partId } }
    if (left != null && part != null) player.play(note, left.partId, ListeningLead(context).resumeStartMs(left, part)) else {
      // It is not there any more: it is not offered again.
      listeningPlaces.settle(note)
      if (note.recordings.isNotEmpty()) voiceEdits.visible = true
    }
  }

  /** [quietly]: what is opened together with the note is decided by who opens it. */
  private suspend fun openWithinOperation(
    id: String,
    authenticator: NoteAuthenticator? = null,
    restorePage: String? = null,
    jump: SearchJump? = null,
    quietly: Boolean = false,
  ) {
    val inspection = withContext(Dispatchers.IO) { store.inspect(id) }
    val folders = context.notebookFolders()
    folders.requireFolder(inspection.info.folderId)
    if (folders.inTrash(inspection.info.folderId) || inspection.info.trashedAt != null) throw UnclassifiedFolder()
    if (!inspection.supported) {
      check(session == null)
      if (inspection.info.locked && id !in unlockedNoteIds) {
        if (!authenticateLock(authenticator, R.string.qlock_prompt_open, inspection.info.title, targetNoteId = id)) {
          return
        }
        access = access.grant(id)
      }
      closeSettings()
      clearReference()
      templateFolder = null
      unsupportedOpen = UnsupportedDocumentView(inspection.info, inspection.containerVersion)
      saved["unsupported"] = id
      return
    }
    // MEDIUM-2 / D54 · Autentica prima di caricare il contenuto completo in memoria e misura l'apertura reale da disco.
    var preUnlocked = false
    if (inspection.info.locked && id !in unlockedNoteIds) {
      if (!authenticateLock(authenticator, R.string.qlock_prompt_open, inspection.info.title, targetNoteId = id)) {
        return
      }
      access = access.grant(id)
      preUnlocked = true
    }
    val bgBeforeLoad = backgroundGeneration
    QuadernoMetrics.beginOpen(id)
    val opening = try {
      prepareEditor(id)
    } catch (error: Throwable) {
      QuadernoMetrics.cancelOpen(id)
      if (preUnlocked) access = access.revoke(id)
      throw error
    }
    val doc = opening.document
    if (doc.info.locked && backgroundGeneration != bgBeforeLoad) {
      QuadernoMetrics.cancelOpen(id)
      if (preUnlocked) access = access.revoke(id)
      return
    }
    if (doc.info.locked && id !in unlockedNoteIds) {
      QuadernoMetrics.cancelOpen(id)
      if (!authenticateLock(authenticator, R.string.qlock_prompt_open, doc.info.title, targetNoteId = id)) {
        return
      }
      access = access.grant(id)
      QuadernoMetrics.beginOpen(id)
    }
    try {
      activate(opening, restorePage = restorePage)
      // As it was left on the disk, by whoever wrote it last.
      listeningPlaces.settle(doc)
      pendingSearchJump = jump
      // A note which is only a voice: there is nothing to see on its page, and whoever opens it wants to hear it.
      if (jump == null && restorePage == null && !quietly && doc.draft == null && doc.isOnlyAVoice()) voiceEdits.visible = true
    } catch (error: Throwable) {
      QuadernoMetrics.cancelOpen(id)
      if (preUnlocked) access = access.revoke(id)
      throw error
    }
  }

  /** NUCLEO §1.7 · Apre una seconda nota in sola lettura nel pannello affiancato (D54-safe, nessun secondo NotebookSession). */
  fun openReference(id: String, authenticator: NoteAuthenticator? = null) = operation(R.string.qn_open_failed) {
    val active = session ?: return@operation
    if (relocked || id == active.noteId) return@operation
    val inspection = withContext(Dispatchers.IO) { store.inspect(id) }
    val folders = context.notebookFolders()
    folders.requireFolder(inspection.info.folderId)
    if (folders.inTrash(inspection.info.folderId) || inspection.info.trashedAt != null) throw UnclassifiedFolder()
    if (!inspection.supported) throw UnsupportedDocument(inspection.info, inspection.containerVersion)
    var newlyUnlocked = false
    if (inspection.info.locked && id !in unlockedNoteIds) {
      if (!authenticateLock(authenticator, R.string.qlock_prompt_open, inspection.info.title, targetNoteId = id)) {
        return@operation
      }
      access = access.grant(id)
      newlyUnlocked = true
    }
    try {
      if (relocked || session?.noteId != active.noteId || session?.noteId == id) return@operation
      // NEW-BLOCKER-1 · Snapshot dopo l'eventuale auth: se l'app va in background durante `loadVisible`, annulla sempre.
      val bgBeforeLoad = backgroundGeneration
      val doc = loadVisible(id)
      if (backgroundGeneration != bgBeforeLoad || relocked || session?.noteId != active.noteId || session?.noteId == id) {
        return@operation
      }
      if (doc.info.locked && id !in unlockedNoteIds) {
        if (!authenticateLock(authenticator, R.string.qlock_prompt_open, doc.info.title, targetNoteId = id)) {
          return@operation
        }
        access = access.grant(id)
        newlyUnlocked = true
      }
      if (relocked || session?.noteId != active.noteId || session?.noteId == id) return@operation
      if (doc.info.locked && id !in unlockedNoteIds) return@operation
      val previous = referenceDoc
      if (previous != null && previous.info.locked && previous.info.id != active.noteId && previous.info.id != id) {
        revokeClipboard(previous.info.id)
        TextTableRenderer.clearCache()
        access = access.revoke(previous.info.id)
      }
      newlyUnlocked = false
      showReference(doc)
    } finally {
      if (newlyUnlocked) access = access.revoke(id)
    }
  }

  /** The exercise at page 145 and the formulas at page 12 of the same handout. It begins from where the note is being read. */
  fun openBesideItself() {
    val active = session ?: return
    if (busy || relocked) return
    val dark = referenceDark
    clearReference()
    dark?.let(::chooseReferenceDark)
    showBesideItself(active)
  }

  private fun showBesideItself(active: NotebookSession) {
    val id = active.noteId
    val page = active.state.value.page.id
    ownPlaces = ReadingPositions(null).apply {
      visit(id, page)
      reading.view(id, page).copyInto(view(id, page))
    }
    referenceTapes = emptyMap()
    if (activeLocked) saved.remove<String>("reference") else saved["reference"] = id
  }

  /** NUCLEO §1.7 · Chiude il pannello affiancato dalla UI (ignorato mentre un'operazione come Swap è in corso). */
  fun closeReference() {
    if (busy) return
    if (referenceDoc != null || ownPlaces != null) session?.let(editorDrafts::finishInk)
    clearReference()
  }

  private fun clearReference() {
    if (ownPlaces != null) {
      ownPlaces = null
      referenceTapes = emptyMap()
      referenceDark = null
      saved.remove<Boolean>("referenceDark")
      saved.remove<String>("reference")
    }
    val previous = referenceDoc ?: return
    if (previous.info.locked) WaveformCache.forget(previous.audioDigests())
    showReference(null)
    referenceDark = null
    saved.remove<Boolean>("referenceDark")
    if (previous.info.locked && previous.info.id != session?.noteId) {
      revokeClipboard(previous.info.id)
      TextTableRenderer.clearCache()
      access = access.revoke(previous.info.id)
    }
  }

  /**
   * NUCLEO §1.7 · Scambia la nota attiva con quella affiancata in sola lettura: salva e chiude l'attiva,
   * la colloca nel pannello affiancato e apre la nota di riferimento come editor attivo.
   */
  fun swapWithReference(authenticator: NoteAuthenticator? = null) = operation(R.string.qn_write_failed) {
    val active = session ?: return@operation
    if (relocked) return@operation
    val ref = referenceDoc ?: return@operation
    if (active.noteId == ref.info.id) {
      clearReference()
      return@operation
    }
    val draft = active.state.value.document.draft
    val mic = NotebookCapture.state.value
    if (draft != null && mic.partId == draft.partId) {
      message = recordingBlock()
      return@operation
    }
    val inspection = try {
      withContext(Dispatchers.IO) { store.inspect(ref.info.id) }
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (error: Exception) {
      refuseSwap(gone(ref.info, null, error))
      return@operation
    }
    var unlockedRef = false
    if (inspection.info.locked && inspection.info.id !in unlockedNoteIds) {
      if (!authenticateLock(authenticator, R.string.qlock_prompt_open, inspection.info.title, targetNoteId = inspection.info.id)) {
        return@operation
      }
      access = access.grant(inspection.info.id)
      unlockedRef = true
    }
    val bgBeforeLoad = backgroundGeneration
    val freshRef = try {
      loadVisible(ref.info.id)
    } catch (cancelled: CancellationException) {
      if (unlockedRef) access = access.revoke(ref.info.id)
      throw cancelled
    } catch (error: Exception) {
      if (unlockedRef) access = access.revoke(ref.info.id)
      refuseSwap(gone(ref.info, inspection.info, error))
      return@operation
    }
    if (freshRef.info.locked && backgroundGeneration != bgBeforeLoad) {
      if (unlockedRef) access = access.revoke(ref.info.id)
      return@operation
    }
    if (freshRef.info.locked && freshRef.info.id !in unlockedNoteIds) {
      if (!authenticateLock(authenticator, R.string.qlock_prompt_open, freshRef.info.title, targetNoteId = freshRef.info.id)) {
        return@operation
      }
      access = access.grant(freshRef.info.id)
      unlockedRef = true
    }
    try {
      var freshLeft: NotebookDocument? = null
      var incoming: NotebookDocument? = freshRef
      var unreadable = false
      val left = saveAndFinish(active, leaveDraft = draft != null) {
        try {
          freshLeft = visibleCopy(active.state.value.document)
          // D54 · The other note waited as long as this one was being saved. Protected meanwhile, it opens covered.
          incoming = visibleCopy(incoming ?: freshRef)
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (_: Exception) {
          unreadable = true
        }
        !unreadable && incoming != null
      }
      val opening = incoming
      if (!left || opening == null) {
        // D54 · Its file said that it is protected now: whatever stopped ⇄, its words do not stay uncovered.
        val covered = !ref.info.locked && (freshRef.info.locked || opening?.info?.locked == true)
        if (unreadable || opening == null) refuseSwap(gone = !unreadable || covered)
        else if (covered) clearReference()
        return@operation
      }
      // Da qui a `activate` nessuna sospensione: la pagina è ancora sotto la penna e la sua nota è già chiusa.
      val leftId = active.noteId
      val path = previousNotes.filter { it != freshRef.info.id }
      // BLOCKER-1 / NEW-LOW-1 · Rivaluta lo stato D54 della nota uscente DOPO tutti i punti di sospensione:
      // per una nota bloccata su disco richiede `leftId in unlockedNoteIds` oltre a `!relocked`.
      val leftWasUnlocked = !relocked && leftId in unlockedNoteIds
      val immersive = fullScreen
      val kept = if (!relocked) editorPlace.carried() else null
      leaveEditor(active)
      QuadernoMetrics.beginOpen(freshRef.info.id)
      try {
        val targetPlace = kept?.takeUnless { opening.info.locked && opening.info.id !in unlockedNoteIds }
        activate(opening, returnTo = path, place = targetPlace)
        session?.let { showFullScreen(it, immersive) }
      } catch (error: Throwable) {
        QuadernoMetrics.cancelOpen(freshRef.info.id)
        throw error
      }
      unlockedRef = false
      val beside = freshLeft
      if (beside != null && (!beside.info.locked || leftWasUnlocked)) {
        if (beside.info.locked) access = access.grant(beside.info.id)
        showReference(beside)
      } else {
        clearReference()
      }
    } finally {
      if (unlockedRef) access = access.revoke(freshRef.info.id)
    }
  }

  /** D54 · Sblocca la nota bloccata coperta dopo il rientro dallo sfondo o la morte del processo. */
  fun unlockActiveNote(authenticator: NoteAuthenticator) {
    val active = session ?: return
    val info = active.state.value.document.info
    if (!activeLocked || !relocked || authenticating) return
    viewModelScope.launch {
      if (authenticateLock(authenticator, R.string.qlock_prompt_open, info.title, targetNoteId = info.id)) {
        if (session === active && activeLocked) {
          access = access.grant(info.id)
          restoreCut()
      if (wordsAreBack) {
        wordsAreBack = false
        message = context.getString(R.string.qlottocj_words_back)
      }
          bringTableBack(active)
          uncovered(active)
          // While it was covered nothing of it was touched.
          takeUpAgain()
        }
      }
    }
  }

  /** Durante la pubblicazione entrambe le direzioni del cambio richiedono la protezione D54. */
  fun toggleActiveNoteLock(authenticator: NoteAuthenticator) {
    val active = session ?: return
    val current = active.state.value
    if (relocked || authenticating) return
    if (current.save == SaveState.CONFLICT) {
      message = context.getString(R.string.qn_failed)
      return
    }
    val id = active.noteId
    val target = !current.document.info.locked
    operation(R.string.qn_write_failed) {
      val prompt = if (target) R.string.qlock_prompt_lock else R.string.qlock_prompt_unlock
      if (!authenticateLock(authenticator, prompt, current.document.info.title, id) || session !== active) return@operation
      if (active.state.value.save == SaveState.CONFLICT) {
        message = context.getString(R.string.qn_failed)
        return@operation
      }
      separateInk = null
      NotebookStore.revokeInkMemory(id)
      dropInkWindow()
      access = access.beginChange(id)
      pdfSearch.revoke(id)
      // At the side it would still be shown for a moment as a note which anybody may see.
      if (target && ownPlaces != null) clearReference()
      if (target) {
        NotebookListeningService.letGo(player)
        letGoOf(id)
        if (scanTarget is ScanTarget.IntoOpenNote) {
          scanTarget = null
          pendingScanChoice = null
          clearScanCachesAsync()
        }
        // If the lock fails, refresh() puts them back.
        val gone = forgetWords(id) { active.state.value.document.revision }
        if (session !== active) return@operation
        if (!gone) {
          // The disk does not even let them be deleted: the note stays as it was, instead of looking protected.
          access = access.settle(id, published = false)
          refresh()
          message = context.getString(R.string.qn_write_failed)
          return@operation
        }
      }
      val result = active.changeLock(target, matches = { expected ->
        store.inspect(id).revision == expected.revision && store.load(id) == expected
      }) { store.inspect(id).info.locked }
      if (session !== active) return@operation
      access = access.settle(id, result.published)
      if (target && activeLocked) editorPlace.clearObjects()
      if (activeLocked) NotebookListeningService.letGo(player)
      if (!activeLocked || relocked) revokeClipboard(id)
      if (relocked) clearSensitiveOverlaysAndCaches() else restoreCut()
      if (activeLocked) {
        // Può mancare anche onNoteChanged se il file è stato installato senza conferma.
        val doc = active.state.value.document
        WaveformCache.forget(doc.audioDigests())
        ThumbnailCache.forget(id)
        withContext(searchIndexDispatcher) {
          searchFlushJob?.cancel()
          searchIndex.remove(id, persist = true, minRevision = doc.revision)
        }
      }
      if (!target && result.commandSaved && result.published == false && store.waitingForInk(id)) {
        // The previously locked generation may have left a completed barrier at process exit.
        restoreInk(id)
      }
      refresh()
      say(when {
        result.published != target -> R.string.qn_failed
        target -> R.string.qlock_locked_done
        else -> R.string.qlock_unlocked_done
      })
    }
  }

  /** What was cut from this note and not pasted yet comes back into the clipboard, for this note: after a restart, or when it can be seen again. */
  private fun restoreCut() {
    val active = session?.takeUnless { relocked } ?: return
    InkClipboard.restore(context, active.noteId, stillThere = { ids ->
      active.state.value.document.pages.any { page -> page.strokes.any { it.id in ids } || page.images.any { it.id in ids } }
    }) { session === active && !relocked }
  }

  /** The words of a protected note do not stay in the clipboard when it is covered or closed: the ones which were cut and never pasted go back into it. */
  private fun putWordsBack(active: NotebookSession, covering: Boolean = false): Boolean {
    val kept = editorDrafts.cutWords?.takeIf { it.noteId == active.noteId } ?: return false
    // The word which the keyboard still holds is part of the page where they go.
    editorDrafts.finishInput(active)
    editorDrafts.cutWords = null
    val before = active.state.value.document.pages
    if (!active.putBack(kept.page, kept.cut, kept.held)) return false
    val now = active.state.value.document
    // They were on more pages: they go on in the next ones again.
    // From the first page of their text, which can be empty now.
    if (now.paginated) now.pages.zip(before).indexOfFirst { (page, was) -> page.text !== was.text }.takeIf { it >= 0 }?.let { changed ->
      active.flowText(setOf(now.pages[now.pagesOfText(changed).first].id, now.pages[changed].id), null) { page, _ -> page.textEnd(context) }
    }
    // Nothing is said over the cover of a note.
    if (covering) wordsAreBack = true else message = context.getString(R.string.qlottocj_words_back)
    return true
  }
  private var wordsAreBack = false

  private fun revokeClipboard(id: String) {
    // First of all: from here on they would be nowhere.
    session?.takeIf { it.noteId == id }?.let(::putWordsBack)
    NoteTextClipboard.revoke(context, id)
    if (InkClipboard.entry?.noteId == id) InkClipboard.clearAsync(context)
  }

  /** Un gesto vecchio non può pubblicare o modificare la nota dopo una chiusura o un riblocco. */
  fun acceptsClipboard(active: NotebookSession, protectedNote: Boolean): Boolean =
    session === active && !relocked && activeLocked == protectedNote &&
      active.state.value.document.info.locked == protectedNote

  /** Cells of a protected note which could not enter it, because they do not fit or the note has changed: they are asked about again when it opens. */
  private val heldTables = HashMap<String, Pair<Pair<String, String>, TableDraft>>()

  private fun bringTableBack(active: NotebookSession) {
    val (ids, draft) = heldTables.remove(active.noteId) ?: return
    val table = active.state.value.document.pages.firstNotNullOfOrNull { page -> page.text.tables.firstOrNull { it.id == ids.second } } ?: return
    draft.follow(table)
    editorDrafts.bringBack(ids, draft)
  }

  /** The cells which are being written enter the note, as a step to undo: Android can close the app from here on, and a protected note is covered. */
  private fun keepTable() {
    val active = session?.takeUnless { relocked } ?: return
    val ids = editorDrafts.editingTable ?: return
    val draft = editorDrafts.table?.takeIf { it.id == ids.second && it.touched } ?: return
    val table = active.state.value.document.pages.firstNotNullOfOrNull { page -> page.text.tables.firstOrNull { it.id == ids.second } } ?: return
    draft.follow(table)
    val problem = if (draft.passed) null else active.writeTable(context, ids, sanitizeTableRows(draft.rows), draft.headerRow)
    if (!draft.passed && problem == null) return
    if (activeLocked) heldTables[active.noteId] = ids to draft
    draft.problem = problem
  }

  /** A picker, a scan or a printer is open, or something is at work, on the note as it is now: a title would make it another one under them. */
  private val asksOutside: Boolean
    get() = busy || printPreview != null || transcriptionReview != null || scanTarget != null || savingIds != null || preview != null ||
      WAITS_OUTSIDE.any { saved.contains(it) }

  fun onAppBackground() {
    listeningPlaces.flush()
    // Of what was done in a note nothing is said over the cover of it, nor to who comes back later.
    passing = null
    keepTable()
    // Whoever closes the cover at the end of a lesson never goes back to the library, and Android can close the app: that
    // evening it would be one more note without a title.
    if (!asksOutside) session?.takeUnless { activeLocked || relocked }?.let { suggestTitle(it, quietly = true) }
    // Android can close the app from here on, and coming back the clipboard is empty.
    if (activeLocked && !relocked) session?.let { putWordsBack(it, covering = true) }
    separateInk = null
    foregroundGeneration.value = null
    access = access.stopped()
    QuadernoMetrics.cancelOpen()
    flushSearchIndexNowAsync()
    if (referenceDoc?.info?.locked == true) clearReference()
    clearSensitiveOverlaysAndCaches()
  }

  /** The player asks here for every voice, whoever wants it: a word found late must not speak once the note is covered. */
  private fun mayListen(): Boolean {
    if (activeLocked) return !relocked && foregroundGeneration.value != null
    NotebookListeningService.keep(context, player)
    // Behind another app without its service it would speak with no command to stop it.
    return foregroundGeneration.value != null || NotebookListeningService.keeps(player)
  }

  fun onAppResume() {
    foregroundGeneration.value = backgroundGeneration
    computerWork.look()
    takeUpAgain()
    maybeUpkeepTrash()
  }

  private fun isRecordingNow(): Boolean {
    if (isActiveRecording() || session?.state?.value?.document?.draft != null) return true
    val mic = NotebookCapture.state.value
    return mic.partId != null && mic.phase !in setOf(MicPhase.IDLE, MicPhase.STOPPED, MicPhase.FAILED)
  }

  /** A tablet is never turned off: also coming back to the app or to the library, once a day by a clock which nobody can change. */
  private fun maybeUpkeepTrash() {
    if (!startupUpkeepFinished || trashWatch?.isActive == true || lastTrashUpkeepElapsedMs?.let { elapsed() - it < TRASH_UPKEEP_INTERVAL_MS } == true) return
    trashWatch = viewModelScope.launch {
      // Almost always there is nothing to throw away, and then the library is never busy under the finger of who opens another note.
      delay(TRASH_WAIT_MS)
      if (!quietLibrary()) return@launch
      val due = try { trashIsDue() } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { return@launch }
      if (due && !quietLibrary()) return@launch
      // Also if the disk refuses: it is asked again tomorrow, and not at every return.
      lastTrashUpkeepElapsedMs = elapsed()
      if (due) operation(R.string.qn_open_failed) { upkeepTrash() }
    }
  }

  private var trashWatch: Job? = null

  private suspend fun trashIsDue(): Boolean {
    trackTrash()
    val clock = device.trashClock
    val folders = context.notebookFolders()
    // The ones which are never thrown away by themselves are not a reason to look every day.
    if (catalog.notes.any { note -> !note.locked && note.id !in catalog.unsupported && DocumentKind.isSupported(note.kind) &&
        folders.classified(note.folderId) && note.trashedAt?.let { clock.expired(TrashClock.noteKey(note.id, it)) } == true }) return true
    return folders.trashedRoots().any { id -> folders.folders[id]?.trashedAt?.let { clock.expired(TrashClock.folderKey(id, it)) } == true }
  }

  /** The library, and nothing open over it which waits for an answer. */
  private fun quietLibrary() = foregroundGeneration.value != null && !busy && session == null && !settingsOpen && undo == null &&
    pagedRequest == null && templateFolder == null && !authenticating && unsupportedOpen == null && preview == null && batch == null &&
    oldLibrary == null && incomingShare == null && scanTarget == null && activeBackupTreeUri == null && !isRecordingNow()

  fun snoozeBackupReminder() {
    device.snoozeBackupReminder(now())
  }

  private fun clearSensitiveOverlaysAndCaches() {
    dropInkWindow()
    conflictPromptOpen = false
    conflictDiffJob?.cancel()
    conflictDiffJob = null
    conflictDiff = null
    conflictDiffLoading = false
    activeBackupTreeUri = null
    backupCatalog = null
    selectedBackupGenerationId = null
    if (noteDetails?.first?.info?.locked == true && noteDetails?.first?.contentProtected == false) {
      noteDetails = null
    }
    // What a protected note sounds like is never kept (D54). Only of the open one, which anybody may see, the shape stays: a
    // lesson of four hours took half a minute to be read again after every look at another app.
    val heard = session?.takeUnless { activeLocked || relocked || closingLocked }?.state?.value?.document
    if (heard == null || heard.info.locked) WaveformCache.clear() else WaveformCache.keepOnly(heard.audioDigests())
    if (activeLocked) {
      // H7 / H1 / H2 / L4 · Chiude modali/anteprime sensibili e rimuove eventuali cache e bozze in chiaro della nota bloccata.
      savingIds = null
      transcriptionReview = null
      printPreview?.let { printFinished(it) }
      val pendingFile = pendingShare
      pendingShare = null
      if (pendingFile != null) CoroutineScope(Dispatchers.IO).launch { pendingFile.delete() }
      NotebookShare.clearAllAsync(context)
      if (scanTarget is ScanTarget.IntoOpenNote) {
        scanTarget = null
        pendingScanChoice = null
        clearScanCachesAsync()
      }
      aria.dismiss()
      editorDrafts.clear()
      editorPlace.clearObjects()
      voiceEdits.clearSensitiveDrafts()
      TextTableRenderer.clearCache()
    }
    access.protectedId?.let(::revokeClipboard)
  }

  private suspend fun authenticateLock(
    authenticator: NoteAuthenticator?,
    titleRes: Int,
    noteTitle: String,
    targetNoteId: String? = null,
  ): Boolean {
    if (authenticator == null) {
      message = context.getString(R.string.qlock_action_blocked)
      return false
    }
    if (authenticating) return false
    val generation = backgroundGeneration
    val owner = session
    val unsupported = unsupportedOpen
    authenticating = true
    return try {
      val outcome = authenticator.authenticate(context.getString(titleRes), noteTitle.ifBlank { null })
      if (session !== owner || unsupportedOpen !== unsupported) return false
      // Su Android la conferma del PIN può aprire una seconda Activity. Solo il dialogo di sistema
      // può confermare al rientro, per la nota richiesta, mai dopo un altro passaggio in background.
      if (generation != backgroundGeneration && !(targetNoteId != null && generation + 1 == backgroundGeneration &&
          authenticator is SystemNoteAuthenticator && authenticator.returningFromCredential())) return false
      when (outcome) {
        NoteAuthOutcome.SUCCESS -> true
        NoteAuthOutcome.CANCELLED -> false
        NoteAuthOutcome.UNAVAILABLE -> {
          message = context.getString(R.string.qlock_requires_security)
          false
        }
        NoteAuthOutcome.FAILED -> {
          message = context.getString(R.string.qlock_failed)
          false
        }
      }
    } finally {
      authenticating = false
    }
  }

  /** D55 · Le note lasciate con ⇄, dalla più vecchia: Indietro ci torna prima che alla biblioteca. */
  private var previousNotes: List<String>
    get() = saved.get<ArrayList<String>>("previous").orEmpty()
    set(value) {
      if (value.isEmpty()) saved.remove<ArrayList<String>>("previous")
      else saved["previous"] = ArrayList(value.takeLast(MAX_PREVIOUS))
    }

  /** ⇄ · Le note aperte di recente qui, senza quella aperta, il cestino e le cartelle che non si mostrano. */
  suspend fun recentNotes(): List<NoteInfo> {
    val folders = context.notebookFolders()
    val index = catalog.notes.associateBy { it.id }
    val unsupportedIds = catalog.unsupported
    return device.opened.recent(except = session?.noteId).mapNotNull { index[it] }
      .filter {
        it.id !in unsupportedIds && DocumentKind.isSupported(it.kind) &&
          it.trashedAt == null && folders.classified(it.folderId) && !folders.inTrash(it.folderId)
      }
      .take(MAX_RECENT)
  }

  /** N4b · ⇄ «In questa cartella»: le altre note nella stessa cartella della nota aperta, per creazione (D55). */
  suspend fun folderNotes(): List<NoteInfo> {
    val active = session ?: return emptyList()
    val folderId = active.state.value.document.info.folderId
    val folders = context.notebookFolders()
    if (!folders.classified(folderId) || folders.inTrash(folderId)) return emptyList()
    val unsupportedIds = catalog.unsupported
    return LibraryOrder.byCreation(
      catalog.notes.filter {
        it.id != active.noteId && it.id !in unsupportedIds && DocumentKind.isSupported(it.kind) &&
          it.trashedAt == null && it.folderId == folderId
      },
    )
  }

  /** NUCLEO §1.7 · Note recenti candidabili al pannello affiancato (esclude attiva e già affiancata). */
  suspend fun referenceRecentNotes(): List<NoteInfo> {
    val refId = referenceDoc?.info?.id
    return recentNotes().filter { it.id != refId }
  }

  /** NUCLEO §1.7 · Note nella stessa cartella candidabili al pannello affiancato (esclude attiva e già affiancata). */
  suspend fun referenceFolderNotes(): List<NoteInfo> {
    val refId = referenceDoc?.info?.id
    return folderNotes().filter { it.id != refId }
  }

  /** Where each folder is, by name. */
  suspend fun folderNames(): Map<String, String> = context.notebookFolders().folderPaths()

  /** Every other note, wherever it is: the one changed last comes first. */
  suspend fun allNotes(): List<NoteInfo> {
    val folders = context.notebookFolders()
    val unsupportedIds = catalog.unsupported
    return catalog.notes.filter {
      it.id != session?.noteId && it.id !in unsupportedIds && DocumentKind.isSupported(it.kind) &&
        it.trashedAt == null && folders.classified(it.folderId) && !folders.inTrash(it.folderId)
    }.sortedByDescending { it.updatedAt }
  }
  suspend fun referenceAllNotes(): List<NoteInfo> = allNotes().filter { it.id != referenceDoc?.info?.id }

  /** N4b · Azzera ordine delle recenti e posizioni di lettura su questo dispositivo (Impostazioni → Biblioteca). */
  fun clearRecentsAndPositions() {
    device.clearRecent()
    reading.clear()
    listeningPlaces.clear()
    say(R.string.qnav_settings_clear_recents_done)
  }

  /** A voice which waits for room is not a recording which can be ended. */
  private fun recordingBlock(draft: CaptureDraft? = session?.state?.value?.document?.draft) = context.getString(
    if (draft == null || NotebookCapture.state.value.partId == draft.partId) R.string.qn_record_block else R.string.qn_record_incomplete)

  internal fun isActiveRecording(): Boolean {
    val active = session ?: return false
    val draft = active.state.value.document.draft ?: return false
    return NotebookCapture.state.value.partId == draft.partId
  }

  /** H3 · Chiude eventuali modali/import in corso prima di attivare una nota da scorciatoia o condivisione. */
  private fun dismissCompetingModals(keepIncomingShare: Boolean = false) {
    aria.dismiss()
    cancelImport()
    cancelBatch()
    closeOldLibrary()
    closeOldLibraryResult()
    noteDetails = null
    transcriptionReview = null
    savingIds = null
    pagedRequest = null
    templateFolder = null
    scanTarget = null
    pendingScanChoice = null
    if (!keepIncomingShare) dismissIncomingShare()
  }

  /**
   * The blank note which has just been born and is open, as it was: until it changes the shortcut has no need for another, and
   * who goes back does not leave it among the others.
   */
  private var bornBlank: NotebookDocument? = null

  /** N4b · Scorciatoia «Nuova nota» sull'icona dell'app: crea e apre una nota nell'ultima cartella visibile. */
  fun createFromShortcut() = whenReady {
    operation(R.string.qn_write_failed) {
      if (isActiveRecording()) {
        message = recordingBlock()
        return@operation
      }
      dismissCompetingModals()
      closeSettings()
      closeUnsupported()
      // What is still under the pen or in the keyboard counts: the note is no longer empty.
      session?.let { editorDrafts.finishInk(it); editorDrafts.finishInput(it) }
      val open = session?.state?.value?.document
      if (open != null && open == bornBlank) return@operation
      if (session != null && !flushAndCloseActive()) return@operation
      val folders = context.notebookFolders().forDisplay()
      val folder = folders.currentId
      folders.requireFolder(folder)
      val paper = folders.paper(folder, device.defaultPaper)
      val spacing = folders.spacing(folder, device.defaultSpacing)
      val first = NotePage(paper = paper)
        .withPaperSpacing(spacing)
        .withPaperTint(folders.tint(folder))
        .withPaperTemplate(folders.template(folder))
      val note = NotebookDocument(info = NoteInfo(folderId = folder), pages = listOf(first), paginated = false)
      activate(withContext(Dispatchers.IO) { store.save(note) })
      bornBlank = session?.state?.value?.document
      refresh()
    }
  }

  /** Lotto 5 · Azione widget «Modelli»: torna alla biblioteca e apre subito la galleria dei modelli sulla cartella attiva. */
  fun openTemplateFromShortcut() = whenReady {
    operation(R.string.qn_write_failed) {
      if (isActiveRecording()) {
        message = recordingBlock()
        return@operation
      }
      dismissCompetingModals()
      closeSettings()
      closeUnsupported()
      if (session != null && !flushAndCloseActive()) return@operation
      previousNotes = emptyList()
      val folders = context.notebookFolders().forDisplay()
      val folder = folders.currentId
      folders.requireFolder(folder)
      if (folders.inTrash(folder)) throw UnclassifiedFolder()
      templateFolder = folder
    }
  }

  /** Lotto 5 · Azione widget «Cerca»: torna alla biblioteca e attiva subito la barra di ricerca globale. */
  fun openSearchFromShortcut() = whenReady {
    operation(R.string.qn_write_failed) {
      if (isActiveRecording()) {
        message = recordingBlock()
        return@operation
      }
      dismissCompetingModals()
      closeSettings()
      closeUnsupported()
      if (session != null && !flushAndCloseActive()) return@operation
      previousNotes = emptyList()
      pendingSearchReading = false
      pendingLibrarySearch = ""
    }
  }

  /**
   * N4b · Ricezione da «Condividi» e «Apri con» (`ACTION_SEND`, `ACTION_SEND_MULTIPLE`, `ACTION_VIEW`).
   * - H1: accetta solo URI `content://` con authority esterna (mai `file://` né authority di questa app).
   * - H2: convalida le foto con `NotebookImages.inspect` prima di mostrare `IncomingShareSheet`.
   * - M6: budget cumulativo 512 MiB, PDF fino a 512 MiB, errori spazio/sicurezza distinti, PDF parziali senza perdere foto.
   * - AZ: testo e foto chiedono la nota, i PDF diventano note, tutto il resto passa dall'importazione di sempre.
   */
  fun receiveShare(uris: List<Uri>) {
    if (uris.isNotEmpty()) receiveShare(SharedContent(uris))
  }

  fun receiveShare(shared: SharedContent) {
    val given = shared.uris.distinct()
    val selected = given.filter { isAllowedShareUri(it, context.packageName) }.take(MAX_SHARED_FILES)
    if (selected.isEmpty() && !shared.hasText) {
      shared.release()
      message = context.getString(R.string.qnav_share_unsupported)
      return
    }
    whenReady {
      operation(R.string.qn_import_failed) {
        noticed(selected.size.coerceAtLeast(1)) {
          try { receiveShared(shared, selected, shared.refused + given.size - selected.size) } finally { shared.release() }
        }
      }
    }
  }

  private suspend fun receiveShared(shared: SharedContent, selected: List<Uri>, refused: Int) {
    val folders = context.notebookFolders().forDisplay()
    val folder = folders.currentId
    folders.requireFolder(folder)
    val batchDir = File(File(context.cacheDir, SHARE_DIR), newId())
    val stagedPdfs = mutableListOf<Pair<File, String>>()
    val stagedPhotos = mutableListOf<File>()
    val texts = mutableListOf<PageText>()
    var textFiles = 0
    var title = SharedText.title(shared.subject)
    var importable = false
    var keepBatch = false
    var spaceError = false
    var unreadable = false
    var longText = false
    try {
      withContext(Dispatchers.Default) {
        try {
          SharedText.read(shared.text)?.let(texts::add)
        } catch (_: SharedTextTooLong) {
          longText = true
        }
      }
      detached {
        batchDir.mkdirs()
        for (uri in selected) {
          importable = try {
            files.importable(uri, File(batchDir, "head"))
          } catch (cancelled: CancellationException) {
            throw cancelled
          } catch (_: Exception) {
            false
          }
          if (importable) return@detached
        }
        var remaining = MAX_SHARE_TOTAL_BYTES
        for ((index, uri) in selected.withIndex()) {
          ensureActive()
          if (remaining <= 0L) break
          val dest = File(batchDir, "item-$index.bin")
          try {
            val cap = minOf(MAX_SHARE_PDF_BYTES, remaining)
            files.receive(uri, dest, cap)
            val size = dest.length()
            when {
              isPdfFile(dest) -> {
                remaining -= size
                stagedPdfs += dest to files.title(uri)
              }
              size <= MAX_SHARE_IMAGE_BYTES && runCatching { NotebookImages.inspect(dest) }.isSuccess -> {
                remaining -= size
                stagedPhotos += dest
              }
              else -> {
                if (files.looksText(uri)) SharedText.of(dest)?.let { text ->
                  texts += text
                  textFiles++
                  if (title.isEmpty()) title = SharedText.title(files.title(uri))
                }
                dest.delete()
              }
            }
          } catch (cancelled: CancellationException) {
            throw cancelled
          } catch (_: NoImportSpace) {
            dest.delete()
            spaceError = true
            break
          } catch (_: IOException) {
            dest.delete()
            unreadable = true
          } catch (_: SharedTextTooLong) {
            dest.delete()
            longText = true
          } catch (_: Exception) {
            dest.delete()
          }
        }
      }
      if (importable) {
        if (isActiveRecording()) {
          message = recordingBlock()
          return
        }
        // It could not give its place: the new note would stay in the library, under a message which asks to try again.
        if (session?.state?.value?.save == SaveState.CONFLICT) {
          message = context.getString(R.string.qn_failed)
          return
        }
        if (selected.size == 1) importOne(selected.single(), folder, ::makeRoom) else importMany(selected, folder, enter = ::makeRoom)
        if (message == null) message = when {
          shared.hasText -> context.getString(R.string.qnav_share_text_left)
          refused > 0 -> context.resources.getQuantityString(R.plurals.qnav_share_skipped, refused, refused)
          else -> null
        }
        return
      }
      val words = try {
        SharedText.join(texts)
      } catch (_: SharedTextTooLong) {
        longText = true
        textFiles = 0
        null
      }
      if (longText) message = context.getString(R.string.qnav_share_text_long)
      if (stagedPdfs.isEmpty() && stagedPhotos.isEmpty() && words == null) {
        when {
          longText -> Unit
          spaceError -> throw NoImportSpace()
          unreadable -> message = context.getString(R.string.qn_import_failed)
          else -> message = context.getString(R.string.qnav_share_unsupported)
        }
        return
      }
      var skipped = refused + selected.size - stagedPdfs.size - stagedPhotos.size - textFiles
      var password = false
      if (stagedPdfs.isNotEmpty()) {
        // D33 / M6 · PDF condivisi: nuove note a pagine; un PDF danneggiato non distrugge gli altri né le foto.
        var lastImported: NotebookDocument? = null
        withContext(Dispatchers.IO) {
          for ((pdfFile, pdfTitle) in stagedPdfs) {
            ensureActive()
            try {
              val fresh = media.pdfNote(pdfFile, pdfTitle, folder)
              context.notebookFolders().requireFolder(folder)
              lastImported = store.save(fresh, mapOf(fresh.assets().single().sha256 to pdfFile))
            } catch (cancelled: CancellationException) {
              throw cancelled
            } catch (error: Exception) {
              if (error is LockedPdf) password = true
              skipped++
            } finally {
              pdfFile.delete()
            }
          }
        }
        val opened = lastImported
        if (opened != null) refresh()
        if (stagedPhotos.isEmpty() && words == null) {
          if (opened == null) {
            message = context.getString(if (password) R.string.qlottobq_pdf_password else R.string.qn_import_failed)
            return
          }
          // H3 · Chiude eventuali vecchi sheet/modali prima di aprire il PDF.
          dismissCompetingModals()
          if (session == null) {
            closeSettings()
            activate(opened)
          } else if (isActiveRecording()) {
            // M6 · Durante una registrazione non si mostra un blocco modale: basta il banner discreto.
            addedPdf = opened.info.id
          } else if (makeRoom()) {
            activate(opened)
          } else {
            addedPdf = opened.info.id
          }
          // Another message does not hide the reason of the PDF which stayed out.
          if (skipped > 0 && (message == null || password)) message = listOfNotNull(message, leftOut(skipped, password)).joinToString("\n")
          return
        }
        if (opened != null) addedPdf = opened.info.id
      }
      val (openInfo, targets) = shareDestinations(folders)
      // Something shared before is still waiting for its note: nothing of it is lost, the two go together. The very same
      // thing again is only somebody who thought that it had not arrived.
      val previous = incomingShare
      val repeated = previous != null && previous.text?.value == words?.value && previous.files.size == stagedPhotos.size &&
        withContext(Dispatchers.IO) { previous.files.map(NotebookArchive::sha256) == stagedPhotos.map(NotebookArchive::sha256) }
      val waiting = previous.takeUnless { repeated }
      val together = try {
        SharedText.join(listOfNotNull(waiting?.text, words))
      } catch (_: SharedTextTooLong) {
        // As when a text is too long by itself: the photos which came with it have their place all the same.
        message = context.getString(R.string.qnav_share_text_long)
        if (stagedPhotos.isEmpty()) {
          if (skipped > 0) message += "\n" + leftOut(skipped, password)
          return
        }
        waiting?.text
      }
      // From the first photo which moves to the new choice nothing can stop it in between.
      withContext(NonCancellable) {
        val photos = withContext(Dispatchers.IO) {
          waiting?.files.orEmpty().mapIndexedNotNull { i, file ->
            File(batchDir, "before-$i.bin").takeIf { i + stagedPhotos.size < MAX_SHARED_FILES && file.renameTo(it) }
          }
        }
        // Its sheet can still be sent away meanwhile: then only what has just arrived asks for a note.
        val before = waiting?.takeIf { incomingShare === it }
        incomingShare = if (before == null) IncomingPhotoShare(batchDir, stagedPhotos.toList(), openInfo, targets, words, title, skipped,
            password = password)
          else IncomingPhotoShare(batchDir, photos + stagedPhotos, openInfo, targets, together, before.title.ifEmpty { title },
            skipped + before.skipped + before.files.size - photos.size, together = true, password = password || before.password)
        keepBatch = true
        if (previous != null) withContext(Dispatchers.IO) { deleteShareTree(previous.batchDir) }
      }
    } finally {
      if (!keepBatch) withContext(NonCancellable + Dispatchers.IO) { deleteShareTree(batchDir) }
    }
  }

  /** How many files stayed out, and the reason which can be put right. */
  private fun leftOut(skipped: Int, password: Boolean): String = listOfNotNull(
    context.resources.getQuantityString(R.plurals.qnav_share_skipped, skipped, skipped),
    if (password) context.getString(R.string.qlottobq_pdf_password) else null,
  ).joinToString("\n")

  /** H3 / H8 · La nota aperta solo se classificata, non nel cestino, non in conflitto e non bloccata/coperta, poi le altre. */
  private fun shareDestinations(folders: LibraryPreferences): Pair<NoteInfo?, List<NoteInfo>> {
    val activeState = session?.state?.value
    val open = activeState?.document?.info?.takeIf { info ->
      activeState.save != SaveState.CONFLICT &&
        info.trashedAt == null &&
        (!info.locked || (!relocked && info.id in unlockedNoteIds)) &&
        folders.classified(info.folderId) &&
        !folders.inTrash(info.folderId)
    }
    val readable = catalog.notes.filter {
      it.id !in catalog.unsupported && DocumentKind.isSupported(it.kind) &&
        it.trashedAt == null && !it.locked && it.id != session?.noteId &&
        folders.classified(it.folderId) && !folders.inTrash(it.folderId)
    }
    return open to LibraryOrder.byLastOpened(readable, device.opened.at).take(MAX_SHARE_TARGETS)
  }

  /**
   * The thread which waits for another app cannot be interrupted. Cancelling leaves it behind: it stops by itself, and
   * removes what it had copied, as soon as the other app answers.
   */
  private suspend fun <T> detached(block: suspend CoroutineScope.() -> T): T {
    val work = CoroutineScope(Dispatchers.IO).async(block = block)
    return try { work.await() } finally { work.cancel() }
  }

  /** The note which was open gives its place to what has just arrived, but never in the middle of a stroke. */
  private suspend fun makeRoom(): Boolean {
    while (session?.let(editorDrafts::marking) == true) delay(PEN_WAIT_MS)
    dismissCompetingModals()
    closeSettings()
    closeUnsupported()
    if (!flushAndCloseActive()) return false
    previousNotes = emptyList()
    return true
  }

  /** Photos which a note has taken and is still writing: no cleaning removes them, or a save to repeat would not find them. */
  private val taken: MutableSet<File> = java.util.concurrent.ConcurrentHashMap.newKeySet()

  private fun deleteShareTree(file: File) = deleteTree(file, taken)

  /** The note on the disk has it, or will never have it. */
  private fun letGo(file: File) {
    taken -= file
    file.delete()
    file.parentFile?.delete()
  }

  /** All or none, in one step of Undo. From here on the files are of the note. */
  private fun NotebookSession.take(pageId: String, photos: List<Pair<PageImage, File>>): Boolean {
    val files = photos.map { it.second }
    taken += files
    return addImages(pageId, photos, ::letGo).also { if (!it) taken -= files.toSet() }
  }

  fun dismissIncomingShare() {
    val share = incomingShare ?: return
    incomingShare = null
    // L2 · Pulizia indipendente da viewModelScope così non viene annullata alla chiusura dell'Activity.
    CoroutineScope(Dispatchers.IO).launch { deleteShareTree(share.batchDir) }
  }

  fun applyIncomingShareToNewNote() {
    if (busy) {
      message = context.getString(R.string.qn_wait)
      return
    }
    val share = incomingShare ?: return
    // H3 · Se è in corso una registrazione, lascia aperto il foglio così l'utente può ancora scegliere «Nota aperta».
    if (isActiveRecording()) {
      message = recordingBlock()
      return
    }
    operation(if (share.text == null) R.string.qn_photo_failed else R.string.qn_failed) {
      val folders = context.notebookFolders().forDisplay()
      val folder = folders.currentId
      folders.requireFolder(folder)
      val paper = folders.paper(folder, device.defaultPaper)
      val spacing = folders.spacing(folder, device.defaultSpacing)
      val template = NotePage(paper = paper)
        .withPaperSpacing(spacing)
        .withPaperTint(folders.tint(folder))
        .withPaperTemplate(folders.template(folder))
      // H2 · Convalida e dispone tutte le foto PRIMA di creare la nota, così non resta mai una nota vuota orfana.
      val placed = withContext(Dispatchers.IO) { stagePlacements(template, share.files, paginated = false) }
      if (incomingShare !== share) return@operation
      if (placed.isEmpty() && share.text == null) {
        incomingShare = null
        withContext(NonCancellable + Dispatchers.IO) { deleteShareTree(share.batchDir) }
        message = context.getString(R.string.qnav_share_unsupported)
        return@operation
      }
      incomingShare = null
      var handedOff = false
      try {
        dismissCompetingModals(keepIncomingShare = true)
        closeSettings()
        if (session != null && !flushAndCloseActive()) {
          // The note which is open has to stay: the choice comes back, with what had arrived.
          incomingShare = share
          handedOff = true
          return@operation
        }
        val first = if (share.text == null) template
          else template.copy(text = requireNotNull(SharedText.append(context, template, share.text)))
        val note = NotebookDocument(info = NoteInfo(folderId = folder, title = share.title), pages = listOf(first), paginated = false)
        val savedDoc = try {
          withContext(Dispatchers.IO) { store.save(note) }
        } catch (failure: Exception) {
          // Nothing was written: the choice comes back, with what had arrived.
          if (failure !is CancellationException) {
            incomingShare = share
            handedOff = true
          }
          throw failure
        }
        activate(savedDoc)
        // As if it had been typed here: without a title of its own, the first line gives one on leaving.
        if (share.title.isEmpty()) openedFirstLine = ""
        val active = requireNotNull(session)
        handedOff = true
        commitStagedPlacements(active, placed, share, afterText = share.text != null)
        refresh()
      } finally {
        if (!handedOff) withContext(NonCancellable + Dispatchers.IO) { deleteShareTree(share.batchDir) }
      }
    }
  }

  /** Going back to the gallery while the photos are being placed matters only to a protected note, which closes. */
  private fun canApplyShareTo(active: NotebookSession, bgBefore: Long): Boolean {
    if (session !== active) return false
    val state = active.state.value
    val info = state.document.info
    if (state.save == SaveState.CONFLICT || info.trashedAt != null) return false
    return !info.locked || !relocked && info.id in unlockedNoteIds && backgroundGeneration == bgBefore
  }

  fun applyIncomingShareToNote(noteId: String) {
    if (busy) {
      message = context.getString(R.string.qn_wait)
      return
    }
    val share = incomingShare ?: return
    val sameOpen = session?.noteId == noteId
    // H3 · Non chiude la registrazione e non scarta le foto se l'utente sceglie un'altra nota mentre registra.
    if (!sameOpen && isActiveRecording()) {
      message = recordingBlock()
      return
    }
    operation(if (share.text == null) R.string.qn_photo_failed else R.string.qn_failed) {
      val bgBefore = backgroundGeneration
      val folders = context.notebookFolders()
      if (sameOpen) {
        val active = requireNotNull(session)
        val state = active.state.value
        val info = state.document.info
        if (state.save == SaveState.CONFLICT || info.trashedAt != null ||
          (info.locked && (relocked || info.id !in unlockedNoteIds)) ||
          !folders.classified(info.folderId) || folders.inTrash(info.folderId)) {
          message = context.getString(if (info.locked) R.string.qlock_action_blocked else R.string.qn_failed)
          return@operation
        }
        // Lotto BH · Calcola la geometria delle foto sulla vera pagina di destinazione (`last()` se precede testo).
        val geometryPage = if (share.text != null) state.document.pages.last() else state.page
        val placed = withContext(Dispatchers.IO) { stagePlacements(geometryPage, share.files, state.document.paginated) }
        // The sheet stays open while the photos are read. Sent away meanwhile, its files are already gone.
        if (incomingShare !== share) return@operation
        // Lotto BH · Ricontrolla sessione e autorizzazione D54 dopo la sospensione IO (es. app in background -> relock).
        if (!canApplyShareTo(active, bgBefore)) {
          message = context.getString(if (active.state.value.document.info.locked) R.string.qlock_action_blocked else R.string.qn_failed)
          return@operation
        }
        val arrived = share.text?.let { appendShared(active, it) }
        if (share.text != null && arrived == null) {
          message = context.getString(R.string.qn_failed)
          return@operation
        }
        incomingShare = null
        dismissCompetingModals(keepIncomingShare = true)
        commitStagedPlacements(active, placed, share, afterText = arrived != null, bgBefore = bgBefore)
        showArrival(active, arrived)
        refresh()
      } else {
        // H3 / D54 · Convalida la nota di destinazione e dispone le foto PRIMA di chiudere la nota aperta o svuotare `incomingShare`.
        val opening = prepareEditor(noteId)
        val doc = opening.document
        check(doc.draft == null)
        if (doc.info.locked) {
          message = context.getString(R.string.qlock_action_blocked)
          return@operation
        }
        // Without a text the photos go where the note opens, which is the page read last.
        val geometryPage = if (share.text != null) doc.pages.last()
          else reading.lastPage(doc).let { shown -> doc.pages.firstOrNull { it.id == shown } } ?: doc.pages.first()
        val placed = withContext(Dispatchers.IO) { stagePlacements(geometryPage, share.files, doc.paginated) }
        if (incomingShare !== share) return@operation
        incomingShare = null
        var handedOff = false
        try {
          dismissCompetingModals(keepIncomingShare = true)
          closeSettings()
          if (session != null && !flushAndCloseActive()) {
            // The note which is open has to stay: the choice comes back, with what had arrived.
            incomingShare = share
            handedOff = true
            return@operation
          }
          activate(opening)
          val active = requireNotNull(session)
          val arrived = if (share.text != null) {
            appendShared(active, share.text) ?: run {
              // Lotto BH · Non scarta i file condivisi se il testo non entra (es. limite pagine/caratteri).
              incomingShare = share
              handedOff = true
              message = context.getString(R.string.qn_failed)
              return@operation
            }
          } else null
          handedOff = true
          commitStagedPlacements(active, placed, share, afterText = arrived != null, bgBefore = bgBefore)
          showArrival(active, arrived)
          refresh()
        } finally {
          if (!handedOff) withContext(NonCancellable + Dispatchers.IO) { deleteShareTree(share.batchDir) }
        }
      }
    }
  }

  /** Shared text goes on after everything in the note, in one step of Undo. Where it begins, or null if it cannot enter. */
  private fun appendShared(active: NotebookSession, text: PageText): Int? {
    if (active.state.value.save == SaveState.CONFLICT) return null
    editorDrafts.finishInk(active)
    editorDrafts.finishInput(active)
    active.showPage(active.state.value.document.pages.lastIndex)
    if (active.state.value.document.paginated && !SharedText.hasRoom(context, active.state.value.page)) {
      var written: PageText? = null
      val added = active.insertPage { fresh ->
        SharedText.append(context, fresh, text)?.let { fresh.copy(text = it) }?.also { written = it.text } ?: fresh
      }
      if (added) return written?.let { active.layShared(it.value.length - text.value.length) }
    }
    val page = active.state.value.page
    val next = SharedText.append(context, page, text) ?: return null
    active.endTypingGroup()
    active.editFrom(page, page.copy(text = next)) ?: return null
    active.endTypingGroup()
    return active.layShared(next.value.length - text.value.length)
  }

  /** What has arrived on this page goes on in the next ones, in the same step: where it begins now, on the page which is shown. */
  private fun NotebookSession.layShared(from: Int): Int {
    val page = state.value.page.id
    return flowText(page, TextCaret(page, from, from)) { sheet, _ -> sheet.textEnd(context) }?.caret?.start ?: from
  }

  /** The page opens where the text which has just arrived begins. */
  private fun showArrival(active: NotebookSession, start: Int?) {
    if (start == null || session !== active) return
    val state = active.state.value
    val value = state.page.text.value
    var end = value.indexOf('\n', start).let { if (it < 0) value.length else it }.coerceAtMost(start + 200)
    if (value.getOrNull(end)?.isLowSurrogate() == true) end--
    editorPlace.arrival = state.page.textMatchAt(state.index, start, end)
  }

  private suspend fun stagePlacements(page: NotePage, staged: List<File>, paginated: Boolean): List<Pair<PageImage, File>> =
    stagePlacementsFrom(page, staged, SheetPoint(page.width / 2.0, 240.0), paginated)

  /**
   * H2 · Trasferisce la proprietà dei file accettati a `NotebookSession.addImage` (`onSaved` cancella il file e la
   * cartella solo quando vuota), così un errore transitorio o `SaveState.FAILED` non lascia mai `pendingFiles` su un
   * percorso già cancellato. Solo i file non accettati vengono rimossi subito nel `finally`.
   * Se la nota si ricopre (D54) o va in conflitto a metà, le foto rimaste tornano in [incomingShare]: il testo è già entrato.
   */
  private suspend fun commitStagedPlacements(
    active: NotebookSession,
    placed: List<Pair<PageImage, File>>,
    share: IncomingPhotoShare,
    afterText: Boolean = false,
    bgBefore: Long? = null,
  ) {
    val batchDir = share.batchDir
    val ownedBySession = hashSetOf<File>()
    var waiting = emptyList<File>()
    var added = 0
    var blockedByLock = false
    var refused = false
    try {
      // H2-b / Lotto BH · Ricontrolla CONFLICT e autorizzazione D54 subito prima di mutare e dopo ogni sospensione.
      fun canMutate(): Boolean = bgBefore == null || canApplyShareTo(active, bgBefore)
      if (active.state.value.save == SaveState.CONFLICT || !canMutate()) {
        blockedByLock = active.state.value.document.info.locked
        message = context.getString(if (blockedByLock) R.string.qlock_action_blocked else R.string.qn_failed)
        waiting = placed.map { it.second }
        return
      }
      // By themselves they are one change: one Undo takes them all away.
      if (!afterText && placed.isNotEmpty()) {
        if (active.take(active.state.value.page.id, placed)) {
          placed.mapTo(ownedBySession) { it.second }
          added = placed.size
        } else refused = true
      } else for ((image, file) in placed) {
        if (active.state.value.save == SaveState.CONFLICT || !canMutate()) {
          blockedByLock = active.state.value.document.info.locked && !canMutate()
          break
        }
        val page = active.state.value.page
        // Next to a text the photo follows it, instead of lying on top.
        val end = page.text.value.length
        val fitted = withContext(Dispatchers.Default) {
          runCatching { page.fitTextPhoto(context, image, end, active.state.value.document.paginated) }.getOrNull()
        }
        if (active.state.value.save == SaveState.CONFLICT || !canMutate()) {
          blockedByLock = active.state.value.document.info.locked && !canMutate()
          break
        }
        val accepted = if (fitted == null) active.take(page.id, listOf(image to file)) else {
          taken += file
          try {
            active.addTextPhoto(page.id, fitted, file, PhotoCursor(page.text.value, end)) { letGo(file) }
          } catch (_: IllegalArgumentException) {
            false
          }.also { if (!it) taken -= file }
        }
        if (accepted) {
          ownedBySession += file
          added++
        } else refused = true
      }
      // What the note does not take is offered again, for another note. The text is already in.
      if (refused || blockedByLock || active.state.value.save == SaveState.CONFLICT) waiting = placed.map { it.second } - ownedBySession
      if (blockedByLock) {
        if (message == null) message = context.getString(R.string.qlock_action_blocked)
        if (added > 0 && !active.flush()) message = context.getString(R.string.qn_failed)
      } else if (!active.flush()) {
        message = context.getString(R.string.qn_failed)
      } else if (refused) {
        message = context.getString(R.string.qn_photo_failed)
      } else if (added > 0 && message == null) {
        message = context.resources.getQuantityString(R.plurals.qnav_share_added, added, added)
      }
    } finally {
      withContext(NonCancellable + Dispatchers.IO) {
        batchDir.listFiles()?.forEach { f -> if (f !in ownedBySession && f !in waiting) deleteShareTree(f) }
        batchDir.delete()
      }
      if (waiting.isNotEmpty()) withContext(NonCancellable) {
        // Meanwhile another note may have been opened.
        val (open, others) = shareDestinations(context.notebookFolders())
        incomingShare = share.copy(files = waiting, openNote = open, targets = others, text = null, skipped = 0, together = false,
          password = false)
      }
    }
  }

  private suspend fun flushAndCloseActive(): Boolean {
    val active = session ?: return true
    if (isActiveRecording()) {
      message = recordingBlock()
      return false
    }
    val draft = active.state.value.document.draft
    if (!saveAndFinish(active, leaveDraft = draft != null)) return false
    clearReference()
    val unused = unused(active)
    leaveEditor(active)
    if (unused != null) putAwayUnused(unused)
    return true
  }

  private fun suggestTitle(active: NotebookSession, quietly: Boolean = false) {
    val state = active.state.value
    val doc = state.document
    if (!openedWithoutTitle || titleExplicitlyEdited || doc.info.locked ||
      state.save == SaveState.CONFLICT || state.save == SaveState.FAILED) return
    val title = AutoTitle.derive(doc)
    // A line which is still being written is not a title yet: something has to follow it.
    if (quietly && !AutoTitle.isFinished(doc)) return
    active.suggestTitle(if (title == openedFirstLine) "" else title, quietly)
  }

  // Shortcuts and the split view can arrive before Android ends an IME batch. Settle
  // the source before deriving its title, then check for late input after the final suspension.
  // [beforeFinish] is the last thing allowed to wait: it runs again whenever the note changed meanwhile, and can still
  // say no, with the note saved and open.
  private suspend fun saveAndFinish(
    active: NotebookSession, leaveDraft: Boolean, beforeFinish: suspend () -> Boolean = { true },
  ): Boolean {
    var titled: List<NotePage>? = null
    fun publish() {
      editorDrafts.finishInk(active)
      editorDrafts.finishInput(active)
      if (activeLocked) putWordsBack(active)
      val pages = active.state.value.document.pages
      if (titled === pages) return
      titled = pages
      suggestTitle(active)
    }
    publish()
    do {
      if (!active.flush()) {
        message = context.getString(R.string.qn_failed)
        return false
      }
      val revision = active.state.value.document.revision
      refresh()
      if (!beforeFinish()) return false
      publish()
    } while (!active.finishIfSaved(revision, leaveDraft))
    // Only now: until here a word of this page could still be tapped, and its voice would go on in the next note.
    player.stop()
    return true
  }

  private fun NotebookSession.finishEditorIfSaved(revision: Long, leaveDraft: Boolean = false): Boolean {
    if (editorDrafts.marking(this)) return false
    editorDrafts.finishInput(this)
    // With them the note has something to save: who asked waits for it, as for any other change.
    if (activeLocked) putWordsBack(this)
    return finishIfSaved(revision, leaveDraft)
  }

  /** As [finishEditorIfSaved], for a note which has just been copied elsewhere. */
  private fun NotebookSession.finishEditorAfterCopy(copied: LocalChanges, leave: Set<String> = emptySet()): Boolean {
    if (editorDrafts.marking(this)) return false
    editorDrafts.finishInput(this)
    return finishAfterCopy(copied, leave)
  }

  /** ⇄ / H10 · Passa a un'altra nota con verifica D54 su disco dentro `operation` (mai autorizzazioni appese su abort). */
  fun switchTo(id: String, authenticator: NoteAuthenticator? = null, carry: Boolean = true) {
    if (busy || session?.noteId == id) return
    // [carry]: from one note to the other while studying. What a notice opens begins as any other note.
    closeNote(next = id, authenticator = authenticator, carry = carry)
  }

  fun close(): Unit = closeNote(next = null)

  /**
   * Chiude la nota aperta e apre [next] (⇄, un risultato di Aria) o, senza, la nota di prima. [accept] controlla la nota
   * che sta per aprirsi; se non si apre più, il percorso si svuota e si resta in biblioteca (L1).
   */
  private fun closeNote(
    next: String?,
    authenticator: NoteAuthenticator? = null,
    carry: Boolean = false,
    accept: suspend (NotebookDocument) -> Boolean = { true },
  ): Unit = operation(R.string.qn_write_failed) {
    val active = session ?: return@operation
    val draft = active.state.value.document.draft
    val mic = NotebookCapture.state.value
    if (draft != null && mic.partId == draft.partId) {
      message = recordingBlock()
      return@operation
    }
    // H10 / M1 · Se `next` è bloccata, controlla i soli metadati (`store.inspect`, senza decodificare testo/tratti in RAM)
    // e autentica PRIMA di chiudere la nota attuale (vale anche per documenti futuri bloccati).
    var unlockedNext = false
    if (next != null) {
      val previewMeta = withContext(Dispatchers.IO) { runCatching { store.inspect(next) }.getOrNull() }
      if (previewMeta != null && previewMeta.info.locked && next !in unlockedNoteIds) {
        if (!authenticateLock(authenticator, R.string.qlock_prompt_open, previewMeta.info.title, targetNoteId = next)) {
          return@operation
        }
        access = access.grant(next)
        unlockedNext = true
      }
    }
    try {
      if (!saveAndFinish(active, leaveDraft = draft != null)) return@operation
      val left = active.noteId
      val path = previousNotes
      val kept = if (carry && !relocked) editorPlace.carried() else null
      val backPlace = if (next != null && !relocked) editorPlace else null
      // D54 · It can be seen again without asking only if it was protected and open, and nobody has gone away in the meantime.
      val seen = backgroundGeneration.takeIf { activeLocked && !relocked }
      val unused = if (next == null) unused(active) else null
      leaveEditor(active)
      if (unused != null) putAwayUnused(unused)
      val (target, returnTo) = if (next != null) {
        next to path.filter { it != left && it != next } + left
      } else {
        val prev = path.lastOrNull()
        if (prev == null) {
          clearReference()
          deferredActions.addLast(::maybeUpkeepTrash)
          return@operation
        }
        prev to path.dropLast(1)
      }
      // Una nota che nel frattempo è andata nel cestino lascia in biblioteca, senza un errore e senza percorso.
      try {
        QuadernoMetrics.beginOpen(target)
        val opening = prepareEditor(target)
        check(accept(opening.document))
        // Se la destinazione è diventata bloccata nel frattempo e non è stata sbloccata, partirà coperta da `activate`.
        val targetPlace = kept?.takeUnless { opening.document.info.locked && target !in unlockedNoteIds }
        activate(opening, returnTo = returnTo, place = targetPlace)
        unlockedNext = false
      } catch (cancelled: CancellationException) {
        QuadernoMetrics.cancelOpen(target)
        throw cancelled
      } catch (_: Exception) {
        QuadernoMetrics.cancelOpen(target)
        // Who has asked for that note is told that it does not open, and stays in the one where they were writing.
        val back = if (next == null) null else try { prepareEditor(left) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { null }
        if (back != null) {
          if (seen == backgroundGeneration && foregroundGeneration.value != null && back.document.info.locked) access = access.grant(left)
          val restoredBack = backPlace?.takeUnless { back.document.info.locked && left !in unlockedNoteIds }?.reopen(back.document)
          activate(back, returnTo = path, place = restoredBack)
          if (message == null) message = context.getString(R.string.qlottocf_not_opened)
        } else {
          clearReference()
          previousNotes = emptyList()
          refresh()
          if (next != null && message == null) message = context.getString(R.string.qlottocf_not_opened)
        }
      }
    } finally {
      if (unlockedNext && next != null) access = access.revoke(next)
    }
  }

  /** The note in [active], if nobody has ever put anything in it. A sheet which goes on grows also under a finger which only pulls it. */
  private fun unused(active: NotebookSession): NotebookDocument? {
    val born = bornBlank ?: return null
    val state = active.state.value
    val now = state.document
    if (state.canUndo || state.canRedo || now.pages.size != born.pages.size) return null
    val same = now.copy(revision = born.revision, info = now.info.copy(updatedAt = born.info.updatedAt), pages = if (now.paginated) now.pages
      else now.pages.mapIndexed { i, page -> page.copy(height = born.pages[i].height) })
    return now.takeIf { same == born }
  }

  /** Lotto DK · Nothing was ever put in it. In the trash and not thrown away: a blank note can also be one which somebody wanted. */
  private suspend fun putAwayUnused(note: NotebookDocument) {
    val id = note.info.id
    val gone = try {
      withContext(Dispatchers.IO) { store.updateInfo(id, note.revision) { info -> if (info == note.info) info.copy(trashedAt = now()) else null } }
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      // It stays where it is, as before.
      return
    }
    if (!gone) return
    refresh()
    offerUndo(context.getString(R.string.qlottodk_unused)) { manage(listOf(id), LibraryAction.Restore) }
  }

  fun keepLocalCopy() = operation(R.string.qn_write_failed) {
    val active = session ?: return@operation
    // Under the pen the note would not close: say so before a copy stays in the library for nothing.
    if (editorDrafts.marking(active)) {
      message = context.getString(R.string.qn_wait)
      return@operation
    }
    editorDrafts.finishInput(active)
    if (activeLocked) putWordsBack(active)
    val local = active.localChanges() ?: return@operation
    val label = local.document.info.title.ifBlank { context.getString(R.string.note_untitled) }
      .take(2000).trimEnd { it.isHighSurrogate() }
    val copy = withContext(Dispatchers.IO) {
      store.saveLocalCopy(local.document, local.files, context.getString(R.string.qn_keep_both, label))
    }
    refresh()
    if (!active.finishEditorAfterCopy(local)) {
      message = context.getString(R.string.qn_copy_new_edits)
      return@operation
    }
    player.stop()
    clearReference()
    leaveEditor(active, written = false)
    if (copy.missingMedia.isNotEmpty()) message = context.getString(R.string.qn_copy_missing)
  }

  // Q9c + Lotto F · Azioni di risoluzione conflitto esplicite (`ConflictResolutionSheet`) con confronto Sessione vs Disco.
  fun openConflictResolution() {
    val active = session ?: return
    val state = active.state.value
    if (state.save != SaveState.CONFLICT || state.document.draft != null) return
    val localDoc = state.document
    if (localDoc.info.locked && relocked) return
    conflictPromptOpen = true
    conflictDiff = null
    conflictDiffLoading = true
    conflictDiffJob?.cancel()
    val noteId = active.noteId
    val bgBefore = backgroundGeneration
    val unlockedNow = !relocked && noteId in unlockedNoteIds
    val localStats = if (localDoc.info.locked && !unlockedNow) {
      ConflictSideStats(
        revision = localDoc.revision,
        paginated = false,
        pageCount = 0,
        wordCount = 0,
        strokeCount = 0,
        recordingCount = 0,
        updatedAt = localDoc.info.updatedAt,
        locked = true,
      )
    } else {
      localDoc.toConflictSideStats()
    }
    conflictDiffJob = viewModelScope.launch {
      val summary = withContext(Dispatchers.IO) {
        runCatching {
          val disk = store.inspectConflictDisk(noteId, includeProtectedContent = unlockedNow) { true }
          val protected = (disk?.locked == true && !unlockedNow) || (localDoc.info.locked && !unlockedNow)
          ConflictDiffSummary(
            session = localStats,
            disk = disk,
            diskMissing = disk == null,
            contentProtected = protected,
          )
        }.getOrNull()
      }
      if (conflictPromptOpen && session === active) {
        val stillSafe = backgroundGeneration == bgBefore && (!localDoc.info.locked || (!relocked && noteId in unlockedNoteIds))
        conflictDiff = if (stillSafe) summary else null
        conflictDiffLoading = false
      }
    }
  }

  fun dismissConflictResolution() {
    conflictPromptOpen = false
    conflictDiffJob?.cancel()
    conflictDiffJob = null
    conflictDiff = null
    conflictDiffLoading = false
  }

  fun resolveConflictKeepBoth() {
    dismissConflictResolution()
    keepLocalCopy()
  }

  fun resolveConflictKeepLocal(authenticator: NoteAuthenticator? = null) {
    dismissConflictResolution()
    operation(R.string.qn_write_failed) {
      val active = session ?: return@operation
      val noteId = active.noteId
      editorDrafts.finishInput(active)
      val disk = withContext(Dispatchers.IO) { store.inspect(noteId) }
      if (session !== active || relocked) return@operation
      // Protected here, or by who has written it in the meantime: once it is saved the clipboard is emptied.
      if (activeLocked || disk.info.locked) putWordsBack(active)
      val local = active.localChanges() ?: return@operation
      // Una revisione protetta da un altro scrittore richiede conferma prima di sostituirla.
      val prompt = disk.info.locked && noteId !in unlockedNoteIds
      if (prompt && !authenticateLock(authenticator, R.string.qlock_prompt_open, disk.info.title, noteId)) return@operation
      if (session !== active || relocked || editorDrafts.marking(active) ||
        active.localChanges()?.document !== local.document) {
        message = context.getString(R.string.qn_wait)
        return@operation
      }
      val bgBefore = backgroundGeneration
      if (disk.info.locked) {
        reading.protect(setOf(noteId), emptySet())
        listeningPlaces.protect(setOf(noteId), emptySet())
      }
      var replaced = disk.revision to disk.info.locked
      var mine = local
      // After the first write there is no going back: what was drawn or typed meanwhile is mine too, and follows it.
      while (true) {
        val (revision, locked) = replaced
        val written = withContext(Dispatchers.IO) {
          val info = mine.document.info
          store.save(mine.document.copy(revision = revision, info = info.copy(locked = info.locked || locked)), mine.files)
        }
        replaced = written.revision to written.info.locked
        editorDrafts.finishInk(active)
        editorDrafts.finishInput(active)
        if (active.finishAfterCopy(mine)) break
        mine = active.localChanges() ?: run {
          message = context.getString(R.string.qn_wait)
          return@operation
        }
      }
      // HIGH-3 · Ri-valuta lo sblocco DOPO l'I/O: se `onAppBackground()` ha ribloccato nel frattempo, non resuscita mai `unlockedNoteIds`.
      val stillUnlocked = !relocked && (prompt || noteId in unlockedNoteIds) && backgroundGeneration == bgBefore
      player.stop()
      clearReference()
      if (prompt) {
        revokeClipboard(noteId)
        closingLocked = true
      }
      leaveEditor(active, written = false)
      if (stillUnlocked) access = access.grant(noteId)
      refresh()
      openWithinOperation(noteId, authenticator, quietly = true)
    }
  }

  fun resolveConflictUseDisk(authenticator: NoteAuthenticator? = null) {
    dismissConflictResolution()
    operation(R.string.qn_write_failed) {
      val active = session ?: return@operation
      val id = active.noteId
      val bgBefore = backgroundGeneration
      if (editorDrafts.marking(active)) {
        message = context.getString(R.string.qn_wait)
        return@operation
      }
      editorDrafts.finishInput(active)
      val local = active.localChanges()
      var saved: NotebookDocument? = null
      if (local != null) {
        // What is thrown away is what was written. A lesson which has just been recorded has no other copy (Lotto DB): it enters the note of the disk
        // when that one is waiting for it, or a note of its own.
        // Only the label of the note is read (D54); and if it has gone away, or is of a newer app, nobody there is waiting.
        val there = if (local.voices.isEmpty()) null else withContext(Dispatchers.IO) {
          runCatching { store.inspect(id).info.locked to store.waitingPart(id) }.getOrNull()
        }
        val waiting = there?.second?.takeIf { it in local.voices }
        saved = keepVoices(local, local.voices - setOfNotNull(waiting) - keptApart, locked = there?.first == true)
        // A lesson takes a while to be copied, and the sheet is still there: what has been begun on it in the meantime was not thrown away by anybody.
        if (!active.finishEditorAfterCopy(local, leave = setOfNotNull(waiting))) {
          if (saved != null) refresh()
          message = context.getString(R.string.qn_wait)
          return@operation
        }
      } else {
        if (!active.finishEditorIfSaved(active.state.value.document.revision)) {
          message = context.getString(R.string.qn_wait)
          return@operation
        }
      }
      val stillUnlocked = !relocked && id in unlockedNoteIds && backgroundGeneration == bgBefore
      player.stop()
      clearReference()
      leaveEditor(active, written = false)
      if (stillUnlocked) access = access.grant(id)
      refresh()
      val failure = runCatching { openWithinOperation(id, authenticator, quietly = true) }.exceptionOrNull()
      if (failure is CancellationException || failure != null && saved == null) throw failure
      // D54 · Its title is the one of the note: protected, it is not said to whoever is there now.
      saved?.let { message = if (it.info.locked) context.getString(R.string.qlottodb_voice_apart_locked) else context.getString(R.string.qlottodb_voice_apart, it.info.title) }
      if (session?.noteId == id && session?.state?.value?.document?.draft != null) whenReady(::recoverRecording)
    }
  }

  /**
   * The recordings of [parts], which are in no file, in a note of their own beside the one which was open. The parts keep their names: if the app ends right after,
   * the drafts are recognised, and do not come in a second time.
   */
  private suspend fun keepVoices(local: LocalChanges, parts: Set<String>, locked: Boolean): NotebookDocument? {
    val voices = local.document.recordings.mapNotNull { recording ->
      val alone = recording.parts.filter { it.id in parts }.ifEmpty { return@mapNotNull null }
      recording.copy(id = newId(), parts = alone, bookmarks = recording.bookmarks.filter { it.audio.partId in parts }, versions = emptyList(), currentVersion = null, deferred = emptyList())
    }.ifEmpty { return null }
    val label = local.document.info.title.ifBlank { context.getString(R.string.note_untitled) }.take(2000).trimEnd { it.isHighSurrogate() }
    val info = local.document.info
    val note = NotebookDocument(info = NoteInfo(title = context.getString(R.string.qlottodb_voice_title, label), folderId = info.folderId, locked = info.locked || locked),
      pages = listOf(NotePage(paper = local.document.pages.first().paper)), recordings = voices)
    val needed = note.assets().mapTo(hashSetOf()) { it.sha256 }
    return try {
      withContext(Dispatchers.IO) { store.save(note, local.files.filterKeys { it in needed }) }.also { keptApart += parts }
    } catch (error: java.io.IOException) {
      throw if (error.isNoSpace()) NoRecordingSpace() else error
    }
  }

  /** The parts which [keepVoices] has put in a note already: something written in the meantime can make it be asked again. */
  private val keptApart = hashSetOf<String>()

  // Q9c + Lotto F · Backup locale cifrato via SAF con permesso persistibile e selettore generazioni.
  fun requestBackupFolderPicker() {
    if (busy) {
      message = context.getString(R.string.qn_wait)
      return
    }
    val persisted = device.backupTreeUri?.let { raw -> runCatching { Uri.parse(raw) }.getOrNull() }
    if (persisted != null && hasPersistedTreeGrant(persisted)) {
      backupCatalog = null
      selectedBackupGenerationId = null
      activeBackupTreeUri = persisted
      return
    }
    if (persisted != null) device.clearBackupTree()
    pendingBackupFolderPicker = true
  }

  private fun hasPersistedTreeGrant(uri: Uri): Boolean = runCatching {
    context.contentResolver.persistedUriPermissions.any { perm ->
      perm.uri == uri && perm.isReadPermission && perm.isWritePermission
    }
  }.getOrDefault(false)

  fun consumeBackupFolderPicker(): Boolean {
    if (!pendingBackupFolderPicker) return false
    pendingBackupFolderPicker = false
    return true
  }

  fun onBackupFolderPicked(treeUri: Uri?) {
    if (treeUri == null) {
      activeBackupTreeUri = null
      backupCatalog = null
      selectedBackupGenerationId = null
      return
    }
    val previous = device.backupTreeUri?.let { raw -> runCatching { Uri.parse(raw) }.getOrNull() }
    if (previous != null && previous != treeUri) {
      runCatching {
        context.contentResolver.releasePersistableUriPermission(
          previous,
          Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
        )
      }
    }
    runCatching {
      context.contentResolver.takePersistableUriPermission(
        treeUri,
        Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
      )
    }
    val label = runCatching { DocumentFile.fromTreeUri(context, treeUri)?.name }.getOrNull()
      ?: treeUri.lastPathSegment
    device.rememberBackupTree(treeUri.toString(), label)
    backupCatalog = null
    selectedBackupGenerationId = null
    activeBackupTreeUri = treeUri
  }

  fun changeBackupFolder() {
    if (busy) {
      message = context.getString(R.string.qn_wait)
      return
    }
    dismissLocalBackupSheet()
    pendingBackupFolderPicker = true
  }

  fun forgetBackupFolder() {
    val persisted = device.backupTreeUri?.let { raw -> runCatching { Uri.parse(raw) }.getOrNull() }
    if (persisted != null) {
      runCatching {
        context.contentResolver.releasePersistableUriPermission(
          persisted,
          Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION,
        )
      }
    }
    device.clearBackupTree()
    dismissLocalBackupSheet()
  }

  fun selectBackupGeneration(id: UUID) {
    selectedBackupGenerationId = id
  }

  fun loadBackupGenerations(passphrase: CharArray) {
    val treeUri = activeBackupTreeUri
    if (treeUri == null) {
      passphrase.fill('\u0000')
      return
    }
    if (busy) {
      passphrase.fill('\u0000')
      message = context.getString(R.string.qn_wait)
      return
    }
    if (passphrase.size < 6) {
      passphrase.fill('\u0000')
      message = context.getString(R.string.qlottob_backup_passphrase_short)
      return
    }
    operation(R.string.qlottob_backup_failed) {
      try {
        val loaded = withContext(Dispatchers.IO) {
          LocalBackupManager.listGenerationsTree(context, treeUri, passphrase) { ensureActive() }
        }
        if (activeBackupTreeUri == treeUri) {
          backupCatalog = loaded
          selectedBackupGenerationId = selectedBackupGenerationId
            ?.takeIf { id -> loaded.versions.any { it.id == id } }
            ?: loaded.versions.firstOrNull()?.id
        }
      } finally {
        passphrase.fill('\u0000')
      }
    }
  }

  fun dismissLocalBackupSheet() {
    activeBackupTreeUri = null
    backupCatalog = null
    selectedBackupGenerationId = null
  }

  fun executeLocalBackup(
    action: LocalBackupAction,
    passphrase: CharArray,
    authenticator: NoteAuthenticator,
  ) {
    val treeUri = activeBackupTreeUri
    val chosenGenerationId = selectedBackupGenerationId
    // When one was chosen the others are not looked at again.
    val copies = if (chosenGenerationId == null) 0 else backupCatalog?.versions?.size ?: 0
    activeBackupTreeUri = null
    backupCatalog = null
    selectedBackupGenerationId = null
    if (treeUri == null) {
      passphrase.fill('\u0000')
      return
    }
    if (busy) {
      passphrase.fill('\u0000')
      message = context.getString(R.string.qn_wait)
      return
    }
    if (passphrase.size < 6) {
      passphrase.fill('\u0000')
      message = context.getString(R.string.qlottob_backup_passphrase_short)
      return
    }
    operation(R.string.qlottob_backup_failed) {
      try {
        if (session?.state?.value?.document?.draft != null) {
          message = recordingBlock()
          return@operation
        }
        if (session?.flush() == false) {
          message = context.getString(R.string.qn_failed)
          return@operation
        }
        val formatter = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT)
        when (action) {
          LocalBackupAction.CREATE -> {
            val folders = context.notebookFolders()
            val version = withContext(Dispatchers.IO) {
              LocalBackupManager.captureToTree(context, treeUri, store, folders, passphrase, device.unfinishedBackups) { ensureActive() }
            }
            device.recordBackupCreated(formatter.format(java.util.Date(version.createdAt)), version.createdAt)
            val waiting = store.notesWithWaitingInk().let { ids -> catalog.notes.filter { it.id in ids } }
            message = context.resources.getQuantityString(R.plurals.qlottobi_backup_created, version.notes, version.notes) +
              (if (waiting.isEmpty()) "" else "\n\n" + context.resources.getQuantityString(R.plurals.qlottoce_backup_ink, waiting.size, waiting.size,
                waitingNames(waiting))) +
              (if (version.waiting == 0) "" else "\n\n" + context.resources.getQuantityString(R.plurals.qlottocu_backup_waiting, version.waiting, version.waiting))
          }
          LocalBackupAction.VERIFY -> {
            val result = withContext(Dispatchers.IO) {
              LocalBackupManager.verifyTree(context, treeUri, passphrase, generationId = chosenGenerationId) { ensureActive() }
            }
            device.recordBackupSeen(formatter.format(java.util.Date(result.latest.createdAt)), result.latest.createdAt)
            message = context.getString(
              R.string.qlottob_backup_verified,
              result.latest.notes,
              result.latest.lockedNotes,
              maxOf(copies, result.catalog.versions.size),
            )
          }
          LocalBackupAction.RESTORE -> {
            val notesBegun = AtomicBoolean(false)
            var restoreCompleted = false
            val arrived = java.util.concurrent.ConcurrentLinkedQueue<String>()
            val restored = try {
              LocalBackupManager.restoreFromTree(
                context,
                treeUri,
                store,
                passphrase,
                generationId = chosenGenerationId,
                beforeNotes = { folders ->
                  notesBegun.set(true)
                  runBlocking { applyRestoredBackupFolders(folders) }
                },
                onArrival = arrived::add,
              ) { _ ->
                authenticating = true
                try {
                  val outcome = authenticator.authenticate(
                    context.getString(R.string.qlottob_backup_title),
                    context.getString(R.string.qlottob_backup_auth_required),
                  )
                  outcome == NoteAuthOutcome.SUCCESS
                } finally {
                  authenticating = false
                }
              }.also { restoreCompleted = true }
            } catch (_: SecurityException) {
              message = context.getString(R.string.qlottob_backup_auth_required)
              return@operation
            } finally {
              if (!restoreCompleted && notesBegun.get()) {
                withContext(NonCancellable) {
                  refresh()
                  // A folder which is in the trash here would hide what has just come back into it, also when the rest has not come.
                  reviveFolders(arrived.toList())
                  access = access.stopped()
                  syncSearchIndexAsync()
                  refresh()
                }
              }
            }
            applyRestoredBackupFolders(restored.folders)
            refresh()
            reviveFolders(arrived.toList())
            access = access.stopped()
            syncSearchIndexAsync()
            refresh()
            device.recordBackupSeen(formatter.format(java.util.Date(restored.version.createdAt)), restored.version.createdAt)
            message = context.resources.getQuantityString(
              R.plurals.qlottobi_backup_restored, restored.restoredNotes, restored.restoredNotes)
          }
        }
      } catch (waiting: RecordingToRecover) {
        val note = waiting.info
        message = if (note.locked) context.getString(R.string.qn_record_backup_locked)
          else context.getString(R.string.qn_record_backup, note.title.ifBlank { context.getString(R.string.note_untitled) })
      } catch (full: BackupNeedsSpace) {
        message = context.getString(R.string.qlottocp_backup_space, android.text.format.Formatter.formatShortFileSize(context, full.bytes))
      } catch (error: Exception) {
        if (error is CancellationException || !error.isNoSpace()) throw error
        message = context.getString(if (action == LocalBackupAction.RESTORE) R.string.qlottocp_backup_full else R.string.qlottocp_backup_no_room)
      } finally {
        passphrase.fill('\u0000')
      }
    }
  }

  private fun waitingNames(notes: List<NoteInfo>): String {
    fun counted(text: Int, count: Int) = if (count == 0) null else context.resources.getQuantityString(text, count, count)
    val named = notes.filter { !it.locked && it.trashedAt == null }
    return (named.take(5).map { "«${it.title.ifBlank { context.getString(R.string.note_untitled) }}»" } + listOfNotNull(
      counted(R.plurals.qlottoce_ink_more, (named.size - 5).coerceAtLeast(0)),
      counted(R.plurals.qlottoce_ink_locked, notes.count { it.locked && it.trashedAt == null }),
      counted(R.plurals.qlottoce_ink_trashed, notes.count { it.trashedAt != null }))).joinToString(", ")
  }

  private suspend fun applyRestoredBackupFolders(folders: LibraryPreferences) {
    if (folders.folders.isNotEmpty() || folders.papers.isNotEmpty() ||
      folders.spacings.isNotEmpty() || folders.tints.isNotEmpty() ||
      folders.templates.isNotEmpty() || folders.sorts.isNotEmpty() ||
      folders.sortReversed.isNotEmpty() || folders.pinnedFirst
    ) {
      updateFolders { existing ->
        LocalBackupManager.mergeLibraryPreferencesSafely(existing, folders)
      }
    }
  }

  /** [written]: what is in the editor is what is on the disk. In a conflict it can be thrown away, or go into another note. */
  private fun leaveEditor(active: NotebookSession, written: Boolean = true) {
    if (ownPlaces != null) clearReference()
    editorDrafts.retireInput(active)
    separateInk = null
    chosenBefore = null
    passing = null
    InkClipboard.leave(active.noteId)
    dismissConflictResolution()
    voiceEdits = VoiceEditing(::editorInput)
    editorDrafts.clear()
    editorPlace.clearObjects()
    editorPlace = EditorPlace()
    bornBlank = null
    flushSearchIndexNowAsync()
    reading.save(active.noteId, active.state.value.page.id, active.state.value.document.info.locked)
    if (written) listeningPlaces.settle(active.state.value.document)
    listeningPlaces.flush()
    pageObserver?.cancel()
    pageObserver = null
    saved.remove<String>("page")
    saved.remove<String>("note")
    saved.remove<String>("autoTitleNote")
    saved.remove<Boolean>("openedUntitled")
    saved.remove<String>("openedFirstLine")
    saved.remove<Boolean>("titleEdited")
    val wasLocked = activeLocked || active.state.value.document.info.locked
    if (wasLocked) {
      TextTableRenderer.clearCache()
    }
    if (wasLocked) revokeClipboard(active.noteId)
    // From here on they are only in the clipboard: another note, or another app, can have taken them.
    editorDrafts.cutWords = null
    wordsAreBack = false
    closingLocked = closingLocked || wasLocked
    access = access.close(active.noteId)
    pendingSearchJump = null
    if (scanTarget is ScanTarget.IntoOpenNote) {
      scanTarget = null
      pendingScanChoice = null
      clearScanCachesAsync()
    }
    closing = active
    session = null
  }

  fun settled() {
    closing = null
    closingLocked = false
    closingUnsupported = null
    if (session == null) fullScreen = false
  }

  fun cover(id: String, cover: Cover?) = operation(R.string.qn_write_failed) {
    val locked = withContext(Dispatchers.IO) {
      val old = loadVisible(id)
      if (old.info.locked) true else {
        store.save(old.copy(info = old.info.copy(cover = cover, updatedAt = System.currentTimeMillis())))
        false
      }
    }
    if (locked) {
      message = context.getString(R.string.qlock_action_blocked)
      return@operation
    }
    refresh()
  }

  fun paper(paper: Paper) {
    val active = session ?: return
    val current = active.state.value
    active.edit(current.page.copy(paper = paper).withPaperTemplate(PaperTemplate.STANDARD))
    viewModelScope.launch {
      if (!rememberNotebookPaper(context, current.document.info.folderId, paper, device.defaultPaper)) {
        message = context.getString(R.string.qn_write_failed)
      }
    }
  }

  /** N2a · Il passo delle righe della pagina aperta, ricordato per la cartella come la carta. */
  fun spacing(spacing: Int) {
    val active = session ?: return
    val current = active.state.value
    active.edit(current.page.withPaperSpacing(spacing))
    viewModelScope.launch {
      try {
        context.libraryPreferences.updateData { it.withSpacing(current.document.info.folderId, spacing, device.defaultSpacing) }
      } catch (_: java.io.IOException) {
        message = context.getString(R.string.qn_write_failed)
      }
    }
  }

  /** N6b + Lotto E · Tinta di sfondo carta della pagina aperta (ricordata anche per cartella). */
  fun paperTint(tint: PaperTint) {
    val active = session ?: return
    val current = active.state.value
    if (current.page.pdf != null) return
    active.edit(current.page.withPaperTint(tint))
    viewModelScope.launch {
      try {
        context.libraryPreferences.updateData { prefs ->
          val folderId = current.document.info.folderId
          if (folderId == NoteInfo.ROOT || folderId in prefs.folders) prefs.withTint(folderId, tint) else prefs
        }
      } catch (_: java.io.IOException) {
        message = context.getString(R.string.qn_write_failed)
      }
    }
  }

  /** Lotto 4 + Lotto E · Modello speciale di carta della pagina aperta (ricordato anche per cartella). */
  fun paperTemplate(template: PaperTemplate) {
    val active = session ?: return
    val current = active.state.value
    if (current.page.pdf != null) return
    active.edit(current.page.withPaperTemplate(template))
    viewModelScope.launch {
      try {
        context.libraryPreferences.updateData { prefs ->
          val folderId = current.document.info.folderId
          if (folderId == NoteInfo.ROOT || folderId in prefs.folders) prefs.withTemplate(folderId, template) else prefs
        }
      } catch (_: java.io.IOException) {
        message = context.getString(R.string.qn_write_failed)
      }
    }
  }

  fun chooseMany(uris: List<Uri>) {
    val selected = uris.distinct()
    if (selected.isEmpty()) return
    if (selected.size == 1) {
      choose(selected.single())
      return
    }
    if (selected.size > MAX_IMPORTED) {
      message = context.getString(R.string.qlottobt_too_many)
      return
    }
    val folder = importFolder
    whenReady {
      // As for a single file: meanwhile something else was opened, and it stays.
      if (session != null || batch != null || preview != null) return@whenReady
      operation(R.string.qn_import_failed) { importMany(selected, folder) }
    }
  }

  /** Lotto CL · A folder of the device with all that is inside of it. The folders are made when the notes are confirmed, and only the ones they need. */
  fun chooseFolder(tree: Uri?) {
    if (tree == null) return
    val folder = importFolder
    whenReady {
      if (session != null || batch != null || preview != null) return@whenReady
      operation(R.string.qn_import_failed) {
        var found: FoundFiles? = null
        try {
          noticed(1) {
            // The other app can never answer: «Annulla» does not wait for it.
            detached {
              val task = currentCoroutineContext()
              found = context.contentResolver.filesIn(tree) { task.ensureActive() }
            }
          }
        } catch (large: FolderTooLarge) {
          message = if (large.files) context.getString(R.string.qlottocl_folder_large, MAX_IMPORTED) else context.getString(R.string.qlottocl_folder_many)
          return@operation
        }
        val files = requireNotNull(found)
        if (files.files.isEmpty()) {
          message = context.getString(if (files.closed.isEmpty()) R.string.qlottocl_folder_empty else R.string.qlottocl_folder_unread)
          return@operation
        }
        val folders = context.notebookFolders()
        folders.requireFolder(folder)
        if (folders.inTrash(folder)) throw UnclassifiedFolder()
        val plan = folders.planFolders(folder, files.files.map { it.path })
        val names = plan.destinations.distinct().associateWith { plan.label(it, folders, NoteInfo.ROOT).joinToString(" › ") }
        importMany(files.files.map { it.uri }, folder, plan, names, files.others, files.closed)
      }
    }
  }

  /** The picker and the other apps share this road. [enter] makes room for the result, or turns it down. */
  private suspend fun importMany(
    selected: List<Uri>, folder: String, plan: FolderPlan? = null, names: Map<String, String> = emptyMap(), others: Int = 0,
    closed: List<ImportFailure> = emptyList(), enter: suspend () -> Boolean = { true },
  ) {
    context.notebookFolders().requireFolder(folder)
    var result: BatchReview? = null
    preparing = currentCoroutineContext()[Job]
    try {
      detached {
        val ready = prepareBatch(context, store, folder, selected, plan = plan, names = names, others = others, closed = closed) { index ->
          withContext(Dispatchers.Main.immediate) { importProgress = index to selected.size }
        }
        if (isActive) result = ready else ready.pending.close()
      }
      if (!enter()) return
      batch = result
      result = null
    } finally {
      preparing = null
      importProgress = null
      result?.let { withContext(NonCancellable + Dispatchers.IO) { it.pending.close() } }
    }
  }

  /** Another app can be slow or never answer, and a file can be heavy. After a moment its progress is shown, with «Annulla». */
  private suspend fun noticed(count: Int, block: suspend () -> Unit) = coroutineScope {
    preparing = coroutineContext[Job]
    val notice = launch {
      delay(SLOW_SHARE_MS)
      if (importProgress == null) importProgress = 1 to count
    }
    try {
      block()
    } finally {
      notice.cancel()
      preparing = null
      importProgress = null
    }
  }

  fun stopPreparing() {
    preparing?.cancel()
  }

  fun cancelBatch() {
    val pending = batch ?: return
    batch = null
    CoroutineScope(Dispatchers.IO).launch { pending.pending.close() }
  }

  /** Null when a note cannot be read now: its folder would look empty. */
  private fun foldersInUse(): Set<String>? = store.catalog().takeIf { it.unreadable == 0 }?.notes?.mapTo(hashSetOf()) { it.folderId }

  fun confirmBatch(transcribe: Boolean, route: TranscriptionPreferences? = transcriptionRoute) = operation(R.string.qn_import_failed) {
    val review = batch ?: return@operation
    val used = review.notes.mapTo(hashSetOf()) { it.folderId }
    val plan = review.folders
    if (plan == null) context.notebookFolders().let { folders -> used.forEach(folders::requireFolder) }
    check(review.revisions.isNotEmpty())
    if (transcribe && (route == null || route != transcriptionRoute)) throw ChangedTranscriptionRoute()
    check(!transcribe || review.hasAudio)
    val arriving = ArrivingFolders(context)
    var made = emptyMap<String, LibraryFolder>()
    var entered = false
    try {
      if (plan != null) {
        val library = context.notebookFolders()
        made = library.withFolders(plan, used).folders - library.folders.keys
        withContext(Dispatchers.IO) { arriving.begin(made) }
        context.libraryPreferences.updateData { it.withFolders(plan, used) }
      }
      withContext(Dispatchers.IO) {
        val task = currentCoroutineContext()
        try {
          review.pending.commit(review.revisions, transcribe, route) { task.ensureActive() }
          entered = true
        } finally {
          // La pubblicazione in blocco può precedere un errore e notifica solo gli ID.
          runCatching { WaveformCache.forget(review.lockedAudioDigests) }
        }
      }
    } finally {
      // The ones which were made for notes which are not there: an uncertain end can have left some of them in.
      if (made.isNotEmpty()) withContext(NonCancellable + Dispatchers.IO) {
        // When it cannot be known now, the next start looks again.
        if (entered) arriving.done(made.keys) else runCatching { arriving.sweep(::foldersInUse) }
      }
    }
    batch = null
    refresh()
  }

  fun choose(uri: Uri?) = whenReady {
    if (uri == null || session != null || preview != null || batch != null || oldLibrary != null) return@whenReady
    operation(R.string.qn_import_failed) { noticed(1) { importOne(uri, importFolder) } }
  }

  /** It was already in the library when «Annulla» came: there it has to be seen, or it would be imported again. */
  private fun showImported() {
    viewModelScope.launch {
      try {
        refresh()
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        // The next read of the library shows it.
      }
    }
  }

  /** As [importMany], for a single file. */
  private suspend fun importOne(uri: Uri, folder: String, enter: suspend () -> Boolean = { true }) {
    context.notebookFolders().requireFolder(folder)
    val reviewVoice = canTranscribe
    var prepared: ImportPreview? = null
    var old: Pair<OldLibraryImport, OldLibraryReview>? = null
    try {
      detached {
        if (OldLibraryImport.recognizes(context, uri)) {
          val opened = OldLibraryImport.open(context, store, NotebookMedia(context, store), uri) { files.receive(uri, it, 256L shl 30) }
          try {
            val review = opened.review { ensureActive() }
            ensureActive()
            old = opened to review
          } finally {
            if (old == null) opened.close()
          }
          return@detached
        }
        val ready = files.prepare(uri, folder, reviewVoice)
        if (isActive) prepared = ready else {
          ready.directory.deleteRecursively()
          if (ready.published) showImported()
        }
      }
      if (old != null) {
        if (enter()) {
          oldLibrary = old
          old = null
        }
        return
      }
      val incoming = requireNotNull(prepared)
      if (incoming.published) try {
        refresh()
      } catch (cancelled: CancellationException) {
        showImported()
        throw cancelled
      }
      if (!enter()) return
      if (incoming.published) {
        incoming.documents.singleOrNull()?.let(::activate)
      } else {
        preview = incoming
        prepared = null
      }
    } finally {
      prepared?.let { withContext(NonCancellable + Dispatchers.IO) { it.directory.deleteRecursively() } }
      old?.let { withContext(NonCancellable + Dispatchers.IO) { it.first.close() } }
    }
  }

  /** From the settings: whatever was open gives its place. */
  fun chooseOldLibrary(uri: Uri?) = whenReady {
    if (uri == null || preview != null || batch != null || oldLibrary != null) return@whenReady
    operation(R.string.qn_import_failed) { noticed(1) { importOne(uri, NoteInfo.ROOT, ::makeRoom) } }
  }

  fun closeOldLibrary() {
    val open = oldLibrary ?: return
    oldLibrary = null
    CoroutineScope(Dispatchers.IO).launch { open.first.close() }
  }

  fun closeOldLibraryResult() { oldLibraryResult = null }

  /** Lotto CU · A note at a time. «Annulla», and also the end of the app, leave here the ones which have come. */
  fun bringOldLibrary(audio: Boolean, gone: Boolean = false) {
    if (busy) return
    val open = oldLibrary ?: return
    oldLibrary = null
    operation(R.string.qlottocu_failed) {
      preparing = currentCoroutineContext()[Job]
      bringing = true
      var result: OldLibraryResult? = null
      try {
        withContext(Dispatchers.IO) {
          result = open.first.bring(audio, gone) { index, count -> withContext(Dispatchers.Main.immediate) { importProgress = index to count } }
        }
      } finally {
        preparing = null
        importProgress = null
        bringing = false
        withContext(NonCancellable + Dispatchers.IO) { open.first.close() }
        if (result == null) showImported()
      }
      refresh()
      oldLibraryResult = result
    }
  }

  fun canCompareSamsung(selected: ImportPreview): Boolean = !selected.samsungCheckFailed &&
    selected.samsung != null && catalog.notes.any {
      it.id !in catalog.unsupported && DocumentKind.isSupported(it.kind) &&
        it.folderId == selected.folder && it.trashedAt == null && !it.locked && it.conversion != null &&
        it.id !in catalog.recordingDrafts
    }

  private fun clearComparison() {
    samsungReview = null
    samsungUpdate = null
    samsungTargets = emptyList()
  }

  fun leaveComparison() {
    if (!busy) clearComparison()
  }

  fun compareSamsung(selected: ImportPreview, targetId: String? = null) {
    if (busy || selected !== preview || !canCompareSamsung(selected)) return
    val input = selected.samsung ?: return
    val target = targetId?.let { id -> samsungTargets.singleOrNull { it.info.id == id } ?: return }
    operation(R.string.qn_samsung_mismatch) {
      preparing = currentCoroutineContext()[Job]
      comparing = true
      try {
        val folders = context.notebookFolders()
        folders.requireFolder(selected.folder)
        val task = currentCoroutineContext()
        val permitted = { info: NoteInfo -> !info.locked && info.folderId == selected.folder && folders.classified(info.folderId) }
        val options = if (target == null) withContext(Dispatchers.IO) {
          store.samsungTargets(selected.folder, { task.ensureActive() }, permitted)
        } else samsungTargets
        val update = if (target == null) null else withContext(Dispatchers.IO) {
          target.compare(input, { task.ensureActive() }, { it.withFlowingText(context) }, permitted) ?: throw StaleRevision()
        }
        if (selected !== preview) return@operation
        context.notebookFolders().requireFolder(selected.folder)
        val candidates = options.map { it.info }
        samsungTargets = options
        samsungUpdate = update
        samsungReview = if (update == null) SamsungReview(candidates) else with(update.changes) {
          SamsungReview(candidates, update.target.info, source, local, conflicts, changedPages, update.canCombine)
        }
      } catch (failure: Exception) {
        clearComparison()
        throw failure
      } finally {
        comparing = false
        preparing = null
      }
    }
  }

  fun createUpdatedSamsung(review: SamsungReview) {
    if (busy || samsungReview !== review || !review.canCombine) return
    val selection = preview ?: return
    val update = samsungUpdate ?: return
    operation(R.string.qn_samsung_mismatch) {
      try {
        val folders = context.notebookFolders()
        folders.requireFolder(selection.folder)
        val task = currentCoroutineContext()
        val created = withContext(Dispatchers.IO) {
          update.stage({ task.ensureActive() }) {
            !it.locked && it.folderId == selection.folder && folders.classified(it.folderId)
          }.use { context.publishSamsung(it) }
        }
        cancelImport()
        refresh()
        context.notebookFolders().requireFolder(created.info.folderId)
        activate(created)
      } finally {
        clearComparison()
      }
    }
  }

  fun cancelImport() {
    val pending = preview ?: return
    clearComparison()
    preview = null
    CoroutineScope(Dispatchers.IO).launch { pending.directory.deleteRecursively() }
  }

  fun confirmImport(transcribe: Boolean = false, route: TranscriptionPreferences? = transcriptionRoute) =
    operation(R.string.qn_import_failed) {
    if (samsungReview != null) return@operation
    val pending = preview ?: return@operation
    context.notebookFolders().requireFolder(pending.folder)
    if (transcribe && (route == null || route != transcriptionRoute)) throw ChangedTranscriptionRoute()
    check(!transcribe || pending.documents.any { it.recordings.any { voice -> voice.canTranscribe } })
    val created = try {
      withContext(Dispatchers.IO) { files.confirm(pending, transcribe, route) }
    } finally {
      // They can be there even if something went wrong after, and then nobody says so.
      for (note in pending.documents) if (note.info.locked) WaveformCache.forget(note.audioDigests())
    }
    cancelImport()
    refresh()
    created.singleOrNull()?.let(::activate)
  }

  private suspend fun reviewOrders(ids: List<String>): TranscriptionReview = withContext(Dispatchers.IO) {
    val folders = context.notebookFolders()
    val task = currentCoroutineContext()
    store.reviewTranscription(ids, { task.ensureActive() }) {
      folders.requireFolder(it.folderId)
      if (it.locked) throw LockedNoteActionBlocked()
      true
    }
  }

  private suspend fun submitOrders(review: TranscriptionReview, action: BatchAction): TranscriptionReview =
    withContext(Dispatchers.IO) {
      val folders = context.notebookFolders()
      val task = currentCoroutineContext()
      store.applyTranscription(review, action) {
        task.ensureActive()
        folders.requireFolder(it.folderId)
        if (it.locked) throw LockedNoteActionBlocked()
        true
      }
    }

  fun reviewTranscription(ids: List<String>) = operation(R.string.qn_transcription_failed) {
    if (ids.isEmpty() || !canTranscribe) return@operation
    if (ids.size > 1000) {
      message = context.getString(R.string.qn_orders_limit)
      return@operation
    }
    val selected = ids.toList()
    try {
      val active = session
      if (active != null && !active.flush()) throw ChangedTranscriptionReview()
      val review = reviewOrders(selected)
      if (active != null && !review.matchesEditor(active.noteId, active.state.value.document.revision)) {
        throw ChangedTranscriptionReview()
      }
      transcriptionReview = review
    } catch (failure: Exception) {
      transcriptionReview = null
      throw failure
    }
  }

  fun dismissTranscription() {
    if (!busy) transcriptionReview = null
  }

  fun confirmTranscription(review: TranscriptionReview, action: BatchAction) {
    if (busy || transcriptionReview !== review) return
    operation(R.string.qn_transcription_failed) {
      try {
        val active = session
        if (active != null && (!active.flush() || !review.matchesEditor(active.noteId, active.state.value.document.revision))) {
          throw ChangedTranscriptionReview()
        }
        transcriptionReview = submitOrders(review, action)
        transcriptionQueueVersion++
        computerWork.look()
      } catch (failure: Exception) {
        transcriptionReview = null
        throw failure
      }
    }
  }

  fun transcribeAll() {
    val active = session ?: return
    reviewTranscription(listOf(active.noteId))
  }

  fun insertImage(uri: Uri?) = whenReady {
    val point = saved.remove<DoubleArray>("imagePoint")
    val pageId = saved.remove<String>("imagePage")
    val noteId = saved.remove<String>("imageNote")
    uri ?: return@whenReady
    whenUncovered {
      operation(R.string.qn_photo_failed) {
        val active = requireNotNull(session)
        val state = active.state.value
        check(state.document.info.id == noteId)
        val index = state.document.pages.indexOfFirst { it.id == pageId }
        require(index >= 0)
        active.showPage(index)
        val page = state.document.pages[index]
        val center = if (point?.size == 2) SheetPoint(point[0], point[1])
          else SheetPoint(page.width / 2.0, page.height / 2.0)
        placePhoto(active, page, center, IncomingPhoto(uri))
      }
    }
  }

  fun receivePhoto(pageId: String, center: SheetPoint, incoming: IncomingPhoto): Boolean {
    val active = session ?: return false
    val state = active.state.value
    val index = state.document.pages.indexOfFirst { it.id == pageId }
    if (busy || relocked || !viewModelScope.isActive || index < 0 || incoming.paste && index != state.index ||
      aria.state.value != null || !incoming.destinationAvailable()) return false
    // Dropped on another of the pages in view: it is the page it falls on, not the one written last.
    active.showPage(index)
    val page = active.state.value.page
    operation(R.string.qn_photo_failed) { placePhoto(active, page, center, incoming) }
    return true
  }

  private suspend fun placePhoto(
    active: NotebookSession,
    page: NotePage,
    center: SheetPoint,
    incoming: IncomingPhoto,
  ) {
    val generation = backgroundGeneration
    fun stillAvailable(): Boolean {
      if (session === active && !relocked && generation == backgroundGeneration &&
        incoming.destinationAvailable() && (!incoming.paste || active.state.value.page.id == page.id)) return true
      message = context.getString(R.string.qn_photo_retry)
      return false
    }
    var pending: File? = null
    try {
      val source = incoming.use {
        withContext(Dispatchers.IO) {
          val copy = File.createTempFile("qn-image-", ".tmp", context.cacheDir)
          pending = copy
          files.receive(incoming.uri, copy, 96L shl 20)
          copy
        }
      }
      val image = media.placeImage(source, page, center)
      if (!stillAvailable()) return
      val cursor = incoming.cursor
      if (cursor == null) {
        check(active.addImage(page.id, image, source) { source.delete() })
      } else {
        val offset = requireNotNull(cursor.resolve(page.text.value))
        val paginated = active.state.value.document.paginated
        val centered = withContext(Dispatchers.Default) { page.fitTextPhoto(context, image, offset, paginated) }
        if (!stillAvailable()) return
        if (!active.addTextPhoto(page.id, centered, source, cursor) { source.delete() }) {
          message = context.getString(R.string.qn_photo_retry)
          return
        }
      }
      pending = null
      if (!active.flush()) message = context.getString(R.string.qn_failed)
    } finally {
      pending?.let { withContext(NonCancellable + Dispatchers.IO) { it.delete() } }
    }
  }

  fun preparePrint() = operation(R.string.qn_print_failed) {
    if (printPreview != null) return@operation
    val active = session ?: return@operation
    if (active.state.value.document.draft != null) {
      message = recordingBlock()
      return@operation
    }
    if (!active.flush()) {
      message = context.getString(R.string.qn_failed)
      return@operation
    }
    val note = active.state.value.document
    if (note.info.locked) throw LockedNoteActionBlocked()
    context.notebookFolders().requireFolder(note.info.folderId)
    val file = withContext(Dispatchers.IO) { File.createTempFile("qn-print-", ".pdf", context.cacheDir) }
    try {
      withContext(Dispatchers.IO) { (printWriter ?: files::printFile)(note, file) }
      val title = files.fileName(note.info, NotebookFormat.PDF)
      val prepared = PrintPreview(file, title, note.info.id, note.revision)
      if (!prepared.accepts(session)) throw StaleRevision()
      printPreview = prepared
    } finally {
      if (printPreview?.file != file) file.delete()
    }
  }

  internal suspend fun canPrint(preview: PrintPreview): Boolean = try {
    context.noteRevisions(store, listOf(preview.id), ::isExportAuthorized)[preview.id] == preview.revision
  } catch (cancelled: CancellationException) {
    throw cancelled
  } catch (_: Exception) {
    false
  }

  fun printFinished(preview: PrintPreview, failure: Int? = null) {
    if (printPreview !== preview) return
    printPreview = null
    if (failure != null) message = context.getString(failure)
    viewModelScope.launch(Dispatchers.IO) { preview.file.delete() }
  }

  // H7 / D54 · Verifica solo il blocco D54 (`store.revisions` applica poi `UnsupportedDocument` dopo `allowed`).
  private fun isExportAuthorized(info: NoteInfo): Boolean = !info.locked

  fun startExport(ids: List<String>) = operation(R.string.qn_export_failed) {
    if (session?.state?.value?.document?.draft != null) {
      message = recordingBlock()
    } else if (session?.flush() == false) {
      message = context.getString(R.string.qn_failed)
    } else {
      // H7 · Controllo autorevole su disco (mai sul solo catalogo in memoria) contro export di note bloccate.
      try {
        context.noteRevisions(store, ids, ::isExportAuthorized)
      } catch (denied: SecurityException) {
        if (denied is UnclassifiedFolder) throw denied
        throw LockedNoteActionBlocked()
      }
      savingIds = ids
      exportFormat = NotebookFormat.PDF
      exportSeparate = ids.size > 1
      exportPageBreaks = emptyMap()
      verifiedBreaks = emptyMap()
      exportOversizedPolicy = OversizedPolicy.SPLIT
      refreshExportPreflight(ids, exportFormat)
    }
  }

  fun dismissExport() {
    verifiedBreaks = emptyMap()
    exportPreflightGen++
    exportPreflightJob?.cancel()
    exportPreflightJob = null
    exportPreflight = null
    exportPreflightError = null
    exportPreflightLoading = false
    savingIds = null
  }

  fun selectExportFormat(format: NotebookFormat) {
    exportFormat = format
    val ids = savingIds ?: return
    // For an assistant it is always one file: going back, the choice is the one of before.
    if (ids.size > 1 && !format.choosesSeparate && format != NotebookFormat.ASSISTANT) exportSeparate = format.separate(ids.size, true)
    refreshExportPreflight(ids, format)
  }

  fun selectExportSeparate(separate: Boolean) {
    exportSeparate = separate
    val ids = savingIds ?: return
    refreshExportPreflight(ids, exportFormat)
  }

  fun selectExportOversizedPolicy(policy: OversizedPolicy) {
    exportOversizedPolicy = policy
    val ids = savingIds ?: return
    refreshExportPreflight(ids, exportFormat)
  }

  fun updateExportBreaks(pageKey: String, breaks: List<Float>) {
    exportPageBreaks = exportPageBreaks + (pageKey to breaks)
    val ids = savingIds ?: return
    refreshExportPreflight(ids, exportFormat)
  }

  fun resetExportBreaks(pageKey: String) {
    exportPageBreaks = exportPageBreaks - pageKey
    val ids = savingIds ?: return
    refreshExportPreflight(ids, exportFormat)
  }

  private fun refreshExportPreflight(ids: List<String>, format: NotebookFormat) {
    val gen = ++exportPreflightGen
    exportPreflightJob?.cancel()
    exportPreflight = null
    exportPreflightError = null
    exportPreflightLoading = true
    val breaksSnapshot = exportPageBreaks
    val policySnapshot = exportOversizedPolicy
    val separateSnapshot = exportSeparate
    exportPreflightJob = viewModelScope.launch {
      try {
        val computed = withContext(Dispatchers.IO) {
          ExportPreflightAnalyzer.analyze(
            context, store, media, ids, format, breaksSnapshot, policySnapshot, separateSnapshot,
          )
        }
        if (gen != exportPreflightGen) return@launch
        exportPreflightLoading = false
        exportPreflight = computed
        if (format == NotebookFormat.PDF) verifiedBreaks = breaksSnapshot
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (error: LockedNoteActionBlocked) {
        if (gen != exportPreflightGen) return@launch
        exportPreflightLoading = false
        exportPreflight = null
        savingIds = null
        message = context.getString(R.string.qlock_action_blocked)
      } catch (error: Exception) {
        if (gen != exportPreflightGen) return@launch
        // An extra cut can exceed the limit of a joined PDF even if this sheet
        // alone fits. Recheck the last accepted cuts against the current files.
        if (error is PrintPageLimit && format == NotebookFormat.PDF && breaksSnapshot != verifiedBreaks) {
          exportPageBreaks = verifiedBreaks
          message = context.getString(R.string.qap_keep_cuts)
          refreshExportPreflight(ids, format)
          return@launch
        }
        exportPreflightLoading = false
        exportPreflight = null
        exportPreflightError = error.message?.takeIf { it.isNotBlank() }
          ?: context.getString(R.string.qn_export_failed)
      }
    }
  }

  fun orderExport(order: List<String>) {
    val selected = requireNotNull(savingIds)
    require(order.size == selected.size && order.toSet() == selected.toSet())
    savingIds = order.toList()
    refreshExportPreflight(savingIds!!, exportFormat)
  }

  /** Lotto CV · Straight to the app of the assistant, without looking for a place on the device first. */
  fun shareForAssistant() = forAssistant(R.string.qn6_share_failed) { ids, stillAllowed ->
    val title = catalog.notes.singleOrNull { it.id == ids.singleOrNull() }?.title.orEmpty().ifBlank { context.getString(R.string.qlottocv_title) }
    val prepared = share.prepareAssistant(title) { files.assistant.write(ids, it) }
    var published = false
    try {
      stillAllowed()
      publishShare(prepared)
      published = true
    } finally {
      if (!published) withContext(NonCancellable + Dispatchers.IO) { prepared.delete() }
    }
  }

  /** Only the words, for whoever cannot attach a file. */
  fun copyForAssistant() = forAssistant(R.string.qn_export_failed) { ids, stillAllowed ->
    // What goes from an app to another has a limit, which is of all that is going at that moment.
    val text = withContext(Dispatchers.IO) { files.assistant.text(ids, MAX_COPIED) }
    stillAllowed()
    val copied = text != null && try {
      context.getSystemService(android.content.ClipboardManager::class.java).setPrimaryClip(android.content.ClipData.newPlainText(context.getString(R.string.qlottocv_title), text))
      true
    } catch (refused: RuntimeException) {
      if (generateSequence<Throwable>(refused) { it.cause }.take(8).none { it is android.os.TransactionTooLargeException }) throw refused
      false
    }
    message = context.getString(if (copied) R.string.qlottocv_copied else R.string.qlottocv_copy_long)
  }

  /** [block] has the notes, and what says that in the meantime none of them was changed, protected or thrown away. */
  private fun forAssistant(failure: Int, block: suspend (List<String>, suspend () -> Unit) -> Unit) {
    val ids = savingIds ?: return
    if (busy) return
    dismissExport()
    operation(failure) {
      if (session?.state?.value?.document?.draft != null) {
        message = recordingBlock()
        return@operation
      }
      val open = session
      check(open?.flush() != false)
      suspend fun revisions() = try {
        context.noteRevisions(store, ids, ::isExportAuthorized)
      } catch (denied: SecurityException) {
        if (denied is UnclassifiedFolder) throw denied
        throw LockedNoteActionBlocked()
      }
      val selected = revisions()
      block(ids) {
        if (open != null && (session !== open || activeLocked || relocked)) throw LockedNoteActionBlocked()
        if (revisions() != selected) throw StaleRevision()
      }
    }
  }

  /** The name to offer for the file, or null if this export has already gone: two quick taps are one. */
  fun prepareExport(format: NotebookFormat, separate: Boolean): String? {
    val ids = savingIds ?: return null
    saved["export"] = ArrayList(ids)
    saved["separate"] = separate
    saved["format"] = format.name
    if (format == NotebookFormat.PDF) pendingPrint.prepare(exportPageBreaks, exportOversizedPolicy)
    else pendingPrint.clear()
    verifiedBreaks = emptyMap()
    exportPreflightGen++
    exportPreflightJob?.cancel()
    exportPreflightJob = null
    exportPreflight = null
    exportPreflightError = null
    exportPreflightLoading = false
    savingIds = null
    val info = if (ids.size != 1) null else session?.state?.value?.document?.info?.takeIf { it.id == ids.first() }
      ?: catalog.notes.firstOrNull { it.id == ids.first() } ?: NoteInfo(id = ids.first())
    return files.fileName(info, format)
  }

  fun write(uri: Uri?) = whenReady {
    val ids = saved.remove<ArrayList<String>>("export") ?: return@whenReady
    val separate = saved.remove<Boolean>("separate") ?: false
    val name = saved.remove<String>("format")
    val print = pendingPrint.take()
    val format = NotebookFormat.entries.firstOrNull { it.name == name } ?: return@whenReady
    uri ?: return@whenReady
    if (print == null) {
      retryDelivery = ids
      message = context.getString(R.string.qap_review_after_restart)
      return@whenReady
    }
    operation(R.string.qn_export_failed) {
      check(session?.flush() != false)
      // H7 · Ricontrolla su disco anche al rientro da SAF o dopo morte processo: mai esportare note bloccate senza sblocco.
      try {
        context.noteRevisions(store, ids, ::isExportAuthorized)
      } catch (denied: SecurityException) {
        if (denied is UnclassifiedFolder) throw denied
        throw LockedNoteActionBlocked()
      }
      val result = try {
        withContext(Dispatchers.IO) {
          files.export(ExportRequest(ids, separate, format, print.breaks, print.policy), uri)
        }
      } catch (error: Exception) {
        retryDelivery = ids
        throw error
      }
      if (result.failures.isEmpty()) {
        message = context.getString(R.string.qn_exported)
      } else {
        retryDelivery = result.failures.keys.toList()
        val names = catalog.notes.associateBy { it.id }
        message = buildString {
          append(context.getString(R.string.qn_exported_some, result.completed, ids.size))
          for ((id, reason) in result.failures.entries.take(5)) {
            val name = names[id]?.title?.take(64)?.ifBlank { null } ?: context.getString(R.string.note_untitled)
            append("\n\n").append(name).append(" · ").append(context.getString(reason))
          }
          if (result.failures.size > 5) append("\n").append(context.getString(R.string.qn_more_files, result.failures.size - 5))
        }
      }
    }
  }

  fun dismissMessage() {
    if (said != null) said = null else loss = null
    pdfRetry = null
    retryDelivery = null
  }

  fun tryDeliveryAgain() {
    val retry = retryDelivery ?: return
    dismissMessage()
    startExport(retry)
  }

  // ── N6 · Fotocamera e scanner documenti (`engine-scan`) ────────────────────────────────────────────────

  /** While a lesson is recorded only pictures can enter: a PDF is a note of its own, and this one would have to close. */
  fun scansOnlyPhotos(): Boolean = scanTarget is ScanTarget.IntoOpenNote && session?.state?.value?.document?.draft != null

  /** The blackboard, in the middle of a lesson too: the camera is a page of this window, and the recording goes on. */
  fun takePhoto(center: SheetPoint) = startScanInEditor(center, photo = true)

  fun startScanInEditor(center: SheetPoint) = startScanInEditor(center, photo = false)

  private fun startScanInEditor(center: SheetPoint, photo: Boolean) {
    if (busy) {
      message = context.getString(R.string.qn_wait)
      return
    }
    val active = session ?: return
    val state = active.state.value
    if (state.save == SaveState.CONFLICT) {
      message = context.getString(R.string.qn_failed)
      return
    }
    scanTarget = ScanTarget.IntoOpenNote(active.noteId, state.page.id, center, photo)
  }

  fun startScanInFolder(folderId: String) {
    if (busy) {
      message = context.getString(R.string.qn_wait)
      return
    }
    if (session != null) return
    scanTarget = ScanTarget.NewNoteInFolder(folderId)
  }

  fun offerScanChoice(result: FluidScanResult?) {
    if (!busy) pendingScanChoice = result
  }

  fun dismissScan() {
    if (!busy) {
      pendingScanChoice = null
      scanTarget = null
    }
  }

  private fun clearScanCachesAsync() {
    val cache = context.cacheDir
    CoroutineScope(Dispatchers.IO).launch {
      deleteShareTree(File(cache, FLUID_SCAN_DIR))
      deleteShareTree(File(cache, SCAN_STAGING_DIR))
    }
  }

  fun applyScanResult(
    result: FluidScanResult,
    format: QuadernoScanFormat,
    onClearScanner: () -> Unit = {},
  ) {
    val target = scanTarget ?: return
    pendingScanChoice = null
    operation(R.string.qn6_scan_failed) {
      val scanTitle = result.title.trim().take(200).ifBlank { context.getString(R.string.qn6_scan_document) }
      try {
        when (target) {
          is ScanTarget.IntoOpenNote -> when (format) {
            QuadernoScanFormat.PHOTOS -> placeInNote(target) { copies ->
              withContext(NonCancellable + Dispatchers.IO) { copies += stageScanImages(result) }
              // H2 · Libera subito i file sorgente di `engine-scan` una volta copiati in staging privato.
              onClearScanner()
              withContext(NonCancellable + Dispatchers.IO) { deleteShareTree(File(context.cacheDir, FLUID_SCAN_DIR)) }
            }
            QuadernoScanFormat.PDF -> {
              val active = session ?: return@operation
              check(active.noteId == target.noteId && active.state.value.document.draft == null)
              val folder = active.state.value.document.info.folderId
              context.notebookFolders().requireFolder(folder)
              if (!active.flush()) {
                message = context.getString(R.string.qn_failed)
                return@operation
              }
              val beforeRevision = active.state.value.document.revision
              val pdfCopy = withContext(Dispatchers.IO) {
                stageScanPdf(result) ?: throw IllegalStateException("PDF di scansione assente")
              }
              onClearScanner()
              withContext(NonCancellable + Dispatchers.IO) { deleteShareTree(File(context.cacheDir, FLUID_SCAN_DIR)) }
              val imported = try {
                withContext(Dispatchers.IO) {
                  val fresh = media.pdfNote(pdfCopy, scanTitle, folder)
                  context.notebookFolders().requireFolder(folder)
                  ensureActive()
                  store.save(fresh, mapOf(fresh.assets().single().sha256 to pdfCopy))
                }
              } finally {
                withContext(NonCancellable + Dispatchers.IO) { pdfCopy.delete() }
              }
              refresh()
              if (session === active && active.finishEditorIfSaved(beforeRevision)) {
                player.stop()
                val path = previousNotes
                leaveEditor(active)
                activate(imported, returnTo = path + target.noteId)
              } else {
                addedPdf = imported.info.id
              }
            }
          }
          is ScanTarget.NewNoteInFolder -> when (format) {
            QuadernoScanFormat.PDF -> {
              check(session == null)
              context.notebookFolders().requireFolder(target.folderId)
              val pdfCopy = withContext(Dispatchers.IO) {
                stageScanPdf(result) ?: throw IllegalStateException("PDF di scansione assente")
              }
              onClearScanner()
              withContext(NonCancellable + Dispatchers.IO) { deleteShareTree(File(context.cacheDir, FLUID_SCAN_DIR)) }
              val imported = try {
                withContext(Dispatchers.IO) {
                  val fresh = media.pdfNote(pdfCopy, scanTitle, target.folderId)
                  context.notebookFolders().requireFolder(target.folderId)
                  ensureActive()
                  store.save(fresh, mapOf(fresh.assets().single().sha256 to pdfCopy))
                }
              } finally {
                withContext(NonCancellable + Dispatchers.IO) { pdfCopy.delete() }
              }
              refresh()
              activate(imported)
            }
            QuadernoScanFormat.PHOTOS -> {
              check(session == null)
              val folders = context.notebookFolders()
              folders.requireFolder(target.folderId)
              val paper = folders.paper(target.folderId, device.defaultPaper)
              val spacing = folders.spacing(target.folderId, device.defaultSpacing)
              val template = NotePage(paper = paper)
                .withPaperSpacing(spacing)
                .withPaperTint(folders.tint(target.folderId))
                .withPaperTemplate(folders.template(target.folderId))
              val copies = withContext(Dispatchers.IO) { stageScanImages(result) }
              if (copies.isEmpty()) throw IllegalStateException("Nessuna pagina scansionata")
              onClearScanner()
              withContext(NonCancellable + Dispatchers.IO) { deleteShareTree(File(context.cacheDir, FLUID_SCAN_DIR)) }
              val owned = hashSetOf<File>()
              try {
                val placed = withContext(Dispatchers.IO) {
                  stagePlacementsFrom(template, copies, SheetPoint(template.width / 2.0, 240.0), paginated = false)
                }
                val note = NotebookDocument(
                  info = NoteInfo(title = scanTitle, folderId = target.folderId),
                  pages = listOf(template),
                  paginated = false,
                )
                val savedDoc = withContext(Dispatchers.IO) { store.save(note) }
                activate(savedDoc)
                val active = requireNotNull(session)
                val targetPageId = active.state.value.page.id
                if (active.state.value.save != SaveState.CONFLICT &&
                  active.take(targetPageId, placed)) owned += copies
                if (owned.isEmpty()) throw IllegalStateException("Impossibile aggiungere le pagine scansionate")
                if (!active.flush()) message = context.getString(R.string.qn_failed)
                refresh()
              } finally {
                withContext(NonCancellable + Dispatchers.IO) {
                  copies.forEach { if (it !in owned) it.delete() }
                }
              }
            }
          }
        }
      } finally {
        onClearScanner()
        pendingScanChoice = null
        scanTarget = null
      }
    }
  }

  /**
   * The picture of the camera, owned from here on. If the voice is ending, or another change is being saved, it waits: a
   * blackboard does not come back.
   */
  fun photoTaken(shot: Bitmap) {
    val target = scanTarget as? ScanTarget.IntoOpenNote
    if (target?.photo != true) {
      shot.recycle()
      return
    }
    whenReady {
      if (scanTarget !== target) shot.recycle()
      else operation(R.string.qn_photo_failed) {
        try {
          placeInNote(target) { copies -> withContext(NonCancellable + Dispatchers.IO) { copies += writeShot(shot) } }
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (problem: Throwable) {
          if (message == null && problem is Exception) throw problem
          sayToo(R.string.qn_photo_failed)
        } finally {
          scanTarget = null
        }
      }
    }
  }

  private fun writeShot(shot: Bitmap): File = try {
    // What is left here by an app which was stopped halfway, the next start cleans.
    val copy = File.createTempFile("qn-camera-", ".tmp", File(context.cacheDir, SCAN_STAGING_DIR).apply { mkdirs() })
    try {
      copy.outputStream().use { check(shot.compress(Bitmap.CompressFormat.JPEG, 92, it)) }
      copy
    } catch (error: Throwable) {
      copy.delete()
      throw error
    }
  } finally {
    shot.recycle()
  }

  /** What the voice had to say in the meantime, and nobody has read yet, stays above it. */
  private fun sayToo(text: Int) { message = listOfNotNull(message, context.getString(text)).distinct().joinToString("\n") }

  /** The files which [stage] adds are deleted here if they do not enter the note, also when the window goes away in the meantime. */
  private suspend fun placeInNote(target: ScanTarget.IntoOpenNote, stage: suspend (MutableList<File>) -> Unit) {
    val active = session ?: return
    val state = active.state.value
    check(active.noteId == target.noteId && state.save != SaveState.CONFLICT)
    fun checkUnlocked() {
      val info = active.state.value.document.info
      if (info.locked && (relocked || info.id !in unlockedNoteIds)) throw LockedNoteActionBlocked()
    }
    checkUnlocked()
    val page = state.document.pages.firstOrNull { it.id == target.pageId } ?: state.page
    val paginated = state.document.paginated
    val copies = mutableListOf<File>()
    val owned = hashSetOf<File>()
    try {
      stage(copies)
      if (copies.isEmpty()) throw IllegalStateException("Nessuna pagina scansionata")
      checkUnlocked()
      val placed = withContext(Dispatchers.IO) { stagePlacementsFrom(page, copies, target.center, paginated) }
      checkUnlocked()
      if (session !== active || active.state.value.save == SaveState.CONFLICT) {
        message = context.getString(R.string.qn_failed)
        return
      }
      val pageIndex = active.state.value.document.pages.indexOfFirst { it.id == page.id }
      if (pageIndex >= 0) active.showPage(pageIndex)
      // M8 · One change: the continuous sheet grows with them, and one Undo takes them all away.
      if (active.take(page.id, placed)) owned += copies
      if (owned.isEmpty()) throw IllegalStateException("Impossibile aggiungere le pagine scansionate")
      if (!active.flush()) sayToo(R.string.qn_failed)
      refresh()
    } finally {
      withContext(NonCancellable + Dispatchers.IO) { copies.forEach { if (it !in owned) it.delete() } }
    }
  }

  private suspend fun stageScanImages(result: FluidScanResult): List<File> {
    val stagingDir = File(context.cacheDir, SCAN_STAGING_DIR).apply { mkdirs() }
    val out = mutableListOf<File>()
    var remaining = MAX_SHARE_TOTAL_BYTES
    try {
      if (result.imageFiles.isNotEmpty()) {
        require(result.imageFiles.size <= MAX_SHARED_FILES) { "Troppe pagine scansionate" }
        for (src in result.imageFiles) {
          currentCoroutineContext().ensureActive()
          val len = src.length()
          require(src.isFile && len in 1L..MAX_SHARE_IMAGE_BYTES) { "Immagine scansionata non valida" }
          if (len > remaining) throw NoImportSpace()
          val copy = File.createTempFile("qn-scan-img-", ".tmp", stagingDir)
          try {
            src.inputStream().use { input -> copy.outputStream().use { input.copyTo(it) } }
            NotebookImages.inspect(copy)
            remaining -= copy.length()
            out += copy
          } catch (error: Throwable) {
            copy.delete()
            throw error
          }
        }
      } else {
        require(result.images.size <= MAX_SHARED_FILES) { "Troppe pagine scansionate" }
        for (uri in result.images) {
          currentCoroutineContext().ensureActive()
          val cap = minOf(MAX_SHARE_IMAGE_BYTES, remaining)
          if (cap <= 0L) throw NoImportSpace()
          val copy = File.createTempFile("qn-scan-img-", ".tmp", stagingDir)
          try {
            files.receive(uri, copy, cap)
            NotebookImages.inspect(copy)
            remaining -= copy.length()
            out += copy
          } catch (error: Throwable) {
            copy.delete()
            throw error
          }
        }
      }
      return out
    } catch (error: Throwable) {
      out.forEach { it.delete() }
      throw error
    }
  }

  private suspend fun stageScanPdf(result: FluidScanResult): File? {
    val stagingDir = File(context.cacheDir, SCAN_STAGING_DIR).apply { mkdirs() }
    val direct = result.pdfFile?.takeIf { it.isFile && it.length() in 5L..MAX_SHARE_PDF_BYTES }
    val copy = File.createTempFile("qn-scan-pdf-", ".tmp", stagingDir)
    try {
      when {
        direct != null -> direct.inputStream().use { input -> copy.outputStream().use { input.copyTo(it) } }
        result.pdf != null -> files.receive(result.pdf!!, copy, MAX_SHARE_PDF_BYTES)
        else -> {
          copy.delete()
          return null
        }
      }
      if (!isPdfFile(copy)) {
        copy.delete()
        return null
      }
      return copy
    } catch (error: Throwable) {
      copy.delete()
      throw error
    }
  }

  /** One below the other. A continuous sheet grows with them; on a page where they do not fit each shows a strip of its own. */
  private suspend fun stagePlacementsFrom(
    page: NotePage,
    staged: List<File>,
    firstCenter: SheetPoint,
    paginated: Boolean,
  ): List<Pair<PageImage, File>> {
    val out = mutableListOf<Pair<PageImage, File>>()
    var workingPage = page
    var nextTop = 0.0
    var crowded = false
    for ((index, file) in staged.withIndex()) {
      val probe = media.placeImage(file, workingPage, firstCenter)
      val placed = if (index == 0) {
        val center = SheetPoint(
          firstCenter.x.coerceIn(60.0, (workingPage.width - 60.0).coerceAtLeast(60.0)),
          firstCenter.y.coerceIn(60.0, (workingPage.height - 60.0).coerceAtLeast(60.0)),
        )
        media.placeImage(file, workingPage, center)
      } else {
        val targetTop = nextTop.toFloat()
        val needed = targetTop + probe.height + 120f
        if (!paginated && needed > workingPage.height) {
          workingPage = workingPage.copy(height = needed.coerceAtMost(LONGEST_SHEET))
        }
        val clampedTop = if (paginated) {
          if (targetTop + probe.height > workingPage.height) crowded = true
          targetTop.coerceIn(0f, (workingPage.height - probe.height).coerceAtLeast(0f))
        } else targetTop
        probe.copy(left = (workingPage.width - probe.width) / 2f, top = clampedTop)
      }
      out += placed to file
      nextTop = (placed.top + placed.height + 40f).toDouble()
    }
    if (!paginated) {
      // The longest sheet there is ends here: they go up all together, still one below the other.
      val beyond = out.maxOfOrNull { (image, _) -> image.top + image.height - LONGEST_SHEET } ?: 0f
      return if (beyond <= 0f) out else out.map { (image, file) -> image.copy(top = (image.top - beyond).coerceAtLeast(0f)) to file }
    }
    if (!crowded) return out
    // Each one a little further down than the one before, as far as the tallest still fits.
    val lowest = out.minOf { (image, _) -> page.height - image.height }.coerceAtLeast(0f)
    val from = minOf(out.first().first.top, lowest / 2)
    val step = (lowest - from) / (out.size - 1)
    return out.mapIndexed { index, (image, file) -> image.copy(top = from + step * index) to file }
  }

  // ── N6 · Condivisione verso altre app (`ACTION_SEND`, sempre in chiaro, mai su note bloccate D54) ───────

  fun consumeShare(): PreparedShare? = pendingShare.also { pendingShare = null }

  private suspend fun requireShareableOnDisk(id: String) {
    try {
      context.noteRevisions(store, listOf(id), ::isExportAuthorized)
    } catch (denied: SecurityException) {
      if (denied is UnclassifiedFolder) throw denied
      throw LockedNoteActionBlocked()
    }
  }

  private fun publishShare(prepared: PreparedShare) {
    val old = pendingShare
    pendingShare = prepared
    if (old != null) CoroutineScope(Dispatchers.IO).launch { old.delete() }
  }

  fun shareActivePdf() = operation(R.string.qn6_share_failed) {
    val active = session ?: return@operation
    if (active.state.value.document.draft != null) {
      message = recordingBlock()
      return@operation
    }
    if (!active.flush()) {
      message = context.getString(R.string.qn_failed)
      return@operation
    }
    val note = active.state.value.document
    if (note.info.locked) throw LockedNoteActionBlocked()
    requireShareableOnDisk(note.info.id)
    val title = note.info.title.ifBlank { context.getString(R.string.note_untitled) }
    val prepared = share.preparePdf(note, title)
    if (session !== active || activeLocked || relocked) {
      withContext(NonCancellable + Dispatchers.IO) { prepared.delete() }
      throw LockedNoteActionBlocked()
    }
    publishShare(prepared)
  }

  fun shareActivePage(seen: RectF? = null) = operation(R.string.qn6_share_failed) {
    val active = session ?: return@operation
    if (active.state.value.document.draft != null) {
      message = recordingBlock()
      return@operation
    }
    if (!active.flush()) {
      message = context.getString(R.string.qn_failed)
      return@operation
    }
    val state = active.state.value
    val note = state.document
    if (note.info.locked) throw LockedNoteActionBlocked()
    requireShareableOnDisk(note.info.id)
    val title = note.info.title.ifBlank { context.getString(R.string.note_untitled) }
    val prepared = share.preparePageImage(note, state.index, title, seen)
    if (session !== active || activeLocked || relocked) {
      withContext(NonCancellable + Dispatchers.IO) { prepared.delete() }
      throw LockedNoteActionBlocked()
    }
    publishShare(prepared)
  }

  fun shareSelection(render: () -> Bitmap?): Boolean {
    if (busy) {
      message = context.getString(R.string.qn_wait)
      return false
    }
    val active = session ?: return false
    if (active.state.value.document.info.locked) {
      message = context.getString(R.string.qlock_action_blocked)
      return false
    }
    operation(R.string.qn6_share_failed) {
      val current = session ?: return@operation
      if (active !== current || activeLocked || relocked) throw LockedNoteActionBlocked()
      val note = current.state.value.document
      if (note.info.locked) throw LockedNoteActionBlocked()
      requireShareableOnDisk(note.info.id)
      val title = note.info.title.ifBlank { context.getString(R.string.note_untitled) }
      val prepared = share.prepareSelectionImage(note, title, render)
      if (session !== current || activeLocked || relocked) {
        withContext(NonCancellable + Dispatchers.IO) { prepared.delete() }
        throw LockedNoteActionBlocked()
      }
      publishShare(prepared)
    }
    return true
  }

  fun shareNotePdf(id: String) = operation(R.string.qn6_share_failed) {
    check(session == null)
    requireShareableOnDisk(id)
    val note = loadVisible(id)
    if (note.info.locked) throw LockedNoteActionBlocked()
    if (note.draft != null) {
      message = recordingBlock(note.draft)
      return@operation
    }
    val title = note.info.title.ifBlank { context.getString(R.string.note_untitled) }
    val prepared = share.preparePdf(note, title)
    publishShare(prepared)
  }

  /** Some pages of the open note, as a PDF of their own. */
  fun sharePages(ids: Set<String>) = operation(R.string.qn6_share_failed) {
    val active = session ?: return@operation
    if (active.state.value.document.draft != null) {
      message = recordingBlock()
      return@operation
    }
    if (!active.flush()) {
      message = context.getString(R.string.qn_failed)
      return@operation
    }
    val note = active.state.value.document
    if (note.info.locked) throw LockedNoteActionBlocked()
    requireShareableOnDisk(note.info.id)
    val chosen = note.pages.filter { it.id in ids }
    check(chosen.isNotEmpty() && chosen.size == ids.size)
    // What is missing on the other pages does not keep these here.
    val part = note.copy(pages = chosen, missingMedia = emptySet()).let { page ->
      val present = page.assets().mapTo(hashSetOf()) { it.sha256 }
      page.copy(missingMedia = note.missingMedia.filterTo(hashSetOf()) { it in present })
    }
    val prepared = share.preparePdf(part, pagesTitle(note, ids))
    if (session !== active || activeLocked || relocked) {
      withContext(NonCancellable + Dispatchers.IO) { prepared.delete() }
      throw LockedNoteActionBlocked()
    }
    publishShare(prepared)
  }

  /** «Fisica · pagine 2–4, 7». */
  private fun pagesTitle(note: NotebookDocument, ids: Set<String>): String {
    val numbers = note.pages.withIndex().filter { it.value.id in ids }.map { it.index + 1 }
    // Together they have to fit in a title, and in the name of a file.
    val title = note.info.title.ifBlank { context.getString(R.string.note_untitled) }.shortened(200)
    return context.resources.getQuantityString(R.plurals.qlottoby_pages_of, numbers.size, title, numberRanges(numbers).shortened(60))
  }

  /** More notes at once, a PDF each. One which cannot go stops all of them: nothing leaves by halves. */
  fun shareNotes(ids: List<String>) = operation(R.string.qn6_share_failed) {
    check(session == null)
    if (incompatibleSelection(ids)) return@operation
    require(ids.size in 1..MAX_SHARED_NOTES)
    val prepared = mutableListOf<PreparedShare>()
    var published = false
    try {
      for (id in ids) {
        requireShareableOnDisk(id)
        val note = loadVisible(id)
        if (note.info.locked) throw LockedNoteActionBlocked()
        if (note.draft != null) {
          message = waitingVoice(note.info)
          return@operation
        }
        prepared += share.preparePdf(note, note.info.title.ifBlank { context.getString(R.string.note_untitled) })
      }
      // Preparing them takes a while: one of them could have been protected or thrown away since.
      ids.forEach { requireShareableOnDisk(it) }
      val first = prepared.first()
      publishShare(first.copy(title = prepared.joinToString { it.title }.take(200), more = prepared.drop(1).map { it.file }))
      published = true
    } finally {
      if (!published) withContext(NonCancellable + Dispatchers.IO) { prepared.forEach { it.delete() } }
    }
  }

  /** More notes become a new one, in the order of [ids]. It is where the first one is. They stay, and so do their voices. */
  fun joinNotes(ids: List<String>) = operation(R.string.qlottobz_failed) {
    check(session == null)
    if (incompatibleSelection(ids)) return@operation
    require(ids.size in 2..MAX_JOINED_NOTES)
    recoverBeforeChanges(ids)
    val seen = catalog
    val notes = seen.notes.filter { it.id in ids && it.trashedAt == null }.sortedBy { ids.indexOf(it.id) }
    check(notes.size == ids.size)
    if (notes.any { it.locked }) throw LockedNoteActionBlocked()
    notes.firstOrNull { it.id in seen.recordingDrafts }?.let {
      message = waitingVoice(it)
      return@operation
    }
    val folders = context.notebookFolders()
    notes.forEach { folders.requireFolder(it.folderId) }
    val first = notes.first()
    val title = first.title.ifBlank { context.getString(R.string.note_untitled) }.shortened(200)
    val fresh = NoteInfo(id = newId(), folderId = first.folderId, tags = notes.flatMap { it.tags }.distinctBy(::canonicalTagKey).take(256).toSet(),
      title = context.resources.getQuantityString(R.plurals.qlottobz_title, notes.size - 1, title, notes.size - 1))
    val joined = try {
      withContext(Dispatchers.IO) {
        store.joinNotes(notes.map { it.id to seen.revisions.getValue(it.id) }, fresh) { !it.locked && folders.classified(it.folderId) }
      }
    } catch (_: UnconfirmedPublication) {
      refresh()
      message = context.getString(R.string.qlottobz_uncertain)
      return@operation
    }
    refresh()
    activate(joined)
  }

  // ── Pages from a note to another ─────────────────────────────────────────────────────────────────────────

  /** Where some pages have gone, to say it and to go there. */
  class SentPages(val count: Int, val title: String, val noteId: String, val moved: Boolean, val voice: Boolean = false)
  var sentPages by mutableStateOf<SentPages?>(null)
    private set
  fun forgetSentPages(sent: SentPages) { if (sentPages === sent) sentPages = null }

  private fun List<NoteInfo>.receivingPages() = filter { !it.locked && it.id !in catalog.recordingDrafts }
  suspend fun recentPageTargets(): List<NoteInfo> = recentNotes().receivingPages()
  suspend fun folderPageTargets(): List<NoteInfo> = folderNotes().receivingPages()
  suspend fun allPageTargets(): List<NoteInfo> = allNotes().receivingPages()

  /**
   * Copies pages of the open note at the end of [target], or into a new note of the same folder. With [move] they then leave this
   * one, as any other change: Undo brings them back here, and the copy stays where it went.
   */
  fun sendPages(ids: Set<String>, target: String?, move: Boolean) = operation(R.string.qlottoby_failed) {
    val active = session ?: return@operation
    if (active.state.value.document.draft != null) {
      message = recordingBlock()
      return@operation
    }
    if (!active.flush()) {
      message = context.getString(R.string.qn_failed)
      return@operation
    }
    val note = active.state.value.document
    if (note.info.locked || catalog.notes.any { it.id == target && it.locked }) throw LockedNoteActionBlocked()
    val chosen = note.pages.filter { it.id in ids }
    check(chosen.isNotEmpty() && chosen.size == ids.size && !(move && chosen.size == note.pages.size))
    val folders = context.notebookFolders()
    folders.requireFolder(note.info.folderId)
    if (target != null) recoverBeforeChanges(listOf(target))
    val fresh = if (target != null) null else NoteInfo(id = newId(), title = pagesTitle(note, ids), folderId = note.info.folderId)
    val saved = try {
      withContext(Dispatchers.IO) {
        // Moved, they take their voice with them: here it would stay without the page which leads to it.
        store.copyPages(note.info.id, note.revision, ids, target ?: fresh!!.id, fresh, voices = move) { info ->
          !info.locked && folders.classified(info.folderId) && !folders.inTrash(info.folderId)
        }
      }
    } catch (waiting: RecordingToRecover) {
      message = waitingVoice(waiting.info)
      return@operation
    } catch (_: UnconfirmedPublication) {
      // Perhaps they are there. Sent again without looking, they could be there twice: the note at the side has to tell the truth.
      refresh()
      if (target != null && referenceDoc?.info?.id == target) {
        // If it cannot be read either, the pages of before are not shown as those of now.
        val there = withContext(Dispatchers.IO) { runCatching { store.load(target) }.getOrNull() }?.takeIf { !it.info.locked }
        if (there != null) showReference(there) else clearReference()
      }
      message = context.getString(R.string.qlottoby_uncertain)
      return@operation
    }
    var left = false
    if (move && session === active && !editorDrafts.touched(active)) {
      // What was written on them in the meantime is only here, also the word which the keyboard still holds: then they stay.
      editorDrafts.finishInput(active)
      left = active.state.value.document.pages.filter { it.id in ids } == chosen && active.removePages(ids)
    }
    val kept = active.flush()
    refresh()
    if (referenceDoc?.info?.id == saved.info.id && !saved.info.locked) showReference(saved)
    sentPages = SentPages(chosen.size, saved.info.title.ifBlank { context.getString(R.string.note_untitled) }, saved.info.id, left && kept,
      voice = move && chosen.any { page -> page.text.anchors.isNotEmpty() || page.strokes.any { it.audio != null } })
    if (move && !left) message = context.getString(R.string.qlottoby_only_copied)
    else if (!kept) message = context.getString(R.string.qn_failed)
  }

  /** Lotto F (Q7) · Condivide una parte audio pulita (`WAV`/`M4A`, rispettando eventuali ritagli) via `FileProvider`. */
  fun shareRecordingAudio(recordingId: String, partId: String) = operation(R.string.qn6_share_failed) {
    val active = session ?: return@operation
    if (active.state.value.document.draft != null) {
      message = recordingBlock()
      return@operation
    }
    if (!active.flush()) {
      message = context.getString(R.string.qn_failed)
      return@operation
    }
    val note = active.state.value.document
    if (note.info.locked) throw LockedNoteActionBlocked()
    requireShareableOnDisk(note.info.id)
    val title = note.info.title.ifBlank { context.getString(R.string.note_untitled) }
    val prepared = share.prepareAudio(note, recordingId, partId, title)
    if (session !== active || activeLocked || relocked) {
      withContext(NonCancellable + Dispatchers.IO) { prepared.delete() }
      throw LockedNoteActionBlocked()
    }
    publishShare(prepared)
  }

  /** Lotto F (Q7) · Esporta/condivide la trascrizione in `.txt` o `.md` via `FileProvider` (bloccata su D54). */
  fun shareRecordingTranscript(
    recordingId: String,
    versionId: String?,
    format: TranscriptExportFormat,
  ) = operation(R.string.qn6_share_failed) {
    val active = session ?: return@operation
    if (active.state.value.document.draft != null) {
      message = recordingBlock()
      return@operation
    }
    if (!active.flush()) {
      message = context.getString(R.string.qn_failed)
      return@operation
    }
    val note = active.state.value.document
    if (note.info.locked) throw LockedNoteActionBlocked()
    requireShareableOnDisk(note.info.id)
    val title = note.info.title.ifBlank { context.getString(R.string.note_untitled) }
    val prepared = share.prepareTranscript(note, recordingId, versionId, format, title)
    if (session !== active || activeLocked || relocked) {
      withContext(NonCancellable + Dispatchers.IO) { prepared.delete() }
      throw LockedNoteActionBlocked()
    }
    publishShare(prepared)
  }

  /** Ogni fotogramma, compresa la prima stima, appartiene alla sessione e alla parte correnti. */
  suspend fun loadRecordingWaveform(
    part: RecordingPart, showDraft: ((WaveformDraft) -> Unit)? = null,
  ): List<Float> = waveformInForeground(part) { id, allowed ->
    val owner = session ?: return@waveformInForeground emptyList()
    val generation = foregroundGeneration.value
    coroutineScope {
      val progress: ((WaveformDraft) -> Unit)? = showDraft?.let { show ->
        { draft ->
          launch(Dispatchers.Main.immediate) {
            if (generation != null && foregroundGeneration.value == generation && canHear(owner, part)) show(draft)
          }
          Unit
        }
      }
      AudioWaveform.extract(context.cacheDir, store, id, part, onDraft = progress, cacheAllowed = allowed)
    }
  }

  private fun canHear(active: NotebookSession, part: RecordingPart): Boolean {
    val note = active.state.value.document
    return session === active && !relocked && (!note.info.locked || note.info.id in unlockedNoteIds) &&
      !part.needsReview && part.asset.sha256 !in note.missingMedia &&
      note.recordings.any { recording ->
        recording.parts.any { it.id == part.id && it.asset == part.asset && it.durationMs == part.durationMs && !it.needsReview }
      }
  }

  internal suspend fun waveformInForeground(
    part: RecordingPart, extract: suspend (String, () -> Boolean) -> List<Float>,
  ): List<Float> {
    val active = session ?: return emptyList()
    while (true) {
      val generation = foregroundGeneration.filterNotNull().first()
      if (!canHear(active, part)) return emptyList()
      // Finished behind another app it is good for when one comes back.
      val peaks = extract(active.noteId) { canHear(active, part) && !activeLocked && !active.state.value.document.info.locked }
      // Un risultato invalidato lascia il produttore sospeso sul segnaposto fino al rientro, anche per stop brevi.
      if (foregroundGeneration.value != generation) continue
      return if (canHear(active, part)) peaks else emptyList()
    }
  }

  /** Lotto F (Q7) · Stato in sola lettura delle registrazioni della nota nella coda trascrizione locale. */
  suspend fun recordingQueueStatuses(note: NotebookDocument): Map<String, LocalQueueBadge> {
    if (note.info.locked || note.info.trashedAt != null) return emptyMap()
    return withContext(Dispatchers.IO) {
      val waitingIds = note.recordings.filter { rec ->
        rec.parts.any { it.asset.sha256 in note.missingMedia }
      }.mapTo(hashSetOf()) { it.id }
      activeTranscriptions.pendingStatesForNote(note.info.id, waitingIds).mapValues { (_, st) ->
        when (st) {
          RecordingQueueState.QUEUED -> LocalQueueBadge.QUEUED
          RecordingQueueState.CHARGING -> LocalQueueBadge.CHARGING
          RecordingQueueState.WAITING_MEDIA -> LocalQueueBadge.WAITING_MEDIA
          RecordingQueueState.FAILED -> LocalQueueBadge.FAILED
        }
      }
    }
  }

  /** Lotto F (Pilastro 5) · Conteggio lapidi (`purged.jsonl`) in sola lettura per Diagnostica. */
  suspend fun readPurgedCount(): Int = withContext(Dispatchers.IO) {
    runCatching { store.purged().size }.getOrDefault(0)
  }

  /** Lotto F (Pilastro 5) · Compatta atomicamente le lapidi di eliminazione, restituendo `(prima, dopo)`. */
  suspend fun compactPurgedTombstones(): Pair<Int, Int> = withContext(Dispatchers.IO) {
    val before = store.purged().size
    val after = store.compactPurged()
    before to after
  }

  /** Lotto F (Pilastro 5) · Ricostruisce da zero l'indice ricerca locale (escludendo sempre D54 e cestino). */
  suspend fun rebuildSearchIndex(): SearchIndexRebuildResult {
    val (unsupportedIds, targetVersion) = withContext(Dispatchers.Main.immediate) {
      // Cancellation while awaiting the old reader must still make the next search rescan pending pages.
      syncedCatalogVersion = -1L
      val prevPdf = pdfSearch.cancel()
      val prevSync = indexSyncJob
      indexSyncJob = null
      try {
        prevSync?.cancelAndJoin()
        prevPdf?.join()
      } finally {
        syncedCatalogVersion = -1L
      }
      catalog.unsupported to catalogVersion
    }
    val started = System.nanoTime()
    return withContext(searchIndexDispatcher) {
      val prevFlush = searchFlushJob
      searchFlushJob = null
      prevFlush?.cancelAndJoin()
      // H2 · Segna l'indice non sincronizzato PRIMA di clear() così un'eventuale cancellazione a metà forza il re-sync.
      syncedCatalogVersion = -1L
      searchIndex.clear()
      val folders = context.notebookFolders()
      val allowedInfo: (NoteInfo) -> Boolean = { info ->
        DocumentKind.isSupported(info.kind) && info.id !in unsupportedIds &&
          info.trashedAt == null && !info.locked && info.id != access.protectedId && folders.classified(info.folderId) && !folders.inTrash(info.folderId)
      }
      val task = currentCoroutineContext()
      val report = searchIndex.sync(store, allowedInfo) { task.ensureActive() }
      searchIndex.flush()
      lastSyncUnreadable = report.unreadable
      syncedCatalogVersion = targetVersion
      pdfSearch.offer(report.pendingPdfPages)
      withContext(Dispatchers.Main.immediate) { searchRevision++ }
      val elapsedMs = ((System.nanoTime() - started) / 1_000_000L).coerceAtLeast(1L)
      SearchIndexRebuildResult(
        indexed = report.indexedCount,
        unreadable = report.unreadable,
        elapsedMs = elapsedMs,
      )
    }
  }

  /** Lotto F (Pilastro 5) · Esegue l'auto-verifica N7 + Q11 in sandbox isolata (`cacheDir`). */
  suspend fun runSelfCheck(): SelfCheckReport = QuadernoSelfCheck.run(context)
}

/** Un'eliminazione appena fatta e il modo di disfarla, finché la notifica è in scena. */
internal class UndoOffer(val title: String, val action: () -> Unit)

private const val MAX_PREVIOUS = 16
private const val MAX_RECENT = 12
/** The index is written whole. Closing the note or leaving the app writes it at once, and a start without it reads again what changed. */
private const val SEARCH_FLUSH_DEBOUNCE_MS = 20_000L
internal class LockedNoteActionBlocked : SecurityException("Locked note")
internal const val MAX_SHARED_FILES = 20
/** In letters. Android refuses more than a megabyte between two apps, and a letter can take two bytes. */
private const val MAX_COPIED = 300_000
/** [NotebookShare] keeps the last dozen of files. */
internal const val MAX_SHARED_NOTES = 10
internal const val MAX_JOINED_NOTES = 20
private const val MAX_SHARE_TARGETS = 30
private const val MAX_SHARE_IMAGE_BYTES = 96L shl 20
private const val MAX_SHARE_PDF_BYTES = 512L shl 20
private const val MAX_SHARE_TOTAL_BYTES = 512L shl 20
private const val SHARE_DIR = "incoming-share"
private const val LONGEST_SHEET = 10_000_000f
/** What is written down before another app is opened to answer. */
private val WAITS_OUTSIDE = listOf("pdfNote", "imageNote", "micNote", "micCreateFolder", "export")
private const val SLOW_SHARE_MS = 1_500L
private const val PEN_WAIT_MS = 50L
private const val RETRY_MS = 3_000L
private const val TRASH_UPKEEP_INTERVAL_MS = 24L * 60L * 60L * 1000L
private const val TRASH_WAIT_MS = 2_000L
private const val SCAN_STAGING_DIR = "quaderno-scan-staging"
private const val FLUID_SCAN_DIR = "fluid-scan"

/** H1 · Accetta solo URI `content://` esterni: rifiuta `file://`, `android.resource://`, prefissi `userId@` vuoti e authority di questa app. */
internal fun isAllowedShareUri(uri: Uri, ownPackageName: String): Boolean {
  if (uri.scheme != ContentResolver.SCHEME_CONTENT) return false
  val rawAuthority = uri.authority ?: return false
  val host = rawAuthority.substringAfterLast('@')
  if (host.isBlank()) return false
  if (ownPackageName.isNotBlank() && (host == ownPackageName || host.startsWith("$ownPackageName."))) {
    return false
  }
  return true
}

private fun isPdfFile(file: File): Boolean {
  if (!file.isFile || file.length() < 5) return false
  val head = ByteArray(5)
  file.inputStream().use { if (it.read(head) < 5) return false }
  return head[0] == '%'.code.toByte() && head[1] == 'P'.code.toByte() && head[2] == 'D'.code.toByte() &&
    head[3] == 'F'.code.toByte() && head[4] == '-'.code.toByte()
}

/** Everything but what is [kept]: a folder which holds some of it stays too. */
private fun deleteTree(file: File, kept: Set<File>) {
  if (file in kept || !file.exists() && !Files.isSymbolicLink(file.toPath())) return
  if (!Files.isSymbolicLink(file.toPath())) {
    file.listFiles()?.forEach { deleteTree(it, kept) }
  }
  file.delete()
}

/** At most [length] characters, with dots where it goes on, and never half of an emoji. */
internal fun String.shortened(length: Int): String {
  if (this.length <= length) return this
  val end = if (this[length - 2].isHighSurrogate()) length - 2 else length - 1
  return take(end).trimEnd() + "…"
}

/** 2, 3, 4, 7 are «2–4, 7». */
internal fun numberRanges(numbers: List<Int>): String {
  val parts = mutableListOf<IntRange>()
  for (number in numbers) {
    val last = parts.lastOrNull()
    if (last != null && number == last.last + 1) parts[parts.lastIndex] = last.first..number else parts += number..number
  }
  return parts.joinToString { if (it.first == it.last) "${it.first}" else if (it.last == it.first + 1) "${it.first}, ${it.last}" else "${it.first}–${it.last}" }
}
