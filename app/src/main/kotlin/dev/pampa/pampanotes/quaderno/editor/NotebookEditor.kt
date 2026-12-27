package dev.pampa.pampanotes.quaderno.editor

import android.os.SystemClock
import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.fluid.icons.*
import dev.antigravity.fluidengine.ui.fluid.icons.Crop
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.*
import dev.pampa.pampanotes.core.quaderno.ink.PrintedHighlight
import dev.pampa.pampanotes.core.quaderno.ink.StudyTape
import dev.pampa.pampanotes.core.quaderno.input.ScreenPoint
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.input.WheelPlacement
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.search.SearchSource
import dev.pampa.pampanotes.core.quaderno.text.PageTextEditor
import dev.pampa.pampanotes.core.quaderno.text.TextAttribute
import dev.pampa.pampanotes.core.quaderno.text.TextFormatting
import dev.pampa.pampanotes.core.quaderno.text.held
import dev.pampa.pampanotes.core.quaderno.text.placeOfSourcePage
import dev.pampa.pampanotes.core.quaderno.text.voiceLengths
import dev.pampa.pampanotes.core.quaderno.voice.TranscriptExportFormat
import dev.pampa.pampanotes.quaderno.noteTextCopy
import dev.pampa.pampanotes.quaderno.InkClipboard
import dev.pampa.pampanotes.quaderno.PageScrollMode
import dev.pampa.pampanotes.quaderno.ReadingPositions
import dev.pampa.pampanotes.quaderno.SearchJump
import dev.pampa.pampanotes.quaderno.SharedContent
import dev.pampa.pampanotes.quaderno.WheelQuickAction
import dev.pampa.pampanotes.quaderno.conversionMessage
import dev.pampa.pampanotes.quaderno.aria.AriaFocus
import dev.pampa.pampanotes.quaderno.diagnostics.QuadernoMetrics
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.media.IncomingPhoto
import dev.pampa.pampanotes.quaderno.output.isTallerThanAnImage
import dev.pampa.pampanotes.quaderno.playback.ListeningPlaces
import dev.pampa.pampanotes.quaderno.playback.KeepListening
import dev.pampa.pampanotes.quaderno.playback.ListeningLead
import dev.pampa.pampanotes.quaderno.playback.NotebookListeningService
import dev.pampa.pampanotes.quaderno.playback.NotebookPlayer
import dev.pampa.pampanotes.quaderno.playback.Playback
import dev.pampa.pampanotes.quaderno.recordedSince
import dev.pampa.pampanotes.quaderno.recordingTime
import dev.pampa.pampanotes.quaderno.text.CutShelf
import dev.pampa.pampanotes.quaderno.text.KeptWords
import dev.pampa.pampanotes.quaderno.text.NotebookTextView
import dev.pampa.pampanotes.quaderno.text.TextTableRenderer
import dev.pampa.pampanotes.quaderno.text.openExternalLink
import dev.pampa.pampanotes.core.quaderno.timeline.ListeningIndex
import dev.pampa.pampanotes.core.quaderno.transcription.ComputerState
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import dev.pampa.pampanotes.quaderno.tools.*
import kotlinx.coroutines.flow.StateFlow

/**
 * Quanto foglio prende la barra in fondo. Prelevando un colore il foglio resta fermo sotto la penna, anche se la scritta
 * va a capo o la tastiera si chiude; la misura nuova però non si perde, e finito il contagocce vale quella.
 */
private class DockHeight {
  var now by mutableIntStateOf(0)
  private var kept = 0

  fun seen(frozen: Boolean): Int {
    if (!frozen) kept = now
    return kept
  }
}

/** A touch as recent as this is still work on the paper. */
private const val JUST_TOUCHED_MS = 1_000L

