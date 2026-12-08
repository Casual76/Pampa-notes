package dev.pampa.pampanotes.ui.note

import dev.pampa.pampanotes.ui.share.ShareSheet
import java.io.File
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import dev.pampa.pampanotes.ui.common.SelectionMark
import dev.pampa.pampanotes.ui.common.TranscribeOptionsSheet
import dev.pampa.pampanotes.ui.common.rememberSelection
import dev.pampa.pampanotes.ui.common.rememberSelectionLabels
import dev.pampa.pampanotes.core.transcription.TranscribeOverrides
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.antigravity.fluidengine.ui.fluid.FluidAlert
import dev.antigravity.fluidengine.ui.fluid.FluidAlertAction
import dev.antigravity.fluidengine.ui.fluid.FluidAmbient
import dev.antigravity.fluidengine.ui.fluid.FluidGlassTabs
import dev.antigravity.fluidengine.ui.fluid.FluidHeroTone
import dev.antigravity.fluidengine.ui.fluid.FluidContextAction
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidNotification
import dev.antigravity.fluidengine.ui.fluid.FluidNotificationTone
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.LocalFluidNotificationHostState
import dev.antigravity.fluidengine.ui.fluid.icons.AutoAwesome
import dev.antigravity.fluidengine.ui.fluid.icons.CheckCircle
import dev.antigravity.fluidengine.ui.fluid.icons.CloudUpload
import dev.antigravity.fluidengine.ui.fluid.icons.Computer
import dev.antigravity.fluidengine.ui.fluid.icons.Delete
import dev.antigravity.fluidengine.ui.fluid.icons.DocumentScanner
import dev.antigravity.fluidengine.ui.fluid.icons.Download
import dev.antigravity.fluidengine.ui.fluid.icons.Edit
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Insights
import dev.antigravity.fluidengine.ui.fluid.icons.IosShare
import dev.antigravity.fluidengine.ui.fluid.icons.Link
import dev.antigravity.fluidengine.ui.fluid.icons.Mic
import dev.antigravity.fluidengine.ui.fluid.icons.MoreHoriz
import dev.antigravity.fluidengine.ui.fluid.icons.MoreVert
import dev.antigravity.fluidengine.ui.fluid.fluidContextMenuAnchor
import androidx.compose.ui.platform.testTag
import dev.antigravity.fluidengine.ui.fluid.icons.Palette
import dev.antigravity.fluidengine.ui.fluid.icons.Refresh
import dev.antigravity.fluidengine.ui.fluid.icons.Star
import dev.antigravity.fluidengine.ui.fluid.toolbar.FluidButtonRole
import dev.antigravity.fluidengine.ui.fluid.toolbar.FluidSelectionBarPlacement
import dev.antigravity.fluidengine.ui.fluid.toolbar.FluidToolbarPlacement
import dev.antigravity.fluidengine.ui.fluid.toolbar.selection
import dev.antigravity.fluidengine.ui.theme.FluidCard
import dev.antigravity.fluidengine.ui.theme.FluidEmptyState
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.theme.FluidStatusBadge
import dev.antigravity.fluidengine.ui.theme.FluidTone
import dev.antigravity.fluidengine.ui.theme.FluidInlineMessage
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.export.ExportScope
import dev.pampa.pampanotes.ui.export.ExportSheet
import dev.pampa.pampanotes.core.db.SourceEntity
import dev.pampa.pampanotes.core.db.SourceKind
import dev.pampa.pampanotes.core.db.SourceStatus
import dev.pampa.pampanotes.core.repo.FailedJobs
import dev.pampa.pampanotes.ui.common.Formats
import dev.pampa.pampanotes.ui.common.CloseWhenGone
import dev.pampa.pampanotes.ui.common.JobProgressBars
import dev.pampa.pampanotes.ui.common.jobErrorText
import dev.pampa.pampanotes.ui.common.jobPhaseText
import dev.pampa.pampanotes.ui.common.MarkdownText
import dev.pampa.pampanotes.ui.common.rememberComputerOnly
import dev.pampa.pampanotes.ui.common.rememberPullToSync
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalResources
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaHomeMark
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaState
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaStrings
import dev.antigravity.fluidengine.aiui.aria.fluidAskAriaPage
import dev.antigravity.fluidengine.aiui.aria.rememberFluidAskAriaState
import dev.antigravity.fluidengine.ui.fluid.FluidSectionHeader
import dev.antigravity.fluidengine.ui.fluid.fluidLanguage
import dev.pampa.pampanotes.ui.aria.AriaSelectableRegion
import dev.pampa.pampanotes.ui.aria.AriaSelectionCapture
import dev.pampa.pampanotes.ui.aria.AriaVisibleText
import dev.pampa.pampanotes.ui.aria.AriaWords
import dev.pampa.pampanotes.ui.aria.AskAriaSession
import dev.pampa.pampanotes.ui.aria.PampaAriaPages
import dev.pampa.pampanotes.ui.aria.PampaAskAriaOverlay
import dev.pampa.pampanotes.ui.aria.openForSelection
import dev.pampa.pampanotes.ui.aria.rememberAriaSelectionCapture
import dev.pampa.pampanotes.ui.aria.rememberAriaUnavailable
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistPage
import dev.pampa.pampanotes.ui.share.PampaDeviceHandoff
import dev.pampa.pampanotes.ui.share.PampaLinks
import dev.pampa.pampanotes.ui.share.rememberPampaHandoff
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.derivedStateOf
import dev.pampa.pampanotes.ui.common.LocalAppCoroutineScope
import dev.pampa.pampanotes.ui.common.NavPreviewCache
import dev.pampa.pampanotes.ui.common.ReportSubject
import dev.pampa.pampanotes.ui.common.asSubject
import dev.pampa.pampanotes.ui.common.rememberOnceOpened
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

