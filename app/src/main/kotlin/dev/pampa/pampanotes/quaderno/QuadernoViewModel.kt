package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import dev.antigravity.fluidengine.viewer.FluidViewerException
import dev.antigravity.fluidengine.viewer.FluidViewerFailure
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.editing.SaveState
import dev.pampa.pampanotes.core.quaderno.word.FigureOutsidePage
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.legacy.IncompleteLegacyAudio
import dev.pampa.pampanotes.core.quaderno.legacy.IncompleteLegacyTranscript
import dev.pampa.pampanotes.core.quaderno.model.*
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
import dev.pampa.pampanotes.core.quaderno.storage.StaleRevision
import dev.pampa.pampanotes.quaderno.library.rememberNotebookPaper
import dev.pampa.pampanotes.quaderno.library.LibraryAction
import dev.pampa.pampanotes.quaderno.editor.VoiceEditing
import dev.pampa.pampanotes.quaderno.aria.AriaFocus
import dev.pampa.pampanotes.quaderno.aria.NotebookAria
import dev.pampa.pampanotes.quaderno.library.libraryPreferences
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.media.NotebookPdf
import dev.pampa.pampanotes.quaderno.media.IncomingPhoto
import dev.pampa.pampanotes.quaderno.capture.NotebookCapture
import dev.pampa.pampanotes.quaderno.capture.MicPhase
import dev.pampa.pampanotes.quaderno.playback.NotebookPlayer
import dev.pampa.pampanotes.quaderno.text.fitTextPhoto
import dev.pampa.pampanotes.quaderno.text.layoutFigures
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first

