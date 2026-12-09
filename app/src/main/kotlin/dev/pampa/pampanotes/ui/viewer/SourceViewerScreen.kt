package dev.pampa.pampanotes.ui.viewer

import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.FileProvider
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.antigravity.fluidengine.ui.fluid.FluidSpinner
import dev.antigravity.fluidengine.ui.fluid.icons.Edit
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.security.LocalFluidAppLock
import dev.antigravity.fluidengine.ui.fluid.share.FluidOpenWith
import dev.antigravity.fluidengine.ui.fluid.share.FluidShareItem
import dev.antigravity.fluidengine.ui.fluid.share.FluidShareSheet
import dev.pampa.pampanotes.security.LocalRecordingsLock
import dev.pampa.pampanotes.security.allowLeavingApp
import dev.pampa.pampanotes.security.cancelLeavingApp
import dev.pampa.pampanotes.security.rememberShareSheetLockGuard
import dev.antigravity.fluidengine.ui.fluid.share.rememberFluidNoOtherAppNotice
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidFileViewer
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidPagePassword
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidPageSource
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidViewerContent
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidViewerInfo
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidViewerInfoProvider
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidViewerInfoRow
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidViewerInfoSection
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidViewerResumeProvider
import dev.antigravity.fluidengine.viewer.FluidViewerFile
import dev.antigravity.fluidengine.viewer.FluidViewerFileCommands
import dev.antigravity.fluidengine.viewer.FluidViewerLiveDetails
import dev.antigravity.fluidengine.viewer.FluidViewerOptions
import dev.antigravity.fluidengine.viewer.FluidViewerOutgoing
import dev.antigravity.fluidengine.viewer.fileActions
import dev.antigravity.fluidengine.viewer.rememberFluidViewerFiles
import dev.antigravity.fluidengine.viewer.rememberFluidViewerResume
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.db.SourceDao
import dev.pampa.pampanotes.core.db.SourceEntity
import dev.pampa.pampanotes.core.db.SourceKind
import dev.pampa.pampanotes.core.files.AppFiles
import dev.pampa.pampanotes.core.files.FilesInUse
import dev.pampa.pampanotes.ui.common.CloseWhenGone
import dev.pampa.pampanotes.ui.ink.InkSessionStore
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.produceState
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaHomeMark
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaStrings
import dev.antigravity.fluidengine.aiui.aria.rememberFluidAskAriaState
import dev.antigravity.fluidengine.ui.fluid.fluidLanguage
import dev.pampa.pampanotes.ui.aria.AriaSourceText
import dev.pampa.pampanotes.ui.aria.AskAriaSession
import dev.pampa.pampanotes.ui.aria.AskAriaViewModel
import dev.pampa.pampanotes.ui.aria.PampaAriaPages
import dev.pampa.pampanotes.ui.aria.PampaAskAriaOverlay
import dev.pampa.pampanotes.ui.aria.rememberAriaUnavailable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn

/** Chiave nel `SavedStateHandle` della voce di navigazione per conservare la fonte corrente in `syncPanes`. */
internal const val VIEWER_CURRENT_SOURCE_ID = "viewerCurrentSourceId"

/** Un allegato della nota pronto per essere aperto in [FluidFileViewer]. */
data class ViewerSourceItem(
  val source: SourceEntity,
  val file: File,
) {
  val annotatable: Boolean get() = isAnnotatableSource(source)
}

data class SourceViewerUiState(
  val noteId: String = "",
  val items: List<ViewerSourceItem> = emptyList(),
  val initialIndex: Int = 0,
  /**
   * Cresce solo se una rimozione prima del documento corrente ne sposta l'indice, cosi' il pager
   * si riancora sullo stesso documento invece di saltare al successivo.
   */
  val anchorRevision: Int = 0,
  val loading: Boolean = true,
)

/** Vero per le fonti che `engine-ink` sa annotare (immagini, pagine a mano e PDF). */
internal fun isAnnotatableSource(source: SourceEntity): Boolean =
  source.kind == SourceKind.PDF ||
    source.kind == SourceKind.IMAGE ||
    source.mime.equals("application/pdf", ignoreCase = true) ||
    source.mime.startsWith("image/", ignoreCase = true)

