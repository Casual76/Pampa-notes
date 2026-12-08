package dev.pampa.pampanotes.ui.ink

import android.content.Context
import android.content.res.Resources
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dev.antigravity.fluidengine.diagnostics.FluidDiagnosticsPage
import dev.antigravity.fluidengine.ink.FluidInkEditor
import dev.antigravity.fluidengine.ink.FluidInkExport
import dev.antigravity.fluidengine.ink.FluidInkSheet
import dev.antigravity.fluidengine.ink.FluidInkSheetLoad
import dev.antigravity.fluidengine.ink.FluidInkStroke
import dev.antigravity.fluidengine.ink.rememberFluidInkImageSheet
import dev.antigravity.fluidengine.ink.rememberFluidInkPdfSheet
import dev.antigravity.fluidengine.ink.rememberFluidInkState
import dev.antigravity.fluidengine.ui.fluid.FluidBackHandler
import dev.antigravity.fluidengine.ui.fluid.FluidNotification
import dev.antigravity.fluidengine.ui.fluid.FluidNotificationTone
import dev.antigravity.fluidengine.ui.fluid.FluidSpinner
import dev.antigravity.fluidengine.ui.fluid.LocalFluidNotificationHostState
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidPageSource
import dev.antigravity.fluidengine.viewer.pdf.FluidPdfDocument
import dev.antigravity.fluidengine.viewer.pdf.FluidPdfIsolation
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.db.SourceDao
import dev.pampa.pampanotes.core.db.SourceEntity
import dev.pampa.pampanotes.core.db.SourceKind
import dev.pampa.pampanotes.core.files.AppFiles
import dev.pampa.pampanotes.core.files.FilesInUse
import dev.pampa.pampanotes.ui.common.LocalAppCoroutineScope
import dev.pampa.pampanotes.ui.viewer.AttachmentSaveError
import dev.pampa.pampanotes.ui.viewer.AttachmentSaveException
import dev.pampa.pampanotes.ui.viewer.InkSidecarPayload
import dev.pampa.pampanotes.ui.viewer.NoteAttachmentSaver
import java.io.File
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Modalita' di apertura dell'editor `engine-ink`. */
sealed interface InkTarget {
  data object Loading : InkTarget
  data class BlankSketch(
    val titleOverride: String? = null,
    val initialStrokes: List<FluidInkStroke> = emptyList(),
  ) : InkTarget
  data class ImageSource(
    val source: SourceEntity,
    val file: File,
    val baseSourceId: String = source.id,
    val initialStrokes: List<FluidInkStroke> = emptyList(),
  ) : InkTarget
  data class PdfSource(
    val source: SourceEntity,
    val file: File,
    val baseSourceId: String = source.id,
    /** Sorgente PDFium condivisa dal visore (sotto lease) oppure aperta dal controller. */
    val pageSource: FluidPageSource? = null,
    val openError: Throwable? = null,
    val initialStrokes: List<FluidInkStroke> = emptyList(),
  ) : InkTarget
  data object Missing : InkTarget
}

data class InkAnnotationUiState(
  val noteId: String = "",
  val target: InkTarget = InkTarget.Loading,
  val saving: Boolean = false,
)

enum class InkFailureKind {
  SHEET_UNAVAILABLE,
  INVALID_NOTE,
  EMPTY_OUTPUT,
  GENERIC,
}

sealed interface InkAnnotationEvent {
  data class Saved(val noteId: String, val sourceId: String) : InkAnnotationEvent
  data class SaveFailed(val kind: InkFailureKind, val detail: String? = null) : InkAnnotationEvent
}

@EntryPoint
@InstallIn(SingletonComponent::class)
internal interface InkOverlayEntryPoint {
  fun sources(): SourceDao
  fun files(): AppFiles
  fun inUse(): FilesInUse
  fun attachmentSaver(): NoteAttachmentSaver
  fun inkSessions(): InkSessionStore
}