@Composable
fun NoteRoute(
  initialTab: String?,
  onBack: () -> Unit,
  onEdit: (String) -> Unit,
  onOpenSession: (String) -> Unit,
  onImportInto: (String) -> Unit,
  /** Una sessione aperta a un momento preciso: il piu' forte, dalle statistiche. */
  onOpenSessionAt: (String, Long) -> Unit,
  onOpenSourceViewer: (noteId: String, sourceId: String) -> Unit = { _, _ -> },
  onScanDocument: (noteId: String) -> Unit = {},
  onNewSketch: (noteId: String) -> Unit = {},
  onRecordVoice: (noteId: String, noteTitle: String) -> Unit = { _, _ -> },
  viewModel: NoteViewModel = hiltViewModel(),
) {
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  val recordingsUnlocked by viewModel.recordingsUnlocked.collectAsStateWithLifecycle()
  if (state.personal && state.lockRecordingsSection && !recordingsUnlocked) {
    dev.pampa.pampanotes.security.RecordingsLockedScreen(
      recordingsLock = viewModel.recordingsLock,
      onBack = onBack,
    )
    return
  }
  var relayOpen by remember { mutableStateOf(false) }
  if (rememberOnceOpened(relayOpen)) {
    dev.pampa.pampanotes.ui.cloudrelay.CloudRelaySheet(visible = relayOpen, onDismiss = { relayOpen = false })
  }
  androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
    viewModel.refreshAvailability()
    viewModel.aria.refreshStatus()
  }
  // Le stringhe dalle risorse osservabili, non dal contesto: cambiano con la lingua e il tema.
  val resources = LocalResources.current
  val notifications = LocalFluidNotificationHostState.current
  val captureOpen by rememberUpdatedState(dev.pampa.pampanotes.ui.nav.LocalCaptureOverlayOpen.current)
  val localScope = rememberCoroutineScope()
  val notifyScope = LocalAppCoroutineScope.current ?: localScope
  fun notify(group: String, message: String, tone: FluidNotificationTone = FluidNotificationTone.Info) {
    notifyScope.launch(start = CoroutineStart.UNDISPATCHED) {
      notifications?.show(
        FluidNotification(
          id = "$group-${java.util.UUID.randomUUID()}",
          title = "",
          message = message,
          tone = tone,
          replaceGroup = group,
        ),
      )
    }
  }
  // «Ripara registrazioni» che sposterebbe parti di sessioni con una versione ripulita: quante.
  var repairAsks by remember { mutableStateOf<Int?>(null) }
  // `FluidNavHost` tiene composta la nota anche quando e' coperta da un'altra pagina: controlliamo
  // il lifecycle di navigazione (RESUMED) cosi' un prompt non compare mai sopra un'altra schermata.
  val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
  val repair = { allowRefined: Boolean ->
    viewModel.repairRecordings(
      allowRefined = allowRefined,
      onDone = { report ->
        if (report.outcome == dev.pampa.pampanotes.core.importing.SdocxRepairer.Outcome.NEEDS_CONFIRMATION) {
          if (lifecycleOwner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
            repairAsks = report.refined
          } else {
            notify("note-repair", resources.getString(R.string.note_repair_confirm_title), tone = FluidNotificationTone.Info)
          }
        } else {
          val message = when {
            report.outcome == dev.pampa.pampanotes.core.importing.SdocxRepairer.Outcome.PENDING && report.renamed + report.moved + report.redated == 0 ->
              resources.getString(R.string.note_repair_unavailable)
            report.renamed + report.moved + report.redated == 0 -> resources.getString(R.string.note_repair_nothing)
            else -> resources.getString(R.string.note_repair_done, report.renamed, report.moved + report.redated)
          }
          val tone = if (report.renamed + report.moved + report.redated > 0) FluidNotificationTone.Success else FluidNotificationTone.Info
          notify("note-repair", message, tone = tone)
        }
      },
      onError = { notify("note-repair", resources.getString(R.string.note_source_fetch_failed, it), tone = FluidNotificationTone.Error) },
    )
  }
  repairAsks?.let { count ->
    FluidAlert(
      onDismissRequest = { repairAsks = null },
      title = stringResource(R.string.note_repair_confirm_title),
      message = pluralStringResource(R.plurals.note_repair_confirm_message, count, count),
      actions = listOf(
        FluidAlertAction(
          label = stringResource(R.string.note_repair_confirm_action),
          emphasis = FluidAlertAction.Emphasis.Preferred,
          onClick = {
            repairAsks = null
            repair(true)
          },
        ),
        FluidAlertAction(label = stringResource(R.string.action_cancel), onClick = { repairAsks = null }),
      ),
    )
  }
  val preview = remember(viewModel.noteId) { NavPreviewCache.note(viewModel.noteId) }
  NoteScreen(
    state = state,
    preview = preview,
    ariaSession = viewModel.aria,
    initialTab = tabFromRoute(initialTab),
    onBack = onBack,
    onEdit = { state.note?.let { onEdit(it.id) } },
    onImport = { state.note?.let { onImportInto(it.id) } },
    onTogglePinned = viewModel::togglePinned,
    onDelete = { viewModel.delete(onBack) },
    onTranscribe = viewModel::transcribe,
    onRetranscribe = viewModel::retranscribe,
    onDeleteSessions = viewModel::deleteSessions,
    onCancelJob = viewModel::cancelJob,
    onDismissJob = viewModel::dismissJob,
    onOpenSession = onOpenSession,
    onOpenSessionAt = onOpenSessionAt,
    onRelayTransfer = { relayOpen = true },
    onOpenSource = { source ->
      val currentNoteId = state.note?.id ?: source.noteId
      viewModel.openSource(
        source,
        onReady = { _ ->
          if (!captureOpen && lifecycleOwner.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) {
            onOpenSourceViewer(currentNoteId, source.id)
          }
        },
        onError = { notify("note-source-error", resources.getString(R.string.note_source_fetch_failed, it), tone = FluidNotificationTone.Error) },
      )
    },
    onScanDocument = { state.note?.let { onScanDocument(it.id) } },
    onNewSketch = { state.note?.let { onNewSketch(it.id) } },
    onRecordVoice = { state.note?.let { onRecordVoice(it.id, it.title) } },
    onRederiveHandwriting = {
      notify("note-handwriting", resources.getString(R.string.note_handwriting_working))
      viewModel.rederiveHandwriting(
        onDone = { count ->
          val message = if (count == 0) resources.getString(R.string.note_handwriting_none)
          else resources.getQuantityString(R.plurals.note_handwriting_done, count, count)
          notify("note-handwriting", message, tone = if (count > 0) FluidNotificationTone.Success else FluidNotificationTone.Info)
        },
        onError = { notify("note-handwriting", resources.getString(R.string.note_source_fetch_failed, it), tone = FluidNotificationTone.Error) },
      )
    },
    onRepairRecordings = {
      notify("note-repair", resources.getString(R.string.note_repair_working))
      repair(false)
    },
  )
}

private fun tabFromRoute(value: String?): NoteTab = when (value) {
  "audio" -> NoteTab.AUDIO
  "fonti", "sources" -> NoteTab.SOURCES
  else -> NoteTab.TEXT
}

