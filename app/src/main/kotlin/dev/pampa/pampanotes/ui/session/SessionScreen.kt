package dev.pampa.pampanotes.ui.session

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaHomeMark
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaStage
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaStrings
import dev.antigravity.fluidengine.aiui.aria.rememberFluidAskAriaState
import dev.pampa.pampanotes.ui.aria.AriaSelectableRegion
import dev.pampa.pampanotes.ui.aria.AriaSelectionCapture
import dev.pampa.pampanotes.ui.aria.AskAriaSession
import dev.pampa.pampanotes.ui.aria.PampaAriaPages
import dev.pampa.pampanotes.ui.aria.PampaAskAriaOverlay
import dev.pampa.pampanotes.ui.aria.openForSelection
import dev.pampa.pampanotes.ui.aria.rememberAriaSelectionCapture
import dev.pampa.pampanotes.ui.aria.rememberAriaUnavailable
import dev.pampa.pampanotes.ui.share.PampaDeviceHandoff
import dev.pampa.pampanotes.ui.share.PampaLinks
import dev.pampa.pampanotes.ui.share.rememberPampaHandoff
import dev.antigravity.fluidengine.ai.bridge.assist.AiAssistPage
import dev.antigravity.fluidengine.ui.fluid.FluidNotification
import dev.antigravity.fluidengine.ui.fluid.FluidNotificationTone
import dev.antigravity.fluidengine.ui.fluid.LocalFluidNotificationHostState
import dev.antigravity.fluidengine.ui.fluid.icons.PhoneAndroid
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import dev.pampa.pampanotes.core.playback.SilenceSkipper
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import dev.antigravity.fluidengine.transcript.FluidTranscript
import dev.antigravity.fluidengine.transcript.FluidTranscriptDefaults
import dev.antigravity.fluidengine.transcript.FluidTranscriptParagraph
import dev.antigravity.fluidengine.transcript.FluidTranscriptSeek
import dev.antigravity.fluidengine.transcript.FluidTranscriptSpan
import dev.antigravity.fluidengine.transcript.FluidTranscriptStrings
import dev.antigravity.fluidengine.ui.fluid.FluidBackHandler
import dev.antigravity.fluidengine.ui.fluid.FluidCapsuleShape
import dev.antigravity.fluidengine.ui.fluid.FluidGlassButton
import dev.antigravity.fluidengine.ui.fluid.LocalFluidMotionPolicy
import dev.antigravity.fluidengine.ui.fluid.fluidLanguage
import dev.antigravity.fluidengine.ui.fluid.fluidPressable
import dev.antigravity.fluidengine.ui.fluid.icons.AutoAwesome
import dev.antigravity.fluidengine.ui.fluid.icons.Bedtime
import dev.antigravity.fluidengine.ui.fluid.icons.Close
import dev.antigravity.fluidengine.ui.fluid.icons.Delete
import dev.antigravity.fluidengine.ui.fluid.icons.Description
import dev.antigravity.fluidengine.ui.fluid.icons.Edit
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.FormatListBulleted
import dev.antigravity.fluidengine.ui.fluid.icons.Layers
import dev.antigravity.fluidengine.ui.fluid.icons.MoreHoriz
import dev.antigravity.fluidengine.ui.fluid.icons.Refresh
import dev.antigravity.fluidengine.ui.fluid.icons.Search
import dev.antigravity.fluidengine.ui.fluid.icons.Speed
import dev.antigravity.fluidengine.ui.fluid.icons.Stop
import dev.antigravity.fluidengine.ui.fluid.toolbar.FluidButtonRole
import dev.pampa.pampanotes.core.transcription.JobPhase
import dev.pampa.pampanotes.core.transcription.TranscribeOverrides
import dev.pampa.pampanotes.core.transcription.TranscriptSearch
import dev.pampa.pampanotes.ui.common.TranscribeOptionsSheet
import dev.pampa.pampanotes.ui.common.rememberOnceOpened
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.antigravity.fluidengine.ui.fluid.FluidAlert
import dev.antigravity.fluidengine.ui.fluid.FluidAlertAction
import dev.antigravity.fluidengine.ui.fluid.FluidAmbient
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidContextAction
import dev.antigravity.fluidengine.ui.fluid.FluidGlassTabs
import dev.antigravity.fluidengine.ui.fluid.FluidHeroTone
import dev.antigravity.fluidengine.ui.fluid.FluidProgressBar
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.fluidNotificationAvoidance
import dev.antigravity.fluidengine.ui.fluid.rememberFluidToolbarTransitionSource
import dev.antigravity.fluidengine.ui.theme.FluidCard
import dev.antigravity.fluidengine.ui.theme.FluidEmptyState
import dev.antigravity.fluidengine.ui.theme.FluidInlineMessage
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.theme.FluidTone
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.db.SegmentEntity
import dev.pampa.pampanotes.core.db.JobEntity
import dev.pampa.pampanotes.core.db.JobState
import dev.pampa.pampanotes.core.db.JobType
import dev.pampa.pampanotes.core.repo.FailedJobs
import dev.pampa.pampanotes.core.db.TranscriptEntity
import dev.pampa.pampanotes.core.db.TranscriptKind
import dev.pampa.pampanotes.core.db.TranscriptStatus
import dev.pampa.pampanotes.core.model.Dates
import dev.pampa.pampanotes.core.settings.RefinementPreset
import dev.pampa.pampanotes.player.PlaybackState
import dev.pampa.pampanotes.ui.common.Formats
import dev.pampa.pampanotes.ui.common.RunText
import dev.pampa.pampanotes.ui.common.CloseWhenGone
import dev.pampa.pampanotes.ui.common.JobProgressBars
import dev.pampa.pampanotes.ui.common.jobErrorText
import dev.pampa.pampanotes.ui.common.jobPhaseText
import dev.pampa.pampanotes.ui.common.TailscaleReminderCard
import dev.pampa.pampanotes.ui.common.TailscaleReminderViewModel
import dev.pampa.pampanotes.ui.common.MarkdownText
import androidx.compose.ui.geometry.Rect
import dev.antigravity.fluidengine.ui.fluid.fluidExpandOrigin
import dev.pampa.pampanotes.ui.common.ReportSubject
import dev.pampa.pampanotes.ui.common.asSubject
import dev.antigravity.fluidengine.ui.fluid.FluidDisclosureGroup
import dev.antigravity.fluidengine.ui.fluid.rememberFluidDisclosureState
import androidx.compose.ui.platform.testTag
import dev.antigravity.fluidengine.ui.fluid.FluidSpokenText
import dev.antigravity.fluidengine.ui.fluid.FluidSpokenWord
import dev.pampa.pampanotes.core.transcription.TranscriptParagraphs
import dev.pampa.pampanotes.core.transcription.Chapters
import dev.pampa.pampanotes.core.transcription.WordSource
import dev.pampa.pampanotes.core.transcription.WordTimings
import dev.pampa.pampanotes.core.transcription.VoiceNames
import dev.antigravity.fluidengine.ui.fluid.fluidRowPressable
import androidx.compose.ui.text.style.TextAlign

@Composable
fun SessionRoute(
  onBack: () -> Unit,
  onOpenSession: (String) -> Unit,
  /** Il salto della ricerca (`at`, `q`) e' stato fatto tutto: la rotta ricostruita non lo porta piu'. */
  onJumpUsed: () -> Unit = {},
  onOpenNote: (String) -> Unit = {},
  viewModel: SessionViewModel = hiltViewModel(),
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
  val cloudPreflight by viewModel.cloudPreflight.collectAsStateWithLifecycle()
  val transcribesInCloud by viewModel.transcribesInCloud.collectAsStateWithLifecycle()
  val transcribeChecking by viewModel.transcribeChecking.collectAsStateWithLifecycle()
  val transcribeError by viewModel.transcribeError.collectAsStateWithLifecycle()
  androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
    viewModel.refreshAvailability()
    viewModel.aria.refreshStatus()
  }
  // Lo stato, non il valore: la posizione cambia cinque volte al secondo, e letta qui farebbe
  // ricomporre tutta la pagina a ogni battito. La leggono solo il lettore e il paragrafo acceso.
  val playback = viewModel.playback.collectAsStateWithLifecycle()
  val following by viewModel.followPlayback.collectAsStateWithLifecycle()
  val refineDefaults by viewModel.refineDefaults.collectAsStateWithLifecycle()
  val refinementAvailable by viewModel.refinementAvailable.collectAsStateWithLifecycle()
  val skipSilence by viewModel.skipSilence.collectAsStateWithLifecycle()
  val skipNotice by viewModel.skipNotice.collectAsStateWithLifecycle()
  val searchJump by viewModel.searchJump.collectAsStateWithLifecycle()
  val jumpPending by viewModel.jumpPending.collectAsStateWithLifecycle()
  // Wave B · L'onda della sessione, solo dai file qui (vedi `SessionViewModel.envelope`).
  val envelope by viewModel.envelope.collectAsStateWithLifecycle()
  LaunchedEffect(jumpPending) { if (!jumpPending && viewModel.openedWithJump) onJumpUsed() }

  SessionScreen(
    state = state,
    ariaSession = viewModel.aria,
    playback = playback,
    following = following,
    onBack = onBack,
    onOpenNote = onOpenNote,
    onPlayPause = viewModel::playPause,
    onStopPlayback = viewModel::stopPlayback,
    onSetSleepTimer = viewModel::setSleepTimer,
    onSleepAtEndOfItem = viewModel::sleepAtEndOfItem,
    onCancelSleepTimer = viewModel::cancelSleepTimer,
    onSkip = viewModel::skip,
    onSeek = viewModel::seekTo,
    onCycleSpeed = viewModel::cycleSpeed,
    onUserScrolled = viewModel::stopFollowing,
    onFollowPlayback = viewModel::followPlayback,
    onTranscribe = { viewModel.transcribe() },
    onTranscribeWith = { viewModel.transcribe(it) },
    cloudPreflight = cloudPreflight,
    transcribesInCloud = transcribesInCloud,
    transcribeChecking = transcribeChecking,
    transcribeError = transcribeError,
    onCancelJob = viewModel::cancelJob,
    onRetrySavedJob = viewModel::retryJob,
    onCancelAlignment = viewModel::cancelAlignment,
    onDismissJob = { viewModel.dismissJob(it) },
    onFetchMissing = viewModel::fetchMissing,
    onRename = viewModel::rename,
    onRenameVoice = viewModel::renameVoice,
    onShowTranscript = viewModel::showTranscript,
    onMovePart = viewModel::movePart,
    onMovePartTo = viewModel::movePartTo,
    onSplitAt = { partId -> viewModel.splitAt(partId, onOpenSession) },
    onMerge = { viewModel.mergeIntoPrevious(onOpenSession) },
    onDeletePart = { partId -> viewModel.deletePart(partId, onBack) },
    onDeleteSession = { viewModel.deleteSession(onBack) },
    refineDefaults = refineDefaults,
    refinementAvailable = refinementAvailable,
    onPrepareRefinement = viewModel::prepareRefinement,
    onRefine = viewModel::refine,
    skipSilence = skipSilence,
    onSkipSilence = { viewModel.setSkipSilence(it) },
    skipNotice = skipNotice,
    searchJump = searchJump,
    onSearchJumpApplied = viewModel::searchJumpApplied,
    envelope = envelope,
  )
}