/**
 * Controller condiviso fra la rotta NavGraph ([InkAnnotationViewModel]) e l'overlay a schermo intero
 * in `AppShell` ([InkAnnotationOverlay]), trattenuto in [InkSessionStore] per sopravvivere anche
 * alla ricreazione dell'Activity durante un salvataggio in corso.
 */
internal class InkAnnotationController(
  private val sessionId: String,
  private val noteId: String,
  private val sourceId: String?,
  private val appContext: Context,
  private val sources: SourceDao,
  private val files: AppFiles,
  private val inUse: FilesInUse,
  private val attachmentSaver: NoteAttachmentSaver,
  private val inkSessions: InkSessionStore,
  private val scope: CoroutineScope,
) {
  private val _uiState = MutableStateFlow(InkAnnotationUiState(noteId = noteId))
  val uiState: StateFlow<InkAnnotationUiState> = _uiState.asStateFlow()

  private val _events = Channel<InkAnnotationEvent>(Channel.BUFFERED)
  val events: Flow<InkAnnotationEvent> = _events.receiveAsFlow()

  private val resourceLock = Any()
  private var heldFile: Set<String> = emptySet()
  private var ownedPdf: FluidPdfDocument? = null
  private var sharedLease: SharedPdfLease? = null
  private var savingActive: Boolean = false
  private var pendingReloadAfterSave: Boolean = false
  private var closed: Boolean = false

  init {
    scope.launch { loadTarget() }
  }

  private suspend fun loadTarget() {
    val draftStrokes: List<FluidInkStroke>? = inkSessions.loadDraft(sessionId)
    if (sourceId == null) {
      _uiState.value = InkAnnotationUiState(
        noteId = noteId,
        target = InkTarget.BlankSketch(initialStrokes = draftStrokes ?: emptyList()),
      )
      return
    }
    val requested = sources.get(sourceId)
    if (requested == null) {
      _uiState.value = InkAnnotationUiState(noteId = noteId, target = InkTarget.Missing)
      return
    }

    val directFile = requested.storedFileName?.let(files::sourceFile)?.takeIf { it.exists() }

    // Se la fonte ha un sidecar `.ink` + `.base` completo, riapriamo i tratti modificabili.
    // Una bozza esplicitamente svuotata (`draftStrokes == emptyList()`) prevale sul sidecar.
    val sidecar = inkSessions.loadEditableSidecar(requested.id)
    if (sidecar != null && sidecar.baseSourceId == null) {
      _uiState.value = InkAnnotationUiState(
        noteId = noteId,
        target = InkTarget.BlankSketch(
          titleOverride = requested.originalName,
          initialStrokes = draftStrokes ?: sidecar.strokes,
        ),
      )
      return
    }

    val baseCandidate = sidecar?.baseSourceId?.let { baseId ->
      val entity = sources.get(baseId)
      val file = entity?.storedFileName?.let(files::sourceFile)?.takeIf { it.exists() }
      if (entity != null && file != null) entity to file else null
    }

    if (baseCandidate != null) {
      val (baseEntity, baseFile) = baseCandidate
      val baseStrokes = draftStrokes ?: sidecar!!.strokes
      val resolved = openSourceTarget(
        effectiveSource = baseEntity,
        file = baseFile,
        initialStrokes = baseStrokes,
        allowLockedFallback = directFile != null && baseEntity.id != requested.id,
      )
      if (resolved == OpenOutcome.FallbackToRequested && directFile != null) {
        // L'originale era un PDF protetto da password non piu' sbloccato nel visore: ripieghiamo
        // sulla copia annotata salvata (gia' in chiaro), senza ricaricare i vecchi tratti sopra.
        val fallback = openSourceTarget(
          effectiveSource = requested,
          file = directFile,
          initialStrokes = draftStrokes ?: emptyList(),
          allowLockedFallback = false,
        )
        if (fallback is OpenOutcome.Ready) {
          _uiState.value = InkAnnotationUiState(noteId = noteId, target = fallback.target)
        }
        return
      }
      if (resolved is OpenOutcome.Ready) {
        _uiState.value = InkAnnotationUiState(noteId = noteId, target = resolved.target)
      }
      return
    }

    if (directFile == null) {
      _uiState.value = InkAnnotationUiState(noteId = noteId, target = InkTarget.Missing)
      return
    }
    val direct = openSourceTarget(
      effectiveSource = requested,
      file = directFile,
      initialStrokes = draftStrokes ?: emptyList(),
      allowLockedFallback = false,
    )
    if (direct is OpenOutcome.Ready) {
      _uiState.value = InkAnnotationUiState(noteId = noteId, target = direct.target)
    }
  }

  private sealed interface OpenOutcome {
    data class Ready(val target: InkTarget) : OpenOutcome
    data object FallbackToRequested : OpenOutcome
    data object Closed : OpenOutcome
  }

  private suspend fun openSourceTarget(
    effectiveSource: SourceEntity,
    file: File,
    initialStrokes: List<FluidInkStroke>,
    allowLockedFallback: Boolean,
  ): OpenOutcome {
    val isPdf = effectiveSource.kind == SourceKind.PDF ||
      effectiveSource.mime.equals("application/pdf", ignoreCase = true)
    val isImage = effectiveSource.kind == SourceKind.IMAGE ||
      effectiveSource.mime.startsWith("image/", ignoreCase = true)
    if (!isPdf && !isImage) {
      return OpenOutcome.Ready(InkTarget.Missing)
    }
    val storedName = effectiveSource.storedFileName ?: return OpenOutcome.Ready(InkTarget.Missing)

    if (isImage) {
      if (!acquireFileHold(storedName)) return OpenOutcome.Closed
      return OpenOutcome.Ready(
        InkTarget.ImageSource(
          source = effectiveSource,
          file = file,
          baseSourceId = effectiveSource.id,
          initialStrokes = initialStrokes,
        ),
      )
    }

    // 1) Condivide con lease la sessione PDFium gia' aperta (e sbloccata da password) dal visore.
    val lease = inkSessions.acquireSharedPdfLease(noteId, effectiveSource.id) {
      onSharedPdfInvalidated()
    }
    if (lease != null) {
      val adopted = synchronized(resourceLock) {
        if (closed) {
          false
        } else {
          sharedLease = lease
          true
        }
      }
      if (!adopted) {
        lease.release()
        return OpenOutcome.Closed
      }
      if (!acquireFileHold(storedName)) return OpenOutcome.Closed
      return OpenOutcome.Ready(
        InkTarget.PdfSource(
          source = effectiveSource,
          file = file,
          baseSourceId = effectiveSource.id,
          pageSource = lease.source,
          initialStrokes = initialStrokes,
        ),
      )
    }

    val useIsolated = FluidPdfIsolation.enabled && Build.FINGERPRINT != "robolectric"
    if (!useIsolated) {
      if (!acquireFileHold(storedName)) return OpenOutcome.Closed
      return OpenOutcome.Ready(
        InkTarget.PdfSource(
          source = effectiveSource,
          file = file,
          baseSourceId = effectiveSource.id,
          initialStrokes = initialStrokes,
        ),
      )
    }

    // 2) Protegge il file prima dell'apertura e adotta `FluidPdfDocument` dentro `Dispatchers.IO`:
    //    anche una cancellazione fra la fine di `open` e il ritorno sul Main non puo' perderlo.
    if (!acquireFileHold(storedName)) return OpenOutcome.Closed
    val outcome = withContext(Dispatchers.IO) {
      var opened: FluidPdfDocument? = null
      try {
        opened = FluidPdfDocument.open(appContext, file)
        if (opened.locked) {
          opened.close()
          opened = null
          if (allowLockedFallback) {
            OpenOutcome.FallbackToRequested
          } else {
            OpenOutcome.Ready(
              InkTarget.PdfSource(
                source = effectiveSource,
                file = file,
                baseSourceId = effectiveSource.id,
                openError = IOException("PDF locked"),
                initialStrokes = initialStrokes,
              ),
            )
          }
        } else {
          val adopted = synchronized(resourceLock) {
            if (closed) {
              false
            } else {
              ownedPdf = opened
              true
            }
          }
          if (!adopted) {
            opened.close()
            opened = null
            OpenOutcome.Closed
          } else {
            val doc = opened
            opened = null
            OpenOutcome.Ready(
              InkTarget.PdfSource(
                source = effectiveSource,
                file = file,
                baseSourceId = effectiveSource.id,
                pageSource = doc,
                initialStrokes = initialStrokes,
              ),
            )
          }
        }
      } catch (cancelled: CancellationException) {
        runCatching { opened?.close() }
        throw cancelled
      } catch (error: Exception) {
        runCatching { opened?.close() }
        OpenOutcome.Ready(
          InkTarget.PdfSource(
            source = effectiveSource,
            file = file,
            baseSourceId = effectiveSource.id,
            openError = error,
            initialStrokes = initialStrokes,
          ),
        )
      }
    }
    return outcome
  }

  private fun onSharedPdfInvalidated() {
    var shouldReloadNow = false
    val stale = synchronized(resourceLock) {
      if (closed) {
        null
      } else {
        val lease = sharedLease.also { sharedLease = null }
        if (savingActive) {
          pendingReloadAfterSave = true
        } else if (lease != null) {
          shouldReloadNow = true
        }
        lease
      }
    }
    runCatching { stale?.release() }
    if (shouldReloadNow) {
      scope.launch { loadTarget() }
    }
  }

  private fun acquireFileHold(storedName: String): Boolean {
    val hold = setOf(FilesInUse.source(storedName))
    val prev = synchronized(resourceLock) {
      if (closed) return false
      heldFile.also { heldFile = hold }
    }
    if (prev.isNotEmpty() && prev != hold) inUse.release(prev - hold, owner = this)
    inUse.hold(hold, HOLD_MS, owner = this)
    return true
  }

  fun persistDraft(revision: Int, strokes: List<FluidInkStroke>) {
    scope.launch { inkSessions.saveDraft(sessionId, revision, strokes) }
  }

  fun clearDraft() {
    scope.launch(NonCancellable) { inkSessions.clearDraft(sessionId) }
  }

  /** Salva i tratti come nuovo allegato + sidecar `.ink`/`.base` atomici (mai sopra l'originale). */
  fun save(
    context: Context,
    sheet: FluidInkSheet,
    strokes: List<FluidInkStroke>,
    annotatedSuffix: String,
    sketchPrefix: String,
  ) {
    val current = _uiState.value
    synchronized(resourceLock) {
      if (savingActive || current.saving) return
      savingActive = true
    }
    _uiState.value = current.copy(saving = true)
    scope.launch {
      try {
        val created = withContext(NonCancellable) {
          val entity = when (val target = current.target) {
            is InkTarget.ImageSource -> {
              val saveAsJpeg = isLossyPhotoSource(target.source)
              val extension = if (saveAsJpeg) "jpg" else "png"
              val mime = if (saveAsJpeg) "image/jpeg" else "image/png"
              val format = if (saveAsJpeg) Bitmap.CompressFormat.JPEG else Bitmap.CompressFormat.PNG
              val quality = if (saveAsJpeg) 92 else 100
              val displayName = NoteAttachmentSaver.annotatedDisplayName(
                originalName = target.source.originalName,
                suffixLabel = annotatedSuffix,
                extension = extension,
              )
              attachmentSaver.saveNewSource(
                noteId = noteId,
                displayName = displayName,
                mime = mime,
                kind = SourceKind.IMAGE,
                inkSidecar = InkSidecarPayload(strokes = strokes, baseSourceId = target.baseSourceId),
              ) { out ->
                FluidInkExport.image(
                  context = context,
                  sheet = sheet,
                  strokes = strokes,
                  output = out,
                  format = format,
                  quality = quality,
                )
              }
            }
            is InkTarget.PdfSource -> {
              val displayName = NoteAttachmentSaver.annotatedDisplayName(
                originalName = target.source.originalName,
                suffixLabel = annotatedSuffix,
                extension = "pdf",
              )
              attachmentSaver.saveNewSource(
                noteId = noteId,
                displayName = displayName,
                mime = "application/pdf",
                kind = SourceKind.PDF,
                inkSidecar = InkSidecarPayload(strokes = strokes, baseSourceId = target.baseSourceId),
              ) { out ->
                FluidInkExport.pdf(
                  sheet = sheet,
                  strokes = strokes,
                  output = out,
                )
              }
            }
            is InkTarget.BlankSketch -> {
              val stamp = SimpleDateFormat("dd-MM HH.mm", Locale.getDefault()).format(Date())
              val displayName = "$sketchPrefix $stamp.png"
              attachmentSaver.saveNewSource(
                noteId = noteId,
                displayName = displayName,
                mime = "image/png",
                kind = SourceKind.IMAGE,
                inkSidecar = InkSidecarPayload(strokes = strokes, baseSourceId = null),
              ) { out ->
                FluidInkExport.drawing(
                  strokes = strokes,
                  output = out,
                  size = sheet.size.takeIf { it.width > 0f && it.height > 0f } ?: A4_SHEET_SIZE,
                  scale = 2f,
                  background = Color.White,
                  cropToContent = false,
                  format = Bitmap.CompressFormat.PNG,
                )
              }
            }
            InkTarget.Loading, InkTarget.Missing -> throw InkSheetUnavailableException()
          }
          // Rimuove la bozza solo dopo il commit riuscito di allegato + sidecar `.ink`/`.base`.
          inkSessions.clearDraft(sessionId)
          entity
        }
        synchronized(resourceLock) { pendingReloadAfterSave = false }
        _uiState.value = _uiState.value.copy(saving = false)
        _events.trySend(InkAnnotationEvent.Saved(noteId = noteId, sourceId = created.id))
      } catch (cancelled: CancellationException) {
        _uiState.value = _uiState.value.copy(saving = false)
        // Un `FluidPdfDocument` chiuso durante l'export lancia `CancellationException`: se lo scope
        // del controller e' ancora attivo, e' un errore del foglio da mostrare all'utente, non un'uscita silenziosa.
        if (!scope.isActive) throw cancelled
        _events.trySend(InkAnnotationEvent.SaveFailed(InkFailureKind.SHEET_UNAVAILABLE))
      } catch (error: Exception) {
        _uiState.value = _uiState.value.copy(saving = false)
        val event = when (error) {
          is InkSheetUnavailableException -> InkAnnotationEvent.SaveFailed(InkFailureKind.SHEET_UNAVAILABLE)
          is AttachmentSaveException -> when (error.kind) {
            AttachmentSaveError.INVALID_NOTE -> InkAnnotationEvent.SaveFailed(InkFailureKind.INVALID_NOTE)
            AttachmentSaveError.EMPTY_OUTPUT -> InkAnnotationEvent.SaveFailed(InkFailureKind.EMPTY_OUTPUT)
          }
          else -> InkAnnotationEvent.SaveFailed(InkFailureKind.GENERIC, error.message)
        }
        _events.trySend(event)
      } finally {
        if (releaseResourcesIfClosed(afterSave = true)) {
          scope.launch { loadTarget() }
        }
      }
    }
  }

  fun close() {
    releaseResourcesIfClosed(afterSave = false)
  }

  private fun releaseResourcesIfClosed(afterSave: Boolean): Boolean {
    var shouldReload = false
    val resources: Triple<FluidPdfDocument?, SharedPdfLease?, Set<String>> = synchronized(resourceLock) {
      if (afterSave) {
        savingActive = false
        if (!closed && pendingReloadAfterSave) {
          pendingReloadAfterSave = false
          shouldReload = true
        }
      } else {
        closed = true
        pendingReloadAfterSave = false
      }
      if (closed && !savingActive) {
        val pdf = ownedPdf.also { ownedPdf = null }
        val lease = sharedLease.also { sharedLease = null }
        val hold = heldFile.also { heldFile = emptySet() }
        Triple(pdf, lease, hold)
      } else {
        Triple(null, null, emptySet())
      }
    }
    runCatching { resources.first?.close() }
    runCatching { resources.second?.release() }
    if (resources.third.isNotEmpty()) inUse.release(resources.third, owner = this)
    return shouldReload
  }

  private class InkSheetUnavailableException : IOException("SHEET_UNAVAILABLE")

  companion object {
    /** A4 verticale in punti tipografici (595 × 842), esportato a 2x (1190 × 1684 px). */
    val A4_SHEET_SIZE = Size(595f, 842f)
    private const val HOLD_MS = 12 * 60 * 60 * 1000L

    internal fun isLossyPhotoSource(source: SourceEntity): Boolean {
      if (source.mime.equals("image/jpeg", ignoreCase = true) || source.mime.equals("image/jpg", ignoreCase = true)) {
        return true
      }
      val ext = source.originalName.substringAfterLast('.', "").lowercase(Locale.ROOT)
      return ext == "jpg" || ext == "jpeg"
    }
  }
}