@Composable
internal fun NoteScreen(
  state: NoteUiState,
  preview: NavPreviewCache.NotePreview? = null,
  ariaSession: AskAriaSession,
  initialTab: NoteTab,
  onBack: () -> Unit,
  onEdit: () -> Unit,
  onImport: () -> Unit,
  onTogglePinned: () -> Unit,
  onDelete: () -> Unit,
  onTranscribe: (String) -> Unit,
  onRetranscribe: (Collection<String>, TranscribeOverrides?) -> Unit,
  onDeleteSessions: (Collection<String>) -> Unit,
  onCancelJob: (String) -> Unit,
  onDismissJob: (String) -> Unit,
  onOpenSession: (String) -> Unit,
  onOpenSessionAt: (String, Long) -> Unit,
  onRelayTransfer: () -> Unit,
  onOpenSource: (SourceEntity) -> Unit,
  onScanDocument: () -> Unit = {},
  onNewSketch: () -> Unit = {},
  onRecordVoice: () -> Unit = {},
  onRederiveHandwriting: () -> Unit,
  onRepairRecordings: () -> Unit,
  computerOnlyOverride: dev.pampa.pampanotes.ui.common.ComputerOnlyControls? = null,
  pullOverride: dev.pampa.pampanotes.ui.common.PullToSync? = null,
) {
  var tab by rememberSaveable { mutableStateOf(initialTab) }
  var confirmingDelete by remember { mutableStateOf(false) }
  var exporting by remember { mutableStateOf(false) }
  var sharing by remember { mutableStateOf(false) }
  var showingStats by remember { mutableStateOf(false) }
  val computerOnly = computerOnlyOverride ?: rememberComputerOnly()
  // Tirando giu' la nota si sincronizza: la trascrizione fatta sull'altro dispositivo arriva adesso.
  val pull = pullOverride ?: rememberPullToSync()
  // La selezione delle sessioni: barra dichiarata 4.0 con «Seleziona tutto» e capsula in basso.
  // Le sessioni con trascrizione in corso (qui o altrove) non sono selezionabili ne' con tocco ne'
  // con «Seleziona tutto» (stessa regola della lista righe in `sessionSelection`).
  val selection = rememberSelection()
  val selectionLabels = rememberSelectionLabels()
  val selecting = selection.active
  val selectableSessionIds = remember(state.sessions, state.activeJobs, state.elsewhere) {
    state.sessions.mapNotNull { session ->
      val id = session.session.id
      if (state.activeJobs[id] != null || state.elsewhere[id] != null) null else id
    }
  }
  val selectedFromState = selection.idsIn(selectableSessionIds)
  // Azioni rapide fuori dalla selezione (es. «Ritrascrivi tutte» o menu singolo) passano un insieme esplicito.
  var pendingSessionIds by remember { mutableStateOf<Set<String>?>(null) }
  val selected = pendingSessionIds ?: selectedFromState
  var confirmingRetranscribe by remember { mutableStateOf(false) }
  // «Ritrascrivi con le tue impostazioni»: le scelte valgono solo per questo giro.
  var choosingTranscribeOptions by remember { mutableStateOf(false) }
  var pendingDeleteSessionIds by remember { mutableStateOf<Set<String>?>(null) }
  val exitSelection = {
    pendingSessionIds = null
    selection.exit()
  }
  val effectivePreview = preview?.takeIf { state.loading && state.note == null && !state.personal }
  // La nota e' della sua materia: l'app prende quel colore gia' dal primo fotogramma.
  ReportSubject(state.folder?.takeUnless { state.personal }?.asSubject() ?: effectivePreview?.folder?.asSubject())

  val tabText = stringResource(R.string.note_tab_text)
  val tabAudio = stringResource(R.string.note_tab_audio)
  val tabSources = stringResource(R.string.note_tab_sources)
  val pinLabel = stringResource(R.string.note_pin)
  val unpinLabel = stringResource(R.string.note_unpin)
  val deleteLabel = stringResource(R.string.action_delete)
  val importLabel = stringResource(R.string.action_import)
  val exportLabel = stringResource(R.string.action_export)
  val editLabel = stringResource(R.string.note_edit)
  val shareLabel = stringResource(R.string.note_share)
  val statsLabel = stringResource(R.string.note_stats_title)
  val selectLabel = stringResource(R.string.action_select)
  val retranscribeLabel = stringResource(R.string.session_retranscribe)
  val rederiveLabel = stringResource(R.string.note_handwriting_rederive)
  val addAudioLabel = stringResource(R.string.note_add_audio)
  val retranscribeAllLabel = stringResource(R.string.note_retranscribe_all)
  val chooseSessionsLabel = stringResource(R.string.note_choose_sessions)
  val repairLabel = stringResource(R.string.note_repair)
  val relayLabel = stringResource(R.string.relay_send_note)
  val scanLabel = stringResource(R.string.note_scan_document)
  val sketchLabel = stringResource(R.string.note_new_sketch)
  val recordLabel = stringResource(R.string.recorder_action_record)
  val shareMenuLabel = stringResource(R.string.note_menu_share)
  val moreLabel = stringResource(R.string.action_more)
  // Wave C · «Continua su un altro dispositivo»: solo quando Pampa Store ha «I tuoi dispositivi» (niente rumore senza Store).
  val handoff = rememberPampaHandoff()
  val handoffLockedLabel = stringResource(R.string.handoff_locked)
  val recordingsLock = dev.pampa.pampanotes.security.LocalRecordingsLock.current
  val personalContentLocked = dev.pampa.pampanotes.security.LocalPersonalContentLocked.current
  val handoffNotifications = LocalFluidNotificationHostState.current
  val handoffScope = rememberCoroutineScope()
  val continueOnDevice: () -> Unit = continueOnDevice@{
    val note = state.note ?: return@continueOnDevice
    val locked = personalContentLocked ||
      (state.lockRecordingsSection && recordingsLock?.isEffectivelyUnlocked() != true)
    if (!PampaDeviceHandoff.allowed(personal = state.personal, recordingsLocked = locked)) {
      handoffScope.launch {
        handoffNotifications?.show(
          FluidNotification(id = "pampa-handoff-locked", title = "", message = handoffLockedLabel, tone = FluidNotificationTone.Warning),
        )
      }
    } else {
      handoff.send(PampaLinks.note(note.id), note.title)
    }
  }
  val menuLabels = NoteMenuLabels(
    add = stringResource(R.string.note_menu_add),
    record = recordLabel,
    sketch = sketchLabel,
    scan = scanLabel,
    importFile = importLabel,
    pin = pinLabel,
    unpin = unpinLabel,
    stats = statsLabel,
    tools = stringResource(R.string.note_menu_tools),
    repair = repairLabel,
    rederive = rederiveLabel,
    retranscribeAll = retranscribeAllLabel,
    chooseSessions = chooseSessionsLabel,
    delete = deleteLabel,
    shareLink = shareLabel,
    sendToDevices = relayLabel,
    continueOnDevice = if (handoff.available) stringResource(R.string.handoff_continue_on_device) else null,
  )

  val aria = rememberFluidAskAriaState()
  val ariaStatus by ariaSession.status.collectAsStateWithLifecycle()
  val ariaUnavailable = rememberAriaUnavailable(ariaStatus, ariaSession)
  val ariaLanguage = fluidLanguage()
  val ariaStrings = FluidAskAriaStrings.of(ariaLanguage)
  // Wave C · Aria vede cio' che e' in vista, non l'inizio della nota: lo scorrimento della lista dice quale paragrafo
  // del corpo sta in cima alla lettura (derivato: la pagina si ricompone al cambio di paragrafo, non a ogni pixel).
  val listState = rememberLazyListState()
  val noteBody = state.note?.body.orEmpty()
  val bodyBlocks = remember(noteBody) { AriaVisibleText.blocks(noteBody) }
  val visibleParagraph by remember(bodyBlocks, noteBody.length, tab) {
    derivedStateOf {
      if (tab != NoteTab.TEXT) return@derivedStateOf 0
      val layout = listState.layoutInfo
      val body = layout.visibleItemsInfo.firstOrNull { it.key == NOTE_BODY_KEY }
      when {
        body != null -> AriaVisibleText.paragraphAt(
          bodyBlocks,
          noteBody.length,
          AriaVisibleText.fractionOf(itemOffset = body.offset, itemSize = body.size, readTop = 0),
        ).coerceAtLeast(0)
        // Il corpo e' gia' tutto passato sopra (si leggono le pagine a mano): l'ultimo paragrafo.
        layout.visibleItemsInfo.isNotEmpty() && layout.visibleItemsInfo.first().key != NOTE_BODY_KEY &&
          listState.firstVisibleItemIndex > 1 -> (bodyBlocks.size - 1).coerceAtLeast(0)
        else -> 0
      }
    }
  }
  // La selezione vera: solo il testo scelto con «Chiedi ad Aria» dal menu della selezione.
  val ariaSelection = rememberAriaSelectionCapture(aria)
  val selectedText = ariaSelection.text
  val audioWords = AriaWords.of(ariaLanguage)
  val visibleItems = remember(tab, state.sessions, state.transcripts, state.sources, ariaLanguage) {
    when (tab) {
      NoteTab.TEXT -> emptyList()
      NoteTab.AUDIO -> state.sessions.take(VISIBLE_ITEMS).mapIndexed { index, session ->
        val label = listOf(session.session.title, session.session.date).filter { it.isNotBlank() }.joinToString(" · ")
          .ifEmpty { "${audioWords.recording} ${index + 1}" }
        val words = state.transcripts[session.session.id]?.wordCount
        if (words != null) "$label · $words ${audioWords.words}" else "$label · ${audioWords.noTranscript}"
      }
      NoteTab.SOURCES -> state.sources.take(VISIBLE_ITEMS).map { "${it.originalName} (${it.kind.name.lowercase()})" }
    }
  }
  val recordingsLockForAria = dev.pampa.pampanotes.security.LocalRecordingsLock.current
  val contentLockedForAria = dev.pampa.pampanotes.security.LocalPersonalContentLocked.current
  val recordingsUnlockedForAria = recordingsLockForAria?.unlocked?.collectAsStateWithLifecycle()?.value == true
  val noteAriaAllowed = state.note != null && PampaDeviceHandoff.allowed(
    personal = state.personal,
    recordingsLocked = contentLockedForAria || (state.lockRecordingsSection && !recordingsUnlockedForAria),
  )
  val ariaPageAt: (() -> AiAssistPage?)? = if (noteAriaAllowed) {
    {
      val liveLocked = contentLockedForAria ||
        (state.lockRecordingsSection && recordingsLockForAria?.isEffectivelyUnlocked() != true)
      if (!PampaDeviceHandoff.allowed(state.personal, liveLocked)) {
        null
      } else {
        state.note?.let { note ->
          PampaAriaPages.forNote(
            noteId = note.id,
            title = note.title,
            folderPath = state.folderPath,
            body = note.body,
            sessionCount = state.sessions.size,
            sourceCount = state.sources.size,
            visibleParagraph = visibleParagraph,
            visibleItems = visibleItems,
            selectedText = selectedText,
            language = ariaLanguage.tag,
          )
        }
      }
    }
  } else {
    null
  }
  val ariaSuggestions = listOf(
    stringResource(R.string.aria_suggest_note_summary),
    stringResource(R.string.aria_suggest_note_questions),
    stringResource(R.string.aria_suggest_note_key_points),
  )

  CloseWhenGone(gone = !state.loading && state.note == null, onBack = onBack)

  val noteComputerAction = state.note?.let { note -> computerOnly.noteAction(note.id, note.folderId, note.title) }

  FluidScreen(
    title = state.note?.title ?: effectivePreview?.title ?: if (state.loading) "" else stringResource(R.string.note_loading),
    subtitle = if (selecting) null else state.folderPath.takeIf { it.isNotBlank() } ?: effectivePreview?.folder?.name,
    onBack = onBack,
    listState = listState,
    // Primary, cioe' la materia: il fondale della nota e' dello stesso colore della sua tessera.
    ambient = FluidAmbient(tone = FluidHeroTone.Primary),
    isRefreshing = pull.isRefreshing,
    onRefresh = pull.onRefresh.takeUnless { selecting },
    extraBottomPadding = if (!selecting && aria.isOpen) with(LocalDensity.current) { aria.occupiedHeightPx.toDp() } else 0.dp,
    titleFacets = if (selecting) emptyList() else buildList {
      if (state.partCount > 0) add(Formats.durationShort(state.audioDurationMs))
      // «3 fonti», non un numero nudo accanto alla durata.
      if (state.sources.isNotEmpty()) add(pluralStringResource(R.plurals.note_source_count, state.sources.size, state.sources.size))
    },
    toolbar = {
      if (selecting) {
        selection(
          state = selection.engineState,
          count = selectedFromState.size,
          onSelectAll = if (selectableSessionIds.isNotEmpty()) ({ selection.selectAll(selectableSessionIds) }) else null,
          onDone = exitSelection,
          placement = FluidSelectionBarPlacement.ReplacingTabBar,
          labels = selectionLabels,
        ) {
          button(
            id = "retranscribe",
            icon = FluidIcons.Refresh,
            label = retranscribeLabel,
            caption = retranscribeLabel,
            enabled = selectedFromState.isNotEmpty(),
            onClick = {
              pendingSessionIds = null
              confirmingRetranscribe = true
            },
          )
          button(
            id = "delete",
            icon = FluidIcons.Delete,
            label = deleteLabel,
            caption = deleteLabel,
            role = FluidButtonRole.Destructive,
            placement = FluidToolbarPlacement.BottomBar,
            enabled = selectedFromState.isNotEmpty(),
            onClick = {
              pendingSessionIds = null
              pendingDeleteSessionIds = selectedFromState.toSet()
            },
          )
        }
      } else {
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
        // La matita solo dove c'e' qualcosa da scrivere: nella scheda Audio il tasto in vista e' il
        // microfono del registratore nativo.
        when (tab) {
          NoteTab.TEXT -> button(id = "edit", icon = FluidIcons.Edit, label = editLabel, onClick = onEdit)
          NoteTab.AUDIO -> button(id = "record", icon = FluidIcons.Mic, label = recordLabel, onClick = onRecordVoice)
          NoteTab.SOURCES -> Unit
        }
        // «Condividi»: il tocco esporta (quello che si fa piu' spesso), tenendo premuto il link pubblico e
        // l'invio agli altri dispositivi. Prima erano tre voci sparse nel menu «⋯».
        action(
          id = "share",
          icon = FluidIcons.IosShare,
          label = shareMenuLabel,
          onClick = { exporting = true },
          menu = {
            noteShareMenu(
              labels = menuLabels,
              onShareLink = { sharing = true },
              onSendToDevices = onRelayTransfer,
              onContinueOnDevice = continueOnDevice.takeIf { handoff.available },
            )
          },
        )
        // Il menu «⋯» a strati (`noteOverflowMenu`): Aggiungi ›, fissa/statistiche/computer, Strumenti ›, Elimina.
        // E' un'azione col suo menu (il tocco lo apre dal suo vetro, TalkBack lo trova fra le azioni del tasto).
        action(id = "note-menu", icon = FluidIcons.MoreHoriz, label = moreLabel) {
          // Ne' quelle in lavoro qui, ne' quelle che un altro dispositivo sta gia' trascrivendo.
          val transcribable = state.sessions.filter {
            it.parts.isNotEmpty() && state.activeJobs[it.session.id] == null && it.session.id !in state.elsewhere
          }
          val hasSdocx = state.sources.any { it.kind == SourceKind.SDOCX }
          noteOverflowMenu(
            labels = menuLabels,
            state = NoteMenuState(
              pinned = state.note?.pinned == true,
              computerOnly = noteComputerAction,
              canRepair = state.partCount > 0 && hasSdocx,
              canRederive = hasSdocx,
              canRetranscribeAll = tab == NoteTab.AUDIO && transcribable.any { state.transcripts[it.session.id] != null },
              canChooseSessions = tab == NoteTab.AUDIO && state.sessions.isNotEmpty(),
            ),
            callbacks = NoteMenuCallbacks(
              onRecord = onRecordVoice,
              onSketch = onNewSketch,
              onScan = onScanDocument,
              onImport = onImport,
              onTogglePinned = onTogglePinned,
              onStats = { showingStats = true },
              onRepair = onRepairRecordings,
              onRederive = onRederiveHandwriting,
              onRetranscribeAll = {
                pendingSessionIds = transcribable.map { it.session.id }.toSet()
                confirmingRetranscribe = true
              },
              onChooseSessions = { selection.start() },
              onDelete = { confirmingDelete = true },
            ),
          )
        }
      }
    },
    overlay = { backdrop ->
      if (!selecting) {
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
  ) {
    if (selecting) {
      sessionSelection(state, selectedFromState) { id -> selection.toggle(id) }
      return@FluidScreen
    }

    item {
      FluidGlassTabs(
        options = listOf(NoteTab.TEXT, NoteTab.AUDIO, NoteTab.SOURCES),
        selected = tab,
        onSelect = { tab = it },
        label = {
          when (it) {
            NoteTab.TEXT -> tabText
            NoteTab.AUDIO -> tabAudio
            NoteTab.SOURCES -> tabSources
          }
        },
      )
    }

    when (tab) {
      NoteTab.TEXT -> textTab(state, aria, onEdit, onOpenSource, ariaSelection, ariaStrings.ask)
      NoteTab.AUDIO -> audioTab(state, onRecordVoice, onImport, onTranscribe, onCancelJob, onDismissJob, onOpenSession) { sessionId ->
        pendingSessionIds = setOf(sessionId)
        confirmingRetranscribe = true
      }
      NoteTab.SOURCES -> sourcesTab(state, onImport, onScanDocument, onNewSketch, onOpenSource)
    }
  }

  if (confirmingRetranscribe) {
    FluidAlert(
      onDismissRequest = { confirmingRetranscribe = false },
      title = stringResource(R.string.session_retranscribe_title),
      message = pluralStringResource(R.plurals.selection_retranscribe_message, selected.size, selected.size),
      actions = listOf(
        FluidAlertAction(
          label = retranscribeLabel,
          emphasis = FluidAlertAction.Emphasis.Preferred,
          onClick = {
            confirmingRetranscribe = false
            onRetranscribe(selected, null)
            exitSelection()
          },
        ),
        FluidAlertAction(
          label = stringResource(R.string.tx_opts_choose),
          onClick = {
            confirmingRetranscribe = false
            choosingTranscribeOptions = true
          },
        ),
        FluidAlertAction(label = stringResource(R.string.action_cancel), onClick = { confirmingRetranscribe = false }),
      ),
    )
  }

  if (rememberOnceOpened(choosingTranscribeOptions)) {
    TranscribeOptionsSheet(
      visible = choosingTranscribeOptions,
      sessionIds = selected.toList(),
      onDismiss = { choosingTranscribeOptions = false },
      onConfirm = { overrides ->
        choosingTranscribeOptions = false
        onRetranscribe(selected, overrides)
        exitSelection()
      },
    )
  }

  pendingDeleteSessionIds?.let { ids ->
    FluidAlert(
      onDismissRequest = { pendingDeleteSessionIds = null },
      title = stringResource(R.string.selection_delete_title),
      message = pluralStringResource(R.plurals.selection_delete_sessions_message, ids.size, ids.size),
      actions = listOf(
        FluidAlertAction(
          label = deleteLabel,
          emphasis = FluidAlertAction.Emphasis.Destructive,
          onClick = {
            pendingDeleteSessionIds = null
            onDeleteSessions(ids)
            exitSelection()
          },
        ),
        FluidAlertAction(label = stringResource(R.string.action_cancel), onClick = { pendingDeleteSessionIds = null }),
      ),
    )
  }

  val activeNoteId = state.note?.id
  if (rememberOnceOpened(exporting && activeNoteId != null)) {
    ExportSheet(
      scope = if (exporting && activeNoteId != null) ExportScope.Note(activeNoteId) else null,
      onDismiss = { exporting = false },
    )
  }
  if (rememberOnceOpened(sharing && activeNoteId != null)) {
    ShareSheet(
      noteId = activeNoteId,
      visible = sharing && activeNoteId != null,
      onDismiss = { sharing = false },
      personal = state.personal,
    )
  }
  if (rememberOnceOpened(showingStats && activeNoteId != null)) {
    NoteStatsSheet(
      sessions = state.sessions,
      personal = state.personal,
      visible = showingStats && activeNoteId != null,
      onOpenMoment = { sessionId, atMs ->
        showingStats = false
        onOpenSessionAt(sessionId, atMs)
      },
      onDismiss = { showingStats = false },
    )
  }

  if (confirmingDelete) {
    FluidAlert(
      onDismissRequest = { confirmingDelete = false },
      title = stringResource(R.string.note_delete_title, state.note?.title.orEmpty()),
      message = stringResource(R.string.note_delete_message),
      actions = listOf(
        FluidAlertAction(
          label = deleteLabel,
          emphasis = FluidAlertAction.Emphasis.Destructive,
          onClick = {
            confirmingDelete = false
            onDelete()
          },
        ),
        FluidAlertAction(label = stringResource(R.string.action_cancel), onClick = { confirmingDelete = false }),
      ),
    )
  }
}

/** La chiave del corpo della nota nella lista: lo scorrimento dice ad Aria quale paragrafo e' in vista. */
internal const val NOTE_BODY_KEY = "note-body"

/** Quante righe delle schede Audio e Fonti vanno nella pagina di Aria. */
private const val VISIBLE_ITEMS = 5

private fun androidx.compose.foundation.lazy.LazyListScope.textTab(
  state: NoteUiState,
  aria: FluidAskAriaState,
  onEdit: () -> Unit,
  onOpenPage: (SourceEntity) -> Unit,
  ariaSelection: AriaSelectionCapture? = null,
  askAriaLabel: String = "",
) {
  // Mentre la nota carica da Room non mostriamo un falso stato vuoto («Nota vuota»).
  if (state.loading && state.note == null) return
  val body = state.note?.body.orEmpty()
  if (body.isBlank() && state.handwriting.isEmpty()) {
    item {
      FluidEmptyState(
        title = stringResource(R.string.note_empty_title),
        detail = stringResource(R.string.note_empty_detail),
        actionLabel = stringResource(R.string.note_edit),
        onAction = onEdit,
      )
    }
  } else if (body.isNotBlank()) {
    item(key = NOTE_BODY_KEY) {
      FluidCard(modifier = Modifier.fluidAskAriaPage(aria)) {
        if (ariaSelection != null && askAriaLabel.isNotEmpty()) {
          // Wave C · «Chiedi ad Aria» nel menu della selezione: Aria riceve il testo scelto, non la nota intera.
          AriaSelectableRegion(capture = ariaSelection, label = askAriaLabel, onAsk = { aria.openForSelection() }) {
            MarkdownText(markdown = body, modifier = Modifier.fillMaxWidth())
          }
        } else {
          MarkdownText(markdown = body, modifier = Modifier.fillMaxWidth())
        }
      }
    }
  }

  // Le pagine scritte a mano stanno qui e non fra le fonti: sono appunti, come il testo sopra. Wave B: in una griglia
  // di anteprime dell'engine, con un'altezza finita (vedi `HandwritingPagesGrid`), il tocco apre la pagina.
  val pages = state.handwriting.filter { it.storedFileName != null }
  if (pages.isNotEmpty()) {
    item(key = "handwriting-header") { FluidSectionHeader(title = stringResource(R.string.note_handwriting_title)) }
    item(key = "handwriting-grid") {
      HandwritingPagesGrid(pages = pages, missing = state.missingSources, onOpen = onOpenPage)
    }
  }
}

private fun androidx.compose.foundation.lazy.LazyListScope.audioTab(
  state: NoteUiState,
  onRecordVoice: () -> Unit,
  onImport: () -> Unit,
  onTranscribe: (String) -> Unit,
  onCancelJob: (String) -> Unit,
  onDismissJob: (String) -> Unit,
  onOpenSession: (String) -> Unit,
  onRetranscribe: (String) -> Unit,
) {
  if (state.loading && state.note == null) return
  if (state.sessions.isEmpty()) {
    item {
      // Registrare e' l'azione dello stato vuoto; aggiungere un file sta in «⋯ › Aggiungi».
      FluidEmptyState(
        title = stringResource(R.string.note_audio_empty_title),
        detail = stringResource(if (state.personal) R.string.note_audio_empty_detail_personal else R.string.note_audio_empty_detail),
        actionLabel = stringResource(R.string.recorder_action_record),
        onAction = onRecordVoice,
      )
    }
    return
  }

  state.sessions.forEachIndexed { index, session ->
    item(key = "session-${session.session.id}") {
      val sessionId = session.session.id
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
          text = sessionTitle(index, session.session.title, session.session.date),
          style = MaterialTheme.typography.titleSmall,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.padding(start = 4.dp),
        )
        FluidListGroup {
          session.partsSorted.forEachIndexed { partIndex, part ->
            if (partIndex > 0) FluidListDivider()
            FluidListRow(
              title = part.originalName,
              subtitle = Formats.duration(part.durationMs) + " · " + partLocation(part, part.id in state.missingParts, part.id in state.relayParts),
              eyebrow = stringResource(R.string.note_part_number, partIndex + 1),
              meta = Formats.bytes(part.sizeBytes),
              onClick = { onOpenSession(sessionId) },
            )
          }
        }

        val job = state.activeJobs[sessionId]
        val transcript = state.transcripts[sessionId]
        val remote = state.elsewhere[sessionId]

        // Un assaggio, non il testo intero. Una lezione da un'ora sono tremila parole, e stamparle
        // qui vorrebbe dire una nota in cui per arrivare alla seconda sessione si scorre un minuto.
        transcript?.let {
          FluidCard(onClick = { onOpenSession(sessionId) }) {
            Text(
              // Le parole, non l'id del modello («whisper-large-v3-turbo» non dice niente a chi legge).
              text = pluralStringResource(R.plurals.note_transcript_words, it.wordCount, it.wordCount),
              style = MaterialTheme.typography.labelMedium,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
              text = preview(it.text),
              style = MaterialTheme.typography.bodyMedium,
              modifier = Modifier.fillMaxWidth(),
            )
          }
        }

        when {
          job != null -> {
            // Cosa sta succedendo, in parole, sopra le barre: la barra da sola non distingueva «il
            // computer carica il modello» da «il computer si e' spento».
            Text(
              text = jobPhaseText(job),
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.padding(start = 4.dp),
            )
            JobProgressBars(job)
            FluidButton(
              text = stringResource(R.string.action_cancel),
              onClick = { onCancelJob(job.id) },
              style = FluidButtonStyle.Plain,
              fillWidth = true,
              modifier = Modifier.fillMaxWidth(),
            )
          }

          // Un altro dispositivo la sta trascrivendo: niente «Trascrivi», che la manderebbe al
          // computer (o a Groq) una seconda volta. Il testo arriva col sync; se c'e' gia' una
          // trascrizione — la si sta rifacendo — resta apribile.
          remote != null -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            FluidInlineMessage(
              title = stringResource(R.string.transcribing_elsewhere, remote.device),
              message = stringResource(R.string.transcribing_elsewhere_detail),
              tone = FluidTone.Info,
            )
            if (transcript != null) {
              FluidButton(
                text = stringResource(R.string.note_open_session),
                onClick = { onOpenSession(sessionId) },
                style = FluidButtonStyle.Plain,
                fillWidth = true,
                modifier = Modifier.fillMaxWidth(),
              )
            }
          }

          // Gia' trascritta: aprirla, o rifarla da capo — col computer di casa invece di Groq, o
          // dopo che l'allineamento delle parole e' stato sistemato. La conferma c'e' perche' la
          // nuova grezza si porta via anche le versioni ripulite.
          transcript != null -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FluidButton(
              text = stringResource(R.string.note_open_session),
              onClick = { onOpenSession(sessionId) },
              style = FluidButtonStyle.Plain,
              fillWidth = true,
              modifier = Modifier.weight(1f),
            )
            FluidButton(
              text = stringResource(R.string.session_retranscribe),
              onClick = { onRetranscribe(sessionId) },
              style = FluidButtonStyle.Plain,
              fillWidth = true,
              modifier = Modifier.weight(1f),
            )
          }

          else -> Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // L'ultimo tentativo e' fallito: il perche', e lo stesso tasto che diventa «Riprova».
            // Una registrazione muta non e' un guasto — e' la risposta — e si dice come nella
            // sessione e in Lavori: niente rosso, «Nessuna parola», «Trascrivi lo stesso».
            // «Nascondi» toglie la riga del lavoro, come nella scheda della sessione: senza, il
            // messaggio restava sotto la sessione per sempre anche deciso di lasciar perdere.
            val failed = state.failedJobs[sessionId]
            val silent = failed?.errorCode == FailedJobs.NO_SPEECH
            if (failed != null) {
              FluidInlineMessage(
                title = stringResource(if (silent) R.string.job_no_speech_title else R.string.job_failed_transcribe),
                message = jobErrorText(failed.errorCode ?: "unknown", failed.errorMessage, failed.provider),
                tone = if (silent) FluidTone.Neutral else FluidTone.Danger,
              )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              if (failed != null) {
                FluidButton(
                  text = stringResource(R.string.job_dismiss),
                  onClick = { onDismissJob(failed.id) },
                  style = FluidButtonStyle.Plain,
                  fillWidth = true,
                  modifier = Modifier.weight(1f),
                )
              }
              FluidButton(
                text = stringResource(
                  when {
                    failed == null -> R.string.note_transcribe
                    silent -> R.string.job_no_speech_retry
                    else -> R.string.job_retry
                  },
                ),
                onClick = { onTranscribe(sessionId) },
                style = if (silent) FluidButtonStyle.Plain else FluidButtonStyle.Tinted,
                fillWidth = true,
                modifier = Modifier.weight(1f),
              )
            }
          }
        }
      }
    }
  }
  item {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      FluidButton(
        text = stringResource(R.string.recorder_action_record),
        onClick = onRecordVoice,
        style = FluidButtonStyle.Tinted,
        fillWidth = true,
        modifier = Modifier.weight(1f),
      )
      FluidButton(
        text = stringResource(R.string.note_add_audio),
        onClick = onImport,
        style = FluidButtonStyle.Plain,
        fillWidth = true,
        modifier = Modifier.weight(1f),
      )
    }
  }
}