@HiltViewModel
class SourceViewerViewModel @Inject constructor(
  private val savedStateHandle: SavedStateHandle,
  sources: SourceDao,
  private val files: AppFiles,
  private val inUse: FilesInUse,
  private val inkSessions: InkSessionStore,
) : ViewModel() {

  private val noteId: String = savedStateHandle.get<String>("noteId").orEmpty()
  private val initialSourceId: String = savedStateHandle.get<String>("sourceId").orEmpty()
  private var heldFiles: Set<String> = emptySet()
  private var resolvedHandwritingScope: Boolean? = null
  private val stableOrder = ArrayList<String>()
  private var currentSourceId: String =
    savedStateHandle.get<String>(VIEWER_CURRENT_SOURCE_ID)?.takeIf { it.isNotBlank() } ?: initialSourceId
  private var lastAnchoredIndex: Int? = null
  private var anchorRevision: Int = 0
  private var lastLiveState: SourceViewerUiState? = null
  private val registeredSharedPdfs = ArrayList<Pair<String, FluidPageSource>>()

  val uiState: StateFlow<SourceViewerUiState> = combine(
    sources.observeByNote(noteId),
    inkSessions.leasedKeys,
  ) { all, leased ->
    val noteHasLease = leased.any { it.noteId == noteId }
    // Finche' `engine-ink` ha un lease attivo su un PDF aperto da questo visore, congeliamo la
    // lista esposta a `FluidViewerFiles` cosi' uno sync non puo' spostare indici o chiudere il PDF.
    val frozen = lastLiveState
    if (noteHasLease && frozen != null && !frozen.loading && frozen.items.isNotEmpty()) {
      return@combine frozen
    }
    val target = all.firstOrNull { it.id == currentSourceId } ?: all.firstOrNull { it.id == initialSourceId }
    val viewingHandwriting = resolvedHandwritingScope ?: run {
      if (target == null) {
        return@combine SourceViewerUiState(
          noteId = noteId,
          items = emptyList(),
          initialIndex = 0,
          anchorRevision = anchorRevision,
          loading = false,
        )
      }
      (target.derivedFromId != null).also { resolvedHandwritingScope = it }
    }
    val scoped = if (viewingHandwriting) {
      all.filter { it.derivedFromId != null }.sortedWith(compareBy({ it.importedAt }, { it.originalName }))
    } else {
      all.filter { it.derivedFromId == null }
    }
    val availableById = LinkedHashMap<String, ViewerSourceItem>()
    for (source in scoped) {
      val stored = source.storedFileName ?: continue
      val file = files.sourceFile(stored)
      if (file.exists()) availableById[source.id] = ViewerSourceItem(source, file)
    }
    // Ordine stabile: gli elementi gia' visti restano al loro posto e i nuovi arrivi (sync,
    // annotazioni, scansioni) entrano in coda senza mai spostare l'indice del pager aperto.
    if (stableOrder.isEmpty()) {
      stableOrder.addAll(availableById.keys)
    } else {
      stableOrder.retainAll(availableById.keys)
      for (id in availableById.keys) {
        if (id !in stableOrder) stableOrder.add(id)
      }
    }
    val items = stableOrder.mapNotNull { availableById[it] }
    val anchored = items.indexOfFirst { it.source.id == currentSourceId }
    val idx = when {
      anchored >= 0 -> anchored
      items.isEmpty() -> 0
      else -> (lastAnchoredIndex ?: 0).coerceIn(0, items.lastIndex)
    }
    if (items.isNotEmpty()) {
      val prevIdx = lastAnchoredIndex
      if (prevIdx != null && anchored >= 0 && anchored != prevIdx) {
        anchorRevision++
      }
      lastAnchoredIndex = idx
      currentSourceId = items[idx].source.id
      savedStateHandle[VIEWER_CURRENT_SOURCE_ID] = currentSourceId
    }
    SourceViewerUiState(
      noteId = noteId,
      items = items,
      initialIndex = idx,
      anchorRevision = anchorRevision,
      loading = false,
    ).also { lastLiveState = it }
  }
    .onEach { state -> holdFiles(state.items) }
    .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SourceViewerUiState(noteId = noteId))

  fun onPageChanged(index: Int) {
    val item = uiState.value.items.getOrNull(index) ?: return
    currentSourceId = item.source.id
    lastAnchoredIndex = index
    savedStateHandle[VIEWER_CURRENT_SOURCE_ID] = currentSourceId
  }

  /**
   * Sostituisce qualunque sessione PDFium registrata prima da questo visore con quella della
   * pagina attualmente visibile (o pulisce tutto se [pageSource] e' `null`): cosi' un renderer
   * espulso dalla finestra del pager (`FluidViewerFiles.evict`) non resta mai nello store.
   */
  fun replaceSharedPdf(sourceId: String, pageSource: FluidPageSource?) {
    clearSharedPdfs()
    if (pageSource != null) {
      inkSessions.registerSharedPdf(noteId, sourceId, pageSource)
      registeredSharedPdfs += (sourceId to pageSource)
    } else {
      inkSessions.unregisterSharedPdf(noteId, sourceId)
    }
  }

  /**
   * Pulisce le sessioni condivise di altre pagine, mantenendo quella di [keepSourceId] se
   * `settledPage` si sta ancora assestando sullo stesso PDF appena selezionato per «Annota».
   */
  fun clearSharedPdfsExcept(keepSourceId: String?) {
    if (keepSourceId == null) {
      clearSharedPdfs()
      return
    }
    val iter = registeredSharedPdfs.iterator()
    while (iter.hasNext()) {
      val (sourceId, pageSource) = iter.next()
      if (sourceId != keepSourceId) {
        inkSessions.unregisterSharedPdf(noteId, sourceId, pageSource)
        iter.remove()
      }
    }
  }

  fun clearSharedPdfs() {
    for ((sourceId, pageSource) in registeredSharedPdfs) {
      inkSessions.unregisterSharedPdf(noteId, sourceId, pageSource)
    }
    registeredSharedPdfs.clear()
  }

  private fun holdFiles(items: List<ViewerSourceItem>) {
    val names = items.mapNotNullTo(HashSet()) { it.source.storedFileName?.let(FilesInUse::source) }
    inUse.release(heldFiles - names, owner = this)
    if (names.isNotEmpty()) inUse.hold(names, HOLD_MS, owner = this)
    heldFiles = names
  }

  override fun onCleared() {
    clearSharedPdfs()
    inUse.release(heldFiles, owner = this)
    heldFiles = emptySet()
    super.onCleared()
  }

  private companion object {
    const val HOLD_MS = 12 * 60 * 60 * 1000L
  }
}