@HiltViewModel
class InkAnnotationViewModel @Inject constructor(
  savedStateHandle: SavedStateHandle,
  @ApplicationContext appContext: Context,
  sources: SourceDao,
  files: AppFiles,
  inUse: FilesInUse,
  attachmentSaver: NoteAttachmentSaver,
  inkSessions: InkSessionStore,
) : ViewModel() {

  private val sessionId: String = savedStateHandle.get<String>("inkSessionId")
    ?: UUID.randomUUID().toString().also { savedStateHandle["inkSessionId"] = it }

  internal val controller = InkAnnotationController(
    sessionId = sessionId,
    noteId = savedStateHandle.get<String>("noteId").orEmpty(),
    sourceId = savedStateHandle.get<String>("sourceId")?.takeIf { it.isNotBlank() },
    appContext = appContext,
    sources = sources,
    files = files,
    inUse = inUse,
    attachmentSaver = attachmentSaver,
    inkSessions = inkSessions,
    scope = viewModelScope,
  )

  val uiState: StateFlow<InkAnnotationUiState> get() = controller.uiState
  val events: Flow<InkAnnotationEvent> get() = controller.events

  override fun onCleared() {
    controller.close()
    super.onCleared()
  }

  companion object {
    val A4_SHEET_SIZE: Size get() = InkAnnotationController.A4_SHEET_SIZE
  }
}