@Composable
private fun SessionScreen(
  state: SessionUiState,
  ariaSession: AskAriaSession,
  playback: State<PlaybackState>,
  following: Boolean,
  onBack: () -> Unit,
  onOpenNote: (String) -> Unit,
  onPlayPause: () -> Unit,
  onStopPlayback: () -> Unit,
  onSetSleepTimer: (Int) -> Unit,
  onSleepAtEndOfItem: () -> Unit,
  onCancelSleepTimer: () -> Unit,
  onSkip: (Long) -> Unit,
  onSeek: (Long) -> Unit,
  onCycleSpeed: () -> Unit,
  onUserScrolled: () -> Unit,
  onFollowPlayback: () -> Unit,
  onTranscribe: () -> Unit,
  /** «Ritrascrivi» con le impostazioni scelte per questa volta sola ([TranscribeOptionsSheet]). */
  onTranscribeWith: (TranscribeOverrides) -> Unit,
  cloudPreflight: dev.pampa.pampanotes.ui.cloudcost.CloudPreflightUiState,
  /** Wave B · Chi trascrive e' un servizio cloud ([SessionViewModel.transcribesInCloud]); nel dubbio si'. */
  transcribesInCloud: Boolean = true,
  transcribeChecking: Boolean,
  transcribeError: String?,
  onCancelJob: (String) -> Unit,
  onRetrySavedJob: (String) -> Unit,
  onCancelAlignment: () -> Unit,
  onDismissJob: (String) -> Unit,
  onFetchMissing: () -> Unit,
  onRename: (String, String) -> Unit,
  onRenameVoice: (key: String, name: String?) -> Unit,
  onShowTranscript: (String) -> Unit,
  onMovePart: (String, Int) -> Unit,
  onMovePartTo: (String, String) -> Unit,
  onSplitAt: (String) -> Unit,
  onMerge: () -> Unit,
  onDeletePart: (String) -> Unit,
  onDeleteSession: () -> Unit,
  refineDefaults: RefineDefaults,
  refinementAvailable: Boolean,
  onPrepareRefinement: () -> Unit,
  onRefine: (RefinementPreset, String) -> Unit,
  skipSilence: Boolean,
  onSkipSilence: (Boolean) -> Unit,
  skipNotice: SkipNotice?,
  searchJump: SearchJump?,
  onSearchJumpApplied: () -> Unit,
  /** Wave B · L'onda della sessione se tutte le registrazioni sono qui; null: il lettore tiene lo scrubber. */
  envelope: dev.antigravity.fluidengine.foundation.audio.FluidAudioEnvelope? = null,
) {
  val listState = rememberLazyListState()
  // La lezione aspetta il computer e Tailscale e' spento: sotto la scheda del lavoro, «accendilo».
  val tailscale: TailscaleReminderViewModel = hiltViewModel()
  val tailscaleCard by tailscale.card.collectAsStateWithLifecycle()
  var renaming by remember { mutableStateOf(false) }
  var confirmingDelete by remember { mutableStateOf(false) }
  // Una registrazione tolta puo' essere l'unica copia: si chiede, come per la sessione intera.
  var confirmingPartDelete by remember { mutableStateOf<String?>(null) }
  var confirmingRetranscribe by remember { mutableStateOf(false) }
  var recoveryJob by remember { mutableStateOf<String?>(null) }
  if (rememberOnceOpened(recoveryJob != null)) {
    dev.pampa.pampanotes.ui.common.CloudRecoveryReader(jobId = recoveryJob, onDismiss = { recoveryJob = null })
  }
  var choosingTranscribeOptions by remember { mutableStateOf(false) }
  var showingCloudCosts by remember { mutableStateOf(false) }
  // Wave B · «Trascrivi» nel cloud chiede prima, con la stima dei costi dentro la conferma.
  var confirmingCloudTranscribe by remember { mutableStateOf(false) }
  // Wave B · Il chip «Tempi stimati ⓘ» apre le note per esteso.
  var showingTimingInfo by remember { mutableStateOf(false) }
  var refining by remember { mutableStateOf(false) }
  var showingSleepTimer by remember { mutableStateOf(false) }
  var followRequest by remember { mutableIntStateOf(0) }
  // Sorgente reale del tasto «Altro» nella barra per MORPH F8.140 di RefineSheet, SessionRenameSheet e SleepTimerSheet.
  val moreSource = rememberFluidToolbarTransitionSource("more")
  // «Rinomina le voci»: la voce toccata, e dove sta la sua etichetta (il pop-up nasce da li').
  var editingVoice by remember { mutableStateOf<VoiceLabel?>(null) }
  var voiceOrigin by remember { mutableStateOf<Rect?>(null) }

  val active = state.activeTranscript
  val cloudRaw = CloudTranscript.appliesTo(active)
  // Exact cloud text never enters Paragraph/WordTimings, even while its display is preparing.
  val paragraphs = remember(state.segments, cloudRaw) { if (cloudRaw) emptyList() else paragraphsOf(state.segments) }
  // Indice leggero di `engine-transcript` (solo confini di paragrafo/segmento, zero decodifica JSON sul thread UI).
  val fluidTranscript = remember(paragraphs) { FluidTranscript(paragraphs.map { it.fluidHeader }) }
  val rawParagraphsShown = active?.kind == TranscriptKind.RAW && !cloudRaw && paragraphs.isNotEmpty()
  val transcriptStrings = FluidTranscriptStrings.of(fluidLanguage())
  val paragraphLayouts = remember(paragraphs) { HashMap<Int, TextLayoutResult>() }
  val preparedCloud by produceState<CloudTranscript?>(null, active, state.parts) {
    value = null
    value = if (cloudRaw && active != null) withContext(Dispatchers.Default) { CloudTranscript.prepare(active, state.parts) } else null
  }
  // produceState retains the previous value until its new effect starts; don't display old text
  // or old audio evidence during a selection/parts change.
  val cloud = preparedCloud?.takeIf { it.source == active && it.currentParts == state.parts }
  val voiceNames = remember(state.session?.voiceNames) { VoiceNames.decode(state.session?.voiceNames) }
  val resources = LocalContext.current.resources
  val runSummary = remember(resources, state.runOfRaw, state.raw, state.segments, state.parts) {
    RunText.sessionLine(resources, state.runOfRaw, state.pace)
  }
  // Wave B · Le note tecniche sui tempi (stimati, mancanti, del cloud) in un chip solo, sopra il testo.
  val timingInfo = remember(active?.kind, cloudRaw, cloud, rawParagraphsShown, state.segments, runSummary) {
    TranscriptTimingInfo.of(
      kind = active?.kind,
      cloudRaw = cloudRaw,
      cloudReady = cloud != null,
      cloudMeasured = cloud?.hasMeasured == true,
      rawParagraphs = rawParagraphsShown,
      wordsEstimated = state.segments.any { it.wordsEstimated || it.wordsJson == null },
      untimedSegments = state.segments.any { it.partEndMs <= it.partStartMs },
      runSummary = runSummary,
    )
  }
  // «Trascrivi»: col computer di casa parte subito; nel cloud chiede prima, con la stima dentro la conferma — anche
  // quando la stima non e' ancora pronta: la conferma si apre e aspetta lei, col tasto spento.
  val needsCloudConfirm = transcribeNeedsCloudConfirm(cloudPreflight, transcribesInCloud)
  val cloudConfirmEnabled = cloudTranscribeEnabled(cloudPreflight, transcribesInCloud)
  val requestTranscribe: () -> Unit = {
    if (needsCloudConfirm) {
      confirmingCloudTranscribe = true
    } else {
      onTranscribe()
    }
  }
  // Quale paragrafo si sta ascoltando: ricerca binaria dell'engine (`FluidTranscript.paragraphAt`),
  // derivata dallo stato della posizione cosi' la pagina ricompone solo al cambio di paragrafo.
  val activeParagraph by remember(fluidTranscript, cloud, active?.kind, cloudRaw) {
    derivedStateOf {
      when {
        cloudRaw -> cloud?.activeBlock(playback.value.positionMs) ?: -1
        active?.kind != TranscriptKind.RAW -> -1
        else -> fluidTranscript.paragraphAt(playback.value.positionMs)
      }
    }
  }
  val playing by remember { derivedStateOf { playback.value.playing } }
  val canStopPlayback by remember { derivedStateOf { playback.value.canStop } }
  val sleepAtMillis by remember { derivedStateOf { playback.value.sleepAtMillis } }
  val sleepAtEndOfItem by remember { derivedStateOf { playback.value.sleepAtEndOfItem } }
  val remainingSleepMinutes = rememberRemainingSleepMinutes(if (sleepAtEndOfItem) null else sleepAtMillis)

  // --- Cerca dentro la registrazione -------------------------------------------------------------
  //
  // Sulla grezza si cerca nei paragrafi che si vedono, e un'occorrenza e' anche un momento: «dopo» e
  // «prima» portano il lettore alla parola. Sulla raffinata si cerca nel testo e basta — non ha tempi —
  // e mentre la ricerca e' aperta la si mostra a blocchi di testo semplice, gli unici in cui si puo'
  // evidenziare (vedi `TranscriptSearch.plainBlocks`).
  val search = rememberTranscriptSearchState()

  ScrollFollower(
    listState = listState,
    following = following,
    playing = playing,
    rawParagraphsShown = rawParagraphsShown,
    cloudRaw = cloudRaw && active?.kind == TranscriptKind.RAW && cloud != null,
    cloudBlockCount = cloud?.blocks?.size ?: 0,
    searchOpen = search.open,
    transcript = fluidTranscript,
    spokenOffsetOf = { index, pos -> paragraphs.getOrNull(index)?.spokenOffsetAt(pos) ?: -1 },
    positionMs = { playback.value.positionMs },
    targetIndex = activeParagraph,
    layouts = paragraphLayouts,
    followRequest = followRequest,
    onUserScrolled = onUserScrolled,
  )
  val scope = rememberCoroutineScope()
  val searchOnRaw = active?.kind == TranscriptKind.RAW && (cloudRaw || paragraphs.isNotEmpty())
  // I blocchi della raffinata si preparano fuori dal thread della UI e solo a ricerca aperta: servono
  // solo a lei, e spezzare il testo di una registrazione di ore costava un fotogramma a ogni apertura
  // della pagina.
  val refinedBlocks by produceState(emptyList<String>(), active?.id, active?.text, searchOnRaw, search.open) {
    value = if (search.open && active != null && !searchOnRaw) {
      withContext(Dispatchers.Default) { TranscriptSearch.plainBlocks(active.text) }
    } else {
      emptyList()
    }
  }
  val searchBlocks = remember(paragraphs, cloud, refinedBlocks, searchOnRaw, cloudRaw) {
    when {
      cloudRaw -> cloud?.blocks?.map { it.text }.orEmpty()
      searchOnRaw -> paragraphs.map { it.text }
      else -> refinedBlocks
    }
  }
  val searchIndexBlocks = remember(searchBlocks, cloud) { cloud?.let { listOf(it.text) } ?: searchBlocks }
  // L'indice si prepara fuori dal thread della UI: diciannove ore sono un milione di caratteri.
  // Prima si butta quello vecchio: fino al nuovo non c'e' niente in cui cercare.
  val preparedSearch by produceState<Pair<List<String>, TranscriptSearch.Index>?>(null, searchIndexBlocks, search.open) {
    value = null
    value = if (search.open) withContext(Dispatchers.Default) { searchIndexBlocks to TranscriptSearch.Index(searchIndexBlocks) } else null
  }
  val searchIndex = preparedSearch?.takeIf { search.open && it.first === searchIndexBlocks }?.second
  var resultsForIndex by remember { mutableStateOf<TranscriptSearch.Index?>(null) }
  var cloudHighlights by remember { mutableStateOf<Map<Int, List<IntRange>>>(emptyMap()) }
  val cloudSearchReady = searchIndex != null && resultsForIndex === searchIndex
  // Cambiati i blocchi (un'altra scheda, un testo arrivato), le occorrenze di prima indicano posti
  // che non ci sono piu': restavano evidenziate sulla scheda nuova finche' la ricerca non ripartiva.
  LaunchedEffect(searchBlocks) { search.clearMatches() }

  fun revealMatch(match: TranscriptSearch.Match, seek: Boolean) {
    if (cloudRaw && (searchIndex == null || resultsForIndex !== searchIndex)) { onUserScrolled(); return }
    val targetPrefix = if (searchOnRaw) PARAGRAPH_KEY else REFINED_BLOCK_KEY
    val targetCount = if (searchOnRaw) {
      if (cloudRaw) cloud?.blocks?.size ?: 0 else paragraphs.size
    } else {
      refinedBlocks.size
    }
    scope.launch { scrollToKeyed(listState, targetPrefix, match.block, targetCount) }
    val paragraph = paragraphs.getOrNull(match.block)
    val time = when {
      !seek || !searchOnRaw -> null
      cloudRaw -> cloud?.timeAt(match.block, match.start)
      paragraph != null -> TranscriptSearch.timeOf(paragraph.base, match.start)
      else -> null
    }
    if (time != null) {
      // Il lettore va alla parola; la lista la segue da se' (seekTo riaccende l'inseguimento).
      onSeek(time)
    } else {
      // Mentre si scrive si guarda, non si ascolta: la lista si ferma sull'occorrenza e non torna
      // al paragrafo che suona finche' non si tocca una frase.
      onUserScrolled()
    }
  }

  fun stepSearch(delta: Int) {
    val total = search.matches.size
    if (total == 0) return
    search.current = (search.current + delta).mod(total)
    search.currentMatch?.let { revealMatch(it, seek = true) }
  }

  // --- Arrivati dalla ricerca di tutte le note ---------------------------------------------------
  //
  // La ricerca dell'app ha aperto la sessione nel momento in cui si dice quello che si cercava
  // (`Routes.SESSION`, `at` e `q`). Il lettore ci va da se' (`SessionViewModel.seekIfAsked`); qui si
  // apre la ricerca con la parola gia' scritta e senza tastiera, e alle prime occorrenze la corrente
  // diventa quella di quel momento e la lista va al suo paragrafo. Una volta sola: il ViewModel segna
  // il salto come fatto, e la ricerca aperta e il momento in attesa sopravvivono alla rotazione.
  var jumpAtMs by rememberSaveable { mutableStateOf<Long?>(null) }
  LaunchedEffect(searchJump, state.loading, active?.id) {
    val jump = searchJump ?: return@LaunchedEffect
    if (state.loading || active == null) return@LaunchedEffect
    search.showWith(jump.query)
    jumpAtMs = jump.atMs
    onSearchJumpApplied()
  }

  LaunchedEffect(searchIndex, search.query) {
    val index = searchIndex ?: return@LaunchedEffect
    val query = search.query
    // Un attimo di respiro fra una lettera e l'altra: cercare «k», «ka», «kan» e «kant» e' tre ricerche
    // buttate su una lezione intera.
    delay(SEARCH_DEBOUNCE_MS)
    val (found, cloudRanges) = withContext(Dispatchers.Default) {
      val matches = TranscriptSearch.find(index, query)
      val located = cloud?.locate(matches) ?: matches
      located to cloud?.highlightIndex(located).orEmpty()
    }
    val before = search.currentMatch
    search.onResults(query, found)
    cloudHighlights = cloudRanges
    resultsForIndex = index
    val jumpAt = jumpAtMs
    if (jumpAt != null) {
      jumpAtMs = null
      if (searchOnRaw) {
        // Il lettore e' gia' li' e la lista ci va senza toccarlo, e senza smettere di seguirlo: premuto
        // play, il testo va avanti con la voce da questo paragrafo.
        if (found.isNotEmpty()) search.current = withContext(Dispatchers.Default) {
          cloud?.matchAt(found, jumpAt) ?: TranscriptSearch.matchAt(paragraphs.map { it.base }, found, jumpAt)
        }
        val block = search.currentMatch?.block ?: cloud?.activeBlock(jumpAt)?.takeIf { it >= 0 }
          ?: paragraphs.indexOfLast { it.startMs <= jumpAt }.coerceAtLeast(0)
        val count = if (cloudRaw) cloud?.blocks?.size ?: 0 else paragraphs.size
        scrollToKeyed(listState, PARAGRAPH_KEY, block, count)
        return@LaunchedEffect
      }
    }
    search.currentMatch?.takeIf { it != before }?.let { revealMatch(it, seek = false) }
  }

  // Indietro chiude la ricerca prima della pagina, e chiuderla la cancella.
  FluidBackHandler(enabled = search.open) { search.close() }

  // --- Capitoli -----------------------------------------------------------------------------------
  //
  // I tratti di parlato fra i silenzi lunghi (vedi `Chapters`): confini e prime parole, mai
  // riassunti. Si calcolano fuori dal thread della UI — diciannove ore sono ventimila segmenti — e
  // solo sulla grezza a schermo, l'unica in cui un capitolo si puo' ritrovare nel testo.
  val chapters by produceState(emptyList<Chapters.Chapter>(), state.segments, state.durationMs, searchOnRaw, cloudRaw) {
    value = if (searchOnRaw && !cloudRaw) {
      withContext(Dispatchers.Default) { Chapters.index(state.segments, state.durationMs.takeIf { it > 0 }) }
    } else {
      emptyList()
    }
  }
  // Il capitolo in ascolto, derivato come il paragrafo attivo: la pagina si ricompone quando cambia
  // capitolo, non a ogni battito. -1 finche' il lettore non e' partito: «adesso» sul primo capitolo
  // di una registrazione mai ascoltata sarebbe falso.
  val currentChapter by remember(chapters) {
    derivedStateOf {
      val now = playback.value
      if (chapters.isEmpty() || (!now.playing && now.positionMs <= 0L)) -1 else Chapters.currentIndex(chapters, now.positionMs)
    }
  }
  var showingChapters by remember { mutableStateOf(false) }

  fun openChapter(chapter: Chapters.Chapter) {
    showingChapters = false
    // Il lettore all'inizio del capitolo, e il testo con lui: l'inizio di un capitolo e' sempre
    // l'inizio di un paragrafo, perche' un silenzio di un minuto va sempre a capo.
    onSeek(chapter.startMs)
    val paragraph = paragraphs.indexOfFirst { it.startMs >= chapter.startMs }.takeIf { it >= 0 } ?: return
    scope.launch { scrollToKeyed(listState, PARAGRAPH_KEY, paragraph, paragraphs.size) }
  }

  val renameLabel = stringResource(R.string.session_rename)
  val refineLabel = stringResource(R.string.refine_action)
  val retranscribeLabel = stringResource(R.string.session_retranscribe)
  val mergeLabel = stringResource(R.string.session_merge)
  val deleteLabel = stringResource(R.string.session_delete)
  val moreLabel = stringResource(R.string.action_more)
  val chaptersLabel = stringResource(R.string.session_chapters)
  val stopPlaybackLabel = stringResource(R.string.player_stop)
  val sleepTimerLabel = when {
    sleepAtEndOfItem -> stringResource(R.string.player_sleep_timer_active_end)
    remainingSleepMinutes != null -> stringResource(R.string.player_sleep_timer_active_minutes, remainingSleepMinutes)
    else -> stringResource(R.string.player_sleep_timer)
  }
  val hasSleepTimer = sleepAtMillis != null || sleepAtEndOfItem
  // Lo stato nel nome, perche' il menu dell'engine non ha una spunta; e la soglia, perche' le righe
  // della trascrizione dicono solo i silenzi di un minuto e piu', e un salto di 14 secondi senza
  // la soglia sembrerebbe un errore.
  val skipSeconds = (SilenceSkipper.MIN_GAP_MS / 1_000L).toInt()
  val skipSilenceLabel = stringResource(if (skipSilence) R.string.session_skip_silence_active else R.string.session_skip_silence_inactive, skipSeconds)
  val noticeText = skipNotice?.let { skippedLabel(it.skippedMs) }
  CloseWhenGone(gone = !state.loading && state.session == null, onBack = onBack)
  // La lezione e' della sua materia: l'app prende quel colore.
  ReportSubject(state.folder?.asSubject())
  val materialLabel = stringResource(R.string.rv2_associated_material)
  val cancelAlignmentLabel = stringResource(R.string.alignment_ui_cancel)

  val searchLabel = stringResource(R.string.session_search)

  val aria = rememberFluidAskAriaState()
  val ariaStatus by ariaSession.status.collectAsStateWithLifecycle()
  val ariaUnavailable = rememberAriaUnavailable(ariaStatus, ariaSession)
  val ariaStrings = FluidAskAriaStrings.of(fluidLanguage())
  // Wave C · La pagina di Aria si compone quando si manda la domanda (o si apre «Cosa vede Aria»): il minuto in
  // ascolto adesso e il paragrafo che lo contiene, senza ricomporre la schermata a ogni battito del lettore.
  val ariaLanguage = fluidLanguage()
  val ariaSelection = rememberAriaSelectionCapture(aria)
  val latestParagraphs by rememberUpdatedState(paragraphs)
  val latestCloud by rememberUpdatedState(cloud)
  val latestCloudRaw by rememberUpdatedState(cloudRaw)
  val latestChapters by rememberUpdatedState(chapters)
  val recordingsLock = dev.pampa.pampanotes.security.LocalRecordingsLock.current
  val personalContentLocked = dev.pampa.pampanotes.security.LocalPersonalContentLocked.current
  val recordingsUnlocked = recordingsLock?.unlocked?.collectAsStateWithLifecycle()?.value == true
  val sessionAriaAllowed = state.session != null && PampaDeviceHandoff.allowed(
    personal = state.personal,
    recordingsLocked = personalContentLocked || (state.lockRecordingsSection && !recordingsUnlocked),
  )
  val ariaPageAt: (() -> AiAssistPage?)? = if (sessionAriaAllowed) {
    {
      val liveLocked = personalContentLocked ||
        (state.lockRecordingsSection && recordingsLock?.isEffectivelyUnlocked() != true)
      if (!PampaDeviceHandoff.allowed(state.personal, liveLocked)) {
        null
      } else {
        state.session?.let { session ->
          val position = playback.value.positionMs.coerceAtLeast(0L)
          val activeKind = state.activeTranscript?.kind
          val cloudDoc = latestCloud
          val (moment, momentStartMs) = when {
            latestCloudRaw && cloudDoc != null && cloudDoc.blocks.isNotEmpty() -> {
              val blockIndex = cloudDoc.activeBlock(position).takeIf { position > 0L && it >= 0 }
                ?: firstVisibleKeyed(listState, PARAGRAPH_KEY)?.coerceIn(0, cloudDoc.blocks.lastIndex)
                ?: 0
              val current = cloudDoc.blocks[blockIndex]
              val next = cloudDoc.blocks.getOrNull(blockIndex + 1)?.text
              val text = if (current.text.length < MOMENT_MIN_CHARS && next != null) "${current.text} $next" else current.text
              text to cloudDoc.timeAt(blockIndex, 0)
            }
            activeKind == TranscriptKind.REFINED && position <= 0L -> null to null
            else -> {
              val shown = latestParagraphs
              val index = when {
                shown.isEmpty() -> -1
                position > 0L -> shown.indexOfLast { it.startMs <= position }.coerceAtLeast(0)
                else -> firstVisibleKeyed(listState, PARAGRAPH_KEY)?.coerceIn(0, shown.lastIndex) ?: 0
              }
              val paragraph = shown.getOrNull(index)
              val text = paragraph?.let { current ->
                // Il contorno: un paragrafo corto si allunga col successivo, cosi' la frase in ascolto non resta senza seguito.
                val next = shown.getOrNull(index + 1)?.text
                if (current.text.length < MOMENT_MIN_CHARS && next != null) "${current.text} $next" else current.text
              }
              text to paragraph?.startMs
            }
          }
          val chapterList = latestChapters
          val chapterLine = if (chapterList.isNotEmpty() && position > 0L) {
            chapterList.getOrNull(Chapters.currentIndex(chapterList, position))?.let {
              PampaAriaPages.chapterLine(it.number, chapterList.size, it.startMs, ariaLanguage.tag)
            }
          } else {
            null
          }
          PampaAriaPages.forSession(
            sessionId = session.id,
            title = listOf(session.title, session.date).filter { it.isNotBlank() }.joinToString(" · "),
            noteTitle = state.note?.title,
            folderPath = state.folder?.name,
            transcriptText = state.activeTranscript?.text,
            wordCount = state.activeTranscript?.wordCount,
            positionMs = position,
            momentText = moment,
            momentStartMs = momentStartMs,
            chapterLine = chapterLine,
            selectedText = ariaSelection.text,
            language = ariaLanguage.tag,
          )
        }
      }
    }
  } else {
    null
  }
  // Wave C · «Continua su un altro dispositivo»: la lezione al minuto in cui la si sta ascoltando, sull'altro telefono o
  // tablet (`pampanotes://session/<id>?at=<ms>`). Solo con «I tuoi dispositivi» di Pampa Store; mai con Registrazioni
  // bloccata.
  val handoff = rememberPampaHandoff()
  val continueOnDeviceLabel = stringResource(R.string.handoff_continue_on_device)
  val handoffLockedLabel = stringResource(R.string.handoff_locked)
  val handoffNotifications = LocalFluidNotificationHostState.current
  val continueOnDevice: () -> Unit = continueOnDevice@{
    val session = state.session ?: return@continueOnDevice
    val locked = personalContentLocked ||
      (state.lockRecordingsSection && recordingsLock?.isEffectivelyUnlocked() != true)
    if (!PampaDeviceHandoff.allowed(personal = state.personal, recordingsLocked = locked)) {
      scope.launch {
        handoffNotifications?.show(
          FluidNotification(id = "pampa-handoff-locked", title = "", message = handoffLockedLabel, tone = FluidNotificationTone.Warning),
        )
      }
    } else {
      val title = listOf(session.title, session.date).filter { it.isNotBlank() }.joinToString(" · ")
        .ifBlank { state.note?.title.orEmpty() }
      handoff.send(PampaLinks.session(session.id, playback.value.positionMs.takeIf { it > 0L }), title)
    }
  }
  val ariaSuggestions = listOf(
    stringResource(R.string.aria_suggest_session_summary),
    stringResource(R.string.aria_suggest_session_concepts),
    stringResource(R.string.aria_suggest_session_exam),
  )
  // Ricerca nella trascrizione e superficie «Chiedi ad Aria» condividono il fondo schermo:
  // aprire l'una chiude l'altra cosi' i due campi di testo non si sovrappongono mai.
  LaunchedEffect(search.open) { if (search.open && aria.isOpen) aria.onPageInteraction() }
  LaunchedEffect(aria.isOpen) { if (aria.isOpen && search.open) search.close() }
  val ariaBottomDp = if (aria.isOpen) with(LocalDensity.current) { aria.occupiedHeightPx.toDp() } else 0.dp
  @OptIn(ExperimentalLayoutApi::class)
  val imeVisible = WindowInsets.isImeVisible
  // Il lettore resta raggiungibile anche con Aria ridotta a pillola o risposta breve (`Working`/`Brief`);
  // si nasconde solo quando Aria e' espansa a schermo (`Open`) o la tastiera occupa il fondo.
  val showPlayerBar = state.playable && aria.stage != FluidAskAriaStage.Open && (!aria.isOpen || !imeVisible)

  FluidScreen(
    title = state.session?.let { sessionHeading(it.title, it.date) } ?: stringResource(R.string.session_loading),
    subtitle = state.note?.title,
    onBack = onBack,
    listState = listState,
    ambient = FluidAmbient(tone = FluidHeroTone.Primary),
    titleFacets = buildList {
      if (state.durationMs > 0) add(Formats.durationShort(state.durationMs))
      state.activeTranscript?.let { add(pluralStringResource(R.plurals.session_words, it.wordCount, it.wordCount)) }
    },
    // Il lettore galleggia sopra la lista (e sopra Aria quando Aria e' compatta), quindi la lista
    // lascia spazio a entrambi per poter leggere fino all'ultimo paragrafo.
    extraBottomPadding = (if (showPlayerBar) PlayerBarHeight else 0.dp) +
      (if (search.open) SearchBarHeight else 0.dp) +
      ariaBottomDp,
    toolbar = {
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
      // La lente apre e chiude la ricerca dentro la registrazione: c'e' solo quando c'e' un testo.
      if (active != null && active.text.isNotBlank()) {
        button(
          id = "search",
          icon = FluidIcons.Search,
          label = searchLabel,
          selected = search.open,
          onClick = { if (search.open) search.close() else search.show() },
        )
      }
      action(
        id = "more",
        icon = FluidIcons.MoreHoriz,
        label = moreLabel,
        menu = {
          buildList {
            if (state.raw?.let(dev.pampa.pampanotes.core.alignment.CloudTranscriptMoments::usesCloudEvidence) == true) {
              add(FluidContextAction(label = cancelAlignmentLabel, icon = FluidIcons.Close, onClick = onCancelAlignment))
            }
            // SessionViewModel deliberately suppresses the subject for personal material. Keep
            // its legacy body, tags, language, sources and existing note-level actions reachable.
            if (!state.loading && state.folder == null) state.note?.let { note ->
              add(FluidContextAction(label = materialLabel, icon = FluidIcons.Description) { onOpenNote(note.id) })
            }
            if (state.playable && state.segments.isNotEmpty()) {
              add(
                FluidContextAction(
                  label = skipSilenceLabel,
                  icon = FluidIcons.Speed,
                  selected = skipSilence,
                  onClick = { onSkipSilence(!skipSilence) },
                ),
              )
            }
            if (state.playable) {
              add(
                FluidContextAction(
                  label = sleepTimerLabel,
                  icon = FluidIcons.Bedtime,
                  selected = hasSleepTimer,
                  onClick = { showingSleepTimer = true },
                ),
              )
              if (canStopPlayback) {
                add(
                  FluidContextAction(
                    label = stopPlaybackLabel,
                    icon = FluidIcons.Stop,
                    onClick = onStopPlayback,
                  ),
                )
              }
            }
            if (chapters.isNotEmpty()) {
              add(FluidContextAction(label = chaptersLabel, icon = FluidIcons.FormatListBulleted) { showingChapters = true })
            }
            if (handoff.available && state.session != null) {
              add(FluidContextAction(label = continueOnDeviceLabel, icon = FluidIcons.PhoneAndroid, onClick = continueOnDevice))
            }
            // B5 · Spento da remoto (`Flags.Refinement`), «Ripulisci» non si offre.
            if (refinementAvailable && state.raw != null && state.job == null) {
              add(
                FluidContextAction(
                  label = refineLabel,
                  icon = FluidIcons.AutoAwesome,
                  onClick = {
                    onPrepareRefinement()
                    refining = true
                  },
                ),
              )
            }
            if (state.canRetranscribe) {
              add(FluidContextAction(label = retranscribeLabel, icon = FluidIcons.Refresh) { confirmingRetranscribe = true })
            }
            add(FluidContextAction(label = renameLabel, icon = FluidIcons.Edit) { renaming = true })
            if (state.canMerge) {
              add(FluidContextAction(label = mergeLabel, icon = FluidIcons.Layers, onClick = onMerge))
            }
            add(
              FluidContextAction(
                label = deleteLabel,
                icon = FluidIcons.Delete,
                destructive = true,
                startsSection = true,
                onClick = { confirmingDelete = true },
              ),
            )
          }
        },
      )
    },
    overlay = { backdrop ->
      val hasTimedTranscript = (rawParagraphsShown && fluidTranscript.hasTimes) ||
        (cloudRaw && active?.kind == TranscriptKind.RAW && cloud?.hasMeasured == true)
      if (playing && !following && !search.open && aria.stage != FluidAskAriaStage.Open && hasTimedTranscript) {
        FluidGlassButton(
          text = transcriptStrings.returnToVoice,
          onClick = {
            onFollowPlayback()
            followRequest++
          },
          backdrop = backdrop,
          modifier = Modifier
            .align(Alignment.BottomCenter)
            .navigationBarsPadding()
            .padding(bottom = (if (showPlayerBar) PlayerBarHeight + 24.dp else 20.dp) + ariaBottomDp)
            .fluidNotificationAvoidance(),
        )
      }
      if (showPlayerBar) {
        PlayerBar(
          state = playback.value,
          backdrop = backdrop,
          onPlayPause = onPlayPause,
          onSkip = onSkip,
          onSeek = onSeek,
          onCycleSpeed = onCycleSpeed,
          notice = noticeText?.takeIf { skipSilence },
          skippingSilence = skipSilence && state.segments.isNotEmpty() && state.segments.all { it.partEndMs > it.partStartMs },
          // I capitoli sono punti sulla pista: l'inizio di ognuno si raggiunge da li'.
          marks = remember(chapters, state.durationMs) { chapterMarks(chapters.map { it.startMs }, state.durationMs) },
          envelope = envelope,
          modifier = Modifier
            .align(Alignment.BottomCenter)
            .navigationBarsPadding()
            .padding(
              start = 16.dp,
              end = 16.dp,
              top = 12.dp,
              bottom = if (aria.isOpen) ariaBottomDp + 8.dp else 12.dp,
            )
            .fluidNotificationAvoidance(),
        )
      }
      if (search.open && !aria.isOpen) {
        // Sopra il lettore, o sopra la tastiera quando c'e': il lettore resta sotto la tastiera, e
        // lasciargli lo spazio vorrebbe dire una barra sospesa a mezz'aria.
        @OptIn(ExperimentalLayoutApi::class)
        val keyboard = WindowInsets.isImeVisible
        TranscriptSearchBar(
          state = search,
          backdrop = backdrop,
          onPrevious = { stepSearch(-1) },
          onNext = { stepSearch(1) },
          onClose = { search.close() },
          modifier = Modifier
            .align(Alignment.BottomCenter)
            .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars))
            .padding(horizontal = 16.dp)
            .padding(bottom = if (state.playable && !keyboard) PlayerBarHeight + 16.dp else 12.dp),
        )
      }
      PampaAskAriaOverlay(
        state = aria,
        session = ariaSession,
        backdrop = backdrop,
        page = null,
        suggestions = ariaSuggestions,
        pageAt = ariaPageAt,
      )
    },
  ) {
    // Wave B · Lettura prima: l'ordine delle sezioni sta in [SessionSectionOrder] — la trascrizione subito in cima, le
    // registrazioni (richiudibili) in fondo. Sopra il testo restano solo le cose su cui si agisce.
    for (section in SessionSectionOrder) {
      when (section) {
        SessionSection.JOB -> {
          jobItem(state, onCancelJob, onRetryJob = {
            if (it.type == JobType.REFINE) refining = true
            else if (FailedJobs.requiresNewRequest(it)) confirmingRetranscribe = true
            // «Trascrivi lo stesso» su una registrazione muta: la stessa strada di «Trascrivi», stima e budget compresi.
            else if (it.errorCode == FailedJobs.NO_SPEECH) requestTranscribe()
            else onRetrySavedJob(it.id)
          }, onDismissJob = onDismissJob, onRecoverJob = { recoveryJob = it })
          val waitingForComputer = state.job?.let { JobPhase.parse(it.phase) } == JobPhase.Endpoint
          if (waitingForComputer) {
            tailscaleCard?.let { card ->
              item(key = "tailscale") {
                TailscaleReminderCard(card, onTurnOn = tailscale::turnOn, onOpen = tailscale::open)
              }
            }
          }
        }
        // «Il testo che arriva a pezzi», sotto la scheda del lavoro finche' il lavoro va (PartialTranscriptBlock.kt).
        SessionSection.PARTIAL -> if (state.job != null) partialTranscriptItems(state.partial, onSeek)
        SessionSection.REMOTE_AUDIO -> remoteAudioItem(state, onFetchMissing)
        // Una parte tornata senza testo, col tasto per rifarla: e' un avviso su cui si agisce.
        SessionSection.ACTIONABLE_NOTICES -> untranscribedItem(state, onRetranscribe = { confirmingRetranscribe = true })
        SessionSection.TRANSCRIPT_HEADER -> transcriptSection(
          state,
          requestTranscribe,
          onShowTranscript,
          transcribeChecking = transcribeChecking,
          transcribeError = transcribeError,
          refinementAvailable = refinementAvailable,
        ) {
          onPrepareRefinement()
          refining = true
        }
        SessionSection.TIMING_CHIP -> if (timingInfo.shown && state.activeTranscript != null) {
          item(key = "timing-chip") { TranscriptTimingChip(info = timingInfo, onOpen = { showingTimingInfo = true }) }
        }
        SessionSection.TRANSCRIPT -> transcriptBody(
          state, paragraphs, activeParagraph, { playback.value.positionMs },
          onSeek = { ms ->
            if (aria.isOpen) aria.onPageInteraction()
            onSeek(ms)
          },
          runSummary = runSummary,
          cloudRaw = cloudRaw,
          cloud = cloud,
          cloudSearchReady = cloudSearchReady,
          cloudHighlights = cloudHighlights,
          search = search,
          refinedBlocks = refinedBlocks.takeIf { search.open },
          chapters = chapters,
          currentChapter = currentChapter,
          onOpenChapters = { showingChapters = true },
          voiceNames = voiceNames,
          transcriptStrings = transcriptStrings,
          onParagraphLayout = { index, layout -> paragraphLayouts[index] = layout },
          onVoiceClick = { voice, origin ->
            voiceOrigin = origin
            editingVoice = voice
          },
          ariaSelection = ariaSelection,
          askAriaLabel = ariaStrings.ask,
          onAskAria = { aria.openForSelection() },
        )
        SessionSection.RECORDINGS -> partsSection(state, onSeek, onMovePart, onMovePartTo, onSplitAt) { confirmingPartDelete = it }
      }
    }
  }

  if (showingTimingInfo && timingInfo.shown) {
    TranscriptTimingAlert(info = timingInfo, onDismiss = { showingTimingInfo = false })
  }

  // Wave B · La conferma di «Trascrivi» nel cloud, con la stima dentro: niente piu' riquadri fissi sopra la pagina.
  if (confirmingCloudTranscribe) {
    FluidAlert(
      onDismissRequest = { confirmingCloudTranscribe = false },
      title = stringResource(R.string.session_cloud_confirm_title),
      message = cloudEstimateText(cloudPreflight),
      actions = listOf(
        FluidAlertAction(
          label = stringResource(R.string.note_transcribe),
          emphasis = FluidAlertAction.Emphasis.Preferred,
          // Spento finche' la stima arriva, e quando il budget la blocca.
          enabled = cloudConfirmEnabled,
          onClick = {
            if (cloudConfirmEnabled) {
              confirmingCloudTranscribe = false
              onTranscribe()
            }
          },
        ),
        FluidAlertAction(
          label = stringResource(R.string.cloud_cost_title),
          onClick = {
            confirmingCloudTranscribe = false
            showingCloudCosts = true
          },
        ),
        FluidAlertAction(label = stringResource(R.string.action_cancel), onClick = { confirmingCloudTranscribe = false }),
      ),
    )
  }

  SleepTimerSheet(
    visible = showingSleepTimer && state.playable,
    sleepAtMillis = sleepAtMillis,
    sleepAtEndOfItem = sleepAtEndOfItem,
    source = moreSource,
    onSelectMinutes = onSetSleepTimer,
    onSelectEndOfPart = onSleepAtEndOfItem,
    onCancel = onCancelSleepTimer,
    onDismiss = { showingSleepTimer = false },
  )

  // I capitoli contano le voci per numero; i nomi dati si ritrovano dalla chiave di ciascuna.
  val namesByNumber = remember(state.segments, voiceNames) {
    TranscriptParagraphs.voices(state.segments).mapNotNull { (key, number) -> voiceNames[key]?.let { number to it } }.toMap()
  }
  ChaptersSheet(
    chapters = chapters,
    current = currentChapter,
    visible = showingChapters && chapters.isNotEmpty(),
    voiceName = { namesByNumber[it] },
    onPick = { openChapter(it) },
    onDismiss = { showingChapters = false },
  )

  val voiceSuggestions = remember(editingVoice, state.session?.voiceNames, state.siblings) {
    val voice = editingVoice ?: return@remember emptyList()
    val columns = (listOfNotNull(state.session) + state.siblings).distinctBy { it.id }.map { it.voiceNames }
    VoiceNames.suggestions(columns, exclude = voice.name)
  }
  VoiceRenameSheet(
    voice = editingVoice,
    suggestions = voiceSuggestions,
    origin = { voiceOrigin },
    onDismiss = { editingVoice = null },
    onConfirm = { voice, name ->
      editingVoice = null
      onRenameVoice(voice.key, name)
    },
  )

  SessionRenameSheet(
    title = state.session?.title.orEmpty(),
    date = state.session?.date.orEmpty(),
    visible = renaming && state.session != null,
    source = moreSource,
    onDismiss = { renaming = false },
    onConfirm = { title, date ->
      renaming = false
      onRename(title, date)
    },
  )

  RefineSheet(
    initialPreset = refineDefaults.preset,
    initialCustomPrompt = refineDefaults.customPrompt,
    hasKey = refineDefaults.hasKey,
    visible = refining && refinementAvailable,
    source = moreSource,
    onDismiss = { refining = false },
    onConfirm = { preset, prompt ->
      refining = false
      onRefine(preset, prompt)
    },
  )

  if (confirmingRetranscribe) {
    FluidAlert(
      onDismissRequest = { confirmingRetranscribe = false },
      title = stringResource(R.string.session_retranscribe_title),
      message = listOfNotNull(
        stringResource(if (state.failedJob?.let { FailedJobs.requiresNewRequest(it) } == true)
          R.string.cloud_recovery_resend_warning else R.string.session_retranscribe_message),
        // Wave B · Nel cloud la stima sta dentro la conferma (anche mentre arriva).
        cloudEstimateText(cloudPreflight).takeIf { needsCloudConfirm },
      ).joinToString("\n\n"),
      actions = buildList {
        add(
          FluidAlertAction(
            label = retranscribeLabel,
            emphasis = FluidAlertAction.Emphasis.Preferred,
            // Come «Trascrivi» nel cloud: spento finche' la stima arriva e quando il budget la blocca.
            enabled = cloudConfirmEnabled,
            onClick = {
              if (cloudConfirmEnabled) {
                confirmingRetranscribe = false
                onTranscribe()
              }
            },
          ),
        )
        add(
          FluidAlertAction(
            label = stringResource(R.string.tx_opts_choose),
            onClick = {
              confirmingRetranscribe = false
              choosingTranscribeOptions = true
            },
          ),
        )
        if (needsCloudConfirm) {
          add(
            FluidAlertAction(
              label = stringResource(R.string.cloud_cost_title),
              onClick = {
                confirmingRetranscribe = false
                showingCloudCosts = true
              },
            ),
          )
        }
        add(FluidAlertAction(label = stringResource(R.string.action_cancel), onClick = { confirmingRetranscribe = false }))
      },
    )
  }

  if (rememberOnceOpened(choosingTranscribeOptions)) {
    TranscribeOptionsSheet(
      visible = choosingTranscribeOptions,
      sessionId = state.session?.id,
      onDismiss = { choosingTranscribeOptions = false },
      onConfirm = { overrides ->
        choosingTranscribeOptions = false
        onTranscribeWith(overrides)
      },
    )
  }
  if (rememberOnceOpened(showingCloudCosts)) {
    dev.pampa.pampanotes.ui.cloudcost.CloudCostsSheet(
      visible = showingCloudCosts,
      onDismiss = { showingCloudCosts = false },
    )
  }

  confirmingPartDelete?.let { partId ->
    val part = state.parts.firstOrNull { it.id == partId }
    FluidAlert(
      onDismissRequest = { confirmingPartDelete = null },
      title = stringResource(R.string.part_delete_title),
      message = stringResource(
        R.string.part_delete_message,
        part?.originalName.orEmpty(),
        Formats.duration(part?.durationMs ?: 0L),
      ),
      actions = listOf(
        FluidAlertAction(
          label = stringResource(R.string.part_delete),
          emphasis = FluidAlertAction.Emphasis.Destructive,
          onClick = {
            confirmingPartDelete = null
            onDeletePart(partId)
          },
        ),
        FluidAlertAction(label = stringResource(R.string.action_cancel), onClick = { confirmingPartDelete = null }),
      ),
    )
  }

  if (confirmingDelete) {
    FluidAlert(
      onDismissRequest = { confirmingDelete = false },
      title = stringResource(R.string.session_delete_title),
      message = pluralStringResource(R.plurals.session_delete_message, state.parts.size, state.parts.size),
      actions = listOf(
        FluidAlertAction(
          label = deleteLabel,
          emphasis = FluidAlertAction.Emphasis.Destructive,
          onClick = {
            confirmingDelete = false
            onDeleteSession()
          },
        ),
        FluidAlertAction(label = stringResource(R.string.action_cancel), onClick = { confirmingDelete = false }),
      ),
    )
  }
}