internal class QuadernoViewModel @JvmOverloads constructor(
  application: Application,
  private val saved: SavedStateHandle,
  private val printWriter: (suspend (NotebookDocument, File) -> Unit)? = null,
  private val transcriptions: NotebookTranscriptions? = null,
  openPdf: (suspend (android.content.Context, File) -> NotebookPdf)? = null,
) : AndroidViewModel(application) {
  val store = File(application.filesDir, "quaderno").let { location ->
    if (transcriptions == null) NotebookStore(location) else NotebookStore(location, transcriptions)
  }
  val media = if (openPdf == null) NotebookMedia(application, store) else NotebookMedia(application, store, openPdf)
  val reading = ReadingPositions(application.getSharedPreferences("quaderno.reading", Application.MODE_PRIVATE))
  val files = NotebookFiles(application, store, media)
  val player = NotebookPlayer(application, store)
  var voiceEdits by mutableStateOf(VoiceEditing(::editorInput))
    private set
  val aria = NotebookAria(viewModelScope, store) { ariaAccess() }
  private val recording = NotebookRecording(application, store)

  var catalog by mutableStateOf(NotebookCatalog(emptyList(), 0))
    private set
  var session by mutableStateOf<NotebookSession?>(null)
    private set
  var closing by mutableStateOf<NotebookSession?>(null)
    private set
  var busy by mutableStateOf(false)
    private set
  var message by mutableStateOf<String?>(null)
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
  private var preparing: Job? = null
  val transcriptionRoute get() = transcriptions?.route?.takeUnless { catalog.transcriptionUnavailable }
  val canTranscribe get() = transcriptionRoute != null
  var transcriptionReview by mutableStateOf<TranscriptionReview?>(null)
    private set
  var savingIds by mutableStateOf<List<String>?>(null)
  var printPreview by mutableStateOf<PrintPreview?>(null)
    private set
  var retryDelivery by mutableStateOf<List<String>?>(null)
    private set
  var importFolder: String
    get() = saved["folder"] ?: NoteInfo.ROOT
    set(value) { saved["folder"] = value }
  private val deferredActions = ArrayDeque<() -> Unit>()
  private var pageObserver: Job? = null

  fun expectImage(point: SheetPoint) {
    val current = session?.state?.value ?: return
    saved["imagePoint"] = doubleArrayOf(point.x, point.y)
    saved["imagePage"] = current.page.id
    saved["imageNote"] = current.document.info.id
  }

  private data class PdfRequest(val source: String, val folder: String, val revision: Long, val uri: Uri)
  private var pdfRetry: PdfRequest? = null
  val canRetryPdf get() = pdfRetry != null
  private var inputSequence = 0L
  var addedPdf by mutableStateOf<String?>(null)
    private set

  fun editorInput() { inputSequence++ }
  fun clearPdfNotice(id: String) { if (addedPdf == id) addedPdf = null }

  suspend fun expectPdf(): Boolean {
    val active = session ?: return false
    if (busy || saved.get<String>("pdfNote") != null) return false
    // The external picker can outlive our process. Do not leave unsaved edits behind.
    val before = inputSequence
    if (!active.flush()) {
      if (session === active && active.state.value.save == SaveState.FAILED) message = context.getString(R.string.qn_failed)
      return false
    }
    if (busy || session !== active || before != inputSequence || saved.get<String>("pdfNote") != null) return false
    saved["pdfNote"] = active.noteId
    saved["pdfFolder"] = active.state.value.document.info.folderId
    saved["pdfRevision"] = active.state.value.document.revision
    return true
  }

  fun addPdf(uri: Uri?) = whenReady {
    val noteId = saved.remove<String>("pdfNote") ?: return@whenReady
    val folder = saved.remove<String>("pdfFolder") ?: return@whenReady
    val revision = saved.remove<Long>("pdfRevision") ?: return@whenReady
    uri ?: return@whenReady
    importPdf(PdfRequest(noteId, folder, revision, uri))
  }

  fun retryPdf() {
    val request = pdfRetry ?: return
    dismissMessage()
    importPdf(request)
  }

  private fun importPdf(request: PdfRequest) {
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
        !active.finishIfSaved(sourceRevision)) {
        // Do not steal focus or interrupt a stroke with a modal dialog.
        addedPdf = imported.info.id
        return@operation
      }
      player.stop()
      leaveEditor(active)
      activate(imported)
    }
  }

  private fun whenReady(action: () -> Unit) {
    if (busy) deferredActions.addLast(action) else action()
  }

  private val context get() = getApplication<Application>()

  init {
    operation(R.string.qn_open_failed) {
      media.cleanAbandonedCopies()
      refresh()
      val folders = context.notebookFolders()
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
      val previous = saved.remove<String>("note")
      val previousPage = saved.remove<String>("page")
      val resume = recovery.active ?: previous
      if (resume != null) {
        activate(loadVisible(resume), previousPage.takeIf { previous == resume })
      }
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

  fun requestRecordingPermission() {
    editorInput()
    saved["micNote"] = session?.state?.value?.document?.info?.id
  }

  fun permissionResult(granted: Boolean) = whenReady {
    val id = saved.remove<String>("micNote") ?: return@whenReady
    val current = session ?: return@whenReady
    if (current.state.value.document.info.id != id) return@whenReady
    if (!granted) {
      message = context.getString(R.string.qn_permission_mic)
      return@whenReady
    }
    operation(R.string.qn_cannot_record) {
      player.stop()
      if (!recording.begin(current)) {
        message = context.getString(R.string.qn_cannot_record)
        if (current.state.value.document.draft != null) whenReady { recoverRecording() }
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
    aria.dismiss()
    printPreview?.file?.delete()
    val group = batch?.pending
    val single = preview?.directory
    if (group != null || single != null) CoroutineScope(Dispatchers.IO).launch {
      group?.close()
      single?.deleteRecursively()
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
          error is FigureOutsidePage -> R.string.qn_photo_overflow
          error is UnclassifiedFolder -> R.string.qlibrary_unclassified
          error is ImportAwaitingConfirmation -> R.string.qn_import_already_saved
          error is SamsungAlreadyImported -> if (group) R.string.qn_samsung_conflict else R.string.qn_samsung_known
          error is SamsungCheckUnavailable -> if (group) R.string.qn_samsung_retry else R.string.qn_source_unknown
          error is UnsupportedVoice -> R.string.qn_voice_unsupported
          error is ChangedTranscriptionReview -> R.string.qn_orders_changed
          error is ChangedTranscriptionRoute -> if (failure == R.string.qn_transcription_failed)
            R.string.qn_orders_changed else R.string.qn_import_route_changed
          error is IncompleteLegacyAudio -> R.string.qn_import_incomplete
          error is IncompleteLegacyTranscript -> R.string.qn_legacy_missing_transcript
          error is NoImportSpace -> R.string.qn_import_space
          error is UnavailableAudio -> R.string.qn_save_error_audio
          error is StaleRevision && failure == R.string.qn_samsung_mismatch -> failure
          error is StaleRevision -> R.string.qn_export_changed
          error is SecurityException && failure == R.string.qn_import_failed -> R.string.qn_import_secure
          else -> failure
        }
        message = context.getString(label)
      } finally {
        busy = false
        while (isActive && !busy && deferredActions.isNotEmpty()) deferredActions.removeFirst().invoke()
      }
    }
  }

  private suspend fun refresh() {
    catalog = withContext(Dispatchers.IO) { store.catalog() }
  }

  private suspend fun loadVisible(id: String): NotebookDocument {
    context.noteRevisions(store, listOf(id))
    val note = withContext(Dispatchers.IO) { store.load(id) }
    context.notebookFolders().requireFolder(note.info.folderId)
    if (note.info.trashedAt != null) throw UnclassifiedFolder()
    return note
  }

  private suspend fun ariaAccess(): (NoteInfo) -> Boolean {
    val library = context.libraryPreferences.data.first()
    return { info ->
      info.trashedAt == null && library.classified(info.folderId)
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
    if (aria.state.value?.results?.any { it.id == id } != true || busy) return
    aria.dismiss()
    if (session?.state?.value?.document?.info?.id == id) return
    if (session != null) close()
    whenReady {
      if (session != null) return@whenReady
      operation(R.string.qn_open_failed) {
        val note = withContext(Dispatchers.IO) { store.load(id) }
        check(ariaAccess()(note.info) && note.draft == null)
        activate(note)
      }
    }
  }

  private fun activate(document: NotebookDocument, restorePage: String? = null) {
    check(document.info.trashedAt == null && session == null)
    val active = NotebookSession(document, { page, paginated -> page.layoutFigures(context, paginated) }, store::save)
    val resume = restorePage?.takeIf { id -> document.pages.any { it.id == id } } ?: reading.lastPage(document)
    if (resume != null) active.showPage(document.pages.indexOfFirst { it.id == resume })
    session = active
    saved["note"] = document.info.id
    pageObserver?.cancel()
    pageObserver = viewModelScope.launch {
      active.state.collect { state ->
        if (saved.get<String>("page") != state.page.id) saved["page"] = state.page.id
      }
    }
  }

  fun create(folder: String, paper: Paper) = newNote(folder, paper, paginated = false)

  fun createPaged(folder: String, paper: Paper) = newNote(folder, paper, paginated = true)

  private fun newNote(folder: String, paper: Paper, paginated: Boolean) = operation(R.string.qn_write_failed) {
    context.notebookFolders().requireFolder(folder)
    val note = NotebookDocument(info = NoteInfo(folderId = folder), pages = listOf(NotePage(paper = paper)), paginated = paginated)
    activate(withContext(Dispatchers.IO) { store.save(note) })
  }

  suspend fun search(query: String): Set<String> = withContext(Dispatchers.IO) {
    val task = currentCoroutineContext()
    val folders = context.notebookFolders()
    store.searchAccessible(query, { folders.classified(it.folderId) }) { task.ensureActive() }
  }

  fun manage(ids: List<String>, action: LibraryAction) = whenReady { applyManagement(ids, action) }

  private fun applyManagement(ids: List<String>, action: LibraryAction) = operation(R.string.qn_write_failed) {
    check(session == null)
    val selected = ids.distinct()
    val folders = context.notebookFolders()
    if (action is LibraryAction.Move) folders.requireFolder(action.folderId)
    val failed = withContext(Dispatchers.IO) {
      var failures = 0
      for (id in selected) {
        ensureActive()
        try {
          val document = store.load(id)
          val info = document.info
          folders.requireFolder(info.folderId)
          check(document.draft == null && (info.trashedAt != null) == (action == LibraryAction.Restore))
          if (action == LibraryAction.Duplicate) {
            val label = info.title.ifBlank { context.getString(R.string.note_untitled) }.take(2000).trimEnd { it.isHighSurrogate() }
            store.duplicate(id, context.getString(R.string.qn_duplicate_title, label))
            continue
          }
          val changed = when (action) {
            is LibraryAction.Pin -> info.copy(pinned = action.enabled)
            is LibraryAction.Move -> info.copy(folderId = action.folderId)
            LibraryAction.Trash -> info.copy(trashedAt = System.currentTimeMillis())
            LibraryAction.Restore -> info.copy(trashedAt = null)
            LibraryAction.Duplicate -> error("Duplicate already handled")
          }
          if (info != changed) store.save(document.copy(info = changed))
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (_: Exception) {
          failures++
        }
      }
      failures
    }
    refresh()
    if (failed > 0) message = context.getString(R.string.qn_manage_failed, failed, selected.size)
  }

  fun open(id: String) = operation(R.string.qn_open_failed) {
    activate(loadVisible(id))
  }

  fun close() = operation(R.string.qn_write_failed) {
    val active = session ?: return@operation
    val draft = active.state.value.document.draft
    val mic = NotebookCapture.state.value
    if (draft != null && mic.partId == draft.partId) {
      message = context.getString(R.string.qn_record_block)
      return@operation
    }
    player.stop()
    do {
      if (!active.flush()) {
        message = context.getString(R.string.qn_failed)
        return@operation
      }
      val revision = active.state.value.document.revision
      refresh()
    } while (!active.finishIfSaved(revision, leaveDraft = draft != null))
    leaveEditor(active)
  }

  fun keepLocalCopy() = operation(R.string.qn_write_failed) {
    val active = session ?: return@operation
    val local = active.localChanges() ?: return@operation
    val label = local.document.info.title.ifBlank { context.getString(R.string.note_untitled) }
      .take(2000).trimEnd { it.isHighSurrogate() }
    val copy = withContext(Dispatchers.IO) {
      store.saveLocalCopy(local.document, local.files, context.getString(R.string.qn_keep_both, label))
    }
    refresh()
    if (!active.finishAfterCopy(local)) {
      message = context.getString(R.string.qn_copy_new_edits)
      return@operation
    }
    player.stop()
    leaveEditor(active)
    if (copy.missingMedia.isNotEmpty()) message = context.getString(R.string.qn_copy_missing)
  }

  private fun leaveEditor(active: NotebookSession) {
    voiceEdits = VoiceEditing(::editorInput)
    reading.save(active.noteId, active.state.value.page.id)
    pageObserver?.cancel()
    pageObserver = null
    saved.remove<String>("page")
    saved.remove<String>("note")
    closing = active
    session = null
  }

  fun settled() {
    closing = null
  }

  fun cover(id: String, cover: Cover?) = operation(R.string.qn_write_failed) {
    withContext(Dispatchers.IO) {
      val old = loadVisible(id)
      store.save(old.copy(info = old.info.copy(cover = cover, updatedAt = System.currentTimeMillis())))
    }
    refresh()
  }

  fun paper(paper: Paper) {
    val active = session ?: return
    val current = active.state.value
    active.edit(current.page.copy(paper = paper))
    viewModelScope.launch {
      if (!rememberNotebookPaper(context, current.document.info.folderId, paper)) {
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
    val folder = importFolder
    whenReady {
      operation(R.string.qn_import_failed) {
        check(session == null && batch == null && preview == null)
        context.notebookFolders().requireFolder(folder)
        var result: BatchReview? = null
        preparing = currentCoroutineContext()[Job]
        try {
          withContext(Dispatchers.IO) {
            result = prepareBatch(context, store, folder, selected) { index ->
              withContext(Dispatchers.Main.immediate) { importProgress = index to selected.size }
            }
          }
          batch = result
          result = null
        } finally {
          preparing = null
          importProgress = null
          result?.let { withContext(NonCancellable + Dispatchers.IO) { it.pending.close() } }
        }
      }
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

  fun confirmBatch(transcribe: Boolean, route: TranscriptionPreferences? = transcriptionRoute) = operation(R.string.qn_import_failed) {
    val review = batch ?: return@operation
    val folders = context.notebookFolders()
    review.notes.forEach { folders.requireFolder(it.folderId) }
    check(review.revisions.isNotEmpty())
    if (transcribe && (route == null || route != transcriptionRoute)) throw ChangedTranscriptionRoute()
    check(!transcribe || review.hasAudio)
    withContext(Dispatchers.IO) {
      val task = currentCoroutineContext()
      review.pending.commit(review.revisions, transcribe, route) { task.ensureActive() }
    }
    batch = null
    refresh()
  }

  fun choose(uri: Uri?) = whenReady {
    if (uri == null || session != null || preview != null || batch != null) return@whenReady
    operation(R.string.qn_import_failed) {
      val folder = importFolder
      context.notebookFolders().requireFolder(folder)
      val reviewVoice = canTranscribe
      var prepared: ImportPreview? = null
      try {
        withContext(Dispatchers.IO) { prepared = files.prepare(uri, folder, reviewVoice) }
        val incoming = requireNotNull(prepared)
        if (incoming.published) {
          refresh()
          incoming.documents.singleOrNull()?.let(::activate)
        } else {
          preview = incoming
          prepared = null
        }
      } finally {
        prepared?.let { withContext(NonCancellable + Dispatchers.IO) { it.directory.deleteRecursively() } }
      }
    }
  }

  fun canCompareSamsung(selected: ImportPreview): Boolean = !selected.samsungCheckFailed &&
    selected.samsung != null && catalog.notes.any {
      it.folderId == selected.folder && it.trashedAt == null && it.conversion != null &&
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
        val permitted = { info: NoteInfo -> info.folderId == selected.folder && folders.classified(info.folderId) }
        val options = if (target == null) withContext(Dispatchers.IO) {
          store.samsungTargets(selected.folder, { task.ensureActive() }, permitted)
        } else samsungTargets
        val update = if (target == null) null else withContext(Dispatchers.IO) {
          target.compare(input, { task.ensureActive() }, permitted) ?: throw StaleRevision()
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
            it.folderId == selection.folder && folders.classified(it.folderId)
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
    val created = withContext(Dispatchers.IO) { files.confirm(pending, transcribe, route) }
    cancelImport()
    refresh()
    created.singleOrNull()?.let(::activate)
  }

  private suspend fun reviewOrders(ids: List<String>): TranscriptionReview = withContext(Dispatchers.IO) {
    val folders = context.notebookFolders()
    val task = currentCoroutineContext()
    store.reviewTranscription(ids, { task.ensureActive() }) {
      folders.requireFolder(it.folderId)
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

  fun receivePhoto(pageId: String, center: SheetPoint, incoming: IncomingPhoto): Boolean {
    val active = session ?: return false
    val page = active.state.value.page
    if (busy || !viewModelScope.isActive || page.id != pageId || aria.state.value != null) return false
    operation(R.string.qn_photo_failed) { placePhoto(active, page, center, incoming) }
    return true
  }

  private suspend fun placePhoto(
    active: NotebookSession,
    page: NotePage,
    center: SheetPoint,
    incoming: IncomingPhoto,
  ) {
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
      val cursor = incoming.cursor
      if (cursor == null) {
        check(active.addImage(page.id, image, source) { source.delete() })
      } else {
        val offset = requireNotNull(cursor.resolve(page.text.value))
        val paginated = active.state.value.document.paginated
        val centered = withContext(Dispatchers.Default) { page.fitTextPhoto(context, image, offset, paginated) }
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
      message = context.getString(R.string.qn_record_block)
      return@operation
    }
    if (!active.flush()) {
      message = context.getString(R.string.qn_failed)
      return@operation
    }
    val note = active.state.value.document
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
    context.noteRevisions(store, listOf(preview.id))[preview.id] == preview.revision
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

  fun startExport(ids: List<String>) = operation(R.string.qn_export_failed) {
    if (session?.state?.value?.document?.draft != null) {
      message = context.getString(R.string.qn_record_block)
    } else if (session?.flush() == false) {
      message = context.getString(R.string.qn_failed)
    } else {
      context.noteRevisions(store, ids)
      savingIds = ids
    }
  }

  fun orderExport(order: List<String>) {
    val selected = requireNotNull(savingIds)
    require(order.size == selected.size && order.toSet() == selected.toSet())
    savingIds = order.toList()
  }

  fun prepareExport(format: NotebookFormat, separate: Boolean): String {
    val ids = requireNotNull(savingIds)
    saved["export"] = ArrayList(ids)
    saved["separate"] = separate
    saved["format"] = format.name
    savingIds = null
    val info = if (ids.size != 1) null else session?.state?.value?.document?.info
      ?: catalog.notes.firstOrNull { it.id == ids.first() }
    return files.fileName(info, format)
  }

  fun write(uri: Uri?) = whenReady {
    val ids = saved.remove<ArrayList<String>>("export") ?: return@whenReady
    val separate = saved.remove<Boolean>("separate") ?: false
    val name = saved.remove<String>("format")
    val format = NotebookFormat.entries.firstOrNull { it.name == name } ?: return@whenReady
    uri ?: return@whenReady
    operation(R.string.qn_export_failed) {
      check(session?.flush() != false)
      context.noteRevisions(store, ids)
      val result = try {
        withContext(Dispatchers.IO) { files.export(ExportRequest(ids, separate, format), uri) }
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
    message = null
    pdfRetry = null
    retryDelivery = null
  }

  fun tryDeliveryAgain() {
    val retry = retryDelivery ?: return
    dismissMessage()
    startExport(retry)
  }
}