@Composable
fun InkAnnotationRoute(
  onBack: () -> Unit,
  onSaved: (noteId: String, newSourceId: String) -> Unit,
  viewModel: InkAnnotationViewModel = hiltViewModel(),
) {
  InkAnnotationHost(
    controller = viewModel.controller,
    onBack = onBack,
    onSaved = onSaved,
  )
}

/**
 * Editor `engine-ink` a schermo intero sopra `FluidPaneScaffold`: il controller e' trattenuto in
 * [InkSessionStore] per `sessionId`, cosi' sopravvive sia a rotazioni/cambi 1↔2 pannelli sia a
 * ricreazioni dell'Activity durante un salvataggio senza doppi invii.
 */
@Composable
internal fun InkAnnotationOverlay(
  sessionId: String,
  noteId: String,
  sourceId: String?,
  onClose: () -> Unit,
  onSaved: (noteId: String, newSourceId: String) -> Unit,
) {
  FluidDiagnosticsPage("ink_editor")
  val appContext = LocalContext.current.applicationContext
  val entry = remember(appContext) {
    EntryPointAccessors.fromApplication(appContext, InkOverlayEntryPoint::class.java)
  }
  val inkSessions = entry.inkSessions()
  val controller = remember(sessionId) {
    inkSessions.getOrCreateController(sessionId) { scope ->
      InkAnnotationController(
        sessionId = sessionId,
        noteId = noteId,
        sourceId = sourceId?.takeIf { it.isNotBlank() },
        appContext = appContext,
        sources = entry.sources(),
        files = entry.files(),
        inUse = entry.inUse(),
        attachmentSaver = entry.attachmentSaver(),
        inkSessions = inkSessions,
        scope = scope,
      )
    }
  }
  InkAnnotationHost(
    controller = controller,
    onBack = {
      inkSessions.disposeController(sessionId)
      onClose()
    },
    onSaved = { savedNoteId, newSourceId ->
      inkSessions.disposeController(sessionId)
      onSaved(savedNoteId, newSourceId)
    },
  )
}