/**
 * Le sessioni come righe da scegliere: una per sessione, con il segno davanti. Una sessione con un
 * lavoro in corso non si sceglie — cancellarla sotto al worker o metterla in coda due volte non ha
 * senso — e la riga lo dice al posto dello stato della trascrizione.
 */
private fun androidx.compose.foundation.lazy.LazyListScope.sessionSelection(
  state: NoteUiState,
  selected: Set<String>,
  onToggle: (String) -> Unit,
) {
  item(key = "selection") {
    FluidListGroup {
      state.sessions.forEachIndexed { index, session ->
        if (index > 0) FluidListDivider()
        val id = session.session.id
        val remote = state.elsewhere[id]
        val busy = state.activeJobs[id] != null || remote != null
        val checked = id in selected
        FluidListRow(
          title = sessionTitle(index, session.session.title, session.session.date),
          subtitle = pluralStringResource(R.plurals.session_part_count, session.parts.size, session.parts.size) + " · " + Formats.duration(session.durationMs),
          meta = when {
            remote != null -> stringResource(R.string.transcribing_elsewhere, remote.device)
            busy -> stringResource(R.string.jobs_section_active)
            state.transcripts[id] != null -> stringResource(R.string.note_transcribed)
            else -> stringResource(R.string.note_to_transcribe)
          },
          tone = if (checked) FluidTone.Primary else FluidTone.Neutral,
          leading = { SelectionMark(checked) },
          onClick = if (busy) null else ({ onToggle(id) }),
        )
      }
    }
  }
}