@Composable
fun SourceViewerRoute(
  onBack: () -> Unit,
  onAnnotate: (noteId: String, sourceId: String) -> Unit,
  onCurrentSourceChanged: (String) -> Unit = {},
  viewModel: SourceViewerViewModel = hiltViewModel(),
  ariaViewModel: AskAriaViewModel = hiltViewModel(),
) {
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  // Wave C · «Chiedi ad Aria» sulla fonte aperta: la sessione e la nota madre (titolo, sezione).
  androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
    ariaViewModel.session.refreshStatus()
  }
  val noteInfo by produceState<AskAriaViewModel.NoteInfo?>(null, state.noteId) {
    value = ariaViewModel.noteInfo(state.noteId)
  }
  CloseWhenGone(gone = !state.loading && state.items.isEmpty(), onBack = onBack)
  // Riporta sulla voce dello stack anche eventuali riancoraggi automatici (es. documento eliminato
  // da sync): cosi' `syncPanes` non ricostruisce mai la rotta con un id gia' rimosso.
  LaunchedEffect(state.items, state.initialIndex) {
    state.items.getOrNull(state.initialIndex)?.source?.id?.let(onCurrentSourceChanged)
  }
  DisposableEffect(viewModel) {
    onDispose { viewModel.clearSharedPdfs() }
  }
  // Il visore e' in sola lettura e la modalita' presentazione PPTX/ODP apre una finestra Dialog
  // separata: smontarlo al blocco (`preserveWhenLocked = false`) chiude subito anche le slide.
  dev.pampa.pampanotes.security.PersonalNoteLockGuard(
    noteId = state.noteId,
    onBack = onBack,
    preserveWhenLocked = false,
  ) {
    SourceViewerScreen(
      state = state,
      onBack = onBack,
      onPageChanged = { index ->
        val pageSourceId = state.items.getOrNull(index)?.source?.id
        viewModel.clearSharedPdfsExcept(pageSourceId)
        viewModel.onPageChanged(index)
        pageSourceId?.let(onCurrentSourceChanged)
      },
      onAnnotate = { sourceId, sharedPdf ->
        viewModel.replaceSharedPdf(sourceId, sharedPdf)
        onAnnotate(state.noteId, sourceId)
      },
      ariaSession = ariaViewModel.session,
      noteInfo = noteInfo,
    )
  }
}