// -------------------------------------------------------------------------------------------------
// Le sezioni
// -------------------------------------------------------------------------------------------------

private fun LazyListScope.jobItem(
  state: SessionUiState,
  onCancelJob: (String) -> Unit,
  onRetryJob: (JobEntity) -> Unit,
  onDismissJob: (String) -> Unit,
  onRecoverJob: (String) -> Unit,
) {
  val job = state.job
  val failed = state.failedJob
  if (job == null && failed != null && state.elsewhere == null) {
    item(key = "job-failed") {
      // Una registrazione muta non e' un guasto: e' la risposta. Niente rosso, e il tasto dice che
      // rifarla da' con ogni probabilita' lo stesso risultato.
      val silent = failed.errorCode == FailedJobs.NO_SPEECH
      val cancelled = failed.state == JobState.CANCELLED
      val newRequest = FailedJobs.requiresNewRequest(failed)
      // Una ripulitura non riuscita, con la grezza li' sotto, non ha perso niente: la lezione si
      // legge lo stesso. Una scheda quieta, non l'allarme in cima alla pagina.
      val minor = failed.type == JobType.REFINE && state.raw != null
      FluidCard(highlighted = !minor) {
        Text(
          text = stringResource(
            when {
              cancelled -> R.string.cloud_recovery_cancelled
              silent -> R.string.job_no_speech_title
              failed.type == JobType.REFINE -> R.string.job_failed_refine
              else -> R.string.job_failed_transcribe
            },
          ),
          style = MaterialTheme.typography.titleSmall,
          color = if (silent || minor || cancelled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error,
        )
        Text(
          text = if (cancelled) stringResource(R.string.cloud_recovery_local)
            else jobErrorText(failed.errorCode ?: "unknown", failed.errorMessage, failed.provider),
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (failed.type == JobType.TRANSCRIBE && failed.provider != "custom") {
          FluidButton(text = stringResource(R.string.cloud_recovery_open), onClick = { onRecoverJob(failed.id) },
            style = FluidButtonStyle.Tinted, fillWidth = true)
          Text(text = stringResource(R.string.cloud_recovery_hide_detail), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        // Hiding the card must not discard received results or their owner row.
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
          FluidButton(
            text = stringResource(R.string.job_dismiss),
            onClick = { onDismissJob(failed.id) },
            style = FluidButtonStyle.Plain,
            fillWidth = true,
            modifier = Modifier.weight(1f),
          )
          FluidButton(
            text = stringResource(when {
              newRequest -> R.string.cloud_recovery_new_request
              silent -> R.string.job_no_speech_retry
              else -> R.string.job_retry
            }),
            onClick = { onRetryJob(failed) },
            style = FluidButtonStyle.Plain,
            fillWidth = true,
            modifier = Modifier.weight(1f),
          )
        }
      }
    }
    return
  }
  if (job == null) {
    // Il lavoro sta su un altro dispositivo: qui non ci sono barre da mostrare, solo dove, e che
    // il testo arrivera' da solo.
    val remote = state.elsewhere ?: return
    item(key = "job-elsewhere") {
      FluidInlineMessage(
        title = stringResource(R.string.transcribing_elsewhere, remote.device),
        message = stringResource(R.string.transcribing_elsewhere_detail),
        tone = FluidTone.Info,
      )
    }
    return
  }
  item(key = "job") {
    FluidCard {
      Text(
        text = jobPhaseText(job),
        style = MaterialTheme.typography.titleSmall,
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
  }
}

/**
 * Le registrazioni che non sono su questo dispositivo.
 *
 * Una sessione arrivata dall'indice in cloud ha le righe e non i file: si dice dove sono e si
 * offre di prenderli, con il peso davanti, perche' da fuori casa passano da Tailscale e sessanta
 * megabyte l'ora sono una scelta da fare sapendolo. Quando invece l'altro dispositivo non le ha
 * ancora archiviate, non c'e' niente da chiedere a nessuno, e lo si dice.
 */
private fun LazyListScope.remoteAudioItem(state: SessionUiState, onFetch: () -> Unit) {
  val allMissing = state.missing?.takeIf { it.isNotEmpty() } ?: return
  if (dev.pampa.pampanotes.core.importing.PampaBundleOmissions.omitted(allMissing, state.relayParts).isNotEmpty()) {
    item(key = "bundle-omitted-audio") {
      FluidInlineMessage(title = stringResource(R.string.session_bundle_omitted_title),
        message = stringResource(R.string.session_bundle_omitted_detail), tone = FluidTone.Warning)
    }
  }
  val missing = allMissing
  item(key = "remote-audio") {
    val fetch = state.fetch
    val bytes = missing.sumOf { it.sizeBytes }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
      when {
        fetch != null && fetch.error == null -> {
          FluidInlineMessage(
            title = stringResource(R.string.session_remote_fetching, (fetch.done + 1).coerceAtMost(fetch.total), fetch.total),
            message = fetch.label,
            tone = FluidTone.Info,
          )
          FluidProgressBar(progress = { fetch.fraction }, modifier = Modifier.padding(horizontal = 4.dp))
        }
        missing.all { it.archivedAt > 0 || it.id in state.relayParts } -> {
          val detail = if (missing.any { it.id in state.relayParts }) stringResource(R.string.relay_audio_available, Formats.bytes(bytes))
            else pluralStringResource(R.plurals.session_remote_detail, missing.size, missing.size, Formats.bytes(bytes))
          FluidInlineMessage(
            title = stringResource(if (state.relayParts.isNotEmpty()) R.string.relay_audio_title else R.string.session_remote_title),
            message = fetch?.error?.let { detail + "\n" + stringResource(R.string.session_remote_error, it) } ?: detail,
            tone = if (fetch?.error != null) FluidTone.Danger else FluidTone.Warning,
          )
          FluidButton(text = stringResource(R.string.session_remote_fetch), onClick = onFetch, fillWidth = true)
        }
        else -> {
          FluidInlineMessage(
            title = stringResource(R.string.session_remote_unavailable_title),
            message = fetch?.error ?: state.relayProblem?.let { stringResource(dev.pampa.pampanotes.ui.cloudrelay.relayMessage(it)) }
              ?: stringResource(R.string.relay_send_from_original),
            tone = FluidTone.Warning,
          )
          // A fresh on-demand lookup may find an upload completed while this page was open.
          FluidButton(text = stringResource(R.string.relay_check_download), onClick = onFetch, fillWidth = true,
            style = FluidButtonStyle.Plain)
        }
      }
    }
  }
}

/** Wave B · Le sezioni della pagina di una sessione. */
enum class SessionSection { JOB, PARTIAL, REMOTE_AUDIO, ACTIONABLE_NOTICES, TRANSCRIPT_HEADER, TIMING_CHIP, TRANSCRIPT, RECORDINGS }

/**
 * Wave B · L'ordine «lettura prima»: il lavoro in corso e cio' su cui si agisce (scaricare, rifare una parte), poi
 * subito la trascrizione — le schede delle versioni, il chip «Tempi stimati ⓘ», il testo — e solo in fondo le
 * registrazioni, chiuse in una sezione richiudibile. Prima le registrazioni stavano sopra il testo, e per leggere la
 * lezione si scorreva oltre l'elenco dei file.
 */
val SessionSectionOrder: List<SessionSection> = listOf(
  SessionSection.JOB,
  SessionSection.PARTIAL,
  SessionSection.REMOTE_AUDIO,
  SessionSection.ACTIONABLE_NOTICES,
  SessionSection.TRANSCRIPT_HEADER,
  SessionSection.TIMING_CHIP,
  SessionSection.TRANSCRIPT,
  SessionSection.RECORDINGS,
)

/** Wave B · Il tag della sezione richiudibile delle registrazioni, per i test. */
const val PARTS_DISCLOSURE_TAG = "session-parts"

/**
 * Wave B · Le registrazioni della sessione, **sotto la trascrizione** e chiuse in una sezione richiudibile
 * («3 registrazioni ›»): si leggono come un nastro solo, e servono quando si vuole riordinarle, separarle o toglierne
 * una (tenendo premuta la riga), non ogni volta che si apre la lezione. Dentro, righe e divisori: nessun secondo
 * gruppo dentro il vetro della sezione.
 */
private fun LazyListScope.partsSection(
  state: SessionUiState,
  onSeek: (Long) -> Unit,
  onMovePart: (String, Int) -> Unit,
  onMovePartTo: (String, String) -> Unit,
  onSplitAt: (String) -> Unit,
  onDeletePart: (String) -> Unit,
) {
  if (state.parts.isEmpty()) return
  item(key = "parts") {
    val up = stringResource(R.string.part_move_up)
    val down = stringResource(R.string.part_move_down)
    val split = stringResource(R.string.part_split)
    val delete = stringResource(R.string.action_delete)
    val moveTo = stringResource(R.string.part_move_to)
    val siblingLabels = state.siblings.associateWith { sessionHeading(it.title, it.date) }
    val disclosure = rememberFluidDisclosureState(initiallyExpanded = false)
    FluidDisclosureGroup(
      title = pluralStringResource(R.plurals.session_parts_disclosure, state.parts.size, state.parts.size),
      state = disclosure,
      summary = Formats.durationShort(state.parts.sumOf { it.durationMs }),
      modifier = Modifier.testTag(PARTS_DISCLOSURE_TAG),
    ) {
      var offset = 0L
      state.parts.forEachIndexed { index, part ->
        val start = offset
        offset += part.durationMs
        if (index > 0) FluidListDivider()
        FluidListRow(
          title = part.originalName,
          subtitle = Formats.duration(part.durationMs),
          eyebrow = stringResource(R.string.note_part_number, index + 1),
          // Il tempo a cui comincia nella sessione: e' cosi' che due registrazioni separate si
          // leggono come un nastro solo.
          meta = stringResource(R.string.part_starts_at, Formats.timestamp(start)),
          tone = if (part in state.missingText) FluidTone.Warning else FluidTone.Neutral,
          onClick = { onSeek(start) },
          contextActions = {
            buildList {
              if (index > 0) add(FluidContextAction(label = up) { onMovePart(part.id, -1) })
              if (index < state.parts.lastIndex) add(FluidContextAction(label = down) { onMovePart(part.id, 1) })
              if (index > 0) add(FluidContextAction(label = split) { onSplitAt(part.id) })
              siblingLabels.forEach { (session, label) ->
                add(FluidContextAction(label = "$moveTo $label") { onMovePartTo(part.id, session.id) })
              }
              add(FluidContextAction(label = delete, destructive = true) { onDeletePart(part.id) })
            }
          },
        )
      }
    }
  }
}

/**
 * Le registrazioni tornate senza testo o rimaste senza: un avviso su cui si agisce, quindi sopra la trascrizione.
 *
 * Tornate vuote e arrivate dopo sono due cose diverse: una registrazione che il servizio ha riportato senza parole —
 * mentre le altre le avevano — non e' «un pezzo che manca», e l'avviso giallo la faceva sembrare un errore dell'app.
 * E' una scheda quieta, col tasto per rifarla.
 */
private fun LazyListScope.untranscribedItem(state: SessionUiState, onRetranscribe: () -> Unit) {
  val returnedEmpty = state.returnedEmpty
  val missingText = state.missingText
  if (returnedEmpty.isNotEmpty() || missingText.isNotEmpty()) {
    item(key = "untranscribed") {
      // L'avviso dice «ritrascrivi la sessione», e il tasto sta qui sotto: prima stava solo nel menu
      // in alto, e chi leggeva l'avviso doveva andarlo a cercare. Stessa conferma del menu.
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (returnedEmpty.isNotEmpty()) {
          FluidInlineMessage(
            title = stringResource(R.string.session_empty_part_title),
            message = pluralStringResource(
              R.plurals.session_empty_part_message,
              returnedEmpty.size,
              returnedEmpty.size,
              returnedEmpty.first().originalName,
            ),
            tone = FluidTone.Neutral,
          )
        }
        if (missingText.isNotEmpty()) {
          FluidInlineMessage(
            title = stringResource(R.string.session_partial_title),
            message = pluralStringResource(
              R.plurals.session_partial_message,
              missingText.size,
              missingText.size,
            ),
            tone = FluidTone.Warning,
          )
        }
        if (state.canRetranscribe) {
          FluidButton(
            text = stringResource(R.string.session_retranscribe),
            onClick = onRetranscribe,
            style = FluidButtonStyle.Tinted,
            fillWidth = true,
            modifier = Modifier.fillMaxWidth(),
          )
        }
      }
    }
  }
}

/**
 * Wave B · «Trascrivi» (e «Ritrascrivi») passano dalla conferma coi costi? Si' se la stima dice cloud; e anche se la
 * stima non e' ancora pronta, o non si e' potuta fare, e chi trascrive e' un servizio cloud: prima un tocco veloce
 * all'apertura della pagina, con la stima ancora in arrivo, partiva senza chiedere niente. Pura.
 */
internal fun transcribeNeedsCloudConfirm(
  preflight: dev.pampa.pampanotes.ui.cloudcost.CloudPreflightUiState,
  providerIsCloud: Boolean,
): Boolean = preflight.cloudItems.isNotEmpty() || (providerIsCloud && (preflight.loading || preflight.failed))

/**
 * Wave B · Il tasto che fa partire la trascrizione dentro la conferma: spento mentre la stima del cloud arriva, e quando
 * la stima dice che il budget la blocca. Pura.
 */
internal fun cloudTranscribeEnabled(
  preflight: dev.pampa.pampanotes.ui.cloudcost.CloudPreflightUiState,
  providerIsCloud: Boolean,
): Boolean = !(providerIsCloud && preflight.loading) && !(preflight.cloudItems.isNotEmpty() && preflight.blocked)

/**
 * Wave B · La stima del cloud, in una frase da mettere **dentro** la conferma di «Trascrivi»: il modello e i minuti,
 * la forbice di spesa, quanto resta del budget, e se qualcosa la blocca. Prima stava in un riquadro fisso sopra la
 * pagina, anche per chi trascrive col computer di casa.
 */
@Composable
internal fun cloudEstimateText(state: dev.pampa.pampanotes.ui.cloudcost.CloudPreflightUiState): String {
  val lines = mutableListOf<String>()
  if (state.loading) lines += stringResource(R.string.cloud_cost_loading)
  if (state.failed) lines += stringResource(R.string.cloud_preflight_unavailable)
  state.cloudItems.take(3).forEach { item ->
    val duration = if (item.durationMs > 0) {
      val mins = ((item.durationMs + 59_999) / 60_000).toInt().coerceAtLeast(1)
      pluralStringResource(R.plurals.cloud_preflight_duration, mins, item.model, mins)
    } else {
      stringResource(R.string.cloud_preflight_unknown_duration, item.model)
    }
    val estimate = item.estimate
    val cost = when {
      estimate.userEstimated -> stringResource(R.string.cloud_preflight_user_estimate, dev.pampa.pampanotes.ui.cloudcost.usd(estimate.maxUsd))
      estimate.maxUsd != null -> stringResource(R.string.cloud_preflight_estimate, dev.pampa.pampanotes.ui.cloudcost.usd(estimate.minUsd), dev.pampa.pampanotes.ui.cloudcost.usd(estimate.maxUsd))
      else -> stringResource(R.string.cloud_preflight_unknown)
    }
    lines += "$duration · $cost"
  }
  state.availableUsd?.let { lines += "${stringResource(R.string.cloud_cost_available)}: ${dev.pampa.pampanotes.ui.cloudcost.usd(it)}" }
  state.cloudItems.mapNotNull { it.blockedReason }.distinct().forEach { lines += jobErrorText(it, null) }
  if (state.batchOverBudget) lines += stringResource(R.string.cloud_error_budget)
  return lines.joinToString("\n")
}

private fun LazyListScope.transcriptSection(
  state: SessionUiState,
  onTranscribe: () -> Unit,
  onShowTranscript: (String) -> Unit,
  transcribeChecking: Boolean,
  transcribeError: String?,
  refinementAvailable: Boolean,
  onRefine: () -> Unit,
) {
  if (state.transcripts.size > 1) {
    item(key = "versions") {
      // Per preset, e unici: due raffinate con lo stesso modello avevano la stessa etichetta, e la
      // scheda si cercava per etichetta — la seconda non si apriva mai.
      val labels = distinctLabels(state.transcripts.map { transcriptLabel(it) })
      val activeIndex = state.transcripts.indexOfFirst { it.id == state.activeTranscript?.id }.coerceAtLeast(0)
      FluidGlassTabs(
        options = state.transcripts.indices.toList(),
        selected = activeIndex,
        onSelect = { index ->
          state.transcripts.getOrNull(index)?.let { onShowTranscript(it.id) }
        },
        label = { labels[it] },
      )
    }
  }

  // Offerto solo quando non esiste ancora una versione ripulita: rifarla sta nel menu in alto, dove
  // vanno le cose che si fanno una volta ogni tanto.
  if (refinementAvailable && state.raw != null && state.transcripts.size == 1 && state.job == null) {
    item(key = "refine") {
      FluidButton(
        text = stringResource(R.string.refine_action),
        onClick = onRefine,
        style = FluidButtonStyle.Plain,
        fillWidth = true,
        modifier = Modifier.fillMaxWidth(),
      )
    }
  }

  if (state.activeTranscript?.status == TranscriptStatus.SUSPICIOUS) {
    item(key = "suspicious") {
      FluidInlineMessage(
        title = stringResource(R.string.transcript_suspicious_title),
        message = stringResource(R.string.transcript_suspicious_message),
        tone = FluidTone.Warning,
      )
    }
  }

  // Con l'avviso del tentativo fallito, che ha gia' il suo tasto, questo ripeterebbe la stessa cosa.
  val failedShown = state.job == null && state.failedJob?.type == JobType.TRANSCRIBE && state.elsewhere == null
  if (state.activeTranscript == null && !state.loading && !failedShown) {
    item(key = "empty") {
      FluidEmptyState(
        title = stringResource(
          if (state.parts.isEmpty()) R.string.session_no_audio_title else R.string.session_no_transcript_title,
        ),
        detail = stringResource(
          when {
            state.parts.isEmpty() -> R.string.session_no_audio_detail
            !state.transcribableHere -> R.string.session_no_transcript_elsewhere
            else -> R.string.session_no_transcript_detail
          },
        ),
      )
    }
    if (state.parts.isNotEmpty() && state.job == null && state.elsewhere == null && state.transcribableHere) {
      item(key = "transcribe") {
        FluidButton(
          text = stringResource(R.string.note_transcribe),
          onClick = onTranscribe,
          enabled = !transcribeChecking,
          loading = transcribeChecking,
          style = FluidButtonStyle.Tinted,
          fillWidth = true,
          modifier = Modifier.fillMaxWidth(),
        )
      }
    }
  }
  // Il perche' di un «Trascrivi» che non e' partito (budget, prezzo che non si sa): sotto il tasto, non in un
  // riquadro fisso sopra la pagina.
  if (transcribeError != null && state.job == null) {
    item(key = "transcribe-error") { FluidInlineMessage(message = jobErrorText(transcribeError, null), tone = FluidTone.Danger) }
  }
}

/**
 * Il testo.
 *
 * Una raffinata non ha segmenti — i tempi vengono dal modello che ha ascoltato, e un testo ripulito
 * da un LLM non ha piu' un cronometro suo — quindi si mostra come markdown e basta. La grezza invece
 * si legge a paragrafi, e ogni frase e' un punto in cui saltare.
 */
private fun LazyListScope.transcriptBody(
  state: SessionUiState,
  paragraphs: List<Paragraph>,
  activeParagraph: Int,
  positionMs: () -> Long,
  onSeek: (Long) -> Unit,
  runSummary: String?,
  search: TranscriptSearchState,
  /** La raffinata a blocchi di testo semplice, mentre si cerca; null quando la ricerca e' chiusa. */
  refinedBlocks: List<String>?,
  cloudRaw: Boolean = false,
  cloud: CloudTranscript? = null,
  cloudSearchReady: Boolean = false,
  cloudHighlights: Map<Int, List<IntRange>> = emptyMap(),
  /** I capitoli della grezza (vuota sotto tre): una riga sopra il testo apre l'elenco. */
  chapters: List<Chapters.Chapter> = emptyList(),
  currentChapter: Int = -1,
  onOpenChapters: () -> Unit = {},
  /** «Rinomina le voci»: i nomi dati alle voci di questa sessione (vedi `VoiceNames`). */
  voiceNames: Map<String, String> = emptyMap(),
  transcriptStrings: FluidTranscriptStrings = FluidTranscriptStrings(),
  onParagraphLayout: (Int, TextLayoutResult) -> Unit = { _, _ -> },
  /** Un tocco sull'etichetta di una voce, con dove sta: apre «Chi e' Voce 2?». */
  onVoiceClick: ((VoiceLabel, Rect?) -> Unit)? = null,
  /** Wave C · La selezione della ripulita per «Chiedi ad Aria» (il menu della selezione); null: niente voce. */
  ariaSelection: AriaSelectionCapture? = null,
  askAriaLabel: String = "",
  onAskAria: () -> Unit = {},
) {
  val active = state.activeTranscript ?: return

  // Wave B · Le note su tempi e allineamento (e la riga del giro) stanno nel chip «Tempi stimati ⓘ» sopra il testo.
  if (cloudRaw) {
    if (cloud != null) {
      itemsIndexed(items = cloud.blocks, key = { index, _ -> "$PARAGRAPH_KEY$index" }) { index, block ->
        CloudTranscriptCard(
          block = block,
          isActive = index == activeParagraph,
          positionMs = positionMs,
          onSeek = onSeek,
          highlights = if (cloudSearchReady) cloudHighlights[index].orEmpty() else emptyList(),
          currentHighlight = if (cloudSearchReady) cloud.highlights(index, listOfNotNull(search.currentMatch)).firstOrNull() else null,
        )
      }
    }
    return
  }

  if (active.kind != TranscriptKind.RAW || paragraphs.isEmpty()) {
    if (refinedBlocks != null) {
      itemsIndexed(items = refinedBlocks, key = { index, _ -> "$REFINED_BLOCK_KEY$index" }) { index, block ->
        FluidCard {
          SearchableText(
            text = block,
            highlights = search.byBlock[index].orEmpty(),
            current = search.currentMatch?.takeIf { it.block == index }?.let { it.start until it.end },
          )
        }
      }
      return
    }
    if (active.text.isNotBlank()) {
      item(key = "refined-${active.id}") {
        FluidCard {
          if (ariaSelection != null && askAriaLabel.isNotEmpty()) {
            AriaSelectableRegion(capture = ariaSelection, label = askAriaLabel, onAsk = onAskAria) {
              MarkdownText(markdown = active.text, modifier = Modifier.fillMaxWidth())
            }
          } else {
            MarkdownText(markdown = active.text, modifier = Modifier.fillMaxWidth())
          }
        }
      }
    }
    return
  }

  // «12 capitoli»: una riga sola sopra il testo, che apre l'elenco (vedi `ChaptersSheet`).
  if (chapters.isNotEmpty()) {
    item(key = "chapters") { ChaptersEntry(chapters = chapters, current = currentChapter, onOpen = onOpenChapters) }
  }

  itemsIndexed(items = paragraphs, key = { index, _ -> "$PARAGRAPH_KEY$index" }) { index, paragraph ->
    val isActive = index == activeParagraph
    // Il silenzio sta nello stesso elemento della lista del paragrafo che viene dopo, non in uno
    // suo: ScrollFollower ritrova i paragrafi per chiave e conta su un elemento per paragrafo.
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
      paragraph.silenceBeforeMs?.let { silence ->
        SilenceRow(silenceMs = silence, resumeMs = paragraph.startMs, onSeek = onSeek)
      }
      ParagraphCard(
        paragraph = paragraph,
        // «Chi parla»: la voce si dice dove cambia, non su ogni card; col nome, se gliel'hanno dato.
        voice = paragraph.voice?.takeIf { it != paragraphs.getOrNull(index - 1)?.voice }?.let { number ->
          paragraph.voiceKey?.let { key -> VoiceLabel(key, number, voiceNames[key]) }
        },
        onVoiceClick = onVoiceClick,
        isActive = isActive,
        // Una lambda e non un valore: la posizione cambia cinque volte al secondo, e passandola come
        // parametro ogni battito rimisurerebbe il paragrafo. Cosi' cambia solo il disegno.
        positionMs = { if (isActive) positionMs() else 0L },
        onSeek = onSeek,
        onLayout = { onParagraphLayout(index, it) },
        transcriptStrings = transcriptStrings,
        highlights = search.byBlock[index].orEmpty(),
        currentHighlight = search.currentMatch?.takeIf { it.block == index }?.let { it.start until it.end },
      )
    }
  }
}

/**
 * «— 16 min di silenzio —» fra due paragrafi.
 *
 * Senza, una pausa di sedici minuti e una di due secondi si vedevano uguali: un paragrafo nuovo e
 * basta, e la frase dopo sembrava la risposta a quella prima. E' una riga quieta — piccola, nel
 * colore secondario, senza card — perche' non e' testo della lezione; un tocco porta dove si
 * ricomincia a parlare, che e' quello che si vuole fare davanti a un quarto d'ora di niente.
 */
@Composable
private fun SilenceRow(silenceMs: Long, resumeMs: Long, onSeek: (Long) -> Unit) {
  val duration = TranscriptParagraphs.silenceDuration(
    silenceMs,
    hours = stringResource(R.string.session_silence_hours),
    minutes = stringResource(R.string.export_label_minutes),
  )
  val label = stringResource(R.string.session_silence, duration)
  val description = stringResource(R.string.session_silence_resume, label, Formats.timestamp(resumeMs))
  Text(
    text = label,
    style = MaterialTheme.typography.labelMedium,
    color = MaterialTheme.colorScheme.onSurfaceVariant,
    textAlign = TextAlign.Center,
    // Alta come un dito anche se il testo e' piccolo: il bersaglio e' la riga, il testo sta al centro.
    modifier = Modifier
      .fillMaxWidth()
      .heightIn(min = 48.dp)
      .fluidRowPressable(onClick = { onSeek(resumeMs) })
      .semantics { contentDescription = description }
      .wrapContentHeight(Alignment.CenterVertically)
      .padding(vertical = 6.dp),
  )
}

// -------------------------------------------------------------------------------------------------
// Il paragrafo
// -------------------------------------------------------------------------------------------------

/**
 * Un paragrafo della trascrizione: testo che scorre, ma dove ogni frase resta un punto in cui saltare.
 *
 * Una riga per segmento sarebbe stata piu' semplice da scrivere e illeggibile da leggere: trecento
 * frasi incolonnate non sono una trascrizione, sono un registro. Qui il testo va a capo da solo e il
 * tocco si traduce in un carattere, e dal carattere nel segmento che lo contiene.
 */
@Composable
internal fun ParagraphCard(
  paragraph: Paragraph,
  /** La voce da dire sopra il paragrafo (solo dove cambia), o null. */
  voice: VoiceLabel?,
  isActive: Boolean,
  positionMs: () -> Long,
  onSeek: (Long) -> Unit,
  onLayout: ((TextLayoutResult) -> Unit)? = null,
  transcriptStrings: FluidTranscriptStrings = FluidTranscriptStrings.of(fluidLanguage()),
  /** Le occorrenze della ricerca in questo paragrafo, e quella corrente se e' qui. */
  highlights: List<IntRange> = emptyList(),
  currentHighlight: IntRange? = null,
  /** Un tocco sulla voce: «Chi e' Voce 2?». */
  onVoiceClick: ((VoiceLabel, Rect?) -> Unit)? = null,
) {
  var layout by remember(paragraph) { mutableStateOf<TextLayoutResult?>(null) }
  var voiceBounds by remember(paragraph, voice?.key) { mutableStateOf<Rect?>(null) }
  val scheme = MaterialTheme.colorScheme
  // Usa solo `fluidHeader` in composizione: zero decodifica JSON parole finche' l'utente non tocca.
  val header = paragraph.fluidHeader
  val timed = header.hasTimes
  val seekParagraphStart = { FluidTranscriptSeek.paragraphStart(header)?.let(onSeek); Unit }
  val renameVoiceAction = stringResource(R.string.session_voice_rename_action)
  val latestSeekStart = rememberUpdatedState(seekParagraphStart)
  val latestOnSeek = rememberUpdatedState(onSeek)
  val latestVoice = rememberUpdatedState(voice)
  val latestOnVoiceClick = rememberUpdatedState(onVoiceClick)

  // Un solo nodo TalkBack per paragrafo (ora + eventuale voce + testo): «Ascolta da qui» come azione
  // principale e «Dai un nome alla voce» come azione personalizzata, esattamente come `FluidTranscriptView`.
  FluidCard(
    highlighted = isActive,
    onClick = null,
    animateContent = false,
    modifier = Modifier.semantics(mergeDescendants = true) {
      if (timed) onClick(label = transcriptStrings.listenFromHere) { latestSeekStart.value(); true }
      if (isActive) stateDescription = transcriptStrings.nowPlaying
      if (voice != null && onVoiceClick != null) {
        customActions = listOf(
          CustomAccessibilityAction(label = renameVoiceAction) {
            latestVoice.value?.let { v -> latestOnVoiceClick.value?.invoke(v, voiceBounds) }
            true
          },
        )
      }
    },
  ) {
    val time = Formats.timestamp(paragraph.startMs)
    val labelColor = if (isActive) scheme.primary else scheme.onSurfaceVariant
    if (voice == null) {
      val atLabel = stringResource(R.string.session_at, time)
      Text(
        text = time,
        style = MaterialTheme.typography.labelMedium,
        color = labelColor,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier
          .then(
            if (timed) {
              Modifier
                .touchHeight()
                .pointerInput(paragraph) { detectTapGestures { latestSeekStart.value() } }
                .wrapContentHeight()
                .clip(FluidCapsuleShape)
                .padding(horizontal = 4.dp, vertical = 2.dp)
            } else {
              Modifier
            },
          )
          .semantics { contentDescription = atLabel },
      )
    } else {
      VoiceTimeLabel(
        time = time,
        voice = voice,
        color = labelColor,
        onVoiceClick = onVoiceClick,
        onTimeClick = if (timed) seekParagraphStart else null,
        onVoiceBoundsChanged = { voiceBounds = it },
      )
    }
    // Il paragrafo che si sta ascoltando si accende parola per parola; gli altri stanno nel colore
    // pieno, perche' un testo velato che nessuno sta ascoltando e' solo un testo sbiadito.
    FluidSpokenText(
      text = paragraph.text,
      words = if (isActive) paragraph.words else emptyList(),
      positionMs = positionMs,
      style = MaterialTheme.typography.bodyLarge,
      spokenColor = scheme.onSurface,
      pendingColor = if (isActive) scheme.onSurfaceVariant.copy(alpha = 0.55f) else scheme.onSurface,
      onTextLayout = {
        layout = it
        onLayout?.invoke(it)
      },
      modifier = Modifier
        .fillMaxWidth()
        .searchHighlights(
          layout = { layout },
          ranges = highlights,
          current = currentHighlight,
          color = scheme.primary.copy(alpha = HIGHLIGHT_ALPHA),
          currentColor = scheme.primary.copy(alpha = CURRENT_HIGHLIGHT_ALPHA),
        )
        .then(
          if (timed) {
            Modifier.pointerInput(paragraph) {
              detectTapGestures { position ->
                val result = layout ?: return@detectTapGestures
                // Decodifica `paragraph.fluid` solo al tocco effettivo (zero lavoro durante lo scroll).
                FluidTranscriptSeek.target(paragraph.fluid, spokenCharAt(result, position))?.let {
                  latestOnSeek.value(it)
                }
              }
            }
          } else {
            Modifier
          },
        ),
    )
  }
}

/**
 * Un paragrafo di [TranscriptParagraphs], con quello che serve solo alla schermata:
 *  - [words]: parole per l'evidenziazione visiva (`FluidSpokenText`, decodificate solo sul paragrafo attivo);
 *  - [fluidHeader]: metadati leggeri (paragrafo + frasi, senza JSON parole) per la ricerca binaria `FluidTranscript`;
 *  - [fluid]: rappresentazione `FluidTranscriptParagraph` con sole parole **misurate** (`!wordsEstimated`),
 *    cosi' `FluidTranscriptSeek.target` salta alla parola esatta dove esiste e ripiega sull'inizio della frase
 *    per i segmenti legacy/stimati.
 */
internal class Paragraph(val base: TranscriptParagraphs.Paragraph) {
  val segments: List<SegmentEntity> get() = base.segments
  val text: String get() = base.text
  private val ranges: List<IntRange> get() = base.ranges
  val startMs: Long get() = base.startMs
  val endMs: Long get() = base.endMs

  /** Il silenzio lungo che lo precede, da dire in una riga sua; null se non c'e'. */
  val silenceBeforeMs: Long? get() = base.silenceBeforeMs

  /** «Chi parla»: il numero della voce, o null senza voci separate. */
  val voice: Int? get() = base.voice

  /** La chiave della voce, a cui si attacca il nome dato dall'utente (`VoiceNames`). */
  val voiceKey: String? get() = base.voiceKey

  private val segmentSpans: List<FluidTranscriptSpan> by lazy {
    segments.mapIndexed { index, segment ->
      val range = ranges[index]
      val end = if (range.isEmpty()) range.first else range.last + 1
      FluidTranscriptSpan(
        start = range.first,
        end = end,
        startMillis = segment.sessionStartMs,
        endMillis = segment.sessionEndMs,
      )
    }
  }

  /**
   * Le parole per l'evidenziazione visiva (`FluidSpokenText`), nel tempo della sessione.
   * Include stime proporzionali sui segmenti senza tempi parola, ma non viene mai costruita
   * preventivamente per tutti i paragrafi: solo per quello attivo.
   */
  val words: List<FluidSpokenWord> by lazy {
    val sources = segments.mapIndexed { index, segment ->
      WordSource(
        range = ranges[index],
        startMs = segment.sessionStartMs,
        endMs = segment.sessionEndMs,
        words = WordTimings.decode(segment.wordsJson, originMs = segment.sessionStartMs),
      )
    }
    WordTimings.spans(text, sources).map { FluidSpokenWord(it.start, it.end, it.startMs, it.endMs) }
  }

  /**
   * Sole parole con tempi **misurati** dal riconoscitore (`!wordsEstimated && !wordsJson.isNullOrBlank()`).
   * I segmenti legacy o stimati restano fuori, cosi' il tocco ripiega sull'inizio della frase.
   */
  private val measuredWords: List<FluidSpokenWord> by lazy {
    val measuredSources = segments.mapIndexedNotNull { index, segment ->
      if (segment.wordsEstimated || segment.wordsJson.isNullOrBlank()) return@mapIndexedNotNull null
      val decoded = WordTimings.decode(segment.wordsJson, originMs = segment.sessionStartMs)
      if (decoded.isEmpty()) return@mapIndexedNotNull null
      WordSource(
        range = ranges[index],
        startMs = segment.sessionStartMs,
        endMs = segment.sessionEndMs,
        words = decoded,
      )
    }
    if (measuredSources.isEmpty()) {
      emptyList()
    } else {
      // `interpolateMismatched = false`: se il conteggio parole del riconoscitore non coincide coi
      // token del testo, salta quel segmento cosi' il tocco ripiega sull'inizio della frase reale.
      WordTimings.spans(text, measuredSources, interpolateMismatched = false)
        .map { FluidSpokenWord(it.start, it.end, it.startMs, it.endMs) }
    }
  }

  /** Versione leggera (senza parole) per l'indice globale `FluidTranscript`: zero decodifica JSON all'apertura. */
  val fluidHeader: FluidTranscriptParagraph by lazy {
    FluidTranscriptParagraph(
      text = text,
      startMillis = startMs,
      endMillis = endMs,
      words = emptyList(),
      segments = segmentSpans,
      speaker = voiceKey,
      key = startMs,
    )
  }

  /** Rappresentazione `engine-transcript` per il salto al tocco: parola misurata > frase > paragrafo. */
  val fluid: FluidTranscriptParagraph by lazy {
    FluidTranscriptParagraph(
      text = text,
      startMillis = startMs,
      endMillis = endMs,
      words = measuredWords,
      segments = segmentSpans,
      speaker = voiceKey,
      key = startMs,
    )
  }

  /** Offset del carattere parlato per la fascia di inseguimento (decodifica le parole solo del paragrafo attivo). */
  fun spokenOffsetAt(positionMs: Long): Int {
    val activeParagraph = FluidTranscriptParagraph(
      text = text,
      startMillis = startMs,
      endMillis = endMs,
      words = words,
      segments = segmentSpans,
      speaker = voiceKey,
      key = startMs,
    )
    return FluidTranscript(listOf(activeParagraph)).spokenOffset(0, positionMs)
  }

  fun segmentAt(offset: Int): SegmentEntity? {
    val index = ranges.indexOfFirst { offset in it }
    return segments.getOrNull(if (index >= 0) index else ranges.lastIndex)
  }
}

/**
 * Il carattere sotto il dito in [layout], per [FluidTranscriptSeek.target]: usa il riquadro del
 * carattere invece del punto di inserimento (stessa regola di `engine-transcript`), cosi' toccare
 * la meta' destra dell'ultima lettera di una parola non salta allo spazio dopo.
 */
internal fun spokenCharAt(layout: TextLayoutResult, position: Offset): Int {
  val text = layout.layoutInput.text
  if (text.isEmpty()) return 0
  val caret = layout.getOffsetForPosition(position)
  val char = if (caret < text.length && layout.getBoundingBox(caret).let { position.x >= it.left && position.x < it.right }) {
    caret
  } else {
    (caret - 1).coerceAtLeast(0)
  }
  val line = layout.getLineForOffset(char)
  val wrappedSpace = text[char].isWhitespace() && line < layout.lineCount - 1 && char == layout.getLineEnd(line) - 1
  return if (wrappedSpace && char > 0) char - 1 else char
}

/**
 * Da segmenti a paragrafi, con la regola del core: a capo a una pausa, al confine fra due
 * registrazioni, e dopo [TranscriptParagraphs.MAX_SEGMENTS_ON_SCREEN] frasi, perche' una card alta
 * dieci schermi non si scorre: si subisce.
 */
internal fun paragraphsOf(segments: List<SegmentEntity>): List<Paragraph> =
  if (segments.any { it.partEndMs <= it.partStartMs }) emptyList()
  else TranscriptParagraphs.split(segments, TranscriptParagraphs.MAX_SEGMENTS_ON_SCREEN).map(::Paragraph)

// -------------------------------------------------------------------------------------------------

/**
 * Porta la lista dove si sta ascoltando usando la fascia di calma di `engine-transcript`
 * ([FluidTranscriptDefaults.BandTop]..[FluidTranscriptDefaults.BandBottom]), e smette appena il
 * dito scorre la lista. Resta completamente fermo sulla scheda raffinata e mentre la ricerca e'
 * aperta, e usa un'unica coroutine cancellabile cosi' inseguimento e «Torna alla voce» non gareggiano.
 */
@Composable
internal fun ScrollFollower(
  listState: LazyListState,
  following: Boolean,
  playing: Boolean,
  rawParagraphsShown: Boolean,
  cloudRaw: Boolean,
  searchOpen: Boolean,
  transcript: FluidTranscript,
  spokenOffsetOf: (Int, Long) -> Int,
  positionMs: () -> Long,
  targetIndex: Int,
  layouts: Map<Int, TextLayoutResult>,
  followRequest: Int,
  onUserScrolled: () -> Unit,
  cloudBlockCount: Int = 0,
) {
  val reducedMotion = LocalFluidMotionPolicy.current.reducedMotion
  val followingState = rememberUpdatedState(following)
  val latestPosition = rememberUpdatedState(positionMs)
  val latestSpokenOffset = rememberUpdatedState(spokenOffsetOf)
  val latestTargetIndex = rememberUpdatedState(targetIndex)
  val scope = rememberCoroutineScope()
  val activeScroll = remember { object { var job: Job? = null } }

  fun runScroll(block: suspend () -> Unit) {
    activeScroll.job?.cancel()
    activeScroll.job = scope.launch { block() }
  }

  DisposableEffect(Unit) {
    onDispose {
      activeScroll.job?.cancel()
      activeScroll.job = null
    }
  }

  // Cancella subito eventuali animazioni in corso quando si mette in pausa, si cambia scheda,
  // si apre la ricerca o l'utente smette di seguire.
  LaunchedEffect(playing, following, rawParagraphsShown, cloudRaw, searchOpen) {
    if (!playing || !following || searchOpen || (!rawParagraphsShown && !cloudRaw)) {
      activeScroll.job?.cancel()
      activeScroll.job = null
    }
  }

  LaunchedEffect(listState) {
    listState.interactionSource.interactions.collect { interaction ->
      if (interaction is DragInteraction.Start) {
        activeScroll.job?.cancel()
        onUserScrolled()
      }
    }
  }

  // Segue la posizione emessa dal lettore (`snapshotFlow`, senza svegliarsi a ogni fotogramma)
  // solo quando la lista mostra davvero i paragrafi grezzi e la ricerca e' chiusa.
  LaunchedEffect(listState, transcript, playing, rawParagraphsShown, searchOpen, reducedMotion) {
    if (!playing || !rawParagraphsShown || searchOpen || !transcript.hasTimes) return@LaunchedEffect
    var lastParagraph = Int.MIN_VALUE
    var lastOffset = Int.MIN_VALUE
    snapshotFlow { latestPosition.value() }
      .distinctUntilChanged()
      .collect { pos ->
        val paragraph = transcript.paragraphAt(pos)
        if (paragraph < 0) return@collect
        val offset = latestSpokenOffset.value(paragraph, pos)
        if (paragraph == lastParagraph && offset == lastOffset) return@collect
        lastParagraph = paragraph
        lastOffset = offset
        if (followingState.value) {
          runScroll {
            keepParagraphLineInView(
              listState = listState,
              prefix = PARAGRAPH_KEY,
              paragraphCount = transcript.paragraphs.size,
              paragraphIndex = paragraph,
              offset = offset,
              layouts = layouts,
              reducedMotion = reducedMotion,
              force = false,
            )
          }
        }
      }
  }

  // Fallback per la vista cloud esatta (blocchi senza `FluidTranscript`), solo a ricerca chiusa.
  LaunchedEffect(targetIndex, following, playing, cloudRaw, cloudBlockCount, searchOpen, reducedMotion) {
    if (!cloudRaw || !following || !playing || searchOpen || targetIndex < 0 || cloudBlockCount <= 0) return@LaunchedEffect
    runScroll { scrollToKeyed(listState, PARAGRAPH_KEY, targetIndex, cloudBlockCount, reducedMotion) }
  }

  val playingState = rememberUpdatedState(playing)
  val rawShownState = rememberUpdatedState(rawParagraphsShown)
  val cloudRawState = rememberUpdatedState(cloudRaw)
  val cloudCountState = rememberUpdatedState(cloudBlockCount)
  val searchOpenState = rememberUpdatedState(searchOpen)
  val transcriptState = rememberUpdatedState(transcript)
  val reducedMotionState = rememberUpdatedState(reducedMotion)
  var handledFollowRequest by remember { mutableIntStateOf(followRequest) }

  // «Torna alla voce»: consuma ogni richiesta ESATTAMENTE una volta (non si ripete chiudendo la
  // ricerca, cambiando scheda o in pausa).
  LaunchedEffect(followRequest) {
    if (followRequest == 0 || followRequest == handledFollowRequest) return@LaunchedEffect
    handledFollowRequest = followRequest
    if (!playingState.value || !followingState.value || searchOpenState.value) return@LaunchedEffect
    if (cloudRawState.value) {
      val idx = latestTargetIndex.value
      val count = cloudCountState.value
      if (idx >= 0 && count > 0) {
        runScroll { scrollToKeyed(listState, PARAGRAPH_KEY, idx, count, reducedMotionState.value) }
      }
      return@LaunchedEffect
    }
    val currentTranscript = transcriptState.value
    if (!rawShownState.value || !currentTranscript.hasTimes) return@LaunchedEffect
    val pos = latestPosition.value()
    val paragraph = currentTranscript.paragraphAt(pos)
    if (paragraph >= 0) {
      val offset = latestSpokenOffset.value(paragraph, pos)
      runScroll {
        keepParagraphLineInView(
          listState = listState,
          prefix = PARAGRAPH_KEY,
          paragraphCount = currentTranscript.paragraphs.size,
          paragraphIndex = paragraph,
          offset = offset,
          layouts = layouts,
          reducedMotion = reducedMotionState.value,
          force = true,
        )
      }
    }
  }
}

private suspend fun keepParagraphLineInView(
  listState: LazyListState,
  prefix: String,
  paragraphCount: Int,
  paragraphIndex: Int,
  offset: Int,
  layouts: Map<Int, TextLayoutResult>,
  reducedMotion: Boolean,
  force: Boolean,
) {
  runCatching {
    val info = listState.layoutInfo
    val viewport = (info.viewportEndOffset - info.viewportStartOffset).toFloat()
    if (viewport <= 0f) return@runCatching
    val rest = viewport * FluidTranscriptDefaults.RestFraction
    val key = "$prefix$paragraphIndex"
    var visible = info.visibleItemsInfo.firstOrNull { it.key == key }
    if (visible == null) {
      // I paragrafi sono sempre gli ultimi `paragraphCount` elementi della lista: se nessuno e'
      // ancora visibile in viewport calcoliamo la base direttamente senza mai saltare all'ultimo elemento.
      val baseOffset = keyedOffset(listState, prefix) ?: (info.totalItemsCount - paragraphCount).coerceAtLeast(0)
      val target = (paragraphIndex + baseOffset).coerceIn(0, (info.totalItemsCount - 1).coerceAtLeast(0))
      val firstVisible = info.visibleItemsInfo.firstOrNull()?.index ?: 0
      if (reducedMotion || kotlin.math.abs(target - firstVisible) > 12) {
        listState.scrollToItem(target, -rest.toInt())
      } else {
        listState.animateScrollToItem(target, -rest.toInt())
      }
      // Attende la misura del paragrafo appena entrato in composizione per allineare la riga parlata.
      withFrameNanos { }
      visible = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == key } ?: return@runCatching
    }
    val latestInfo = listState.layoutInfo
    val latestViewport = (latestInfo.viewportEndOffset - latestInfo.viewportStartOffset).toFloat()
    if (latestViewport <= 0f) return@runCatching
    val layout = layouts[paragraphIndex]
    val lineTop = if (layout != null && offset >= 0 && layout.layoutInput.text.isNotEmpty()) {
      val safeOffset = offset.coerceIn(0, layout.layoutInput.text.length - 1)
      layout.getLineTop(layout.getLineForOffset(safeOffset))
    } else {
      0f
    }
    val above = (visible.size - (layout?.size?.height ?: visible.size)).coerceAtLeast(0)
    val y = visible.offset - latestInfo.viewportStartOffset + above + lineTop
    val inBand = y >= latestViewport * FluidTranscriptDefaults.BandTop && y <= latestViewport * FluidTranscriptDefaults.BandBottom
    if (inBand && !force) return@runCatching
    val delta = y - latestViewport * FluidTranscriptDefaults.RestFraction
    if (kotlin.math.abs(delta) < 1f) return@runCatching
    if (reducedMotion) listState.scrollBy(delta) else listState.animateScrollBy(delta)
  }
}

/**
 * Porta a schermo il blocco numero [index] fra gli ultimi [itemCount] elementi della lista (la cui
 * chiave comincia con [prefix]): calcola la base in O(1) senza mai saltare all'ultimo elemento.
 */
private suspend fun scrollToKeyed(
  listState: LazyListState,
  prefix: String,
  index: Int,
  itemCount: Int,
  reducedMotion: Boolean = false,
) {
  if (itemCount <= 0) return
  runCatching {
    val info = listState.layoutInfo
    if (info.totalItemsCount <= 0) return@runCatching
    val baseOffset = keyedOffset(listState, prefix) ?: (info.totalItemsCount - itemCount).coerceAtLeast(0)
    val target = (index + baseOffset).coerceIn(0, (info.totalItemsCount - 1).coerceAtLeast(0))
    val firstVisible = info.visibleItemsInfo.firstOrNull()?.index ?: 0
    if (reducedMotion || kotlin.math.abs(target - firstVisible) > 12) {
      listState.scrollToItem(target)
    } else {
      listState.animateScrollToItem(target)
    }
  }
}

/** Di quanto l'indice nella lista e' spostato rispetto al numero del blocco, se se ne vede uno. */
private fun keyedOffset(listState: LazyListState, prefix: String): Int? =
  listState.layoutInfo.visibleItemsInfo.firstNotNullOfOrNull { info ->
    val number = (info.key as? String)?.takeIf { it.startsWith(prefix) }?.removePrefix(prefix)?.toIntOrNull()
    number?.let { info.index - it }
  }

private const val PARAGRAPH_KEY = "paragraph-"

/** Wave C · Sotto questi caratteri il paragrafo in ascolto si porta dietro il successivo, nella pagina di Aria. */
private const val MOMENT_MIN_CHARS = 280

/** Wave C · Il primo elemento in vista con la chiave [prefix]`<n>`: il suo `n`, o null. */
private fun firstVisibleKeyed(listState: LazyListState, prefix: String): Int? =
  listState.layoutInfo.visibleItemsInfo.firstNotNullOfOrNull { info ->
    (info.key as? String)?.takeIf { it.startsWith(prefix) }?.removePrefix(prefix)?.toIntOrNull()
  }
private const val REFINED_BLOCK_KEY = "refined-block-"

/** Quanto aspetta la ricerca dopo l'ultima lettera prima di cercare. */
private const val SEARCH_DEBOUNCE_MS = 150L

/** Il velo delle occorrenze, e quello piu' pieno della corrente: nel colore della materia. */
private const val HIGHLIGHT_ALPHA = 0.20f
private const val CURRENT_HIGHLIGHT_ALPHA = 0.45f

/** Un blocco della raffinata mentre si cerca: testo semplice, con le occorrenze dietro. */
@Composable
private fun SearchableText(text: String, highlights: List<IntRange>, current: IntRange?) {
  var layout by remember { mutableStateOf<TextLayoutResult?>(null) }
  val scheme = MaterialTheme.colorScheme
  Text(
    text = text,
    style = MaterialTheme.typography.bodyLarge,
    color = scheme.onSurface,
    onTextLayout = { layout = it },
    modifier = Modifier
      .fillMaxWidth()
      .searchHighlights(
        layout = { layout },
        ranges = highlights,
        current = current,
        color = scheme.primary.copy(alpha = HIGHLIGHT_ALPHA),
        currentColor = scheme.primary.copy(alpha = CURRENT_HIGHLIGHT_ALPHA),
      ),
  )
}

/** «Saltati 14 s», «Saltati 16 min», «Saltati 1 h 20 min». */
@Composable
private fun skippedLabel(skippedMs: Long): String =
  if (skippedMs < 60_000L) {
    stringResource(R.string.player_skipped_seconds, (skippedMs / 1_000L).toInt().coerceAtLeast(1))
  } else {
    stringResource(
      R.string.player_skipped,
      TranscriptParagraphs.silenceDuration(
        skippedMs,
        hours = stringResource(R.string.session_silence_hours),
        minutes = stringResource(R.string.export_label_minutes),
      ),
    )
  }

// -------------------------------------------------------------------------------------------------
// Etichette
// -------------------------------------------------------------------------------------------------

@Composable
private fun sessionHeading(title: String, date: String): String {
  val pretty = Dates.parseOrNull(date)?.let { Formats.relativeDate(it) } ?: date
  return if (title.isBlank()) pretty else "$title · $pretty"
}

@Composable
private fun transcriptLabel(transcript: TranscriptEntity): String = when (transcript.kind) {
  TranscriptKind.RAW -> stringResource(R.string.transcript_raw)
  TranscriptKind.REFINED -> when (transcript.preset) {
    "CLEAN" -> stringResource(R.string.refine_preset_clean)
    "STRUCTURED" -> stringResource(R.string.refine_preset_structured)
    "CUSTOM" -> stringResource(R.string.refine_preset_custom)
    else -> stringResource(R.string.transcript_refined, transcript.model)
  }
}

/** «Personalizzata», «Personalizzata 2»: le schede si scelgono per etichetta, e devono essere diverse. */
private fun distinctLabels(labels: List<String>): List<String> {
  val seen = mutableMapOf<String, Int>()
  return labels.map { label ->
    val count = (seen[label] ?: 0) + 1
    seen[label] = count
    if (count == 1) label else "$label $count"
  }
}