/** Le prime righe di una trascrizione, tagliate a fine parola. */
private fun preview(text: String, maxChars: Int = 220): String {
  val flat = text.replace(Regex("""\s+"""), " ").trim()
  if (flat.length <= maxChars) return flat
  val cut = flat.take(maxChars)
  return cut.substringBeforeLast(' ', cut).trimEnd(',', ';', ':', '.') + "…"
}

/**
 * Le fonti: da dove viene il testo, e la strada per riaprire l'originale.
 *
 * E' l'unica utilita' vera di questa scheda, e va detta in cima: un elenco di nomi di file con
 * accanto dei megabyte non dice a nessuno cosa farci.
 */
private fun androidx.compose.foundation.lazy.LazyListScope.sourcesTab(
  state: NoteUiState,
  onImport: () -> Unit,
  onScanDocument: () -> Unit,
  onNewSketch: () -> Unit,
  onOpenSource: (SourceEntity) -> Unit,
) {
  if (state.loading && state.note == null) return
  if (state.sources.isEmpty()) {
    item {
      // Importare e' l'azione dello stato vuoto; scansione e schizzo stanno in «⋯ › Aggiungi».
      FluidEmptyState(
        title = stringResource(R.string.note_sources_empty_title),
        detail = stringResource(R.string.note_sources_empty_detail),
        actionLabel = stringResource(R.string.action_import),
        onAction = onImport,
      )
    }
    return
  }

  item(key = "sources") {
    FluidListGroup {
      state.sources.forEachIndexed { index, source ->
        if (index > 0) FluidListDivider()
        SourceTile(
          source = source,
          missing = source.id in state.missingSources,
          relayReady = source.id in state.relaySources,
          onOpen = { onOpenSource(source) },
        )
      }
    }
  }
  item {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      FluidButton(
        text = stringResource(R.string.note_scan_document),
        onClick = onScanDocument,
        style = FluidButtonStyle.Tinted,
        fillWidth = true,
        modifier = Modifier.weight(1f),
      )
      FluidButton(
        text = stringResource(R.string.note_new_sketch),
        onClick = onNewSketch,
        style = FluidButtonStyle.Plain,
        fillWidth = true,
        modifier = Modifier.weight(1f),
      )
    }
  }
  item {
    FluidButton(
      text = stringResource(R.string.action_import),
      onClick = onImport,
      style = FluidButtonStyle.Plain,
      fillWidth = true,
      modifier = Modifier.fillMaxWidth(),
    )
  }
}