@Composable
internal fun NotebookEditor(
  session: NotebookSession,
  reading: ReadingPositions,
  media: NotebookMedia,
  player: NotebookPlayer,
  voiceEdits: VoiceEditing,
  /** Lotto CW · Where a voice was left the last time. */
  listeningPlaces: ListeningPlaces? = null,
  onRecord: () -> Unit,
  onRecover: () -> Unit,
  onKeepLocal: () -> Unit,
  onResolveConflict: (() -> Unit)? = null,
  onBack: () -> Unit,
  onPaper: (Paper) -> Unit,
  onEditorInput: () -> Unit,
  /** True: its pages go in this note, after the one which is shown. */
  onAddPdf: (Boolean) -> Unit,
  onImage: (SheetPoint) -> Unit,
  onIncomingPhoto: (String, SheetPoint, IncomingPhoto) -> Boolean,
  /** What falls on the sheet and is neither one photo nor words. */
  onDroppedFiles: (SharedContent) -> Unit = {},
  onNotice: (Int) -> Unit,
  onNoticeText: (String) -> Unit = {},
  onExport: () -> Unit,
  onPrint: () -> Unit,
  onAria: (AriaFocus) -> Unit,
  ariaVisible: Boolean,
  onTranscribe: (() -> Unit)?,
  onSwitch: (() -> Unit)? = null,
  /** N2a · Il passo delle righe della pagina aperta. */
  onSpacing: (Int) -> Unit = {},
  /** N4b · Tema di partenza del foglio scelto dalle Impostazioni (null = segue il tema di sistema; resta reversibile D09). */
  initialDark: Boolean? = null,
  /** N4b · Disegno col dito di serie dalle Impostazioni (D22: falso di serie). */
  defaultDrawWithFinger: Boolean = false,
  /** Chosen here it is chosen for the next notes too. */
  onDrawWithFinger: (Boolean) -> Unit = {},
  onFingerScrolls: () -> Unit = {},
  /** A real pen touched the sheet, or came close to it. */
  onPen: () -> Unit = {},
  /** The colour of the last highlighted words, for the next ones. */
  textHighlight: Int = android.graphics.Color.YELLOW,
  onTextHighlight: (Int) -> Unit = {},
  /** The same, over the words of a PDF. */
  printedHighlight: Int = PRINTED_HIGHLIGHTS.first().first,
  onPrintedHighlight: (Int) -> Unit = {},
  /** The words chosen in the note on the side: the keys and Back arrive here. */
  beside: BesideWords? = null,
  /** N5 · Salto pendente dalla ricerca globale verso una pagina e una parola specifica (con Trova precompilato). */
  searchJump: SearchJump? = null,
  canVisitSearchJump: (SearchJump) -> Boolean = { true },
  onConsumeSearchJump: (SearchJump) -> Unit = {},
  /** N5 · «Cerca in tutte le note» dal menu dell'editor o da Trova. */
  onSearchAllNotes: ((String, Boolean) -> Unit)? = null,
  /** D54 · Blocca o sblocca la nota aperta con impronta o PIN. */
  onToggleLock: (() -> Unit)? = null,
  /** Ricontrollo sincrono anche se la composizione sta ancora mostrando la pagina precedente. */
  acceptsClipboard: (Boolean) -> Boolean = { it == session.state.value.document.info.locked },
  /** N6 · Fotocamera e scanner documenti (`engine-scan`) al punto visibile della pagina. */
  onScan: ((SheetPoint) -> Unit)? = null,
  onTakePhoto: ((SheetPoint) -> Unit)? = null,
  /** Pages chosen in their grid, for another note. With true they leave this one. */
  onSendPages: ((Set<String>, Boolean) -> Unit)? = null,
  onSharePages: ((Set<String>) -> Unit)? = null,
  /** N6 · Condivisione verso altre app (PDF della nota, pagina PNG o selezione PNG, sempre in chiaro). */
  onSharePdf: (() -> Unit)? = null,
  onSharePage: (() -> Unit)? = null,
  onSharePageRegion: ((android.graphics.RectF) -> Unit)? = null,
  onShareSelection: ((() -> android.graphics.Bitmap?) -> Boolean)? = null,
  /** N6 · Intercettazione opzionale dell'apertura URL (per prove); di serie apre `ACTION_VIEW` sicuro. */
  onOpenLink: ((String) -> Unit)? = null,
  /** N6b · Tinta dello sfondo carta della pagina aperta. */
  onPaperTint: (PaperTint) -> Unit = {},
  /** Lotto 4 (NUCLEO §1.3) · Modello speciale di carta (Cornell, Pentagramma, Isometrica, Margine doppio). */
  onPaperTemplate: (PaperTemplate) -> Unit = {},
  /** D49 / N6b · Modalità di scorrimento delle note a pagine (verticale continuo o orizzontale a libro). */
  pageScrollMode: PageScrollMode = PageScrollMode.CONTINUOUS,
  onPageScrollMode: (PageScrollMode) -> Unit = {},
  /** N6b · Abilita tocco con 2 dita = Annulla e 3 dita = Ripeti. */
  fingerTapUndo: Boolean = true,
  /** U02 / N6b · Modalità mancini (barra a sinistra, ruota e comandi rapidi adattati). */
  leftHanded: Boolean = false,
  /** NUCLEO §1.7 · Stato e azioni per il pannello affiancato in sola lettura (due note affiancate). */
  referenceOpen: Boolean = false,
  referenceVisible: Boolean = false,
  splitAvailable: Boolean = false,
  onOpenReference: (() -> Unit)? = null,
  onCloseReference: (() -> Unit)? = null,
  /** H2 · Bozze in memoria sul ViewModel (tabelle, Trova): sopravvivono alle rotazioni senza finire nel Bundle IPC. */
  editorDrafts: EditorDrafts? = null,
  /** Reading mode and cursor of this opening. Without an owner they last as long as the saved state of this page. */
  place: EditorPlace? = null,
  /** Q7 · Aggiunge una nuova parte a una registrazione vocale esistente della nota aperta. */
  onAppendRecording: ((String) -> Unit)? = null,
  /** Q7 · Sposta una registrazione vocale completa verso un'altra nota compatibile. */
  onMoveRecording: ((String, String) -> Unit)? = null,
  moveRecordingCandidates: List<NoteInfo> = emptyList(),
  moveRecordingFolders: Map<String, String> = emptyMap(),
  /** Q6 · Riprova in modo non distruttivo la conversione dal file `.sdocx` privato (se presente). */
  onRetrySamsungConversion: (() -> Unit)? = null,
  /** Lotto E · Azione rapida configurabile esposta nella ruota S Pen (`ESPERIENZA.md:65`). */
  wheelQuickAction: WheelQuickAction = WheelQuickAction.RULER,
  /** Lotto E · Suggerimenti tag esistenti in biblioteca per `NotebookTags`. */
  allLibraryTags: List<String> = emptyList(),
  /** Lotto E · Apre la scheda «Dettagli nota» (`ESPERIENZA.md:26`). */
  onShowDetails: (() -> Unit)? = null,
  /** Lotto F (Q7) · Condivisione audio pulito / trascrizione (.txt/.md), forma d'onda e badge coda locale. */
  onShareAudio: ((recordingId: String, partId: String) -> Unit)? = null,
  onShareTranscript: ((recordingId: String, versionId: String?, format: TranscriptExportFormat) -> Unit)? = null,
  loadWaveform: WaveformLoader? = null,
  loadQueueStatuses: (suspend (NotebookDocument) -> Map<String, LocalQueueBadge>)? = null,
  queueVersion: Long = 0L,
  computer: StateFlow<ComputerState>? = null,
  /** When given, the window owns the choice (and the system bars), so a swap of the two notes keeps it. */
  windowFullScreen: Boolean? = null,
  onFullScreen: (Boolean) -> Unit = {},
) {
  val state by session.state.collectAsStateWithLifecycle()
  var slowSave by remember(session) { mutableStateOf(false) }
  LaunchedEffect(session, state.save) {
    if (state.save == SaveState.SAVING) kotlinx.coroutines.delay(750L)
    slowSave = state.save == SaveState.SAVING
  }
  val note = state.document
  val page = state.page
  val info = note.info
  val wayBack = remember(session) { WayBack() }
  /** It is said once for each time the note is opened: who has locked it knows. */
  var zoomSaid by remember(session) { mutableStateOf(false) }
  LaunchedEffect(wayBack, page.id) { wayBack.reached(page.id) }
  // M7 · Osserva alla radice solo l'attivazione/chiusura della riproduzione (`Boolean` distinto): i tick da 150 ms
  // aggiornano la sola `EditorPlaybackBarHost` e `canvas.listening.follow(...)` senza ricomporre l'intero editor.
  // Over, or of the note which has just been left, it is not heard here.
  fun heard(p: Playback) = p.partId != null && !p.failed && !p.preview && (p.noteId == null || p.noteId == info.id) &&
    (p.playing || p.wanted || p.loading || (p.trimEndMs.takeIf { it > 0L } ?: p.durationMs).let { end -> end <= 0L || p.positionMs < end })
  // Turning the screen does not begin the listening again.
  val heardAlready = remember(player, info.id) { heard(player.state.value) }
  val listening by remember(player, info.id) {
    player.state.map(::heard).distinctUntilChanged()
  }.collectAsStateWithLifecycle(initialValue = heardAlready)
  var voices by voiceEdits::visible
  var follow by rememberSaveable(info.id) { mutableStateOf(false) }
  var followPaused by rememberSaveable(info.id) { mutableStateOf(false) }
  /** What was chosen in this note: a protected one writes nothing outside of itself, and still remembers it while it is open. */
  var followChoice by rememberSaveable(info.id) { mutableStateOf<Boolean?>(null) }
  val wasListening = remember(info.id) { booleanArrayOf(false) }
  val followPages = remember(session) { arrayOf(session.state.value.document.pages) }
  val touchedAt = remember(session) { longArrayOf(-JUST_TOUCHED_MS) }
  fun pauseFollow() {
    // Before the voice only what is being done now counts: who wrote a line a minute ago still wants the sheet to follow.
    touchedAt[0] = SystemClock.uptimeMillis()
    if (follow || listening) followPaused = true
    follow = false
  }
  LaunchedEffect(session) {
    session.state.collect { latest ->
      if (latest.document.pages !== followPages[0]) {
        followPages[0] = latest.document.pages
        pauseFollow()
      }
    }
  }
  val listeningSession by rememberUpdatedState(session)
  var hits by remember(session, note.pages, note.recordings, note.draft) { mutableStateOf(emptyList<AudioAnchor>()) }
  // D12 / Lotto E · Indice riascolto attivo non solo durante la riproduzione, ma anche a player fermo appena la nota
  // contiene ancore audio (disattivato durante una registrazione in corso).
  val audioLinks = remember(session) { AudioLinks() }
  val hasAudioAnchors = remember(note.pages, note.recordings, note.draft) {
    note.draft == null && note.recordings.any { it.parts.isNotEmpty() } && audioLinks.any(note.pages)
  }
  val isListeningNow by rememberUpdatedState(listening)
  val audioVersion = remember(session, note.pages, note.recordings, hasAudioAnchors) { Any() }
  val built by produceState<Pair<Any, ListeningIndex>?>(null, audioVersion) {
    if (!hasAudioAnchors) {
      value = null
      return@produceState
    }
    if (!isListeningNow && value != null) kotlinx.coroutines.delay(150L)
    value = audioVersion to withContext(Dispatchers.Default) { ListeningIndex(note) }
  }
  val timeline = built?.takeIf { it.first === audioVersion }?.second
  val accent = MaterialTheme.colorScheme.primary.toArgb()
  val reducedMotion = LocalFluidMotionPolicy.current.reducedMotion
  // D43: fuori dal foglio, anche sotto il 100%, un grigio chiaro del tema (scuro in tema scuro).
  val surround = MaterialTheme.colorScheme.surfaceContainerHigh
  // N1: la barra di scorrimento ha il colore dei contorni del tema.
  val scrollColor = MaterialTheme.colorScheme.outline
  val scope = rememberCoroutineScope()
  val cache = remember(info.id) { SheetBitmaps(info.id, media, scope) }
  LaunchedEffect(cache) {
    try { awaitCancellation() } finally { cache.pdf.dispose() }
  }
  val backdrop = rememberGlassBackdrop()
  val density = LocalDensity.current
  val focus = LocalFocusManager.current
  val windowSize = LocalWindowInfo.current.containerSize
  val windowWidth = with(density) { windowSize.width.toDp() }
  var editorWidthPx by remember { mutableIntStateOf(0) }
  val effectiveWidth = if (editorWidthPx > 0) with(density) { editorWidthPx.toDp() } else windowWidth
  val wide = effectiveWidth >= 600.dp
  val narrow = effectiveWidth < 400.dp
  val low = with(density) { windowSize.height.toDp() } < LOW_WINDOW
  var renaming by remember { mutableStateOf(false) }
  val keyboard = WindowInsets.ime
  // A floating keyboard is open too, but it takes no room.
  val keyboardBelow by remember(keyboard, density) { derivedStateOf { keyboard.getBottom(density) > 0 } }
  /** The page whose words are waiting for a colour: listening can turn it in the meantime. */
  var choosingHighlight by remember(info.id) { mutableStateOf<String?>(null) }
  var choosingPrinted by remember(info.id) { mutableStateOf(false) }
  var placingPdf by rememberSaveable(info.id) { mutableStateOf(false) }
  @OptIn(ExperimentalLayoutApi::class)
  val typingLow = low && WindowInsets.isImeVisible && keyboardBelow && !renaming
  val gutter = if (wide) minOf(56.dp, effectiveWidth * .037f) else 0.dp
  // The owner lets go of its place as soon as the note closes: the page which leaves keeps the one it had.
  val held = remember(session) { place } ?: if (info.locked) remember(info.id) { EditorPlace() }
    else rememberSaveable(info.id, saver = EditorPlace.saver) { EditorPlace() }
  val systemDark = isSystemInDarkTheme()
  // Only a choice made here is kept: without one the sheet follows the phone, also when the evening theme comes on.
  var chosenDark by held::chosenDark
  var lastInitialDark by remember(session) { mutableStateOf(initialDark) }
  if (initialDark != lastInitialDark) {
    lastInitialDark = initialDark
    chosenDark = null
  }
  val dark = chosenDark ?: initialDark ?: systemDark
  val context = LocalContext.current
  val resources = LocalResources.current
  val modals = LocalFluidGlassModalHostState.current
  val paster = remember(context) { InkPaster(context.cacheDir) }
  val listeningLead = remember(context) { ListeningLead(context) }
  val settings = remember(context) { ToolPreferences(context) }
  val initialRecentColors = remember(settings) { settings.recentColors().map { androidx.compose.ui.graphics.Color(it) } }
  val recentColors = rememberFluidRecentColors(
    initial = initialRecentColors,
    capacity = ToolPreferences.MAX_RECENT_COLORS,
    onChange = { list -> settings.saveRecentColors(list.map { it.toArgb() }) },
  )
  val initialTools = remember(session) { settings.load(defaultDrawWithFinger).copy(selected = held.tool) }
  var tools by remember(session) { mutableStateOf(initialTools) }
  var lastSavedTools by remember(session) { mutableStateOf(initialTools) }
  // M8-a · Salva solo quando cambia davvero rispetto all'ultimo salvataggio: l'uscita animata non sovrascrive mai le Impostazioni.
  LaunchedEffect(session, tools) {
    if (tools != lastSavedTools) {
      settings.save(tools)
      lastSavedTools = tools
    }
  }
  // From the notice which explains it, or from another window: the note which is open follows.
  LaunchedEffect(defaultDrawWithFinger) {
    if (tools.drawWithFinger != defaultDrawWithFinger) {
      val next = tools.copy(drawWithFinger = defaultDrawWithFinger)
      // It is kept elsewhere: with the pens there is nothing new to save.
      if (tools == lastSavedTools) lastSavedTools = next
      tools = next
    }
  }
  val latestTools by rememberUpdatedState(tools)
  val latestSavedTools by rememberUpdatedState(lastSavedTools)
  DisposableEffect(settings) {
    onDispose { if (latestTools != latestSavedTools) settings.save(latestTools) }
  }
  val lastView = remember(info.id, page.id) { reading.view(info.id, page.id) }
  val cursor = held.cursor
  // The old window takes the focus away before the new one can ask: what counts is who was typing when Android saved.
  val wasTyping = rememberSaveable(info.id, saver = Saver<Boolean, Boolean>({ cursor.focused }, { it })) { false }
  var overflow by remember(page.id) { mutableStateOf<Int?>(null) }
  var canvas by remember { mutableStateOf<NotebookSheet?>(null) }
  var wheel by remember { mutableStateOf<WheelPlacement?>(null) }
  val group = held.group
  val selection = group?.ids.orEmpty()
  /** N1 · «Incolla» offerto dove il lazo si è fermato (H4: legato alla pagina di origine per resistere a switch rapidi). */
  var pasteOffer by remember(info.id) { mutableStateOf<Triple<String, SheetPoint, ScreenPoint>?>(null) }
  LaunchedEffect(page.id) { if (pasteOffer != null && pasteOffer?.first != page.id) pasteOffer = null }
  /** N6b · Offerta breve «Ripristina tratto» dopo raddrizzamento forma (`pageId`, originale, raddrizzato). */
  var shapeRevert by remember(info.id) { mutableStateOf<Triple<String, PenStroke, PenStroke>?>(null) }
  LaunchedEffect(shapeRevert) {
    if (shapeRevert != null) {
      kotlinx.coroutines.delay(4500L)
      shapeRevert = null
    }
  }
  LaunchedEffect(page.id, page.strokes) {
    val offer = shapeRevert ?: return@LaunchedEffect
    if (offer.first != page.id || page.strokes.none { it.id == offer.third.id }) shapeRevert = null
  }
  val selectionWork = remember(session) { SelectionWork() }
  // A closed note takes no more changes. Say so: ink or text which disappears in silence looks saved. The keyboard
  // repeats its last word while the page leaves: that one is already in the note.
  fun refused(edited: NotePage?) {
    if (!session.closed) return
    val kept = edited?.let { page -> session.state.value.document.pages.firstOrNull { it.id == page.id } }
    if (kept != null && kept.text.value == edited.text.value && kept.strokes == edited.strokes && kept.images == edited.images) return
    Log.w("QuadernoEditor", "Modifica rifiutata: la nota era già chiusa")
    onNotice(R.string.qn_closed_edit)
  }
  var formatting by remember { mutableStateOf(TextFormatting(TextStyle())) }
  val namespace = rememberFluidGlassNamespace()
  var menu by remember(page.id) { mutableStateOf<WorkspacePanel?>(null) }
  var ownFullScreen by rememberSaveable(info.id) { mutableStateOf(false) }
  val givenFullScreen by rememberUpdatedState(windowFullScreen)
  val fullScreen by remember(info.id) { derivedStateOf { givenFullScreen ?: ownFullScreen } }
  remember(session, held) {
    cursor.comeBack(wasTyping)
    if (searchJump?.readingOnly == true) {
      held.readingOnly = true
      held.clearObjects()
    }
    held
  }
  var readingOnly by held::readingOnly
  var rulerVisible by rememberSaveable(info.id) { mutableStateOf(false) }
  var eyedropperActive by remember(info.id) { mutableStateOf(false) }
  LaunchedEffect(page.id) { eyedropperActive = false }
  // NUCLEO §1.7 / L2 · Al ridimensionamento multi-finestra, split-screen, schermo intero, sola lettura o cambio tema
  // consegna lo strato bagnato ed elimina overlay/snapshot stantii (incluso il contagocce).
  LaunchedEffect(windowSize, editorWidthPx, referenceVisible, fullScreen, readingOnly, dark) {
    canvas?.settleInk()
    wheel = null
    pasteOffer = null
    eyedropperActive = false
  }
  var availableHeight by remember { mutableIntStateOf(0) }
  if (windowFullScreen == null) FullScreenBars(fullScreen)
  var papers by remember { mutableStateOf(false) }
  var paperTemplates by remember { mutableStateOf(false) }
  var paperTints by remember { mutableStateOf(false) }
  var spacings by remember { mutableStateOf(false) }
  var showMissingMedia by remember(info.id) { mutableStateOf(false) }
  LaunchedEffect(note.missingMedia) {
    if (note.missingMedia.isEmpty()) showMissingMedia = false
  }
  val queueStatuses by produceState<Map<String, LocalQueueBadge>>(
    initialValue = emptyMap(),
    key1 = info.id,
    key2 = note.revision,
    key3 = voices to queueVersion,
  ) {
    value = if (!voices || loadQueueStatuses == null) emptyMap()
    else runCatching { loadQueueStatuses(note) }.getOrDefault(emptyMap())
  }
  /** Lotto 5 (NUCLEO §1.9 · H1) · Annunci TalkBack cortesi sequenziati (ri-annunciano anche testi identici e si smontano dopo 2 s). */
  var sheetAnnouncement by remember(info.id) { mutableStateOf<Pair<Long, String>?>(null) }
  var announcementSeq by remember(info.id) { mutableLongStateOf(0L) }
  fun announceSheet(msg: String) {
    if (msg.isNotEmpty()) sheetAnnouncement = (++announcementSeq) to msg
  }
  LaunchedEffect(sheetAnnouncement?.first) {
    val current = sheetAnnouncement ?: return@LaunchedEffect
    kotlinx.coroutines.delay(2_000L)
    if (sheetAnnouncement?.first == current.first) sheetAnnouncement = null
  }
  var lastAnnouncedTool by remember(info.id) { mutableStateOf(tools.selected to tools.pen.brush) }
  var lastAnnouncedReading by remember(info.id) { mutableStateOf(readingOnly) }
  var lastAnnouncedRuler by remember(info.id) { mutableStateOf(rulerVisible) }
  var lastAnnouncedEyedropper by remember(info.id) { mutableStateOf(eyedropperActive) }
  LaunchedEffect(tools.selected, tools.pen.brush, readingOnly) {
    val pair = tools.selected to tools.pen.brush
    if (pair != lastAnnouncedTool) {
      lastAnnouncedTool = pair
      if (!readingOnly) {
        val labelRes = if (tools.selected == EditorTool.PEN) penStyles[tools.pen.brush] ?: tools.selected.label else tools.selected.label
        announceSheet(resources.getString(R.string.qlotto5_a11y_tool_changed, resources.getString(labelRes)))
      }
    }
  }
  LaunchedEffect(readingOnly) {
    if (readingOnly != lastAnnouncedReading) {
      lastAnnouncedReading = readingOnly
      announceSheet(resources.getString(if (readingOnly) R.string.qlotto5_a11y_reading_on else R.string.qlotto5_a11y_reading_off))
    }
  }
  LaunchedEffect(rulerVisible) {
    if (rulerVisible != lastAnnouncedRuler) {
      lastAnnouncedRuler = rulerVisible
      announceSheet(resources.getString(if (rulerVisible) R.string.qlotto5_a11y_ruler_on else R.string.qlotto5_a11y_ruler_off))
    }
  }
  LaunchedEffect(eyedropperActive) {
    if (eyedropperActive != lastAnnouncedEyedropper) {
      lastAnnouncedEyedropper = eyedropperActive
      if (eyedropperActive) announceSheet(resources.getString(R.string.qlotto5_a11y_eyedropper_on))
    }
  }
  var outlineOpen by remember(info.id) { mutableStateOf(false) }
  var insertSpaceOpen by remember(info.id) { mutableStateOf(false) }
  var tagsOpen by remember(info.id) { mutableStateOf(false) }
  var pageList by rememberSaveable { mutableStateOf(false) }
  var find by rememberSaveable { mutableStateOf(false) }
  var readPdf by rememberSaveable(info.id) { mutableStateOf(false) }
  /** The page of a handout whose outline is being read, from whatever page one is on. */
  var handout by rememberSaveable(info.id) { mutableStateOf<String?>(null) }
  var pdfDestination by remember { mutableStateOf<PdfJump?>(null) }
  var destination by remember { mutableStateOf<TextMatch?>(null) }
  var prefillFindQuery by remember(info.id) { mutableStateOf(editorDrafts?.prefillFindQuery.orEmpty()) }
  var prefillFindPdf by remember(info.id) { mutableStateOf(editorDrafts?.prefillFindPdf) }
  var prefillFindHeard by remember(info.id) { mutableStateOf(editorDrafts?.prefillFindHeard == true) }
  LaunchedEffect(info.id, prefillFindQuery, prefillFindPdf, prefillFindHeard) {
    editorDrafts?.prefillFindQuery = prefillFindQuery
    editorDrafts?.prefillFindPdf = prefillFindPdf
    editorDrafts?.prefillFindHeard = prefillFindHeard
  }
  var searchBannerQuery by remember(info.id, page.id) { mutableStateOf<String?>(null) }
  var searchCell by remember(info.id, page.id) { mutableStateOf<SearchSource.Cell?>(null) }
  var restoreVisit by remember(session) {
    mutableStateOf(editorDrafts?.libraryVisit?.takeIf {
      searchJump == null && it.noteId == info.id && it.pageId == page.id
    })
  }
  val visit = searchJump ?: restoreVisit
  LaunchedEffect(info.id, page.id) {
    if (editorDrafts?.libraryVisit?.pageId != page.id) editorDrafts?.libraryVisit = null
  }
  var details by remember { mutableStateOf(false) }
  var confirmPrint by remember { mutableStateOf(false) }
  var createTable by rememberSaveable(info.id) { mutableStateOf(false) }
  // With its draft, which is not lost when the tablet is turned: the sheet opens again on it.
  val tableDrafts = editorDrafts ?: remember(info.id) { EditorDrafts() }
  var editingTable by tableDrafts::editingTable
  // Q9c (`SYNC.md:9`) · Avviso esplicito prima del primo tratto su pagina con sfondo PDF mancante.
  var missingPdfDrawPage by remember(info.id) { mutableStateOf<String?>(null) }
  var shareSheet by remember(info.id) { mutableStateOf(false) }
  var clearInk by remember(page.id) { mutableStateOf<Pair<NotePage, NotebookTools>?>(null) }
  var image by held::photo
  if (image != null) LaunchedEffect(page, image) { held.follow(session.state.value.page) }
  var pictures by remember(page.id) { mutableStateOf(false) }
  var loadError by remember(page.id, page.pdf, note.missingMedia) { mutableStateOf(false) }
  // Without room on the drive not even a photo which is already there can be prepared. Once the note is saved there is some.
  var saveHadFailed by remember(session) { mutableStateOf(false) }
  LaunchedEffect(state.save) {
    if (state.save == SaveState.FAILED) saveHadFailed = true
    else if (state.save == SaveState.SAVED && saveHadFailed) {
      saveHadFailed = false
      cache.retry()
      loadError = false
      canvas?.invalidate()
    }
  }
  val dock = remember { DockHeight() }
  val toolScroll = rememberScrollState()
  var returnToText by rememberSaveable { mutableStateOf(false) }
  var foreground by remember { mutableStateOf(false) }
  LaunchedEffect(info.id, canvas) {
    if (canvas != null) {
      withFrameNanos { }
      QuadernoMetrics.completeOpen(info.id)
    }
  }
  val retryLoadOnStart by rememberUpdatedState {
    if (loadError && cache.retryOnce(session::canRead) && !cache.hasFailures) loadError = false
  }
  LifecycleStartEffect(cache) {
    cache.resume()
    foreground = true
    retryLoadOnStart()
    canvas?.invalidate()
    onStopOrDispose {
      foreground = false
      cache.pause()
    }
  }

  /** Anche quando il foglio nuovo non ha ancora ripreso il gruppo di prima: il suo pannello è già a schermo. */
  fun letGo() {
    held.group = null
    canvas?.clearSelection()
  }

  fun finish() {
    // D40: un pannello, un menu o una pagina stanno per comparire sopra il foglio.
    canvas?.settleInk()
    canvas?.editor?.finishEditing()
    canvas?.flowText(now = false)
    wheel = null
    eyedropperActive = false
    letGo()
  }

  if (beside != null) SideEffect {
    beside.leave = {
      finish()
      pauseFollow()
      pasteOffer = null
      if (canvas?.editor?.hasFocus() == true) focus.clearFocus()
    }
  }

  /** Null takes the colour away. The words are let go, so that what has been done can be seen. */
  fun highlightPrinted(color: Int?) {
    val sheet = canvas ?: return
    val chosen = sheet.printed.chosen ?: return
    val current = session.state.value.page
    if (readingOnly || current.id != chosen.pageId || current.pdf != chosen.words.source || current.pdfTurns != chosen.words.turns) {
      onNotice(R.string.qlottoca_refused)
      return
    }
    val lines = chosen.words.linesOn(current, chosen.range)
    val next = if (color == null) PrintedHighlight.clear(current, lines)
      else PrintedHighlight.mark(current, lines, color and 0xffffff or PRINTED_ALPHA, session.recordingTime())
    if (!PrintedHighlight.fits(session.state.value.document, next)) onNotice(R.string.qn_selection_limit)
    else if (next !== current && session.editFrom(current, next) == null) onNotice(R.string.qlottoca_refused)
    else sheet.clearSelection()
  }

  val copyNoteText = noteTextCopy(info.id, info.locked)
  fun copyPrinted() {
    val chosen = canvas?.printed?.chosen ?: return
    if (!copyNoteText(chosen.text)) {
      onNotice(R.string.qn_clipboard_failed)
      return
    }
    letGo()
    // From Android 13 the system says it by itself.
    if (android.os.Build.VERSION.SDK_INT < 33) onNotice(R.string.qn_pdf_copied)
  }

  /** D33 · On a sheet which goes on a PDF is always a note of its own. Among pages it can be either, and it is asked each time. */
  fun addPdf() {
    if (!note.paginated) onAddPdf(false) else {
      finish()
      focus.clearFocus()
      placingPdf = true
    }
  }

  fun startEyedropper() {
    if (readingOnly) return
    onEditorInput()
    selectionWork.cancel()
    canvas?.settleInk()
    canvas?.editor?.finishEditing()
    focus.clearFocus()
    wheel = null
    menu = null
    letGo()
    eyedropperActive = true
  }

  fun setTools(next: NotebookTools) {
    if (tools.selected != next.selected) {
      finish()
      focus.clearFocus()
      // AndroidView receives the tool on the next frame. Stop delayed edits at the tap itself.
      if (tools.selected == EditorTool.TEXT) canvas?.editor?.invalidatePageInput()
    }
    if (next.selected == EditorTool.TEXT) pauseFollow()
    if (tools.drawWithFinger != next.drawWithFinger) onDrawWithFinger(next.drawWithFinger)
    held.tool = next.selected
    tools = next
  }

  fun toggleReading() {
    onEditorInput()
    selectionWork.cancel()
    finish()
    focus.clearFocus()
    readingOnly = !readingOnly
    canvas?.readingOnly = readingOnly
  }

  fun toggleFullScreen() {
    onEditorInput()
    canvas?.settleInk()
    wheel = null
    val on = !fullScreen
    ownFullScreen = on
    onFullScreen(on)
  }

  fun openSearch() {
    finish()
    focus.clearFocus()
    pauseFollow()
    find = true
  }

  /** Where else the handout speaks of it. */
  fun searchPrinted() {
    val term = canvas?.printed?.chosen?.text ?: return
    openSearch()
    // Also when it is the word of before, and in the meantime another one was looked for.
    editorDrafts?.run { lastAppliedInitialQuery = ""; lastAppliedInitialPdf = null }
    prefillFindQuery = term
    prefillFindPdf = true
    prefillFindHeard = false
  }

  fun visitPdf(target: PdfJump, led: Boolean = false) {
    if (!led && !find && !readPdf) return
    find = false
    readPdf = false
    finish()
    focus.clearFocus()
    pauseFollow()
    if (!target.page.matches(session.state.value.document)) {
      onNotice(R.string.qn_pdf_changed)
      return
    }
    if (!readingOnly && tools.selected == EditorTool.TEXT) setTools(tools.copy(selected = EditorTool.PEN))
    wayBack.jumped(session.state.value, target.page.index, led)
    session.showPage(target.page.index)
    pdfDestination = target
  }

  fun addPhoto() {
    finish()
    canvas?.visibleCenter()?.let(onImage)
  }

  /**
   * N1 · Incolla i tratti e le foto copiati, al centro di quello che si vede o dove il lazo si è fermato ([at]), in un
   * solo passo di storia, e li lascia scelti per spostarli. Le foto già nella nota (o nella sua storia) non chiedono
   * file; quelle perse restano fuori e i tratti arrivano lo stesso ([InkPaster]).
   */
  fun pasteInk(at: SheetPoint?): Boolean {
    pasteOffer = null
    val entry = InkClipboard.entry
    if (entry == null) {
      onNotice(R.string.qn_paste_ink_empty)
      return false
    }
    val sheet = canvas ?: return false
    if (readingOnly) return false
    val targetId = session.state.value.page.id
    val protection = session.state.value.document.info.locked
    val point = at ?: sheet.visibleCenter()
    val selectionTurn = sheet.selectionTurn
    scope.launch {
      val outcome = paster.paste(entry, session, targetId, point) {
        canvas === sheet && !readingOnly && !sheet.readingOnly && acceptsClipboard(protection)
      }
      when (outcome) {
        InkPaster.Outcome.Empty -> onNotice(R.string.qn_paste_ink_empty)
        InkPaster.Outcome.Waiting -> onNotice(R.string.qn_paste_ink_waiting)
        InkPaster.Outcome.TooLarge -> onNotice(R.string.qn_paste_ink_failed)
        InkPaster.Outcome.Limit -> onNotice(R.string.qn_paste_ink_limit)
        InkPaster.Outcome.Refused -> onNotice(R.string.qn_paste_ink_error)
        is InkPaster.Outcome.Pasted -> {
          // A new gesture may already be dragging another group while the photos arrive.
          if (outcome.ids.isNotEmpty() && canvas === sheet && sheet.selectionTurn == selectionTurn) {
            sheet.selectWhenShown(outcome.ids)
          }
          if (outcome.missingPhotos > 0) {
            val plural = if (outcome.ids.isEmpty()) R.plurals.qn_paste_ink_photos_lost
              else R.plurals.qn_paste_ink_partial
            onNoticeText(resources.getQuantityString(plural, outcome.missingPhotos, outcome.missingPhotos))
          } else if (session.flush() && session.state.value.document.pages.sumOf { p -> p.strokes.count { it.id in outcome.ids } + p.images.count { it.id in outcome.ids } } == outcome.ids.size) {
            // Saved with it, and not after an undo which has taken it away again.
            InkClipboard.placed(entry)
          }
        }
      }
    }
    return true
  }

  LaunchedEffect(ariaVisible) {
    if (!ariaVisible && returnToText) {
      returnToText = false
      withFrameNanos { }
      if (tools.selected == EditorTool.TEXT) canvas?.editor?.focusForTyping(false)
    }
  }

  fun playAt(anchor: AudioAnchor, linked: Boolean = false) {
    // A finger can lift just after the note closed: its voice would go on in the library or in the next note.
    if (session.closed) return
    val latest = session.state.value.document
    // The microphone would record the old voice too.
    if (latest.draft != null) {
      onNotice(R.string.qlisten_recording)
      return
    }
    val part = latest.recordings.firstNotNullOfOrNull { voice -> voice.parts.find { it.id == anchor.partId } }
    val issue = if (part == null) R.string.qn_media_waiting else part.playbackIssue(latest)
    if (issue != null) {
      onNotice(issue)
      return
    }
    if (!readingOnly && tools.selected == EditorTool.TEXT) setTools(tools.copy(selected = EditorTool.PEN))
    // Whoever chooses what to hear has done writing, also if the choice was made on the sheet.
    touchedAt[0] = -JUST_TOUCHED_MS
    followPaused = false
    if (!follow && listening && hasAudioAnchors && (followChoice ?: listeningLead.followSheet)) scope.launch {
      // For a moment the player still says where it was: the sheet would go there and come back.
      val near = anchor.startMs - (listeningLead.seconds + 1) * 1_000L..maxOf(anchor.startMs, anchor.endMs) + 2_000L
      withTimeoutOrNull(5_000L) { player.state.first { it.loading || it.partId == anchor.partId && it.positionMs in near } } ?: return@launch
      if (!followPaused && !follow && listening) {
        followPages[0] = session.state.value.document.pages
        follow = true
      }
    }
    if (linked) player.playLinked(latest, anchor, listeningLead.seconds)
    else player.play(latest, anchor.partId, anchor.startMs)
  }

  fun play(anchor: AudioAnchor) = playAt(anchor)
  fun playLinked(anchor: AudioAnchor) = playAt(anchor, linked = true)

  // M7 / HIGH-3 · Aggiornamento imperativo dell'evidenziazione «Segui sul foglio» senza ricomporre `NotebookEditor` ogni 150 ms,
  // sospeso automaticamente quando la UI va in background (`repeatOnLifecycle(STARTED)`).
  val lifecycleOwner = LocalLifecycleOwner.current
  // Something of this page is open over it, or is being chosen on it: another page would take it away.
  val inHand by rememberUpdatedState(wheel != null || eyedropperActive || rulerVisible && !readingOnly || renaming || image != null || pictures ||
    editingTable != null || createTable || insertSpaceOpen || menu != null || papers || paperTemplates || paperTints || spacings || placingPdf ||
    clearInk != null || choosingHighlight != null)
  LaunchedEffect(player, session, timeline, follow, accent, canvas, lifecycleOwner) {
    val activeTimeline = timeline
    if (!follow || activeTimeline == null) {
      canvas?.listening?.follow(null, accent)
      return@LaunchedEffect
    }
    lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
      player.state.collect { p ->
        val latest = session.state.value
        if (latest.document.pages !== followPages[0]) {
          followPages[0] = latest.document.pages
          pauseFollow()
          return@collect
        }
        if (inHand || canvas?.isBusyWriting() == true) return@collect
        val currentMoment = p.moment(activeTimeline)
        val target = currentMoment?.pageId
        if (target != null && target != latest.page.id) {
          finish()
          val idx = latest.document.pages.indexOfFirst { it.id == target }
          if (idx >= 0) {
            session.showPage(idx)
            canvas.displayPageChange(session, reading)
          }
        }
        canvas?.listening?.follow(currentMoment, accent)
      }
    }
  }
  LaunchedEffect(listening, hasAudioAnchors) {
    if (!listening) {
      follow = false
      if (wasListening[0]) followPaused = false
      wasListening[0] = false
    } else {
      wasListening[0] = true
      if (!follow && !followPaused && hasAudioAnchors && (followChoice ?: listeningLead.followSheet)) {
        val justTouched = SystemClock.uptimeMillis() - touchedAt[0] < JUST_TOUCHED_MS
        if (canvas?.isBusyTouching() == true || !readingOnly && (justTouched || tools.selected == EditorTool.TEXT)) {
          followPaused = true
        } else {
          followPages[0] = session.state.value.document.pages
          follow = true
        }
      }
    }
  }
  LibraryHitVisit(
    jump = visit, session = session, canvas = canvas, foreground = foreground, cache = cache, tint = accent,
    current = { request ->
      if (request === restoreVisit) editorDrafts?.libraryVisit === request && searchJump == null
      else canVisitSearchJump(request)
    },
    banner = { term, pdf, cell ->
      prefillFindQuery = term
      prefillFindPdf = pdf
      prefillFindHeard = false
      searchBannerQuery = term
      searchCell = cell
      editorDrafts?.libraryVisit = visit?.takeIf { it.position != null }
    },
    showVoice = { target ->
      prefillFindQuery = visit?.query.orEmpty()
      prefillFindPdf = null
      prefillFindHeard = true
      voiceEdits.searchMark = target
      voiceEdits.expandedTranscriptId = target.recordingId.takeIf { target.versionId != null }
      voices = true
    },
    notice = onNotice,
    consume = { request ->
      if (restoreVisit === request) restoreVisit = null else onConsumeSearchJump(request)
    },
  )
  LaunchedEffect(destination, page.id, canvas) {
    val target = destination ?: return@LaunchedEffect
    val current = canvas ?: return@LaunchedEffect
    if (target.pageId == page.id && target.source == page.text) {
      withFrameNanos { }
      if (current.page.id == target.pageId && current.editor.pageText == target.source) {
        val cell = target.cell
        if (cell != null) current.readingMark.visitCell(target.pageId, target.source, cell.tableId, cell.row, cell.column,
          target.start, target.end, accent)
        // With the pen in hand too: a title chosen in the outline is where the page goes.
        else if (readingOnly || tools.selected != EditorTool.TEXT) current.readingMark.visit(target, accent, fromLibrary = true)
        else {
          current.editor.focusForTyping(false)
          // M3 · A table or the place of a photo lies inside these words. Selected, the first key would take it away: the
          // cursor stays before them and they are only marked.
          // And of words which end on the next page only a part is here.
          if (target.crossesBlock || target.rests.isNotEmpty()) {
            current.editor.setSelection(target.start, target.start)
            current.readingMark.visit(target, accent, fromLibrary = true)
          } else if (current.editor.selectionStart == target.start && current.editor.selectionEnd == target.end) {
            // Already selected, but the page has gone elsewhere: no change of the cursor brings it back.
            current.readingMark.visit(target, accent, fromLibrary = true)
          } else current.editor.setSelection(target.start, target.end)
        }
      }
      destination = null
    }
  }
  LaunchedEffect(held.arrival, page.id, canvas) {
    val target = held.arrival ?: return@LaunchedEffect
    val current = canvas ?: return@LaunchedEffect
    if (target.pageId != page.id) return@LaunchedEffect
    withFrameNanos { }
    current.readingMark.visit(target, accent, fromLibrary = true)
    held.arrival = null
  }
  LaunchedEffect(pdfDestination, page.id, canvas) {
    val target = pdfDestination ?: return@LaunchedEffect
    val current = canvas ?: return@LaunchedEffect
    // M9 · Consuma `pdfDestination` solo quando la pagina di destinazione è davvero attiva, evitando di perdere il salto.
    if (target.page.id == page.id) {
      withFrameNanos { }
      if (target.page.matches(session.state.value.document)) current.pdfNavigation.visit(target, accent)
      pdfDestination = null
    }
  }

  val undo: () -> Unit = {
    if (!selectionWork.cancelForHistory(canvas)) {
      finish()
      if (canvas.stepHistory(session, redo = false, reading = reading)) {
        announceSheet(resources.getString(R.string.qlotto5_a11y_undone))
      }
    }
  }
  val redo: () -> Unit = {
    if (!selectionWork.cancelForHistory(canvas)) {
      finish()
      if (canvas.stepHistory(session, redo = true, reading = reading)) {
        announceSheet(resources.getString(R.string.qlotto5_a11y_redone))
      }
    }
  }
  val back = {
    if (menu != null) menu = null
    else if (wheel != null) wheel = null
    else if (eyedropperActive) eyedropperActive = false
    else if (outlineOpen) outlineOpen = false
    else if (paperTemplates) paperTemplates = false
    else if (paperTints) paperTints = false
    else if (find) find = false
    else if (readPdf) readPdf = false
    else if (selectionWork.cancel()) Unit
    else if (voices) voiceEdits.close()
    else if (hits.isNotEmpty()) hits = emptyList()
    else if (pasteOffer != null) pasteOffer = null
    else if (selection.isNotEmpty() || canvas?.printed?.chosen != null) letGo()
    else if (beside?.active == true) beside.clear()
    else if (rulerVisible) rulerVisible = false
    else if (fullScreen) toggleFullScreen()
    else if (readingOnly) toggleReading()
    else if (tools.selected == EditorTool.TEXT) setTools(tools.copy(selected = EditorTool.PEN))
    else { finish(); onBack() }
    Unit
  }
  val voiceAction: (() -> Unit)? = if (note.draft != null) null else ({
    finish()
    focus.clearFocus()
    voices = true
  })
  val reserveControls = fullScreen && (effectiveWidth < 1024.dp || page.pdf != null)
  FluidBackHandler(enabled = !ariaVisible, onBack = back)
  DisposableEffect(cache) { onDispose { cache.dispose() } }
  KeepListening(player, allowed = !info.locked)
  LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
    eyedropperActive = false
    canvas?.keepStroke()
    canvas?.editor?.finishEditing()
    val covered = session.state.value.document.info.locked
    reading.save(info.id, session.state.value.page.id, covered)
    if (covered) NotebookListeningService.letGo(player)
    if (!NotebookListeningService.keeps(player)) player.pause()
    if (latestTools != latestSavedTools) {
      settings.save(latestTools)
      lastSavedTools = latestTools
    }
  }

  val horizontalInsets = if (referenceVisible) {
    WindowInsetsSides.Start + WindowInsetsSides.Top
  } else {
    WindowInsetsSides.Horizontal + WindowInsetsSides.Top
  }
  Column(Modifier.fillMaxSize().onSizeChanged { editorWidthPx = it.width }.background(MaterialTheme.colorScheme.background)
    .onPreviewKeyEvent { key ->
      val event = key.nativeKeyEvent
      if (ariaVisible || menu != null || voices || find || readPdf || pageList || tagsOpen || papers ||
        paperTemplates || paperTints || outlineOpen || insertSpaceOpen ||
        pictures || image != null || clearInk != null || hits.isNotEmpty() || details || confirmPrint ||
        createTable || editingTable != null || shareSheet || spacings || showMissingMedia || missingPdfDrawPage != null) {
        return@onPreviewKeyEvent false
      }
      if (event.action == android.view.KeyEvent.ACTION_DOWN && !event.isAltPressed &&
        !event.isCtrlPressed && !event.isMetaPressed) {
        when (event.keyCode) {
          android.view.KeyEvent.KEYCODE_F11 -> {
            if (event.repeatCount == 0) toggleFullScreen()
            return@onPreviewKeyEvent true
          }
          android.view.KeyEvent.KEYCODE_ESCAPE -> if (eyedropperActive || rulerVisible || fullScreen || readingOnly || wheel != null || selection.isNotEmpty() ||
            canvas?.printed?.chosen != null || beside?.active == true) {
            if (event.repeatCount == 0) back()
            return@onPreviewKeyEvent true
          }
        }
      }
      if (event.action == android.view.KeyEvent.ACTION_DOWN && !event.isAltPressed &&
        (event.isCtrlPressed || event.isMetaPressed)) {
        when (event.keyCode) {
          android.view.KeyEvent.KEYCODE_F -> if (event.repeatCount == 0) openSearch()
          // The words chosen on the side are copied from here, unless some of these are chosen too.
          android.view.KeyEvent.KEYCODE_C -> if (beside?.active == true && selection.isEmpty() && canvas?.let { sheet ->
              sheet.printed.chosen == null && (sheet.isFocused || sheet.editor.isFocused && !sheet.editor.hasSelection())
            } == true) {
            if (event.repeatCount == 0) beside.copy()
          } else return@onPreviewKeyEvent false
          android.view.KeyEvent.KEYCODE_A -> if (beside?.active == true && selection.isEmpty() && canvas?.isFocused == true &&
            canvas?.printed?.chosen == null) beside.printed?.everything() else return@onPreviewKeyEvent false
          android.view.KeyEvent.KEYCODE_Z -> if (!readingOnly) { if (event.isShiftPressed) redo() else undo() }
          android.view.KeyEvent.KEYCODE_Y -> if (!readingOnly) redo()
          android.view.KeyEvent.KEYCODE_S -> if (!event.isShiftPressed) {
            if (event.repeatCount == 0 && !readingOnly) {
              finish()
              scope.launch { if (session.flush()) onNotice(R.string.qlottoe_saved_now) }
            }
          } else return@onPreviewKeyEvent false
          android.view.KeyEvent.KEYCODE_P -> if (!event.isShiftPressed) {
            if (event.repeatCount == 0 && !info.locked) {
              finish()
              if (info.conversion == null) onPrint() else confirmPrint = true
            }
          } else return@onPreviewKeyEvent false
          android.view.KeyEvent.KEYCODE_PLUS, android.view.KeyEvent.KEYCODE_EQUALS, android.view.KeyEvent.KEYCODE_NUMPAD_ADD ->
            canvas?.zoomStep(1.25)
          android.view.KeyEvent.KEYCODE_MINUS, android.view.KeyEvent.KEYCODE_NUMPAD_SUBTRACT ->
            canvas?.zoomStep(0.8)
          android.view.KeyEvent.KEYCODE_0, android.view.KeyEvent.KEYCODE_NUMPAD_0 -> if (!event.isShiftPressed) {
            canvas?.resetZoom()
          } else return@onPreviewKeyEvent false
          else -> return@onPreviewKeyEvent false
        }
        true
      } else false
    }
    .windowInsetsPadding(WindowInsets.safeDrawing.only(horizontalInsets))
    .then(
      if (!readingOnly) Modifier
      else if (referenceVisible) Modifier.windowInsetsPadding(WindowInsets.navigationBars.only(WindowInsetsSides.Bottom))
      else Modifier.navigationBarsPadding(),
    )) {
    // On a phone in landscape the keyboard takes half of the screen: the words come before the bars. Closing it, they return.
    if (!fullScreen && !typingLow) NoteHeader(info, namespace, wide, readingOnly, back,
      rename = { onEditorInput(); session.rename(it) },
      review = { details = true },
      aria = {
        canvas?.ariaFocus()?.let { at ->
          returnToText = canvas?.editor?.hasFocus() == true
          wheel = null
          focus.clearFocus()
          onAria(at)
        }
      },
      voice = voiceAction, toggleReading = ::toggleReading, fullScreen = ::toggleFullScreen,
      menu = { finish(); menu = it },
      switch = onSwitch?.takeUnless { narrow }?.let { open -> { finish(); open() } },
      onRenaming = { renaming = it })
    if (state.save == SaveState.CONFLICT || state.save == SaveState.FAILED) {
      @OptIn(ExperimentalLayoutApi::class)
      Column(
        modifier = Modifier
          .fillMaxWidth()
          .padding(horizontal = FluidScreenDefaults.HorizontalPadding, vertical = FluidMetrics.GlassSpacing / 2)
          .semantics { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing / 2),
      ) {
        Text(
          text = stringResource(if (state.save == SaveState.CONFLICT) R.string.qn_stale else R.string.qn_failed),
          color = MaterialTheme.colorScheme.error,
          style = MaterialTheme.typography.bodyMedium,
        )
        FlowRow(
          horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
          verticalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing / 2),
        ) {
          if (state.save == SaveState.FAILED) {
            FluidButton(stringResource(R.string.qn_retry), { editorDrafts?.retrySave(session) ?: session.retry() })
          } else if (note.draft == null) {
            FluidButton(
              stringResource(R.string.qn_keep_local),
              {
                finish()
                focus.clearFocus()
                onKeepLocal()
              },
            )
            if (onResolveConflict != null) {
              FluidButton(
                stringResource(R.string.qlottob_conflict_resolve_button),
                {
                  finish()
                  focus.clearFocus()
                  onResolveConflict()
                },
                style = FluidButtonStyle.Tinted,
              )
            }
          }
        }
      }
    }
    note.draft?.let { RecordingBar(session, it, ::finish, onRecover, readingOnly) }
    searchBannerQuery?.let { term ->
      @OptIn(ExperimentalLayoutApi::class)
      Row(
        modifier = Modifier
          .fillMaxWidth()
          .background(MaterialTheme.colorScheme.secondaryContainer)
          .padding(horizontal = FluidScreenDefaults.HorizontalPadding, vertical = FluidMetrics.GlassSpacing / 2),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
      ) {
        FlowRow(
          modifier = Modifier.weight(1f),
          horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
          verticalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing / 2),
          itemVerticalAlignment = Alignment.CenterVertically,
        ) {
          Text(
            text = stringResource(R.string.qsearch_jump_banner, term),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
          )
          val cell = searchCell
          if (cell != null) {
            Text(stringResource(R.string.qn6_table_cell_label, cell.row + 1, cell.column + 1),
              style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSecondaryContainer)
          }
          FluidButton(
            text = stringResource(R.string.qsearch_jump_open_find),
            onClick = ::openSearch,
            style = FluidButtonStyle.Tinted,
          )
        }
        FluidBarAction(
          icon = FluidIcons.Close,
          contentDescription = stringResource(R.string.qsearch_jump_clear),
          onClick = {
            editorDrafts?.libraryVisit = null
            canvas?.readingMark?.clear()
            canvas?.pdfNavigation?.clear()
            searchCell = null
            searchBannerQuery = null
            prefillFindQuery = ""
            prefillFindPdf = null
            prefillFindHeard = false
          },
        )
      }
    }
    val allBookmarks = remember(note.recordings) { note.recordings.flatMap { it.bookmarks } }
    EditorPlaybackBarHost(
      player = player,
      follow = follow,
      onToggleFollow = {
        val next = !follow
        if (next) {
          canvas?.editor?.finishEditing()
          canvas?.editor?.clearFocus()
          focus.clearFocus()
          canvas?.clearRecentPenForFollow()
          followPages[0] = session.state.value.document.pages
        }
        follow = next
        followPaused = false
        followChoice = next
        if (!info.locked) listeningLead.followSheet = next
      },
      onAddBookmark = if (readingOnly || note.draft != null) null else ({ partId, timeMs ->
        val rec = session.state.value.document.recordings.firstOrNull { r -> r.parts.any { it.id == partId } }
        val part = rec?.parts?.firstOrNull { it.id == partId }
        if (rec != null && part != null) {
          val clamped = timeMs.coerceIn(0L, part.durationMs)
          if (session.addBookmark(rec.id, partId, clamped, "")) {
            onNotice(R.string.qlottoc_bookmark_added)
          }
        }
      }),
      bookmarks = allBookmarks,
      onJumpBookmark = { anchor -> playAt(anchor) },
      compact = low && playbackFitsOneRow(effectiveWidth, density.fontScale),
    )
    val keepStepperInFullScreen = note.pages.size > 1 && pageScrollMode == PageScrollMode.HORIZONTAL
    if (note.paginated && !typingLow && (!fullScreen || keepStepperInFullScreen)) {
      PageStepper(
        index = state.index,
        count = note.pages.size,
        bookmarked = page.isBookmarked,
        open = { finish(); pauseFollow(); pageList = true },
        back = remember(wayBack.page, state.index, note.pages) { wayBack.place(state) },
      ) {
        finish()
        pauseFollow()
        session.showPage(it)
        canvas?.scrollToPage(it)
      }
    }
    if (!readingOnly) overflow?.let { at ->
      if (at == 0 && page.height >= pageSize(PageFormat.A4, PageOrientation.PORTRAIT, shortSide = page.width).height) {
        Text(stringResource(R.string.qn_figure_too_tall), style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = FluidScreenDefaults.HorizontalPadding))
      } else FluidButton(stringResource(if (at == 0) R.string.qn_continue_page else R.string.qlottoch_flow), {
        finish()
        canvas?.let { sheet ->
          when (val split = sheet.measuredOverflow()) {
            null -> Unit
            // A line which is taller than this page can have room on a taller one.
            0 -> sheet.continueWriting(session, reading, page.id, split)
            // Refused, it would make a note which cannot be saved any more.
            else -> {
              val refused = { onNotice(R.string.qlottoch_no_room) }
              if (!sheet.flowText(session, reading, setOf(sheet.page.id), scope, refused)) refused()
            }
          }
        }
      }, modifier = Modifier.align(Alignment.CenterHorizontally))
    }
    WaitingMedia(
      page = page,
      missingMedia = note.missingMedia,
      noteMissingCount = note.missingMedia.size,
      onClick = { showMissingMedia = true },
    )
    if (loadError) {
      val retryLabel = stringResource(R.string.qn_retry)
      Box(
        modifier = Modifier
          .fillMaxWidth()
          .heightIn(min = FluidMetrics.TouchTarget)
          .semantics {
            liveRegion = LiveRegionMode.Polite
            onClick(label = retryLabel, action = null)
          }
          .fluidPressable(
            onClick = {
              cache.retry()
              loadError = false
              canvas?.invalidate()
            },
            role = Role.Button,
          )
          .padding(horizontal = FluidScreenDefaults.HorizontalPadding, vertical = FluidMetrics.GlassSpacing),
        contentAlignment = Alignment.CenterStart,
      ) {
        Text(
          text = stringResource(R.string.qn_media_error),
          style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.error,
        )
      }
    }
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val physicalLeft = leftHanded != isRtl
    FocusActions(reserveControls, voiceAction, ::toggleFullScreen, atStart = physicalLeft)
    CompositionLocalProvider(LocalGlassBackdrop provides backdrop) {
      Box(Modifier.fillMaxWidth().weight(1f).imePadding().onSizeChanged { availableHeight = it.height }) {
        val baseCanvas = stringResource(R.string.qn_canvas, page.strokes.size, page.images.size)
        val activeToolLabel = when {
          readingOnly -> stringResource(R.string.qlotto5_a11y_reading_on)
          eyedropperActive -> stringResource(R.string.qlotto4_eyedropper)
          tools.selected == EditorTool.PEN -> stringResource(penStyles[tools.pen.brush] ?: tools.selected.label)
          else -> stringResource(tools.selected.label)
        }
        val content = if (note.paginated) {
          stringResource(R.string.qlotto5_a11y_sheet_paged, baseCanvas, activeToolLabel, state.index + 1, note.pages.size)
        } else {
          stringResource(R.string.qlotto5_a11y_sheet_continuous, baseCanvas, activeToolLabel)
        }
        sheetAnnouncement?.let { (seq, msg) ->
          key(seq) {
            Box(
              Modifier
                .size(1.dp)
                .semantics {
                  liveRegion = LiveRegionMode.Polite
                  contentDescription = msg
                },
            )
          }
        }
        val bottom = if (readingOnly) 0.dp else with(density) { dock.seen(frozen = eyedropperActive).toDp() }
        val sheetInset = Modifier.fillMaxSize().padding(start = gutter, end = gutter, bottom = bottom)
        // D40 · Lo strato SurfaceView bagnato sta fuori dal layer Offscreen di `glassBackdropSource` (come
        // `FluidInkCanvas`), prima del foglio nell'ordine di hit-test Compose così non intercetta mai tocchi o hover.
        val wetHostRef = remember { arrayOfNulls<android.widget.FrameLayout>(1) }
        var sheetInteracting by remember { mutableStateOf(false) }
        val freezeBackdrop = remember { { sheetInteracting } }
        var hoverTick by remember { mutableIntStateOf(0) }
        val lastAllowMediaLoad = remember(info.id) { booleanArrayOf(state.save == SaveState.SAVED) }
        AndroidView(
          modifier = sheetInset,
          factory = { context ->
            object : android.widget.FrameLayout(context) {
              override fun dispatchTouchEvent(ev: android.view.MotionEvent?) = false
              override fun dispatchGenericMotionEvent(ev: android.view.MotionEvent?) = false
              override fun dispatchHoverEvent(event: android.view.MotionEvent?) = false
            }.apply {
              importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
              isFocusable = false
              isClickable = false
              wetHostRef[0] = this
            }
          },
          onRelease = { wetHostRef[0] = null },
        )
        Box(Modifier.fillMaxSize().background(surround).glassBackdropSource(backdrop, frozen = freezeBackdrop)) {
          Box(sheetInset) {
            AndroidView(
              modifier = Modifier.fillMaxSize().paperUnderWheel(if (wheel != null) canvas else null)
                .semantics { contentDescription = content },
              factory = { context -> NotebookSheet(context).also { sheet ->
                canvas = sheet
                beside?.writing = sheet
                editorDrafts?.attach(session, sheet.editor)
                sheet.setWetHost(wetHostRef[0])
                sheet.onHoverInvalidate = { hoverTick++ }
                sheet.onInteractingChange = { sheetInteracting = it }
                sheet.onGestureStart = {
                  onEditorInput()
                  sheet.commands.startGesture(selectionWork)
                  pasteOffer = null
                  shapeRevert = null
                }
                sheet.editor.onInput = onEditorInput
                sheet.onWheel = { wheel = it }
                sheet.wheelOpen = { wheel != null }
                sheet.onShapeStraightened = { pid, raw, straight -> shapeRevert = Triple(pid, raw, straight) }
                sheet.onSelection = { ids ->
                  selectionWork.cancel()
                  if (!session.closed) held.select(sheet.page, ids)
                }
                // Una maniglia ha spostato gli oggetti scelti sul foglio stesso.
                sheet.onChange = { changed ->
                  if (!session.closed && sheet.selection.ids.isNotEmpty()) held.select(changed, sheet.selection.ids)
                }
                sheet.onIncomingPhoto = { id, point, incoming ->
                  incoming.destinationAvailable = { !readingOnly && !sheet.readingOnly && canvas === sheet }
                  onIncomingPhoto(id, point, incoming)
                }
                sheet.onDroppedFiles = onDroppedFiles
                sheet.editor.endTypingGroup = session::endTypingGroup
                sheet.editor.onFormattingChange = { formatting = it }
                sheet.editor.onUndo = undo
                sheet.editor.onRedo = redo
                sheet.commitErase = { pass ->
                  session.erasePages(pass).also { erased ->
                    if (erased != null) {
                      if (pass.limitReached) onNotice(R.string.qn_erase_ink_limit)
                    } else if (sheet.pages.any { page -> pass.preview(page)?.changed == true }) refused(null)
                  }
                }
                sheet.commitPage = { before, edited ->
                  session.editFrom(before, edited, sheet.editor.inputBatch).also { if (it == null) refused(edited) }
                }
                sheet.noteClosed = { session.closed }
                sheet.recordingTime = { session.recordingTime() }
                sheet.recordedSince = { session.recordedSince(it) }
                sheet.onPasteHere = { at, screen -> pasteOffer = Triple(session.state.value.page.id, at, screen) }
                sheet.onActivePage = { target -> sheet.selectPage(session, reading, target) }
                sheet.onFlowText = { written, now -> sheet.flowText(session, reading, written, scope.takeUnless { now }) }
                sheet.onEraseBetweenPages = { forward -> sheet.eraseBetweenPages(session, reading, forward) }
                sheet.changeStretch = { stretch, change -> sheet.changeStretch(session, reading, stretch, change) }
                sheet.across.onChosen = { count -> if (count > 1) announceSheet(resources.getQuantityString(R.plurals.qlottock_chosen, count, count)) }
                sheet.across.onMarked = { onNotice(R.string.qlottock_marked) }
                sheet.onReadingView = { pageId, zoom, x, y ->
                  reading.view(info.id, pageId).also {
                    it[0] = zoom
                    it[1] = x
                    it[2] = y
                  }
                }
                sheet.onVisiblePages = { visible, prefetch ->
                  val latest = session.state.value
                  cache.bindVisible(visible, prefetch, latest.document.missingMedia, sheet,
                    allowPrefetch = latest.save == SaveState.SAVED)
                }
              } },
              update = { sheet ->
                sheet.contentDescription = content
                sheet.onUndoGesture = { sheet.commands.finishHistoryGesture(undo) }
                sheet.onRedoGesture = { sheet.commands.finishHistoryGesture(redo) }
                sheet.editor.onUndo = undo
                sheet.editor.onRedo = redo
                sheet.onRulerSnap = { deg ->
                  announceSheet(resources.getString(R.string.qlotto5_a11y_ruler_snapped, deg))
                }
                sheet.editor.clipboardError = { onNotice(R.string.qn_clipboard_failed) }
                sheet.editor.cutIncludesPhoto = { onNotice(R.string.qn_cut_includes_photo) }
                sheet.editor.tableTooTall = { onNotice(it) }
                cache.onFailure = { loadError = true }
                sheet.onOverflow = { overflow = it }
                sheet.onFingerScrolls = onFingerScrolls
                sheet.onPen = onPen
                sheet.bitmap = { asset, index -> cache.get(sheet, asset, index, session.canRead(asset)) }
                sheet.onCopyPrinted = ::copyPrinted
                sheet.writesElsewhere = { renaming || ariaVisible || modals?.isPresenting == true }
                sheet.readPrinted = scope.printedReader(cache.pdf) { session.state.value.document }
                sheet.readLinks = scope.printedLinks(cache.pdf) { session.state.value.document }
                sheet.onPrintedLink = { link ->
                  if (foreground) {
                    link.target?.let { visitPdf(PdfJump(it.page, top = it.top), led = true) }
                    link.address?.let(sheet.onOpenLink)
                  }
                }
                sheet.onZoomKept = {
                  if (!zoomSaid) onNotice(R.string.qlottodo_zoom_kept)
                  zoomSaid = true
                }
                val latest = session.state.value
                sheet.offersPicture = acceptsClipboard(false)
                sheet.selectionAllowed = acceptsClipboard
                sheet.commitCut = { before, edited ->
                  session.cutFrom(before, edited, sheet.missingMedia).also { if (it == null) refused(edited) }
                }
                sheet.copySelectionAsset = { id, asset, file -> media.copyAsset(id, asset, file) }
                sheet.onPictureNotice = onNotice
                sheet.editor.sensitiveClipboard = !sheet.offersPicture
                sheet.editor.clipboardNoteId = session.noteId
                sheet.editor.keptCut = editorDrafts?.let { drafts ->
                  CutShelf({ session.state.value.document.voiceLengths() },
                    { receipt, cut -> session.state.value.let { KeptWords(session.noteId, it.page.id, receipt, cut, it.document.held(cut)) } },
                    { drafts.cutWords?.takeIf { it.noteId == session.noteId } }, { drafts.cutWords = it })
                }
                sheet.editor.clipboardProtected = { !acceptsClipboard(false) }
                sheet.editor.clipboardAllowed = { acceptsClipboard(latest.document.info.locked) }
                if (latest.page.id != page.id) return@AndroidView
                sheet.onImage = { selected ->
                  finish()
                  focus.clearFocus()
                  image = PhotoDraft(session.state.value.page.id, selected)
                }
                sheet.onOpenLink = { url ->
                  if (onOpenLink != null) onOpenLink(url)
                  else if (!openExternalLink(context, url)) onNotice(R.string.qn6_link_open_failed)
                }
                sheet.onEditTable = { pageId, tableId ->
                  if (!readingOnly) {
                    finish()
                    focus.clearFocus()
                    editingTable = pageId to tableId
                  }
                }
                sheet.lastViewPageId = page.id
                sheet.lastView = lastView
                sheet.surround = surround.toArgb()
                sheet.scroll.color = scrollColor.toArgb()
                sheet.accentColor = accent
                sheet.reducedMotion = reducedMotion
                sheet.noteId = info.id
                sheet.onPasteInk = { pasteInk(null) }
                sheet.onCutKept = { kept ->
                  onNoticeText(resources.getQuantityString(R.plurals.qn_cut_photos_kept, kept, kept))
                }
                sheet.onCopied = { entry ->
                  InkClipboard.fill(sheet.context, entry) { asset, file -> media.copyAsset(entry.noteId, asset, file) }
                }
                sheet.pageCursor = cursor
                sheet.readingOnly = readingOnly
                sheet.acceptsDroppedText = !ariaVisible && modals?.isPresenting != true
                sheet.fingerTapUndo = fingerTapUndo
                sheet.leftHanded = leftHanded
                sheet.rulerVisible = rulerVisible && !readingOnly
                sheet.eyedropperActive = eyedropperActive && !readingOnly
                sheet.onColorPicked = { pickedArgb ->
                  eyedropperActive = false
                  val opaque = androidx.compose.ui.graphics.Color(pickedArgb or 0xFF000000.toInt())
                  recentColors.add(opaque)
                  val darkPaper = dark && session.state.value.page.paperFollowsTheme
                  setTools(latestTools.pickInk(opaque, darkPaper))
                }
                val activeTools = if (readingOnly) tools.copy(selected = EditorTool.PEN, drawWithFinger = false) else tools
                if (sheet.page !== latest.page) held.follow(latest.page)
                // Solo questi: ciò che è appena stato incollato aspetta la sua pagina.
                if (held.group == null && sheet.selection.ids.isNotEmpty()) sheet.selection.clear()
                sheet.bind(
                  latest.document.pages,
                  latest.index,
                  activeTools,
                  dark,
                  latest.document.paginated,
                  horizontalPaging = pageScrollMode == PageScrollMode.HORIZONTAL,
                  fromLibrary = visit != null,
                )
                // Il primo bind azzera la selezione del foglio appena creato.
                if (sheet.selection.ids.isEmpty() && !readingOnly && sheet.page === latest.page) {
                  held.group?.let { sheet.selectWhenShown(it.ids) }
                }
                if (!sheet.study.synced && sheet.page === latest.page) {
                  sheet.study.synced = true
                  if (held.revealedTapes.isNotEmpty()) {
                    sheet.study.restore(held.revealedTapes, latest.document.pages, latest.page.id, sheet.strip.continuous)
                  }
                  held.keepTapes(sheet.study.snapshot(), latest.page.id)
                }
                sheet.study.onRevealed = { revealed ->
                  if (!session.closed) held.keepTapes(revealed, session.state.value.page.id)
                }
                sheet.followText(latest.steps)
                // While a stroke is being saved it can wait. When a save has failed, what the file already has is still there.
                val allowMediaLoad = latest.save == SaveState.SAVED || latest.save == SaveState.FAILED
                val mediaBecameAllowed = allowMediaLoad && !lastAllowMediaLoad[0]
                lastAllowMediaLoad[0] = allowMediaLoad
                sheet.missingMedia = latest.document.missingMedia
                sheet.onMissingPdfDrawAttempt = { pageId -> missingPdfDrawPage = pageId }
                val visibleNow = sheet.visiblePages()
                cache.bindVisible(visibleNow, sheet.prefetchPages(), latest.document.missingMedia, sheet,
                  allowPrefetch = allowMediaLoad)
                // Only for what is missing: drawing a whole handout again after each stroke would slow the next one down.
                if ((mediaBecameAllowed || latest.save == SaveState.SAVED) && cache.takePutOff()) sheet.invalidate()
                sheet.setWetHost(wetHostRef[0])
                sheet.listening.index = if (hasAudioAnchors) built?.second else null
                sheet.listening.currentDocument = if (hasAudioAnchors) ({ session.state.value.document }) else null
                sheet.listening.onJump = { found ->
                  val choices = session.state.value.document.reachable(found)
                  if (choices.size == 1) playLinked(choices.single()) else hits = choices
                }
                sheet.listening.onPan = ::pauseFollow
                sheet.editor.onFocusGained = ::pauseFollow
                sheet.editor.onInput = {
                  pauseFollow()
                  onEditorInput()
                }
              },
              onReset = null,
              onRelease = {
                // Losing the focus now is not the writer's choice.
                it.pageCursor = null
                it.study.onRevealed = null
                it.listening.index = null
                it.listening.currentDocument = null
                it.editor.onFocusGained = {}
                it.onSelection = {}
                it.onChange = {}
                it.onImage = {}
                it.onWheel = {}
                it.wheelOpen = { false }
                it.onHoverInvalidate = null
                it.onInteractingChange = {}
                it.wet.detach()
                it.setWetHost(null)
                sheetInteracting = false
                it.editor.finishEditing()
                editorDrafts?.detach(session, it.editor)
                if (beside?.writing === canvas) {
                  beside?.writing = null
                  beside?.leave = {}
                }
                canvas = null
              },
            )
          }
        }
        // Cursore hover S Pen su un livello puro `drawBehind` fuori da `glassBackdropSource`: zero ridisegni del foglio
        // e zero ricatture vetro a 120–240 Hz, completamente trasparente a tocchi, hover e accessibilità.
        Spacer(
          sheetInset.clipToBounds().drawBehind {
            @Suppress("UNUSED_VARIABLE")
            val tick = hoverTick
            canvas?.drawHoverOverlay(drawContext.canvas.nativeCanvas)
          },
        )
        // I vetri che compaiono sopra il foglio stanno fuori dalla sorgente che rifrangono.
        PasteOfferCapsule(pasteOffer?.third, onPaste = { pasteInk(pasteOffer?.second) }, modifier = sheetInset)
        FocusActions(fullScreen && !reserveControls, voiceAction, ::toggleFullScreen, atStart = physicalLeft)
        val showFloatingPagePill = note.paginated &&
          ((fullScreen && !keepStepperInFullScreen) || (!fullScreen && note.pages.size > 1))
        if (note.paginated) {
          // N2a/D46 · Il nodo resta sempre montato per continuità della regione viva TalkBack,
          // ma non disegna la pillola scura duplicata sopra il titolo su note da 1 pagina fuori schermo intero.
          PageIndicator(
            index = state.index,
            count = note.pages.size,
            showVisual = showFloatingPagePill,
            modifier = Modifier
              .align(if (fullScreen) Alignment.TopCenter else Alignment.TopEnd)
              .padding(end = if (fullScreen) 0.dp else FluidMetrics.GlassSpacing),
          )
        }
        RevertShapeCapsule(
          visible = shapeRevert != null && !readingOnly && selection.isEmpty(),
          modifier = Modifier.fillMaxSize()
            .padding(bottom = with(density) { dock.seen(frozen = eyedropperActive).toDp() } + FluidMetrics.GroupSpacing),
          onRevert = {
            shapeRevert?.let { (pid, raw, straight) ->
              shapeRevert = null
              onEditorInput()
              canvas?.settleInk()
              val current = session.state.value.page
              if (current.id == pid) {
                val idx = current.strokes.indexOfFirst { it.id == straight.id }
                val existing = current.strokes.getOrNull(idx)
                // MEDIUM #8 · Verifica integrità del tratto e preserva `existing.audio` così non resuscita mai ancore scartate.
                if (existing != null &&
                  existing.points == straight.points &&
                  existing.brush == straight.brush &&
                  existing.color == straight.color &&
                  existing.width == straight.width) {
                  val replaced = current.strokes.toMutableList().apply { set(idx, raw.copy(audio = existing.audio)) }
                  session.editFrom(current, current.copy(strokes = replaced))
                }
              }
            }
          },
        )
        val busy = selectionWork.busy || slowSave && state.save == SaveState.SAVING
        // D40: la barra di avanzamento sta sopra il foglio, e lo strato bagnato sopra a tutto.
        LaunchedEffect(busy) { if (busy) canvas?.settleInk() }
        if (busy) {
          val saving = stringResource(if (selectionWork.busy) R.string.qn_working else R.string.qn_saving)
          LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter)
            .semantics { contentDescription = saving })
        }
        val typing = !readingOnly && selection.isEmpty() && tools.selected == EditorTool.TEXT
        val stack = typing && with(density) { availableHeight.toDp() >= 224.dp }
        // Una capsula sola per strumenti, formato, selezione, contagocce e lettura: cambia forma, non si scambia.
        val wheelOrigin = remember { floatArrayOf(Float.NaN) }
        DockCapsule(
          modifier = Modifier.align(Alignment.BottomCenter).onSizeChanged { dock.now = it.height },
          below = {
            if (stack) formattingDock(
              canvas?.editor, formatting, dark && page.paperFollowsTheme,
              { setTools(tools.copy(selected = EditorTool.PEN)) }, undo, redo, state.canUndo, state.canRedo, stacked = true,
                highlight = textHighlight, onHighlight = { finish(); choosingHighlight = page.id }, namespace = namespace)
            else null
          },
          overSheet = {
            wheel?.let { placement ->
              Box(sheetInset) {
                NotebookWheel(
                  placement = placement,
                  // A second release can move the wheel before Compose has
                  // replaced these commands at their old coordinates.
                  onCover = { box, compact -> canvas?.wheelCover(box, compact) },
                  onHover = { canvas?.wheelHover(it) != false || wheel != placement },
                  tools = tools,
                  onTools = ::setTools,
                  dark = dark && page.paperFollowsTheme,
                  canUndo = state.canUndo,
                  canRedo = state.canRedo,
                  onUndo = undo,
                  onRedo = redo,
                  onDismiss = { wheel = null },
                  recents = recentColors,
                  onEyedropper = ::startEyedropper,
                  quickAction = wheelQuickAction,
                  roll = !note.paginated,
                  onQuickAction = { action ->
                    when (action) {
                      WheelQuickAction.RULER -> {
                        eyedropperActive = false
                        canvas?.settleInk()
                        rulerVisible = !rulerVisible
                      }
                      WheelQuickAction.EYEDROPPER -> startEyedropper()
                      WheelQuickAction.LASSO -> setTools(tools.copy(selected = EditorTool.LASSO))
                      WheelQuickAction.TAPE -> setTools(tools.copy(selected = EditorTool.TAPE))
                      WheelQuickAction.ERASER -> setTools(tools.copy(selected = EditorTool.ERASER))
                      WheelQuickAction.KEYBOARD -> {
                        setTools(tools.copy(selected = EditorTool.TEXT))
                        canvas?.editor?.focusForTyping()
                      }
                      WheelQuickAction.INSERT_SPACE -> {
                        finish()
                        focus.clearFocus()
                        if (page.pdf == null) insertSpaceOpen = true
                        else onNotice(R.string.qlottoe_insert_space_unavailable)
                      }
                      WheelQuickAction.NEW_PAGE -> {
                        finish()
                        focus.clearFocus()
                        if (note.paginated) {
                          session.insertPage()
                          canvas.displayPageChange(session, reading)
                        } else {
                          // The new space is below: it is shown, wherever one was.
                          if (session.insertVerticalSpace(state.index, page.height, MORE_PAPER)) canvas?.showBottom(session, reading)
                          else onNotice(R.string.qlottoe_insert_space_unavailable)
                        }
                      }
                    }
                  },
                )
              }
            }
          },
          face = {
            val printed = canvas?.printed?.chosen?.takeIf { it.pageId == page.id }
            when {
              printed != null -> printedDock(printed, ::copyPrinted, everything = { canvas?.printed?.everything() },
                dismiss = { letGo() }, search = ::searchPrinted) {
                if (!readingOnly) PrintedHighlightAction(page, printed, printedHighlight, namespace,
                  highlight = { highlightPrinted(if (it) printedHighlight else null) }, chooseColor = { choosingPrinted = true })
              }
              readingOnly -> tapeReadingDock(canvas?.study)
              group != null -> selectionDock(note, page, selection, canvas?.selectedObjects()?.second,
                { asset, index -> canvas?.bitmap?.invoke(asset, index) }, dark && page.paperFollowsTheme,
                draft = group,
                onChange = { requested, next ->
                  val current = session.state.value
                  if (held.group !== group || current.page !== page || current.document.pages !== note.pages ||
                    canvas?.selectedObjects()?.first != requested || session.editFrom(page, next) == null) {
                    onNotice(R.string.qn_selection_changed)
                  } else {
                    canvas.showSelectionResult(session, reading, page)
                    if (canvas?.selection?.ids == requested) held.select(session.state.value.page, requested)
                  }
                },
                onFailure = onNotice, dismiss = { letGo() }, work = selectionWork,
                onCopy = { cut -> canvas?.copySelection(cut) },
                recents = recentColors,
                onListen = if (note.draft == null && note.recordings.any { it.parts.isNotEmpty() }) ::playLinked else null,
                onShare = if (!info.locked && onShareSelection != null) ({
                  val render = canvas?.captureSelectionBitmap()
                  // M9 · Cancella la selezione solo se la condivisione è stata davvero accettata (non se `busy`).
                  if (render != null && onShareSelection(render)) {
                    letGo()
                  }
                }) else null,
                onTransfer = { requested, target, copy ->
                  val latest = session.state.value
                  if (held.group !== group || latest.page !== page || latest.document.pages !== note.pages ||
                    canvas?.selectedObjects()?.first != requested) onNotice(R.string.qn_selection_changed)
                  else {
                    pauseFollow()
                    selectionWork.transfer(scope, requested, {
                      session.state.value.document.pages === note.pages &&
                        session.transferSelectionAsync(page, it, target, copy)
                    }) { success ->
                      if (success) {
                        val before = note.pages.getOrNull(session.state.value.index)
                        if (before?.id == target) canvas.showSelectionResult(session, reading, before)
                      } else onNotice(R.string.qn_page_transfer_refused)
                    }
                  }
                })
              typing && !stack && !eyedropperActive -> formattingDock(
                canvas?.editor, formatting, dark && page.paperFollowsTheme,
                { setTools(tools.copy(selected = EditorTool.PEN)) }, undo, redo, state.canUndo, state.canRedo,
                highlight = textHighlight, onHighlight = { finish(); choosingHighlight = page.id }, namespace = namespace)
              else -> {
                val tool = toolDock(
                  tools, ::setTools, dark && page.paperFollowsTheme, state.canUndo, state.canRedo, undo, redo,
                  onWheel = {
                    eyedropperActive = false
                    canvas?.eyedropperActive = false
                    canvas?.showWheelFromDock(wheelOrigin[0])
                  }, wheelPosition = { wheelOrigin[0] = it }, study = canvas?.study,
                  onKeyboard = {
                    pauseFollow()
                    canvas?.editor?.focusForTyping()
                  },
                  clearPage = if (tools.selected == EditorTool.ERASER && !selectionWork.busy &&
                    StudyTape.canClear(page, tools.eraseHighlighterOnly, tools.eraseTapeOnly)) {
                    { clearInk = page to tools }
                  } else null,
                  // «Rimuovi tutto il nastro»: the same confirmed, single undoable step as the eraser's.
                  clearTapes = if (tools.selected == EditorTool.TAPE && !selectionWork.busy &&
                    StudyTape.canClear(page, highlighterOnly = false, tapeOnly = true)) {
                    { clearInk = page to tools.copy(eraseHighlighterOnly = false, eraseTapeOnly = true) }
                  } else null,
                  recents = recentColors,
                  leftHanded = leftHanded,
                  rulerVisible = rulerVisible,
                  onToggleRuler = {
                    onEditorInput()
                    eyedropperActive = false
                    canvas?.settleInk()
                    rulerVisible = !rulerVisible
                  },
                  onEyedropper = ::startEyedropper, scroll = toolScroll,
                  // Beside another note the width is known only once it has been measured.
                  favorites = effectiveWidth >= FAVORITES_WIDTH && (editorWidthPx > 0 || !referenceVisible))
                // Gli strumenti restano composti: il pannello da cui si è scelto il contagocce deve potersi richiudere.
                if (eyedropperActive) eyedropperDock { eyedropperActive = false } else tool
              }
            }
          },
        )
      }
    }
  }

  NotebookFindPanel(
    note = note,
    session = session,
    visible = find && foreground,
    close = { find = false },
    pdfReader = cache.pdf,
    visitPdf = { visitPdf(it) },
    readingOnly = readingOnly,
    initialQuery = prefillFindQuery,
    initialPdf = prefillFindPdf,
    initialHeard = prefillFindHeard,
    onSearchAllNotes = onSearchAllNotes?.let { visit -> { term -> visit(term, readingOnly) } },
    drafts = editorDrafts,
    listen = { moment ->
      if (find) {
        find = false
        finish()
        playLinked(moment)
      }
    },
  ) { hit ->
    if (!find) return@NotebookFindPanel
    find = false
    finish()
    val candidate = session.state.value.document.pages.getOrNull(hit.index)
    if (candidate?.id != hit.pageId || candidate.text != hit.source) {
      onNotice(R.string.qn_find_changed)
      return@NotebookFindPanel
    }
    wayBack.jumped(session.state.value, hit.index)
    session.showPage(hit.index)
    // A cell is written from its table: here it is only shown.
    if (!readingOnly && hit.cell == null) setTools(tools.copy(selected = EditorTool.TEXT))
    destination = hit
  }
  if (note.paginated) PageList(state, session, pageList, media, readingOnly = readingOnly, onNotice = onNotice,
    onLeave = { index -> wayBack.jumped(session.state.value, index) },
    onJump = { index -> canvas?.scrollToPage(index) }, isOpen = { pageList }, isReadingOnly = { readingOnly },
    onSend = onSendPages, onShare = onSharePages.takeUnless { info.locked }) {
    pageList = false
  }
  val printedPage = handout.let { id -> if (id == null) page else note.pages.firstOrNull { it.id == id } }?.takeIf { it.pdf != null }
  // The page has gone away under its panel: nothing is open any more, and the keys are for the sheet again.
  LaunchedEffect(readPdf, printedPage == null) { if (readPdf && printedPage == null) readPdf = false }
  if (printedPage != null) PdfPagePanel(note, printedPage, cache.pdf, readPdf && foreground, { readPdf = false }, { visitPdf(it) }, open = { canvas?.onOpenLink?.invoke(it) }, sensitive = info.locked,
    outline = handout != null)
  MissingMediaSheet(
    note = note,
    visible = showMissingMedia && foreground,
    onDismiss = { showMissingMedia = false },
  )
  VoicePanel(
    note = note,
    session = session,
    player = player,
    visible = voices,
    leftAt = { listeningPlaces?.run { version; of(note, it) } },
    onDismiss = voiceEdits::close,
    onRecord = onRecord,
    play = ::play,
    onTranscribe = onTranscribe,
    playLinked = ::playLinked,
    correction = voiceEdits,
    readingOnly = readingOnly,
    onAppendPart = onAppendRecording,
    onMoveRecording = onMoveRecording,
    moveCandidates = moveRecordingCandidates,
    moveFolders = moveRecordingFolders,
    onShareAudio = onShareAudio,
    onShareTranscript = onShareTranscript,
    loadWaveform = loadWaveform,
    queueStatuses = queueStatuses,
    computer = computer,
  )
  JumpToAudio(note, hits, { hits = emptyList() }) { anchor ->
    val current = session.state.value.document
    if (listeningSession === session && current.pages == note.pages &&
      current.recordings == note.recordings && current.draft == null) playLinked(anchor)
  }
  WorkspaceMenu(menu, namespace, { menu = null }) {
    val add = buildList {
      if (!readingOnly) {
        if (onTakePhoto != null) add(NoteCommand(R.string.qlottobx_take_photo, FluidIcons.PhotoCamera) {
          finish()
          focus.clearFocus()
          canvas?.visibleCenter()?.let(onTakePhoto)
        })
        add(NoteCommand(R.string.qn_photo, FluidIcons.Image, ::addPhoto))
        if (onScan != null) {
          add(NoteCommand(R.string.qn6_scan_document, FluidIcons.DocumentScanner) {
            finish()
            focus.clearFocus()
            canvas?.visibleCenter()?.let(onScan)
          })
        }
        add(NoteCommand(R.string.qn6_table_insert, FluidIcons.TableChart) {
          finish()
          focus.clearFocus()
          pauseFollow()
          createTable = true
        })
        if (InkClipboard.entry != null) add(NoteCommand(R.string.qn_paste_ink, FluidIcons.Inbox) { pasteInk(null) })
        add(NoteCommand(R.string.qn_paste_photo, FluidIcons.ContentCopy) {
          if (canvas?.editor?.pastePhoto() != true) onNotice(R.string.qn_paste_photo_hint)
        })
        add(NoteCommand(if (note.paginated) R.string.qlottocc_add_pdf else R.string.qn_add_pdf_note, FluidIcons.PictureAsPdf, ::addPdf))
        if (page.pdf == null) add(NoteCommand(R.string.qlottoe_insert_space, FluidIcons.UnfoldMore) {
          finish()
          focus.clearFocus()
          insertSpaceOpen = true
        })
        if (note.paginated) add(NoteCommand(R.string.qn_add_page, FluidIcons.Add) {
          session.insertPage()
          canvas.displayPageChange(session, reading)
        })
      }
    }
    if (menu == WorkspacePanel.Insert) listOf(add)
    else listOf(
      buildList {
        add(NoteCommand(R.string.qn_find, FluidIcons.Search, ::openSearch))
        // On a narrow phone the bar leaves its place to the title.
        if (narrow && onSwitch != null) add(NoteCommand(R.string.qnav_switch, FluidIcons.SwapHoriz) {
          finish()
          onSwitch()
        })
        add(NoteCommand(R.string.qn6b_outline, FluidIcons.FormatListBulleted) {
          finish()
          focus.clearFocus()
          pauseFollow()
          outlineOpen = true
        })
        if (onSearchAllNotes != null) {
          add(NoteCommand(R.string.qsearch_all_notes, FluidIcons.Search) {
            finish()
            onSearchAllNotes(prefillFindQuery, readingOnly)
          })
        }
        if (referenceOpen && onCloseReference != null) {
          add(NoteCommand(R.string.qlotto6_split_close, FluidIcons.Close) {
            finish()
            onCloseReference()
          })
        } else if (splitAvailable && onOpenReference != null) {
          add(NoteCommand(R.string.qlotto6_split_open, FluidIcons.MenuBook) {
            finish()
            focus.clearFocus()
            onOpenReference()
          })
        }
        if (!wide) {
          add(NoteCommand(R.string.qn_fullscreen, InkSymbols.expand, ::toggleFullScreen))
          if (!readingOnly) add(NoteCommand(R.string.qn_reading, FluidIcons.MenuBook, ::toggleReading))
          if (info.conversion != null) add(NoteCommand(R.string.qn_converted, FluidIcons.Info) { details = true })
        }
        if (page.pdf != null) add(NoteCommand(R.string.qn_pdf_page_action, FluidIcons.PictureAsPdf) {
          focus.clearFocus()
          pauseFollow()
          handout = null
          readPdf = true
        })
        // A page scanned on its side: it is put right with what is written on it.
        if (!readingOnly && note.paginated && page.pdf != null) add(NoteCommand(R.string.qlottoe_page_rotate, FluidIcons.RotateRight) {
          finish()
          focus.clearFocus()
          // At once, before a pen or a key can come between: what was being written has just ended.
          if (session.turnPdfPages(setOf(page.id))) announceSheet(resources.getQuantityString(R.plurals.qlottocd_turned, 1, 1))
          else onNotice(if (session.state.value.page.isTyped) R.string.qlottocd_turn_refused else R.string.qlottocd_turn_failed)
        })
        val editableImages = page.images.filterNot { page.isPaperBackgroundPhoto(it) }
        if (!readingOnly && editableImages.isNotEmpty()) {
          add(NoteCommand(R.string.qn_manage_photos, FluidIcons.PhotoLibrary) {
            finish()
            focus.clearFocus()
            val single = editableImages.singleOrNull()
            image = single?.let { PhotoDraft(page.id, it) }
            pictures = single == null
          })
        }
        if (!readingOnly) {
          add(NoteCommand(
            if (page.isBookmarked) R.string.qlottoe_page_bookmark_remove else R.string.qlottoe_page_bookmark_add,
            if (page.isBookmarked) FluidIcons.Filled.Star else FluidIcons.Star,
          ) {
            val next = !page.isBookmarked
            if (session.setPageBookmark(state.index, next)) {
              onNotice(if (next) R.string.qlottoe_page_bookmarked_notice else R.string.qlottoe_page_bookmark_removed_notice)
            }
          })
          add(NoteCommand(R.string.qn_tags, FluidIcons.Label) {
            onEditorInput()
            focus.clearFocus()
            tagsOpen = true
          })
          add(NoteCommand(if (info.pinned) R.string.qlibrary_unpin else R.string.qlibrary_pin,
            if (info.pinned) FluidIcons.Filled.Star else FluidIcons.Star) {
            session.favorite(!info.pinned)
          })
          if (onToggleLock != null) {
            add(NoteCommand(
              if (info.locked) R.string.qlock_unlock_note else R.string.qlock_lock_note,
              if (info.locked) FluidIcons.LockOpen else FluidIcons.Lock,
            ) {
              finish()
              onToggleLock()
            })
          }
        }
        // Also while reading: they change nothing.
        if (onShowDetails != null) {
          add(NoteCommand(R.string.qlottoe_details_action, FluidIcons.Info) {
            finish()
            focus.clearFocus()
            onShowDetails()
          })
        }
      },
      buildList {
        if (!readingOnly && page.pdf == null) add(NoteCommand(R.string.qn_paper, FluidIcons.GridView) { papers = true })
        if (!readingOnly && page.pdf == null) add(NoteCommand(R.string.qlotto4_paper_template, FluidIcons.Description) { paperTemplates = true })
        if (!readingOnly && page.pdf == null) add(NoteCommand(R.string.qn6b_paper_tint, FluidIcons.Palette) { paperTints = true })
        if (!readingOnly && page.pdf == null && (page.paper != Paper.PLAIN || page.paperTemplate != PaperTemplate.STANDARD)) {
          add(NoteCommand(R.string.qpage_spacing, FluidIcons.DragHandle) { spacings = true })
        }
        if (!readingOnly && note.paginated && note.pages.size > 1 && page.pdf == null) {
          add(NoteCommand(R.string.qlottoe_page_apply_paper_all, FluidIcons.Layers) {
            if (session.applyPaperToAllPages(page.paper, page.paperSpacing, page.paperTint, page.paperTemplate)) {
              onNotice(R.string.qlottoe_page_apply_paper_all_done)
            }
          })
        }
        if (note.paginated) {
          val horizontal = pageScrollMode == PageScrollMode.HORIZONTAL
          add(NoteCommand(
            if (horizontal) R.string.qn6b_scroll_mode_continuous_action else R.string.qn6b_scroll_mode_horizontal_action,
            if (horizontal) FluidIcons.SwapVert else FluidIcons.SwapHoriz,
          ) {
            onPageScrollMode(if (horizontal) PageScrollMode.CONTINUOUS else PageScrollMode.HORIZONTAL)
          })
        }
        add(NoteCommand(if (dark) R.string.qn_light else R.string.qn_dark, FluidIcons.Nightlight) { chosenDark = !dark })
        add(NoteCommand(if (tools.keepZoom) R.string.qlottocm_zoom_free else R.string.qlottocm_zoom_keep, FluidIcons.Crop) {
          setTools(tools.copy(keepZoom = !tools.keepZoom))
        })
        if (!readingOnly) add(NoteCommand(
          if (tools.drawWithFinger) R.string.qn_finger_off else R.string.qn_finger_on, FluidIcons.Fingerprint) {
          setTools(tools.copy(drawWithFinger = !tools.drawWithFinger))
        })
      },
      buildList {
        // H7 / D54 · Una nota bloccata non esce in chiaro (export/stampa/condivisione): prima va rimosso il blocco.
        if (!info.locked) {
          if (onSharePdf != null || onSharePage != null || onSharePageRegion != null) {
            add(NoteCommand(R.string.qn6_share, FluidIcons.Share) {
              finish()
              // The page which is shared is the one which is seen now, also if the voice goes on.
              pauseFollow()
              shareSheet = true
            })
          }
          add(NoteCommand(R.string.qn_save_as, FluidIcons.Save, onExport))
          add(NoteCommand(R.string.qn_print, FluidIcons.Print) {
            finish()
            if (info.conversion == null) onPrint() else confirmPrint = true
          })
        }
      },
      add,
    )
  }
  FluidConfirmationDialog(
    visible = papers, onDismissRequest = { papers = false }, title = stringResource(R.string.qn_paper),
    actions = Paper.entries.map { option -> FluidAlertAction(stringResource(option.label()), { onPaper(option) }) },
  )
  PaperSpacingDialog(spacings, onPick = onSpacing, onDismiss = { spacings = false })
  PaperTemplateSheet(
    visible = paperTemplates && !readingOnly && page.pdf == null,
    current = page.paperTemplate,
    onPick = onPaperTemplate,
    onDismiss = { paperTemplates = false },
  )
  PaperTintSheet(
    visible = paperTints && !readingOnly && page.pdf == null,
    current = page.paperTint,
    dark = dark && page.paperFollowsTheme,
    onPick = onPaperTint,
    onDismiss = { paperTints = false },
  )
  OutlineSheet(
    visible = outlineOpen,
    note = note,
    from = state.index,
    onHandout = { id ->
      outlineOpen = false
      finish()
      focus.clearFocus()
      pauseFollow()
      handout = id
      readPdf = true
    },
    onJump = { item ->
      outlineOpen = false
      finish()
      focus.clearFocus()
      pauseFollow()
      val liveDoc = session.state.value.document
      val targetPage = liveDoc.pages.getOrNull(item.pageIndex)
      if (targetPage != null && targetPage.id == item.pageId) {
        wayBack.jumped(session.state.value, item.pageIndex)
        session.showPage(item.pageIndex)
        canvas?.scrollToPage(item.pageIndex)
        val raw = targetPage.text.value
        // MEDIUM #11 · Controlla anche i confini surrogati UTF-16 dopo eventuali modifiche concorrenti.
        if (item.offset in 0 until item.endOffset && item.endOffset <= raw.length &&
          raw.getOrNull(item.offset)?.isLowSurrogate() != true &&
          raw.getOrNull(item.endOffset)?.isLowSurrogate() != true) {
          destination = targetPage.textMatchAt(item.pageIndex, item.offset, item.endOffset)
        }
      }
    },
    onJumpPage = { idx ->
      outlineOpen = false
      finish()
      focus.clearFocus()
      pauseFollow()
      if (idx in session.state.value.document.pages.indices) {
        wayBack.jumped(session.state.value, idx)
        session.showPage(idx)
        canvas?.scrollToPage(idx)
      }
    },
    onJumpVoice = { anchor ->
      outlineOpen = false
      finish()
      focus.clearFocus()
      playAt(anchor)
    },
    onDismiss = { outlineOpen = false },
  )
  FluidGlassSheet(
    visible = insertSpaceOpen && !readingOnly && page.pdf == null,
    onDismissRequest = { insertSpaceOpen = false },
    paneTitle = stringResource(R.string.qlottoe_insert_space_title),
  ) {
    fun runSpace(delta: Float) {
      insertSpaceOpen = false
      finish()
      val y = canvas?.visibleMidpointSheetY() ?: (page.height * 0.5f)
      if (session.insertVerticalSpace(state.index, y, delta)) {
        onNotice(R.string.qlottoe_insert_space_done)
      } else {
        onNotice(R.string.qlottoe_insert_space_unavailable)
      }
    }
    FluidSheetScaffold(
      title = stringResource(R.string.qlottoe_insert_space_title),
      message = stringResource(R.string.qlottoe_insert_space_subtitle),
      actions = {
        FluidButton(stringResource(R.string.qn_cancel), { insertSpaceOpen = false }, style = FluidButtonStyle.Plain, fillWidth = true)
      },
    ) {
      FluidButton(stringResource(R.string.qlottoe_insert_space_add_small), { runSpace(240f) }, style = FluidButtonStyle.Tinted, fillWidth = true)
      FluidButton(stringResource(R.string.qlottoe_insert_space_add_medium), { runSpace(480f) }, style = FluidButtonStyle.Tinted, fillWidth = true)
      FluidButton(stringResource(R.string.qlottoe_insert_space_add_large), { runSpace(960f) }, style = FluidButtonStyle.Tinted, fillWidth = true)
      FluidButton(stringResource(R.string.qlottoe_insert_space_remove), { runSpace(-240f) }, style = FluidButtonStyle.Plain, fillWidth = true)
    }
  }
  if (tagsOpen) NotebookTags(
    tags = info.tags,
    add = { session.addTag(it) },
    remove = { session.removeTag(it) },
    close = { tagsOpen = false },
    suggestions = allLibraryTags,
  )
  clearInk?.let { (expected, filter) ->
    FluidAlert(onDismissRequest = { clearInk = null }, title = stringResource(filter.clearLabel),
      message = stringResource(R.string.qtools_clear_keep),
      actions = listOf(
        FluidAlertAction(stringResource(R.string.qn_cancel), { clearInk = null }),
        FluidAlertAction(stringResource(R.string.qtools_clear_now), {
          clearInk = null
          finish()
          selectionWork.submit(scope, emptySet(), {
            StudyTape.clear(expected, filter.eraseHighlighterOnly, filter.eraseTapeOnly)
          }) { _, next ->
            if (session.state.value.page !== expected || next == null) onNotice(R.string.qn_selection_changed)
            else if (next !== expected) session.editFrom(expected, next)
          }
        }, FluidAlertAction.Emphasis.Destructive),
      ))
  }
  if (confirmPrint) FluidAlert(onDismissRequest = { confirmPrint = false },
    title = stringResource(R.string.qn_print), message = stringResource(R.string.qn_print_incomplete),
    actions = listOf(
      FluidAlertAction(stringResource(R.string.qn_cancel), { confirmPrint = false }),
      FluidAlertAction(stringResource(R.string.qn_print), { confirmPrint = false; onPrint() }),
    ))
  if (details) info.conversion?.let { notice ->
    SamsungConversionReportSheet(
      visible = true,
      notice = notice,
      hasSource = note.originals.any { it.mime == "application/sdocx" && it.sha256 !in note.missingMedia },
      readingOnly = readingOnly,
      locked = info.locked,
      placeOf = note::placeOfSourcePage,
      onGoToPage = { idx ->
        finish()
        focus.clearFocus()
        pauseFollow()
        // Of the file it comes from: other pages can have been born for its text.
        val place = session.state.value.document.placeOfSourcePage(idx) ?: return@SamsungConversionReportSheet
        wayBack.jumped(session.state.value, place)
        session.showPage(place)
        canvas?.scrollToPage(place)
      },
      onRetryConversion = onRetrySamsungConversion,
      onAttachImage = ::addPhoto,
      onAttachPdf = { onAddPdf(false) },
      onDismiss = { details = false },
    )
  }
  if (pictures) PagePictures(page, { pictures = false }) {
    pictures = false
    image = PhotoDraft(page.id, it)
  }
  image?.takeIf { it.matches(page) }?.let { draft ->
    val selected = draft.image
    val linked = page.text.figures.any { it.imageId == selected.id }
    ImageEditorDialog(
      image = selected,
      draft = draft,
      noteId = info.id,
      media = media,
      following = linked,
      waiting = selected.asset.sha256 in note.missingMedia,
      onDismiss = { if (image === draft) image = null },
      apply = { replacement, pin ->
        if (image === draft) {
          image = null
          if (!draft.matches(session.state.value.page) || !session.reframePicture(page.id, selected, replacement, pin)) {
            onNotice(R.string.qn_photo_changed)
          }
        }
      },
      onDuplicate = { sourceImg ->
        if (image === draft) {
          image = null
          if (!draft.matches(session.state.value.page) || !session.duplicatePicture(page.id, sourceImg)) onNotice(R.string.qn_photo_failed)
        }
      },
    )
  }
  TableCreateSheet(
    visible = createTable && !readingOnly,
    onDismiss = { createTable = false },
    onCreate = { rows, cols, headerRow ->
      val currentDoc = session.state.value.document
      val currentPage = session.state.value.page
      if (currentPage.text.tables.size >= TextTable.MAX_TABLES_PER_PAGE) {
        createTable = false
        onNotice(R.string.qn6_table_limit)
      } else {
        val raw = currentPage.text.value
        val candidate = canvas?.editor?.selectionEnd?.takeIf {
          (canvas?.editor?.hasFocus() == true || tools.selected == EditorTool.TEXT) &&
            it in 0..raw.length && raw.getOrNull(it)?.isLowSurrogate() != true
        }
        val offset = candidate ?: raw.length
        val textEditor = PageTextEditor(currentPage.text)
        textEditor.select(offset, offset)
        val created = textEditor.insertTable(rows, cols, headerRow)
        // M10 · Su nota a pagine fisse verifica che la singola tabella entri fisicamente nella pagina.
        val problem = TextTableRenderer.problem(context, currentPage.copy(text = textEditor.page), listOf(created), currentDoc.paginated)
        if (problem != null) {
          createTable = false
          onNotice(problem)
        } else {
          // M7 · Separa l'inserimento tabella dal gruppo Undo della digitazione precedente.
          session.endTypingGroup()
          val committed = session.editFrom(currentPage, currentPage.copy(text = textEditor.page))
          session.endTypingGroup()
          createTable = false
          if (committed != null) editingTable = currentPage.id to created.id
        }
      }
    },
  )
  // With its line a table can go to another page, also while it is open.
  val activeTableEdit = editingTable?.let { (_, tid) ->
    note.pages.firstNotNullOfOrNull { page -> page.text.tables.firstOrNull { it.id == tid }?.let { page to it } }
  }
  // M5 / MEDIUM-5 · Pulisce `editingTable` e la bozza tabella in memoria se sparisce (Undo/conflitto) o in sola lettura.
  LaunchedEffect(activeTableEdit, readingOnly) {
    val ids = editingTable ?: return@LaunchedEffect
    val place = session.state.value.document.pages.firstOrNull { p -> p.text.tables.any { it.id == ids.second } }?.id
    val kept = place != null
    // A table which was created a moment ago can reach the session before this composition.
    if (kept && !readingOnly) {
      if (place != ids.first) editingTable = place!! to ids.second
      return@LaunchedEffect
    }
    if (!kept) onNotice(R.string.qlottobk_table_gone)
    editingTable = null
    editorDrafts?.clearTable()
  }
  TableEditSheet(
    table = activeTableEdit?.second?.takeUnless { readingOnly },
    onDismiss = { editingTable = null },
    drafts = tableDrafts,
    onSave = { rows, headerRow -> editingTable?.let { ids -> session.writeTable(context, ids, rows, headerRow, activeTableEdit?.second) } },
    onDelete = {
      val ids = editingTable
      if (ids != null) {
        val livePage = session.state.value.document.pages.firstOrNull { p -> p.text.tables.any { it.id == ids.second } }
        if (livePage != null) {
          val textEditor = PageTextEditor(livePage.text)
          if (textEditor.deleteTable(ids.second)) {
            session.endTypingGroup()
            session.editFrom(livePage, livePage.copy(text = textEditor.page))
            session.endTypingGroup()
          }
        }
      }
      editingTable = null
    },
  )
  HighlightColors(
    visible = choosingHighlight == page.id && !readingOnly,
    namespace = namespace,
    current = formatting.style.highlight?.takeUnless { TextAttribute.HIGHLIGHT in formatting.mixed },
    highlighted = formatting.style.highlight != null || TextAttribute.HIGHLIGHT in formatting.mixed,
    dark = dark && page.paperFollowsTheme,
    onDismiss = { choosingHighlight = null },
  ) { color ->
    val chosen = choosingHighlight
    choosingHighlight = null
    if (color != null) onTextHighlight(color)
    if (canvas?.page?.id == chosen && session.state.value.page.id == chosen) canvas?.editor?.setHighlight(color)
  }
  LaunchedEffect(page.id) { choosingHighlight = null }
  val printed = canvas?.printed?.chosen?.takeIf { it.pageId == page.id && !readingOnly }
  LaunchedEffect(printed == null) { if (printed == null) choosingPrinted = false }
  HighlightColors(
    visible = choosingPrinted && printed != null,
    namespace = namespace,
    current = printedHighlight,
    highlighted = printed != null && remember(page, printed) {
      val lines = printed.words.linesOn(page, printed.range)
      PrintedHighlight.clear(page, lines) !== page
    },
    dark = false,
    onDismiss = { choosingPrinted = false },
    colors = PRINTED_HIGHLIGHTS,
  ) { color ->
    choosingPrinted = false
    if (color != null) onPrintedHighlight(color)
    highlightPrinted(color)
  }
  if (placingPdf) {
    fun place(here: Boolean) { placingPdf = false; onAddPdf(here) }
    FluidAlert(
      onDismissRequest = { placingPdf = false },
      title = stringResource(R.string.qlottocc_pdf_where),
      message = stringResource(R.string.qlottocc_pdf_where_detail, state.index + 1),
      actions = listOf(
        FluidAlertAction(stringResource(R.string.qlottocc_pdf_here), emphasis = FluidAlertAction.Emphasis.Preferred, onClick = { place(true) }),
        FluidAlertAction(stringResource(R.string.qlottocc_pdf_new), onClick = { place(false) }),
        FluidAlertAction(stringResource(R.string.qn_cancel), onClick = { placingPdf = false }),
      ),
    )
  }
  missingPdfDrawPage?.let { pendingPageId ->
    FluidAlert(
      onDismissRequest = { missingPdfDrawPage = null },
      title = stringResource(R.string.qlottob_missing_pdf_draw_title),
      message = stringResource(R.string.qlottob_missing_pdf_draw_message),
      actions = listOf(
        FluidAlertAction(stringResource(R.string.qn_cancel), { missingPdfDrawPage = null }),
        FluidAlertAction(
          stringResource(R.string.qlottob_missing_pdf_draw_continue),
          {
            canvas?.acknowledgeMissingPdfDraw(pendingPageId)
            missingPdfDrawPage = null
          },
          FluidAlertAction.Emphasis.Preferred,
        ),
      ),
    )
  }
  FluidConfirmationDialog(
    visible = shareSheet && !info.locked,
    onDismissRequest = { shareSheet = false },
    title = stringResource(R.string.qn6_share_title),
    actions = buildList {
      if (onSharePdf != null) {
        add(FluidAlertAction(stringResource(R.string.qn6_share_pdf), onClick = {
          shareSheet = false
          onSharePdf()
        }))
      }
      if (onSharePage != null || onSharePageRegion != null) {
        // The name says what is sent: of a sheet which is too long for an image, only what is seen now.
        val part = !note.paginated && (page.isTallerThanAnImage || canvas?.isTallerThanAnImage == true) && onSharePageRegion != null
        add(FluidAlertAction(stringResource(if (part) R.string.qlottocm_share_seen else R.string.qn6_share_page), onClick = {
          shareSheet = false
          val seen = if (part) canvas?.visibleArea() else null
          if (seen != null) onSharePageRegion?.invoke(seen)
          else if (onSharePage != null) onSharePage()
          else onSharePageRegion?.invoke(android.graphics.RectF(0f, 0f, page.width, page.height))
        }))
      }
    },
  )
}