@Composable
private fun InkAnnotationHost(
  controller: InkAnnotationController,
  onBack: () -> Unit,
  onSaved: (noteId: String, newSourceId: String) -> Unit,
) {
  val state by controller.uiState.collectAsStateWithLifecycle()
  dev.pampa.pampanotes.security.PersonalNoteLockGuard(
    noteId = state.noteId,
    onBack = onBack,
  ) {
    InkAnnotationHostBody(
      controller = controller,
      state = state,
      onBack = onBack,
      onSaved = onSaved,
    )
  }
}

@Composable
private fun InkAnnotationHostBody(
  controller: InkAnnotationController,
  state: InkAnnotationUiState,
  onBack: () -> Unit,
  onSaved: (noteId: String, newSourceId: String) -> Unit,
) {
  val context = LocalContext.current
  val resources = LocalResources.current
  val notifications = LocalFluidNotificationHostState.current
  val localScope = rememberCoroutineScope()
  val notifyScope = LocalAppCoroutineScope.current ?: localScope

  fun notify(message: String, tone: FluidNotificationTone) {
    notifyScope.launch(start = CoroutineStart.UNDISPATCHED) {
      notifications?.show(
        FluidNotification(
          id = "ink-${UUID.randomUUID()}",
          title = "",
          message = message,
          tone = tone,
          replaceGroup = "ink-save",
        ),
      )
    }
  }

  LaunchedEffect(controller) {
    controller.events.collect { event ->
      when (event) {
        is InkAnnotationEvent.Saved -> {
          notify(resources.getString(R.string.ink_saved_notice), FluidNotificationTone.Success)
          onSaved(event.noteId, event.sourceId)
        }
        is InkAnnotationEvent.SaveFailed -> {
          notify(formatInkError(resources, event), FluidNotificationTone.Error)
        }
      }
    }
  }

  LaunchedEffect(state.target) {
    if (state.target == InkTarget.Missing) {
      controller.clearDraft()
      notify(resources.getString(R.string.ink_open_failed), FluidNotificationTone.Error)
      onBack()
    }
  }

  InkAnnotationScreen(
    state = state,
    onCancel = {
      controller.clearDraft()
      onBack()
    },
    onStrokesChanged = controller::persistDraft,
    onDone = { sheet, strokes ->
      controller.save(
        context = context.applicationContext,
        sheet = sheet,
        strokes = strokes,
        annotatedSuffix = resources.getString(R.string.ink_annotated_suffix),
        sketchPrefix = resources.getString(R.string.ink_sketch_prefix),
      )
    },
  )
}