/**
 * Dove sta il file di una registrazione, in due parole. Con l'indice in cloud «il file non c'e'» e'
 * normale, e senza dirlo non si capisce perche' una lezione chiede di scaricare o non si trascrive.
 */
@Composable
private fun partLocation(part: dev.pampa.pampanotes.core.db.AudioPartEntity, missing: Boolean, relayReady: Boolean): String = stringResource(
  when {
    missing && relayReady -> R.string.relay_audio_title
    dev.pampa.pampanotes.core.importing.PampaBundleOmissions.isOmitted(part, localAvailable = !missing) -> R.string.note_part_omitted_bundle
    !missing && part.archivedAt > 0 -> R.string.note_part_here_and_pc
    !missing -> R.string.note_part_here_only
    part.archivedAt > 0 -> R.string.note_part_on_pc
    else -> R.string.note_part_elsewhere
  },
)

private fun sourceTone(status: SourceStatus): FluidTone = when (status) {
  SourceStatus.OK -> FluidTone.Neutral
  SourceStatus.PARTIAL -> FluidTone.Warning
  SourceStatus.FAILED -> FluidTone.Danger
}

@Composable
private fun sourceSubtitle(source: SourceEntity, missing: Boolean, relayReady: Boolean): String {
  val detail = source.detail
  return when {
    // Il file non e' qui: e' la prima cosa da dire, prima di quante lettere ne sono uscite.
    missing && relayReady -> stringResource(R.string.relay_available)
    missing && source.archivedAt > 0 -> stringResource(R.string.note_source_remote)
    missing -> stringResource(R.string.relay_send_from_original)
    detail != null -> detail
    source.extractedChars > 0 -> pluralStringResource(R.plurals.note_source_chars, source.extractedChars, source.extractedChars)
    else -> stringResource(R.string.note_source_attached)
  }
}