/**
 * Un tasto che si offre per qualche secondo sopra il foglio compare e si ritira per lente: il contenitore c'è sempre e
 * occupa tutto il foglio, così il vetro che se ne va resta dov'era. I tocchi altrove passano alla pagina.
 */
@Composable
internal fun RevertShapeCapsule(visible: Boolean, onRevert: () -> Unit, modifier: Modifier = Modifier) {
  val glass = rememberFluidGlassNamespace()
  FluidGlassContainer(modifier) {
    if (visible) Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
      FluidGlassButton(
        text = stringResource(R.string.qn6b_revert_shape),
        onClick = onRevert,
        modifier = Modifier.fluidGlassId("revert", glass),
        leading = { FluidIcon(FluidIcons.Undo, contentDescription = null) },
      )
    }
  }
}

@Composable
internal fun PasteOfferCapsule(at: ScreenPoint?, onPaste: () -> Unit, modifier: Modifier = Modifier) {
  // N1, L10 · Sopra il punto in cui il lazo si è fermato (sotto se in cima non c'è posto), dentro i bordi, in misure
  // dell'engine e con coordinate fisiche perché `at` arriva da MotionEvent (sempre dal bordo sinistro, anche in RTL).
  val glass = rememberFluidGlassNamespace()
  val gap = FluidMetrics.ScreenEdgeMargin
  val margin = FluidMetrics.CapsuleSideMargin
  FluidGlassContainer(modifier) {
    if (at != null) Layout(
      content = {
        FluidGlassIconButton(onPaste, Modifier.fluidGlassId("paste", glass)) {
          FluidIcon(FluidIcons.Inbox, stringResource(R.string.qn_paste_ink))
        }
      },
      modifier = Modifier.fillMaxSize(),
    ) { measurables, constraints ->
      val button = measurables.single().measure(constraints.copy(minWidth = 0, minHeight = 0))
      val maxW = constraints.maxWidth
      val maxH = constraints.maxHeight
      val gapPx = gap.roundToPx()
      val marginPx = minOf(margin.roundToPx(), ((maxW - button.width) / 2).coerceAtLeast(0))
      val x = (at.x.roundToInt() - button.width / 2)
        .coerceIn(marginPx, (maxW - button.width - marginPx).coerceAtLeast(marginPx))
      val above = at.y.roundToInt() - button.height - gapPx
      val below = at.y.roundToInt() + gapPx
      val maxY = (maxH - button.height).coerceAtLeast(0)
      val y = (if (above >= 0) above else below).coerceIn(0, maxY)
      layout(maxW, maxH) { button.place(x, y) }
    }
  }
}

