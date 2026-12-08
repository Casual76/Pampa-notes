package dev.pampa.pampanotes.ui.scan

import android.content.Context
import android.content.res.Resources
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.components.SingletonComponent
import dev.antigravity.fluidengine.diagnostics.FluidDiagnosticsPage
import dev.antigravity.fluidengine.scan.FluidDocumentScanner
import dev.antigravity.fluidengine.scan.FluidScanCamera
import dev.antigravity.fluidengine.scan.FluidScanOptions
import dev.antigravity.fluidengine.scan.FluidScanOutput
import dev.antigravity.fluidengine.scan.FluidScanResult
import dev.antigravity.fluidengine.scan.FluidScanState
import dev.antigravity.fluidengine.scan.rememberFluidCameraXScanCamera
import dev.antigravity.fluidengine.scan.rememberFluidScanState
import androidx.compose.ui.res.stringResource
import dev.antigravity.fluidengine.ui.fluid.FluidAlert
import dev.antigravity.fluidengine.ui.fluid.FluidAlertAction
import dev.antigravity.fluidengine.ui.fluid.FluidBackHandler
import dev.antigravity.fluidengine.ui.fluid.FluidNotification
import dev.antigravity.fluidengine.ui.fluid.FluidNotificationTone
import dev.antigravity.fluidengine.ui.fluid.FluidSpinner
import dev.antigravity.fluidengine.ui.fluid.LocalFluidNotificationHostState
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.db.FolderEntity
import dev.pampa.pampanotes.core.db.SourceKind
import dev.pampa.pampanotes.core.repo.FolderRepository
import dev.pampa.pampanotes.core.repo.NoteRepository
import dev.pampa.pampanotes.ui.common.LocalAppCoroutineScope
import dev.pampa.pampanotes.ui.viewer.AttachmentSaveError
import dev.pampa.pampanotes.ui.viewer.AttachmentSaveException
import dev.pampa.pampanotes.ui.viewer.NoteAttachmentSaver
import dev.pampa.pampanotes.ui.viewer.PendingAttachmentSpec
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

enum class ScanSaveFormat {
  AUTO,
  PDF,
  IMAGES,
}

enum class ScanFailureKind {
  MISSING_OUTPUT,
  UNREADABLE_OUTPUT,
  INVALID_NOTE,
  EMPTY_OUTPUT,
  GENERIC,
}

sealed interface DocumentScanEvent {
  data class Saved(val noteId: String, val sourceId: String, val createdNewNote: Boolean) : DocumentScanEvent
  data class SaveFailed(val kind: ScanFailureKind, val detail: String? = null) : DocumentScanEvent
}

/**
 * Trattiene i controller di scansione attivi per `sessionId` attraverso ricreazioni dell'Activity,
 * cosi' un salvataggio gia' avviato o appena completato consegna il proprio esito all'overlay
 * ricreato senza mai consentire un secondo invio duplicato.
 */
@Singleton
class ScanSessionStore @Inject constructor() {
  private data class RetainedScan(
    val controller: DocumentScanController,
    val scope: CoroutineScope,
  )

  private val controllers = ConcurrentHashMap<String, RetainedScan>()

  internal fun getOrCreateController(
    sessionId: String,
    factory: (CoroutineScope) -> DocumentScanController,
  ): DocumentScanController {
    val retained = controllers.computeIfAbsent(sessionId) {
      val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
      RetainedScan(factory(scope), scope)
    }
    return retained.controller
  }