@Composable
private fun sourceKindLabel(kind: SourceKind): String = stringResource(
  when (kind) {
    SourceKind.PDF -> R.string.kind_pdf
    SourceKind.DOCX -> R.string.kind_docx
    SourceKind.SDOCX -> R.string.kind_sdocx
    SourceKind.MARKDOWN -> R.string.kind_markdown
    SourceKind.TEXT -> R.string.kind_text
    SourceKind.IMAGE -> R.string.kind_image
    SourceKind.AUDIO -> R.string.kind_audio
    SourceKind.CLIPBOARD -> R.string.kind_clipboard
    SourceKind.SHARE -> R.string.kind_share
    SourceKind.OTHER -> R.string.kind_other
  },
)

@Composable
private fun sourceStatusLabel(status: SourceStatus): String = stringResource(
  when (status) {
    SourceStatus.OK -> R.string.source_status_ok
    SourceStatus.PARTIAL -> R.string.source_status_partial
    SourceStatus.FAILED -> R.string.source_status_failed
  },
)

@Composable
internal fun sessionTitle(index: Int, title: String, date: String): String {
  val number = stringResource(R.string.note_session_number, index + 1)
  val prettyDate = dev.pampa.pampanotes.core.model.Dates.parseOrNull(date)?.let { Formats.relativeDate(it) } ?: date
  return if (title.isBlank()) "$number — $prettyDate" else "$number — $prettyDate · $title"
}