private fun Paper.label() = when (this) {
  Paper.PLAIN -> R.string.qn_plain
  Paper.RULED -> R.string.qn_ruled
  Paper.GRID -> R.string.qn_grid
  Paper.DOTS -> R.string.qn_dots
}

@Composable
private fun EditorPlaybackBarHost(
  player: NotebookPlayer,
  follow: Boolean,
  onToggleFollow: () -> Unit,
  onAddBookmark: ((String, Long) -> Unit)? = null,
  bookmarks: List<Bookmark> = emptyList(),
  onJumpBookmark: ((AudioAnchor) -> Unit)? = null,
  compact: Boolean = false,
) {
  val playback by player.state.collectAsStateWithLifecycle()
  val context = LocalContext.current
  val habit = remember(context) { ListeningLead(context) }
  var pass by remember(habit) { mutableStateOf(habit.passSilences) }
  SideEffect { player.passSilences = pass }
  var options by remember { mutableStateOf(false) }
  // Closed with the voice: the next one does not open it again.
  if (playback.partId == null) SideEffect { options = false }
  if (playback.partId != null) {
    PlaybackBar(player, playback, follow, onToggleFollow, onAddBookmark, bookmarks, onJumpBookmark, compact, onOptions = { options = true })
  }
  ListeningOptions(options && playback.partId != null, playback,
    passSilences = pass, onPassSilences = { pass = it; habit.passSilences = it }, onRest = player::restAfter, onDismiss = { options = false })
}