private fun formatInkError(resources: Resources, failure: InkAnnotationEvent.SaveFailed): String = when (failure.kind) {
  InkFailureKind.SHEET_UNAVAILABLE ->
    resources.getString(R.string.ink_save_failed, resources.getString(R.string.ink_error_sheet_unavailable))
  InkFailureKind.INVALID_NOTE ->
    resources.getString(R.string.ink_save_failed, resources.getString(R.string.ink_error_invalid_note))
  InkFailureKind.EMPTY_OUTPUT ->
    resources.getString(R.string.ink_save_failed, resources.getString(R.string.ink_error_empty_output))
  InkFailureKind.GENERIC ->
    failure.detail?.takeIf { it.isNotBlank() }?.let { resources.getString(R.string.ink_save_failed, it) }
      ?: resources.getString(R.string.ink_save_failed_generic)
}

@Composable
internal fun InkAnnotationScreen(
  state: InkAnnotationUiState,
  onCancel: () -> Unit,
  onDone: (FluidInkSheet, List<FluidInkStroke>) -> Unit,
  modifier: Modifier = Modifier,
  onStrokesChanged: (revision: Int, strokes: List<FluidInkStroke>) -> Unit = { _, _ -> },
) {
  val target = state.target
  if (target is InkTarget.Loading || target is InkTarget.Missing) {
    Box(
      modifier = modifier
        .fillMaxSize()
        .background(MaterialTheme.colorScheme.surfaceContainerHighest)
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
    FluidBackHandler(enabled = target is InkTarget.Loading) {}
    return
  }

  val initialStrokes = when (target) {
    is InkTarget.BlankSketch -> target.initialStrokes
    is InkTarget.ImageSource -> target.initialStrokes
    is InkTarget.PdfSource -> target.initialStrokes
    InkTarget.Loading, InkTarget.Missing -> emptyList()
  }
  val inkState = rememberFluidInkState(initial = initialStrokes)

  LaunchedEffect(inkState.revision) {
    if (inkState.revision > 0) {
      onStrokesChanged(inkState.revision, inkState.strokes.toList())
    }
  }

  val title = when (target) {
    is InkTarget.ImageSource -> target.source.originalName
    is InkTarget.PdfSource -> target.source.originalName
    is InkTarget.BlankSketch -> target.titleOverride ?: stringResource(R.string.ink_new_sketch_title)
    InkTarget.Loading, InkTarget.Missing -> null
  }

  val sheetLoad: FluidInkSheetLoad = when (target) {
    is InkTarget.BlankSketch -> remember {
      FluidInkSheetLoad.Ready(FluidInkSheet.blank(size = InkAnnotationController.A4_SHEET_SIZE))
    }
    is InkTarget.ImageSource -> rememberFluidInkImageSheet(Uri.fromFile(target.file))
    is InkTarget.PdfSource -> when {
      target.openError != null -> FluidInkSheetLoad.Failed(target.openError)
      target.pageSource != null -> rememberFluidInkPdfSheet(source = target.pageSource)
      else -> rememberFluidInkPdfSheet(Uri.fromFile(target.file))
    }
    InkTarget.Loading, InkTarget.Missing -> FluidInkSheetLoad.Loading
  }

  Box(modifier = modifier.fillMaxSize()) {
    FluidInkEditor(
      state = inkState,
      sheet = sheetLoad,
      onCancel = { if (!state.saving) onCancel() },
      onDone = {
        val ready = (sheetLoad as? FluidInkSheetLoad.Ready)?.sheet ?: return@FluidInkEditor
        if (!state.saving) {
          onDone(ready, inkState.strokes.toList())
        }
      },
      title = title,
      busy = state.saving,
      modifier = Modifier.fillMaxSize(),
    )
    if (state.saving) {
      Box(
        modifier = Modifier
          .fillMaxSize()
          .pointerInput(Unit) {
            awaitPointerEventScope {
              while (true) {
                awaitPointerEvent().changes.forEach { it.consume() }
              }
            }
          },
      )
      // Entra in composizione solo quando `saving` diventa vero, registrandosi per ultimo sul dispatcher.
      FluidBackHandler(enabled = true) {}
    }
  }
}