/** Wave B · Dove sta il file di una fonte, per lo stato della sua tessera. */
internal enum class SourceAvailability { READY, REMOTE, UNAVAILABLE }

/**
 * Qui (si apre), sul computer o in arrivo dal relay (si scarica al tocco), o da nessuna parte raggiungibile adesso (si
 * puo' solo riprovare a cercarla). Pura.
 */
internal fun sourceAvailability(missing: Boolean, relayReady: Boolean, archived: Boolean): SourceAvailability = when {
  !missing -> SourceAvailability.READY
  relayReady || archived -> SourceAvailability.REMOTE
  else -> SourceAvailability.UNAVAILABLE
}

/** Il tag delle tessere delle fonti, per i test. */
const val SOURCE_TILE_TAG = "note-source-tile"

/**
 * Wave B · Una fonte come tessera di file dell'engine (`FluidFileTile`): il nome intero (l'estensione resta), il peso,
 * lo stato del file e — se il file e' qui ed e' un'immagine o un PDF — la sua miniatura, letta solo dal dispositivo.
 * Il tocco apre (o scarica) come prima; i tre puntini hanno le stesse azioni e, se l'estrazione del testo non e' andata
 * del tutto, lo dicono. Una fonte senza file conservato (un testo incollato) resta una riga.
 */
@Composable
internal fun SourceTile(source: SourceEntity, missing: Boolean, relayReady: Boolean, onOpen: () -> Unit) {
  if (source.storedFileName == null) {
    FluidListRow(
      title = source.originalName,
      subtitle = sourceSubtitle(source, missing = missing, relayReady = relayReady),
      eyebrow = sourceKindLabel(source.kind),
      meta = Formats.bytes(source.sizeBytes),
      tone = sourceTone(source.status),
      // Un testo estratto solo in parte (o non estratto) lo dice anche senza un file da aprire.
      badge = if (source.status != SourceStatus.OK) {
        { FluidStatusBadge(label = sourceStatusLabel(source.status), tone = sourceTone(source.status)) }
      } else {
        null
      },
    )
    return
  }
  val availability = sourceAvailability(missing = missing, relayReady = relayReady, archived = source.archivedAt > 0)
  val status = when (availability) {
    SourceAvailability.READY -> dev.antigravity.fluidengine.ui.fluid.FluidFileStatus.Ready
    SourceAvailability.REMOTE -> dev.antigravity.fluidengine.ui.fluid.FluidFileStatus.Remote
    SourceAvailability.UNAVAILABLE -> dev.antigravity.fluidengine.ui.fluid.FluidFileStatus.Failed
  }
  val context = LocalContext.current
  val local = source.storedFileName.let { File(context.filesDir, "sources/$it") }
  val previewable = source.kind == SourceKind.IMAGE || source.kind == SourceKind.PDF || source.mime.startsWith("image/")
  // Se il file c'e' lo dice `missing`, guardato fuori dal thread della UI: niente `isFile` sul disco a ogni composizione.
  val thumbnail = if (availability == SourceAvailability.READY && previewable) {
    val sizePx = with(LocalDensity.current) { 40.dp.roundToPx() * 2 }
    dev.antigravity.fluidengine.viewer.rememberFluidFileThumbnail(
      file = dev.antigravity.fluidengine.viewer.FluidViewerFile(
        uri = android.net.Uri.fromFile(local),
        name = source.originalName,
        mimeType = source.mime.ifBlank { null },
        sizeBytes = source.sizeBytes.takeIf { it >= 0L },
        revision = source.sha256.ifBlank { null },
      ),
      sizePx = sizePx,
    )
  } else {
    null
  }
  val openLabel = stringResource(if (availability == SourceAvailability.READY) R.string.action_open else R.string.session_remote_fetch)
  val extraction = when {
    source.status != SourceStatus.OK -> sourceStatusLabel(source.status)
    else -> null
  }
  val detail = sourceSubtitle(source, missing = missing, relayReady = relayReady)
  val moreLabel = stringResource(R.string.source_tile_more, source.originalName)
  dev.antigravity.fluidengine.ui.fluid.FluidFileTile(
    name = source.originalName,
    onClick = onOpen,
    mimeType = source.mime.ifBlank { null },
    sizeBytes = source.sizeBytes.takeIf { it >= 0L },
    status = status,
    // Una fonte che adesso non si trova (ne' qui, ne' sul computer, ne' in arrivo): «Riprova» la cerca di nuovo,
    // come faceva il tocco sulla riga di prima.
    onRetry = onOpen.takeIf { availability == SourceAvailability.UNAVAILABLE },
    thumbnail = if (thumbnail != null) {
      {
        androidx.compose.foundation.Image(
          bitmap = thumbnail.image,
          contentDescription = null,
          contentScale = thumbnail.contentScale,
          // La miniatura riempie il riquadro da 40 × 40 della tessera, non solo la sua larghezza.
          modifier = Modifier.fillMaxSize(),
        )
      }
    } else {
      null
    },
    trailingMenu = {
      val menu = dev.antigravity.fluidengine.ui.fluid.rememberFluidContextMenu(
        actions = {
          buildList {
            // Quello che la riga di prima diceva sotto il nome (caratteri estratti, dove sta il file) sta sotto
            // l'azione; se l'estrazione del testo e' andata in parte, una voce che si legge, non un'azione.
            if (availability != SourceAvailability.UNAVAILABLE) {
              add(FluidContextAction(label = openLabel, subtitle = detail, onClick = onOpen))
            } else {
              add(FluidContextAction(label = detail, enabled = false) {})
            }
            extraction?.let { add(FluidContextAction(label = it, enabled = false) {}) }
          }
        },
      )
      dev.antigravity.fluidengine.ui.fluid.FluidGlassIconButton(
        onClick = { menu.open() },
        modifier = Modifier.fluidContextMenuAnchor(menu),
        grip = dev.antigravity.fluidengine.ui.fluid.FluidPressGrip.YieldsToScroll,
      ) {
        dev.antigravity.fluidengine.ui.fluid.FluidIcon(FluidIcons.MoreVert, contentDescription = moreLabel)
      }
    },
    modifier = Modifier.testTag(SOURCE_TILE_TAG),
  )
}