@Composable
private fun PageStepper(
  index: Int,
  count: Int,
  bookmarked: Boolean = false,
  open: () -> Unit,
  back: Int? = null,
  onIndex: (Int) -> Unit,
) {
  val glass = rememberFluidGlassNamespace()
  BoxWithConstraints(Modifier.fillMaxWidth()) {
    val words = maxWidth >= STEPPER_WITH_WORDS * LocalDensity.current.fontScale.coerceAtLeast(1f)
    // Always here: a button which goes away is still in its place while it leaves.
    FluidGlassContainer(Modifier.fillMaxWidth()) {
      Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        FluidBarAction(FluidIcons.ChevronLeft, stringResource(R.string.qn_prev), { onIndex(index - 1) },
          Modifier.fluidGlassId("prev", glass), enabled = index > 0)
        val pageListLabel = stringResource(R.string.qn_page_list)
        Row(
          modifier = Modifier
            .weight(1f, fill = false)
            .defaultMinSize(minWidth = FluidMetrics.TouchTarget, minHeight = FluidMetrics.TouchTarget)
            .semantics { onClick(label = pageListLabel, action = null) }
            .fluidPressable(onClick = open, role = Role.Button, focusShape = FluidCapsuleShape)
            .padding(horizontal = FluidMetrics.GlassSpacing),
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
          if (bookmarked) {
            androidx.compose.material3.Icon(
              imageVector = FluidIcons.Filled.Star,
              contentDescription = stringResource(R.string.qlottoe_page_bookmark_badge),
              tint = MaterialTheme.colorScheme.primary,
              modifier = Modifier.size(16.dp),
            )
          }
          Text(stringResource(R.string.qn_page, index + 1, count), style = MaterialTheme.typography.labelLarge)
        }
        FluidBarAction(FluidIcons.ChevronRight, stringResource(R.string.qn_next), { onIndex(index + 1) },
          Modifier.fluidGlassId("next", glass), enabled = index + 1 < count)
        // Lotto DA · Born from the arrow beside it.
        if (back != null) {
          Spacer(Modifier.width(FluidMetrics.GlassSpacing))
          if (words) FluidGlassButton(
            text = stringResource(R.string.qlottoda_back, back + 1), onClick = { onIndex(back) },
            modifier = Modifier.testTag("qpage:back").fluidGlassId("back", glass),
            size = FluidGlassSize.Compact, leading = { FluidIcon(FluidIcons.Undo, contentDescription = null) }, maxLines = 1,
          ) else FluidBarAction(FluidIcons.Undo, stringResource(R.string.qlottoda_back_page, back + 1), { onIndex(back) }, Modifier.testTag("qpage:back").fluidGlassId("back", glass))
        }
      }
    }
  }
}

/** Below this, the page before a long jump is only an arrow. */
private val STEPPER_WITH_WORDS = 440.dp