@Composable
internal fun SourceViewerScreen(
  state: SourceViewerUiState,
  onBack: () -> Unit,
  onAnnotate: (sourceId: String, sharedPdf: FluidPageSource?) -> Unit,
  modifier: Modifier = Modifier,
  onPageChanged: (Int) -> Unit = {},
  /** Wave C · «Chiedi ad Aria» sulla fonte aperta; null: niente tasto (le prove del visore lo lasciano fuori). */
  ariaSession: AskAriaSession? = null,
  /** La nota madre: titolo e sezione, per la pagina di Aria. */
  noteInfo: AskAriaViewModel.NoteInfo? = null,
) {
  if (state.loading || state.items.isEmpty()) {
    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
      FluidSpinner()
    }
    return
  }
  val context = LocalContext.current
  val annotateLabel = stringResource(R.string.viewer_annotate)
  val detailsSectionTitle = stringResource(R.string.viewer_details_section)
  val noOtherApp = rememberFluidNoOtherAppNotice()
  var sharingItem by remember { mutableStateOf<FluidShareItem?>(null) }

  val viewerFiles = remember(state.items) {
    state.items.map { item ->
      FluidViewerFile(
        uri = Uri.fromFile(item.file),
        name = item.source.originalName,
        mimeType = item.source.mime.ifBlank { null },
        sizeBytes = item.source.sizeBytes.takeIf { it >= 0L },
        modifiedAtMillis = item.source.importedAt.takeIf { it > 0L },
        revision = item.source.sha256.ifBlank { null },
      )
    }
  }
  val itemByUri = remember(state.items) {
    state.items.associateBy { Uri.fromFile(it.file) }
  }
  val shareableUriOf: (FluidViewerFile) -> Uri? = remember(context, itemByUri) {
    { file ->
      val local = itemByUri[file.uri]?.file
      if (local == null) {
        null
      } else {
        runCatching {
          FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", local)
        }.getOrNull()
      }
    }
  }
  val appLock = LocalFluidAppLock.current
  val recordingsLock = LocalRecordingsLock.current
  // Passiamo `openWith` e `share` anche a `rememberFluidViewerFiles` cosi' la pagina «Nessuna
  // anteprima» (es. `.sdocx` o PDF rotti) mostra subito i tasti «Apri con…» e «Condividi».
  val files = rememberFluidViewerFiles(
    files = viewerFiles,
    options = remember { FluidViewerOptions(readOnly = true) },
    openWith = { file ->
      val contentUri = shareableUriOf(file) ?: return@rememberFluidViewerFiles
      allowLeavingApp(appLock, recordingsLock)
      FluidOpenWith.openWith(
        context = context,
        uri = contentUri,
        mimeType = file.mimeType ?: "*/*",
        title = file.name,
        onNoOtherApp = {
          cancelLeavingApp(appLock, recordingsLock)
          noOtherApp(file.name)
        },
      )
    },
    share = { file ->
      val contentUri = shareableUriOf(file) ?: return@rememberFluidViewerFiles
      sharingItem = FluidShareItem.file(
        uri = contentUri,
        fileName = file.name,
        mimeType = file.mimeType ?: "*/*",
        sizeBytes = file.sizeBytes,
      )
    },
  )
  val commands = remember(shareableUriOf) {
    FluidViewerFileCommands(
      outgoing = { file, _ ->
        val contentUri = shareableUriOf(file) ?: return@FluidViewerFileCommands null
        FluidViewerOutgoing(contentUri)
      },
    )
  }
  val resume = rememberFluidViewerResume(
    files = files,
    key = { file -> itemByUri[file.uri]?.source?.id?.let { "pampa-source:$it" } ?: file.uri.toString() },
  )

  // Wave C · La pagina di Aria segue la fonte in vista: titolo, tipo, nota madre e, per testo e Markdown, un estratto
  // letto qui (fuori dal thread della UI). Nessun file parte verso PampAI (`file = null`, D-07: scelta di Alessio, anche se R36 lo permette).
  var currentIndex by remember(state.anchorRevision) { mutableIntStateOf(state.initialIndex) }
  val currentItem = state.items.getOrNull(currentIndex) ?: state.items.getOrNull(state.initialIndex)
  val aria = rememberFluidAskAriaState()
  val ariaStatus = ariaSession?.status?.collectAsStateWithLifecycle()?.value
  val ariaUnavailable = ariaSession?.let { rememberAriaUnavailable(ariaStatus, it) }
  val ariaLanguage = fluidLanguage()
  val ariaStrings = FluidAskAriaStrings.of(ariaLanguage)
  val recordingsLockForAria = LocalRecordingsLock.current
  val contentLockedForAria = dev.pampa.pampanotes.security.LocalPersonalContentLocked.current
  val recordingsUnlockedForAria = recordingsLockForAria?.unlocked?.collectAsStateWithLifecycle()?.value == true
  // Fail-closed: se il contenuto personale e' oscurato, o finche' `noteInfo` non e' risolto con Registrazioni bloccata,
  // non si legge ne' si espone nulla della fonte ad Aria.
  val sourceAriaBlocked = contentLockedForAria ||
    (noteInfo == null && !recordingsUnlockedForAria) ||
    (noteInfo?.personal == true && noteInfo?.lockRecordingsSection != false && !recordingsUnlockedForAria)
  val sourceExcerpt by produceState<String?>(null, currentItem?.source?.id, currentItem?.file, ariaSession != null, sourceAriaBlocked) {
    val item = currentItem
    value = null
    value = if (!sourceAriaBlocked && ariaSession != null && item != null && AriaSourceText.isTextual(item.source)) {
      withContext(Dispatchers.IO) { AriaSourceText.read(item.file) }
    } else {
      null
    }
  }
  val ariaPageAt: (() -> dev.antigravity.fluidengine.ai.bridge.assist.AiAssistPage?)? =
    if (currentItem != null && !sourceAriaBlocked) {
      {
        val item = currentItem
        val info = noteInfo
        val liveUnlocked = recordingsLockForAria?.isEffectivelyUnlocked() == true
        val liveBlocked = contentLockedForAria ||
          (info == null && !liveUnlocked) ||
          (info?.personal == true && info.lockRecordingsSection && !liveUnlocked)
        if (liveBlocked) {
          null
        } else {
          PampaAriaPages.forSource(
            noteId = item.source.noteId,
            fileName = item.source.originalName,
            kindLabel = item.source.kind.name,
            mime = item.source.mime,
            noteTitle = info?.title,
            excerpt = sourceExcerpt,
            personal = info?.personal == true,
            recordingsLocked = false,
            language = ariaLanguage.tag,
          )
        }
      }
    } else {
      null
    }
  val ariaSuggestions = listOf(
    stringResource(R.string.aria_suggest_source_summary),
    stringResource(R.string.aria_suggest_source_explain),
    stringResource(R.string.aria_suggest_source_link),
  )

  FluidViewerResumeProvider(resume) {
    FluidViewerInfoProvider(
      info = { index ->
        val item = state.items.getOrNull(index) ?: return@FluidViewerInfoProvider null
        val doc = files.document(index)
        val rawDetails = doc?.details
        val detailRows = (if (rawDetails is FluidViewerLiveDetails) rawDetails.current else rawDetails.orEmpty())
          .groupBy { it.section }
          .map { (sectionTitle, rows) ->
            FluidViewerInfoSection(
              title = sectionTitle ?: detailsSectionTitle,
              rows = rows.map { FluidViewerInfoRow(it.label, it.value) },
            )
          }
        val facts = buildList {
          doc?.type?.label?.takeIf { it.isNotBlank() }?.let(::add)
        }
        FluidViewerInfo(
          file = viewerFiles[index].info,
          title = item.source.originalName,
          subtitle = item.source.detail,
          facts = facts,
          sections = detailRows,
        )
      },
    ) {
      key(state.anchorRevision) {
        FluidFileViewer(
          count = files.count,
          initial = state.initialIndex,
          content = files::content,
          onBack = onBack,
          onPageChange = { index ->
            currentIndex = index
            onPageChanged(index)
          },
          modifier = modifier,
          fileActions = { index -> files.fileActions(index, commands) },
          overlay = { backdrop ->
            if (ariaSession != null) {
              PampaAskAriaOverlay(
                state = aria,
                session = ariaSession,
                backdrop = backdrop,
                page = null,
                suggestions = ariaSuggestions,
                pageAt = ariaPageAt,
              )
            }
          },
          toolbar = { index ->
            if (ariaSession != null) {
              item(
                id = "aria",
                label = ariaStrings.ask,
                onClick = { aria.onHome() },
              ) {
                FluidAskAriaHomeMark(
                  state = aria,
                  announce = false,
                  unavailable = ariaUnavailable,
                )
              }
            }
            val item = state.items.getOrNull(index)
            val doc = files.document(index)
            val pageSource = (doc?.content as? FluidViewerContent.Pages)?.source
            val lockedPdf = (pageSource as? FluidPagePassword)?.locked == true
            if (item != null && item.annotatable && !lockedPdf) {
              button(
                id = "annotate",
                icon = FluidIcons.Edit,
                label = annotateLabel,
                onClick = {
                  val shared = pageSource?.takeIf { it.countFinal && it.count > 0 }
                  onAnnotate(item.source.id, shared)
                },
              )
            }
          },
        )
      }
    }
  }

  val contentLocked = dev.pampa.pampanotes.security.LocalPersonalContentLocked.current
  val visibleSharingItem = if (contentLocked) null else sharingItem
  val shareLockGuard = rememberShareSheetLockGuard(visibleSharingItem != null)
  FluidShareSheet(
    item = visibleSharingItem,
    onShared = shareLockGuard::onOutcome,
    onDismissRequest = { sharingItem = null },
  )
}