  internal fun disposeController(sessionId: String) {
    val removed = controllers.remove(sessionId) ?: return
    removed.scope.cancel()
  }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface ScanOverlayEntryPoint {
  fun attachmentSaver(): NoteAttachmentSaver
  fun notes(): NoteRepository
  fun folders(): FolderRepository
  fun scanSessions(): ScanSessionStore
}

/**
 * Controller condiviso per lo scanner `engine-scan`: supporta sia l'inserimento in una nota gia'
 * aperta (`noteId != null`) sia la creazione di una nuova nota dalla Home/cartella (`noteId == null`),
 * e committa atomicamente (file prima, poi transazione Room per nota + allegati) sia PDF che JPEG.
 */
internal class DocumentScanController(
  internal val noteId: String?,
  internal val folderId: String?,
  private val attachmentSaver: NoteAttachmentSaver,
  private val notes: NoteRepository,
  private val folders: FolderRepository,
  private val scope: CoroutineScope,
) {
  private val _saving = MutableStateFlow(false)
  val saving: StateFlow<Boolean> = _saving.asStateFlow()

  private val _pendingResult = MutableStateFlow<FluidScanResult?>(null)
  val pendingResult: StateFlow<FluidScanResult?> = _pendingResult.asStateFlow()

  private val _events = Channel<DocumentScanEvent>(Channel.BUFFERED)
  val events: Flow<DocumentScanEvent> = _events.receiveAsFlow()

  fun offerResult(result: FluidScanResult) {
    if (_saving.value) return
    _pendingResult.value = result
  }

  fun dismissPendingResult() {
    _pendingResult.value = null
  }

  /**
   * Copia tutti gli output prodotti da `engine-scan` in modo atomico: prima prepara e verifica
   * tutti i file su disco, poi crea l'eventuale nuova nota e inserisce tutte le fonti in una sola
   * transazione SQLite. Su errore non restano ne' note vuote ne' set parziali di immagini.
   */
  fun saveScan(
    context: Context,
    result: FluidScanResult,
    fallbackTitle: String,
    defaultFolderName: String,
    pageSummary: String,
    format: ScanSaveFormat = ScanSaveFormat.AUTO,
  ) {
    if (!_saving.compareAndSet(expect = false, update = true)) return
    _pendingResult.value = null
    scope.launch {
      try {
        val baseTitle = result.title.trim().ifEmpty { fallbackTitle }
        val specs = buildOutputSpecs(
          context = context,
          result = result,
          baseTitle = baseTitle,
          pageSummary = pageSummary,
          format = format,
        )
        val createdNewNote = noteId.isNullOrBlank()
        val (targetNoteId, savedSources) = attachmentSaver.saveBatchAtomic(specs) {
          if (!noteId.isNullOrBlank()) {
            noteId
          } else {
            val targetFolderId = resolveTargetFolderId(defaultFolderName)
            notes.create(
              folderId = targetFolderId,
              title = baseTitle,
              untitled = fallbackTitle,
            ).id
          }
        }
        _saving.value = false
        _events.trySend(
          DocumentScanEvent.Saved(
            noteId = targetNoteId,
            sourceId = savedSources.first().id,
            createdNewNote = createdNewNote,
          ),
        )
      } catch (cancelled: CancellationException) {
        _saving.value = false
        throw cancelled
      } catch (error: Exception) {
        _saving.value = false
        val event = when (error) {
          is ScanOutputException -> DocumentScanEvent.SaveFailed(error.kind)
          is AttachmentSaveException -> when (error.kind) {
            AttachmentSaveError.INVALID_NOTE -> DocumentScanEvent.SaveFailed(ScanFailureKind.INVALID_NOTE)
            AttachmentSaveError.EMPTY_OUTPUT -> DocumentScanEvent.SaveFailed(ScanFailureKind.EMPTY_OUTPUT)
          }
          else -> DocumentScanEvent.SaveFailed(ScanFailureKind.GENERIC, error.message)
        }
        _events.trySend(event)
      }
    }
  }

  private suspend fun resolveTargetFolderId(defaultFolderName: String): String {
    if (!folderId.isNullOrBlank() && folders.get(folderId) != null) return folderId
    val all = folders.all()
    val preferred = all.firstOrNull { !it.isPersonal } ?: all.firstOrNull()
    if (preferred != null) return preferred.id
    return folders.create(
      name = defaultFolderName,
      untitled = defaultFolderName,
      kind = FolderEntity.KIND_SCHOOL,
    ).id
  }

  private fun buildOutputSpecs(
    context: Context,
    result: FluidScanResult,
    baseTitle: String,
    pageSummary: String,
    format: ScanSaveFormat,
  ): List<PendingAttachmentSpec> {
    if (format != ScanSaveFormat.IMAGES) {
      val directPdf = result.pdfFile
      if (directPdf != null) {
        if (directPdf.exists()) {
          val displayName = if (baseTitle.endsWith(".pdf", ignoreCase = true)) baseTitle else "$baseTitle.pdf"
          return listOf(
            PendingAttachmentSpec(
              displayName = displayName,
              mime = "application/pdf",
              kind = SourceKind.PDF,
              detail = pageSummary,
              writeContent = { out -> directPdf.inputStream().buffered().use { it.copyTo(out) } },
            ),
          )
        } else if (result.pdf == null) {
          throw ScanOutputException(ScanFailureKind.UNREADABLE_OUTPUT)
        }
      }
      val pdfUri = result.pdf
      if (pdfUri != null) {
        val displayName = if (baseTitle.endsWith(".pdf", ignoreCase = true)) baseTitle else "$baseTitle.pdf"
        return listOf(
          PendingAttachmentSpec(
            displayName = displayName,
            mime = "application/pdf",
            kind = SourceKind.PDF,
            detail = pageSummary,
            writeContent = { out ->
              val stream = context.contentResolver.openInputStream(pdfUri)
                ?: throw ScanOutputException(ScanFailureKind.UNREADABLE_OUTPUT)
              stream.buffered().use { it.copyTo(out) }
            },
          ),
        )
      }
      if (format == ScanSaveFormat.PDF) {
        throw ScanOutputException(ScanFailureKind.MISSING_OUTPUT)
      }
    }
    if (result.imageFiles.isNotEmpty()) {
      // Mai scartare silenziosamente una pagina mancante: o entrano tutte o fallisce tutto.
      if (result.imageFiles.any { !it.exists() }) {
        throw ScanOutputException(ScanFailureKind.UNREADABLE_OUTPUT)
      }
      return result.imageFiles.mapIndexed { idx, imgFile ->
        val suffix = if (result.imageFiles.size == 1) "" else " (${idx + 1})"
        PendingAttachmentSpec(
          displayName = "$baseTitle$suffix.jpg",
          mime = "image/jpeg",
          kind = SourceKind.IMAGE,
          detail = pageSummary,
          writeContent = { out -> imgFile.inputStream().buffered().use { it.copyTo(out) } },
        )
      }
    }
    if (result.images.isNotEmpty()) {
      return result.images.mapIndexed { idx, uri ->
        val suffix = if (result.images.size == 1) "" else " (${idx + 1})"
        PendingAttachmentSpec(
          displayName = "$baseTitle$suffix.jpg",
          mime = "image/jpeg",
          kind = SourceKind.IMAGE,
          detail = pageSummary,
          writeContent = { out ->
            val stream = context.contentResolver.openInputStream(uri)
              ?: throw ScanOutputException(ScanFailureKind.UNREADABLE_OUTPUT)
            stream.buffered().use { it.copyTo(out) }
          },
        )
      }
    }
    throw ScanOutputException(ScanFailureKind.MISSING_OUTPUT)
  }

  private class ScanOutputException(val kind: ScanFailureKind) : IOException(kind.name)
}

@HiltViewModel
class DocumentScanViewModel @Inject constructor(
  savedStateHandle: SavedStateHandle,
  attachmentSaver: NoteAttachmentSaver,
  notes: NoteRepository,
  folders: FolderRepository,
) : ViewModel() {

  val noteId: String? = savedStateHandle.get<String>("noteId")?.takeIf { it.isNotBlank() }

  internal val controller = DocumentScanController(
    noteId = noteId,
    folderId = savedStateHandle.get<String>("folderId")?.takeIf { it.isNotBlank() },
    attachmentSaver = attachmentSaver,
    notes = notes,
    folders = folders,
    scope = viewModelScope,
  )

  val saving: StateFlow<Boolean> get() = controller.saving
  val events: Flow<DocumentScanEvent> get() = controller.events
}

@Composable
fun DocumentScanRoute(
  onBack: () -> Unit,
  onSaved: (noteId: String, sourceId: String) -> Unit,
  viewModel: DocumentScanViewModel = hiltViewModel(),
) {
  DocumentScanHost(
    controller = viewModel.controller,
    onBack = onBack,
    onSaved = onSaved,
  )
}

/**
 * Scanner documenti `engine-scan` a schermo intero sopra `FluidPaneScaffold`: il controller e'
 * trattenuto in [ScanSessionStore] per `sessionId`, cosi' sia le pagine scansionate sia un
 * salvataggio gia' avviato sopravvivono a rotazioni, cambi 1↔2 pannelli e ricreazioni dell'Activity.
 */
@Composable
internal fun DocumentScanOverlay(
  sessionId: String,
  noteId: String?,
  folderId: String?,
  onClose: () -> Unit,
  onSaved: (noteId: String, sourceId: String) -> Unit,
) {
  FluidDiagnosticsPage("document_scan")
  val appContext = LocalContext.current.applicationContext
  val entry = remember(appContext) {
    EntryPointAccessors.fromApplication(appContext, ScanOverlayEntryPoint::class.java)
  }
  val scanSessions = entry.scanSessions()
  val controller = remember(sessionId) {
    scanSessions.getOrCreateController(sessionId) { scope ->
      DocumentScanController(
        noteId = noteId?.takeIf { it.isNotBlank() },
        folderId = folderId?.takeIf { it.isNotBlank() },
        attachmentSaver = entry.attachmentSaver(),
        notes = entry.notes(),
        folders = entry.folders(),
        scope = scope,
      )
    }
  }
  DocumentScanHost(
    controller = controller,
    onBack = {
      scanSessions.disposeController(sessionId)
      onClose()
    },
    onSaved = { savedNoteId, newSourceId ->
      scanSessions.disposeController(sessionId)
      onSaved(savedNoteId, newSourceId)
    },
  )
}

@Composable
private fun DocumentScanHost(
  controller: DocumentScanController,
  onBack: () -> Unit,
  onSaved: (noteId: String, sourceId: String) -> Unit,
) {
  dev.pampa.pampanotes.security.PersonalNoteLockGuard(
    noteId = controller.noteId,
    folderId = controller.folderId,
    onBack = onBack,
  ) {
    DocumentScanHostBody(
      controller = controller,
      onBack = onBack,
      onSaved = onSaved,
    )
  }
}

@Composable
private fun DocumentScanHostBody(
  controller: DocumentScanController,
  onBack: () -> Unit,
  onSaved: (noteId: String, sourceId: String) -> Unit,
) {
  val context = LocalContext.current
  val resources = LocalResources.current
  val notifications = LocalFluidNotificationHostState.current
  val localScope = rememberCoroutineScope()
  val notifyScope = LocalAppCoroutineScope.current ?: localScope
  val camera = rememberFluidCameraXScanCamera()
  val saving by controller.saving.collectAsStateWithLifecycle()
  val pendingResult by controller.pendingResult.collectAsStateWithLifecycle()
  // Produce sia PDF sia JPEG in cache cosi' l'utente sceglie il formato desiderato senza riscansionare.
  val scanOptions = remember { FluidScanOptions(output = FluidScanOutput.PdfAndImages) }
  val scanState = rememberFluidScanState(scanOptions)
  val formatTitle = stringResource(R.string.scan_format_title)
  val formatPdfLabel = stringResource(R.string.scan_format_pdf)
  val formatImagesLabel = stringResource(R.string.scan_format_images)
  val cancelLabel = stringResource(R.string.action_cancel)

  fun submitScan(result: FluidScanResult, format: ScanSaveFormat) {
    val pages = result.pageCount.coerceAtLeast(1)
    val pageSummary = resources.getQuantityString(R.plurals.scan_page_count, pages, pages)
    controller.saveScan(
      context = context.applicationContext,
      result = result,
      fallbackTitle = resources.getString(R.string.scan_default_title),
      defaultFolderName = resources.getString(R.string.scan_default_folder),
      pageSummary = pageSummary,
      format = format,
    )
  }

  fun notify(message: String, tone: FluidNotificationTone) {
    notifyScope.launch(start = CoroutineStart.UNDISPATCHED) {
      notifications?.show(
        FluidNotification(
          id = "scan-${UUID.randomUUID()}",
          title = "",
          message = message,
          tone = tone,
          replaceGroup = "document-scan",
        ),
      )
    }
  }

  LaunchedEffect(controller) {
    controller.events.collect { event ->
      when (event) {
        is DocumentScanEvent.Saved -> {
          scanState.clear()
          val noticeRes = if (event.createdNewNote) R.string.scan_saved_new_note_notice else R.string.scan_saved_notice
          notify(resources.getString(noticeRes), FluidNotificationTone.Success)
          onSaved(event.noteId, event.sourceId)
        }
        is DocumentScanEvent.SaveFailed -> {
          notify(formatScanError(resources, event), FluidNotificationTone.Error)
        }
      }
    }
  }

  DocumentScanScreen(
    state = scanState,
    camera = camera,
    saving = saving,
    onCancel = onBack,
    onDone = { result ->
      val hasPdf = result.pdfFile != null || result.pdf != null
      val hasImages = result.imageFiles.isNotEmpty() || result.images.isNotEmpty()
      if (hasPdf && hasImages) {
        controller.offerResult(result)
      } else {
        submitScan(result, ScanSaveFormat.AUTO)
      }
    },
  )

  FluidAlert(
    item = pendingResult,
    onDismissRequest = controller::dismissPendingResult,
    title = { formatTitle },
    message = { shown ->
      val pages = shown.pageCount.coerceAtLeast(1)
      resources.getQuantityString(R.plurals.scan_format_message, pages, pages)
    },
    actions = { shown ->
      listOf(
        FluidAlertAction(
          label = formatPdfLabel,
          emphasis = FluidAlertAction.Emphasis.Preferred,
          onClick = { submitScan(shown, ScanSaveFormat.PDF) },
        ),
        FluidAlertAction(
          label = formatImagesLabel,
          onClick = { submitScan(shown, ScanSaveFormat.IMAGES) },
        ),
        FluidAlertAction(
          label = cancelLabel,
          onClick = controller::dismissPendingResult,
        ),
      )
    },
  )
}

private fun formatScanError(resources: Resources, failure: DocumentScanEvent.SaveFailed): String = when (failure.kind) {
  ScanFailureKind.MISSING_OUTPUT ->
    resources.getString(R.string.scan_save_failed, resources.getString(R.string.scan_error_missing_output))
  ScanFailureKind.UNREADABLE_OUTPUT ->
    resources.getString(R.string.scan_save_failed, resources.getString(R.string.scan_error_unreadable_output))
  ScanFailureKind.INVALID_NOTE ->
    resources.getString(R.string.scan_save_failed, resources.getString(R.string.ink_error_invalid_note))
  ScanFailureKind.EMPTY_OUTPUT ->
    resources.getString(R.string.scan_save_failed, resources.getString(R.string.ink_error_empty_output))
  ScanFailureKind.GENERIC ->
    failure.detail?.takeIf { it.isNotBlank() }?.let { resources.getString(R.string.scan_save_failed, it) }
      ?: resources.getString(R.string.scan_save_failed_generic)
}

@Composable
internal fun DocumentScanScreen(
  camera: FluidScanCamera,
  onCancel: () -> Unit,
  onDone: (FluidScanResult) -> Unit,
  modifier: Modifier = Modifier,
  saving: Boolean = false,
  state: FluidScanState = rememberFluidScanState(remember { FluidScanOptions(output = FluidScanOutput.PdfAndImages) }),
) {
  val scrimColor = MaterialTheme.colorScheme.scrim.copy(alpha = 0.45f)
  Box(modifier = modifier.fillMaxSize()) {
    FluidDocumentScanner(
      state = state,
      camera = camera,
      onDone = { result ->
        if (!saving) onDone(result)
      },
      onCancel = {
        if (!saving) {
          state.clear()
          onCancel()
        }
      },
      modifier = Modifier.fillMaxSize(),
    )
    if (saving) {
      Box(
        modifier = Modifier
          .fillMaxSize()
          .background(scrimColor)
          .pointerInput(Unit) {
            awaitPointerEventScope {
              while (true) {
                awaitPointerEvent().changes.forEach { it.consume() }
              }
            }
          },
        contentAlignment = Alignment.Center,
      ) {
        FluidSpinner()
      }
      // Entra in composizione solo quando `saving` diventa vero, registrandosi per ultimo sul
      // dispatcher e bloccando Back anche dalla schermata di revisione delle pagine.
      FluidBackHandler(enabled = true) {}
    }
  }
}
