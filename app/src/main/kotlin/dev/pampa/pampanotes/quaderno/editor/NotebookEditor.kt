package dev.pampa.pampanotes.quaderno.editor

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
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
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.editing.*
import dev.pampa.pampanotes.core.quaderno.ink.StudyTape
import dev.pampa.pampanotes.core.quaderno.input.ScreenPoint
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.input.WheelPlacement
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.search.SearchFieldKind
import dev.pampa.pampanotes.core.quaderno.search.SearchText
import dev.pampa.pampanotes.core.quaderno.text.PageTextEditor
import dev.pampa.pampanotes.core.quaderno.text.TextFormatting
import dev.pampa.pampanotes.core.quaderno.voice.TranscriptExportFormat
import dev.pampa.pampanotes.quaderno.InkClipboard
import dev.pampa.pampanotes.quaderno.PageScrollMode
import dev.pampa.pampanotes.quaderno.ReadingPositions
import dev.pampa.pampanotes.quaderno.SearchJump
import dev.pampa.pampanotes.quaderno.WheelQuickAction
import dev.pampa.pampanotes.quaderno.conversionMessage
import dev.pampa.pampanotes.quaderno.aria.AriaFocus
import dev.pampa.pampanotes.quaderno.diagnostics.QuadernoMetrics
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.media.IncomingPhoto
import dev.pampa.pampanotes.quaderno.playback.NotebookPlayer
import dev.pampa.pampanotes.quaderno.playback.ListeningLead
import dev.pampa.pampanotes.quaderno.recordingTime
import dev.pampa.pampanotes.quaderno.text.NotebookTextView
import dev.pampa.pampanotes.quaderno.text.TextTableRenderer
import dev.pampa.pampanotes.quaderno.text.openExternalLink
import dev.pampa.pampanotes.core.quaderno.timeline.ListeningIndex
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import dev.pampa.pampanotes.quaderno.tools.*

@Composable
internal fun NotebookEditor(
  session: NotebookSession,
  reading: ReadingPositions,
  media: NotebookMedia,
  player: NotebookPlayer,
  voiceEdits: VoiceEditing,
  onRecord: () -> Unit,
  onRecover: () -> Unit,
  onKeepLocal: () -> Unit,
  onResolveConflict: (() -> Unit)? = null,
  onBack: () -> Unit,
  onPaper: (Paper) -> Unit,
  onEditorInput: () -> Unit,
  onAddPdf: () -> Unit,
  onImage: (SheetPoint) -> Unit,
  onIncomingPhoto: (String, SheetPoint, IncomingPhoto) -> Boolean,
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
  /** N5 · Salto pendente dalla ricerca globale verso una pagina e una parola specifica (con Trova precompilato). */
  searchJump: SearchJump? = null,
  onConsumeSearchJump: () -> Unit = {},
  /** N5 · «Cerca in tutte le note» dal menu dell'editor o da Trova. */
  onSearchAllNotes: ((String) -> Unit)? = null,
  /** D54 · Blocca o sblocca la nota aperta con impronta o PIN. */
  onToggleLock: (() -> Unit)? = null,
  /** H11 · Segnala una copia di tratti/foto negli appunti interni così da svuotarli allo sfondo/chiusura se bloccata. */
  onCopiedInk: () -> Unit = {},
  /** N6 · Fotocamera e scanner documenti (`engine-scan`) al punto visibile della pagina. */
  onScan: ((SheetPoint) -> Unit)? = null,
  /** N6 · Condivisione verso altre app (PDF della nota, pagina PNG o selezione PNG, sempre in chiaro). */
  onSharePdf: (() -> Unit)? = null,
  onSharePage: (() -> Unit)? = null,
  onSharePageRegion: ((Float, Float) -> Unit)? = null,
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
  /** Q7 · Aggiunge una nuova parte a una registrazione vocale esistente della nota aperta. */
  onAppendRecording: ((String) -> Unit)? = null,
  /** Q7 · Sposta una registrazione vocale completa verso un'altra nota compatibile. */
  onMoveRecording: ((String, String) -> Unit)? = null,
  moveRecordingCandidates: List<NoteInfo> = emptyList(),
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
  loadWaveform: (suspend (RecordingPart) -> List<Float>)? = null,
  loadQueueStatuses: (suspend (NotebookDocument) -> Map<String, LocalQueueBadge>)? = null,
  queueVersion: Long = 0L,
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
  // M7 · Osserva alla radice solo l'attivazione/chiusura della riproduzione (`Boolean` distinto): i tick da 150 ms
  // aggiornano la sola `EditorPlaybackBarHost` e `canvas.listening.follow(...)` senza ricomporre l'intero editor.
  val listening by remember(player) {
    player.state.map { it.partId != null && !it.failed }.distinctUntilChanged()
  }.collectAsStateWithLifecycle(initialValue = false)
  var voices by voiceEdits::visible
  var follow by rememberSaveable { mutableStateOf(false) }
  var hits by remember { mutableStateOf(emptyList<AudioAnchor>()) }
  // D12 / Lotto E · Indice riascolto attivo non solo durante la riproduzione, ma anche a player fermo appena la nota
  // contiene ancore audio (disattivato durante una registrazione in corso).
  val hasAudioAnchors = remember(note.pages, note.recordings, note.draft) {
    note.draft == null && note.recordings.any { it.parts.isNotEmpty() } &&
      note.pages.any { it.text.anchors.isNotEmpty() || it.strokes.any { s -> s.audio != null } }
  }
  val isListeningNow by rememberUpdatedState(listening)
  val timeline by produceState<ListeningIndex?>(null, note.pages, note.recordings, hasAudioAnchors) {
    if (!hasAudioAnchors) {
      value = null
      return@produceState
    }
    if (!isListeningNow && value != null) kotlinx.coroutines.delay(150L)
    value = withContext(Dispatchers.Default) { ListeningIndex(note) }
  }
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
  val gutter = if (wide) minOf(56.dp, effectiveWidth * .037f) else 0.dp
  val systemDark = isSystemInDarkTheme()
  var dark by rememberSaveable(info.id, initialDark) { mutableStateOf(initialDark ?: systemDark) }
  val context = LocalContext.current
  val resources = LocalResources.current
  val paster = remember(context) { InkPaster(context.cacheDir) }
  val listeningLead = remember(context) { ListeningLead(context) }
  val settings = remember(context) { ToolPreferences(context) }
  val initialRecentColors = remember(settings) { settings.recentColors().map { androidx.compose.ui.graphics.Color(it) } }
  val recentColors = rememberFluidRecentColors(
    initial = initialRecentColors,
    capacity = ToolPreferences.MAX_RECENT_COLORS,
    onChange = { list -> settings.saveRecentColors(list.map { it.toArgb() }) },
  )
  val initialTools = remember(info.id, defaultDrawWithFinger) { settings.load(defaultDrawWithFinger) }
  var tools by rememberSaveable(info.id, stateSaver = notebookToolsSaver) { mutableStateOf(initialTools) }
  var lastSavedTools by remember(info.id) { mutableStateOf(initialTools) }
  // M8-a · Salva solo quando cambia davvero rispetto all'ultimo salvataggio: l'uscita animata non sovrascrive mai le Impostazioni.
  LaunchedEffect(info.id, tools) {
    if (tools != lastSavedTools) {
      settings.save(tools)
      lastSavedTools = tools
    }
  }
  val latestTools by rememberUpdatedState(tools)
  val latestSavedTools by rememberUpdatedState(lastSavedTools)
  DisposableEffect(settings) {
    onDispose { if (latestTools != latestSavedTools) settings.save(latestTools) }
  }
  val lastView = remember(info.id, page.id) { reading.view(info.id, page.id) }
  val savedSelection = key(info.id, page.id) { rememberSaveable { intArrayOf(-1, -1) } }
  var overflow by remember(page.id) { mutableStateOf<Int?>(null) }
  var canvas by remember { mutableStateOf<NotebookSheet?>(null) }
  var wheel by remember { mutableStateOf<WheelPlacement?>(null) }
  var selection by remember { mutableStateOf(emptySet<String>()) }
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
  var formatting by remember { mutableStateOf(TextFormatting(TextStyle())) }
  val namespace = rememberFluidGlassNamespace()
  var menu by remember(page.id) { mutableStateOf<WorkspacePanel?>(null) }
  var fullScreen by rememberSaveable(info.id) { mutableStateOf(false) }
  var readingOnly by rememberSaveable(info.id) { mutableStateOf(false) }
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
  FullScreenBars(fullScreen)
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
  var readPdf by rememberSaveable { mutableStateOf(false) }
  var pdfDestination by remember { mutableStateOf<PdfJump?>(null) }
  var destination by remember { mutableStateOf<TextMatch?>(null) }
  var prefillFindQuery by remember(info.id) { mutableStateOf(editorDrafts?.prefillFindQuery.orEmpty()) }
  var prefillFindPdf by remember(info.id) { mutableStateOf(editorDrafts?.prefillFindPdf) }
  LaunchedEffect(info.id, prefillFindQuery, prefillFindPdf) {
    editorDrafts?.prefillFindQuery = prefillFindQuery
    editorDrafts?.prefillFindPdf = prefillFindPdf
  }
  var searchBannerQuery by remember(info.id) { mutableStateOf<String?>(null) }
  var details by remember { mutableStateOf(false) }
  var confirmPrint by remember { mutableStateOf(false) }
  var createTable by remember(info.id) { mutableStateOf(false) }
  var editingTable by remember(info.id) { mutableStateOf<Pair<String, String>?>(null) }
  // Q9c (`SYNC.md:9`) · Avviso esplicito prima del primo tratto su pagina con sfondo PDF mancante.
  var missingPdfDrawPage by remember(info.id) { mutableStateOf<String?>(null) }
  var shareSheet by remember(info.id) { mutableStateOf(false) }
  var clearInk by remember(page.id) { mutableStateOf<Pair<NotePage, NotebookTools>?>(null) }
  var image by remember(info.id) { mutableStateOf<Pair<String, PageImage>?>(null) }
  LaunchedEffect(page.id) { if (image != null && image?.first != page.id) image = null }
  var pictures by remember(page.id) { mutableStateOf(false) }
  var loadError by remember(page.id, page.pdf, note.missingMedia) { mutableStateOf(false) }
  var dockHeight by remember { mutableIntStateOf(0) }
  var returnToText by rememberSaveable { mutableStateOf(false) }
  var foreground by remember { mutableStateOf(false) }
  LaunchedEffect(info.id, canvas) {
    if (canvas != null) {
      withFrameNanos { }
      QuadernoMetrics.completeOpen(info.id)
    }
  }
  LifecycleStartEffect(cache) {
    cache.resume()
    foreground = true
    canvas?.invalidate()
    onStopOrDispose {
      foreground = false
      cache.pause()
    }
  }

  fun finish() {
    // D40: un pannello, un menu o una pagina stanno per comparire sopra il foglio.
    canvas?.settleInk()
    canvas?.editor?.finishEditing()
    wheel = null
    eyedropperActive = false
    canvas?.clearSelection()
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
    canvas?.clearSelection()
    eyedropperActive = true
  }

  fun setTools(next: NotebookTools) {
    if (tools.selected != next.selected) {
      finish()
      focus.clearFocus()
      // AndroidView receives the tool on the next frame. Stop delayed edits at the tap itself.
      if (tools.selected == EditorTool.TEXT) canvas?.editor?.invalidatePageInput()
    }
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
    fullScreen = !fullScreen
  }

  fun openSearch() {
    finish()
    focus.clearFocus()
    follow = false
    find = true
  }

  fun visitPdf(target: PdfJump) {
    if (!find && !readPdf) return
    find = false
    readPdf = false
    finish()
    focus.clearFocus()
    follow = false
    if (!target.page.matches(session.state.value.document)) {
      onNotice(R.string.qn_pdf_changed)
      return
    }
    if (!readingOnly && tools.selected == EditorTool.TEXT) setTools(tools.copy(selected = EditorTool.PEN))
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
    val point = at ?: sheet.visibleCenter()
    scope.launch {
      when (val outcome = paster.paste(entry, session, targetId, point)) {
        InkPaster.Outcome.Empty -> onNotice(R.string.qn_paste_ink_empty)
        InkPaster.Outcome.Waiting -> onNotice(R.string.qn_paste_ink_waiting)
        InkPaster.Outcome.TooLarge -> onNotice(R.string.qn_paste_ink_failed)
        InkPaster.Outcome.Limit -> onNotice(R.string.qn_paste_ink_limit)
        InkPaster.Outcome.Refused -> onNotice(R.string.qn_paste_ink_error)
        is InkPaster.Outcome.Pasted -> {
          if (outcome.ids.isNotEmpty()) canvas?.selectWhenShown(outcome.ids)
          if (outcome.missingPhotos > 0) {
            val plural = if (outcome.ids.isEmpty()) R.plurals.qn_paste_ink_photos_lost
              else R.plurals.qn_paste_ink_partial
            onNoticeText(resources.getQuantityString(plural, outcome.missingPhotos, outcome.missingPhotos))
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

  fun playAt(anchor: AudioAnchor, startMs: Long) {
    val latest = session.state.value.document
    val part = latest.recordings.firstNotNullOfOrNull { voice -> voice.parts.find { it.id == anchor.partId } }
    val issue = if (part == null) R.string.qn_media_waiting else part.playbackIssue(latest)
    if (issue != null) {
      onNotice(issue)
      return
    }
    if (!readingOnly && tools.selected == EditorTool.TEXT) setTools(tools.copy(selected = EditorTool.PEN))
    player.play(latest, anchor.partId, startMs)
  }

  fun play(anchor: AudioAnchor) = playAt(anchor, anchor.startMs)
  fun playLinked(anchor: AudioAnchor) = playAt(anchor, listeningLead.startMs(anchor))

  // M7 / HIGH-3 · Aggiornamento imperativo dell'evidenziazione «Segui sul foglio» senza ricomporre `NotebookEditor` ogni 150 ms,
  // sospeso automaticamente quando la UI va in background (`repeatOnLifecycle(STARTED)`).
  val lifecycleOwner = LocalLifecycleOwner.current
  LaunchedEffect(player, session, timeline, follow, accent, canvas, lifecycleOwner) {
    val activeTimeline = timeline
    if (!follow || activeTimeline == null) {
      canvas?.listening?.follow(null, accent)
      return@LaunchedEffect
    }
    lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
      player.state.collect { p ->
        val active = p.partId != null && !p.failed
        val currentMoment = if (active) p.partId?.let { activeTimeline.at(it, p.positionMs) } else null
        val target = currentMoment?.pageId
        if (target != null && target != session.state.value.page.id) {
          finish()
          val idx = session.state.value.document.pages.indexOfFirst { it.id == target }
          if (idx >= 0) session.showPage(idx)
        }
        canvas?.listening?.follow(currentMoment, accent)
      }
    }
  }
  LaunchedEffect(listening) { if (!listening) follow = false }
  // N5 · Applica il salto da ricerca globale: apre la pagina trovata, evidenzia la parola e precompila Trova.
  LaunchedEffect(searchJump, info.id) {
    val jump = searchJump ?: return@LaunchedEffect
    if (jump.noteId != info.id) return@LaunchedEffect
    onConsumeSearchJump()
    val q = jump.query.trim()
    if (q.isNotEmpty()) {
      prefillFindQuery = q
      prefillFindPdf = if (jump.field == SearchFieldKind.PDF) true else if (jump.field == SearchFieldKind.TEXT) false else null
      searchBannerQuery = q
    }
    val currentDoc = session.state.value.document
    val targetIdx = jump.pageId?.let { pid -> currentDoc.pages.indexOfFirst { it.id == pid }.takeIf { it >= 0 } }
      ?: jump.pageIndex?.takeIf { it in currentDoc.pages.indices }
    if (targetIdx != null) {
      session.showPage(targetIdx)
      canvas?.scrollToPage(targetIdx)
    }
    when (jump.field) {
      SearchFieldKind.TEXT -> {
        val idx = targetIdx ?: session.state.value.index
        val targetPage = currentDoc.pages.getOrNull(idx)
        // M3 · Gli offset da ricerca in una tabella puntano al testo appiattito della tabella, non a `page.text.value`.
        val directHit = if (targetPage != null && jump.matchStart != null && jump.matchEnd != null) {
          val rawText = targetPage.text.value
          val s = jump.matchStart
          val e = jump.matchEnd
          val safeRange = s in 0 until e && e <= rawText.length &&
            rawText.getOrNull(s)?.isLowSurrogate() != true &&
            rawText.getOrNull(e)?.isLowSurrogate() != true
          if (safeRange) {
            val sliceNorm = SearchText.normalizeQuery(rawText.substring(s, e))
            val queryWords = SearchText.queryWords(SearchText.normalizeQuery(q))
            if (queryWords.isEmpty() || queryWords.any { it in sliceNorm }) {
              targetPage.textMatchAt(idx, s, e)
            } else null
          } else null
        } else null
        val hit = directHit
          ?: currentDoc.findTyped(q).matches.firstOrNull { targetIdx == null || it.index == targetIdx }
          ?: SearchText.queryWords(SearchText.normalizeQuery(q)).firstNotNullOfOrNull { word ->
            currentDoc.findTyped(word).matches.firstOrNull { targetIdx == null || it.index == targetIdx }
          }
          ?: targetPage?.let { p ->
            val words = SearchText.queryWords(SearchText.normalizeQuery(q))
            val matchingTable = p.text.tables.firstOrNull { tbl ->
              val flat = SearchText.normalizeQuery(tbl.rows.flatten().joinToString(" "))
              words.isNotEmpty() && words.all { it in flat }
            }
            matchingTable?.let { p.textMatchAt(idx, it.offset, it.offset + 1) }
          }
        if (hit != null) {
          if (!readingOnly) setTools(tools.copy(selected = EditorTool.TEXT))
          destination = hit
        }
      }
      SearchFieldKind.PDF -> {
        if (q.isNotEmpty()) {
          // M9 · Cerca prima sulla sola pagina di destinazione (senza scansionare l'intero PDF), con ripiego per parole.
          val hit = if (targetIdx != null) {
            runCatching { cache.pdf.findOnPage(currentDoc, targetIdx, q) }.getOrNull()?.matches?.firstOrNull()
              ?: SearchText.queryWords(SearchText.normalizeQuery(q)).firstNotNullOfOrNull { word ->
                runCatching { cache.pdf.findOnPage(currentDoc, targetIdx, word) }.getOrNull()?.matches?.firstOrNull()
              }
          } else {
            runCatching { cache.pdf.find(currentDoc, q) }.getOrNull()?.matches?.firstOrNull()
          }
          if (hit != null) {
            if (!readingOnly && tools.selected == EditorTool.TEXT) setTools(tools.copy(selected = EditorTool.PEN))
            session.showPage(hit.page.index)
            pdfDestination = PdfJump(hit.page, hit.bounds)
          }
        }
      }
      SearchFieldKind.BOOKMARK -> {
        // L5 · Riproduce il segnalibro trovato se l'audio è disponibile; altrimenti apre il pannello voce sulla registrazione.
        val targetRec = jump.recordingId?.let { rid -> currentDoc.recordings.firstOrNull { it.id == rid } }
        val mark = jump.timeMs?.let { ms -> targetRec?.bookmarks?.firstOrNull { it.audio.startMs == ms } }
        val part = mark?.let { m -> targetRec?.parts?.firstOrNull { it.id == m.audio.partId } }
        if (mark != null && part != null && part.playbackIssue(currentDoc) == null) {
          play(mark.audio)
        } else {
          voiceEdits.expandedTranscriptId = jump.recordingId
          voices = true
        }
      }
      SearchFieldKind.TRANSCRIPT -> {
        voiceEdits.expandedTranscriptId = jump.recordingId
        voices = true
      }
      else -> Unit
    }
  }
  LaunchedEffect(destination, page.id, canvas) {
    val target = destination ?: return@LaunchedEffect
    val current = canvas ?: return@LaunchedEffect
    if (target.pageId == page.id && target.source == page.text) {
      withFrameNanos { }
      if (current.page.id == target.pageId && current.editor.pageText == target.source) {
        if (readingOnly || tools.selected != EditorTool.TEXT) current.readingMark.visit(target, accent)
        else {
          current.editor.focusForTyping(false)
          // M3 · Se il salto punta al `\n` ancora di una tabella, collassa il cursore così il primo tasto non elimina la tabella.
          val isTableAnchor = target.end == target.start + 1 &&
            current.page.text.tables.any { it.offset == target.start }
          if (isTableAnchor) current.editor.setSelection(target.start, target.start)
          else current.editor.setSelection(target.start, target.end)
        }
      }
      destination = null
    }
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
    if (!selectionWork.cancel()) {
      finish()
      val before = session.state.value
      session.undo()
      if (session.state.value !== before) announceSheet(resources.getString(R.string.qlotto5_a11y_undone))
    }
  }
  val redo: () -> Unit = {
    if (!selectionWork.cancel()) {
      finish()
      val before = session.state.value
      session.redo()
      if (session.state.value !== before) announceSheet(resources.getString(R.string.qlotto5_a11y_redone))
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
    else if (selection.isNotEmpty()) canvas?.clearSelection()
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
  LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
    eyedropperActive = false
    canvas?.editor?.finishEditing()
    reading.save(info.id, session.state.value.page.id)
    player.pause()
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
        createTable || editingTable != null || shareSheet) {
        return@onPreviewKeyEvent false
      }
      if (event.action == android.view.KeyEvent.ACTION_DOWN && !event.isAltPressed &&
        !event.isCtrlPressed && !event.isMetaPressed) {
        when (event.keyCode) {
          android.view.KeyEvent.KEYCODE_F11 -> {
            if (event.repeatCount == 0) toggleFullScreen()
            return@onPreviewKeyEvent true
          }
          android.view.KeyEvent.KEYCODE_ESCAPE -> if (eyedropperActive || rulerVisible || fullScreen || readingOnly || wheel != null || selection.isNotEmpty()) {
            if (event.repeatCount == 0) back()
            return@onPreviewKeyEvent true
          }
        }
      }
      if (event.action == android.view.KeyEvent.ACTION_DOWN && !event.isAltPressed &&
        (event.isCtrlPressed || event.isMetaPressed)) {
        when (event.keyCode) {
          android.view.KeyEvent.KEYCODE_F -> if (event.repeatCount == 0) openSearch()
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
    if (!fullScreen) NoteHeader(info, namespace, wide, readingOnly, back,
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
      switch = onSwitch?.let { open -> { finish(); open() } })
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
            FluidButton(stringResource(R.string.qn_retry), session::retry)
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
            searchBannerQuery = null
            prefillFindQuery = ""
            prefillFindPdf = null
          },
        )
      }
    }
    val allBookmarks = remember(note.recordings) { note.recordings.flatMap { it.bookmarks } }
    EditorPlaybackBarHost(
      player = player,
      follow = follow,
      onToggleFollow = { follow = !follow },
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
      onJumpBookmark = { anchor -> playAt(anchor, anchor.startMs) },
    )
    if (note.paginated) {
      PageStepper(
        index = state.index,
        count = note.pages.size,
        bookmarked = page.isBookmarked,
        open = { finish(); follow = false; pageList = true },
      ) {
        finish()
        follow = false
        session.showPage(it)
        canvas?.scrollToPage(it)
      }
    }
    if (!readingOnly) overflow?.let { at ->
      if (at == 0 && page.height >= pageSize(PageFormat.A4, PageOrientation.PORTRAIT, shortSide = page.width).height) {
        Text(stringResource(R.string.qn_figure_too_tall), style = MaterialTheme.typography.bodySmall,
          color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = FluidScreenDefaults.HorizontalPadding))
      } else FluidButton(stringResource(R.string.qn_continue_page), {
        finish()
        session.continueText(at)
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
    if (reserveControls) FocusActions(
      voiceAction,
      ::toggleFullScreen,
      Modifier.align(if (physicalLeft) Alignment.Start else Alignment.End),
    )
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
        val bottom = if (readingOnly) 0.dp else with(density) { dockHeight.toDp() }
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
              modifier = Modifier.fillMaxSize().semantics { contentDescription = content },
              factory = { context -> NotebookSheet(context).also { sheet ->
                canvas = sheet
                sheet.setWetHost(wetHostRef[0])
                sheet.onHoverInvalidate = { hoverTick++ }
                sheet.onInteractingChange = { sheetInteracting = it }
                sheet.onGestureStart = { onEditorInput(); selectionWork.cancel(); pasteOffer = null; shapeRevert = null }
                sheet.editor.onInput = onEditorInput
                sheet.onWheel = { wheel = it }
                sheet.onShapeStraightened = { pid, raw, straight -> shapeRevert = Triple(pid, raw, straight) }
                sheet.onSelection = {
                  selectionWork.cancel()
                  selection = it
                }
                sheet.onIncomingPhoto = onIncomingPhoto
                sheet.editor.endTypingGroup = session::endTypingGroup
                sheet.editor.onFormattingChange = { formatting = it }
                sheet.editor.onUndo = undo
                sheet.editor.onRedo = redo
                sheet.commitPage = { before, edited -> session.editFrom(before, edited) }
                sheet.recordingTime = { session.recordingTime() }
                sheet.onPasteHere = { at, screen -> pasteOffer = Triple(session.state.value.page.id, at, screen) }
                sheet.onActivePage = { target -> session.showPage(target) }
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
                sheet.onUndoGesture = undo
                sheet.onRedoGesture = redo
                sheet.editor.onUndo = undo
                sheet.editor.onRedo = redo
                sheet.onRulerSnap = { deg ->
                  announceSheet(resources.getString(R.string.qlotto5_a11y_ruler_snapped, deg))
                }
                sheet.editor.clipboardError = { onNotice(R.string.qn_clipboard_failed) }
                cache.onFailure = { loadError = true }
                sheet.onOverflow = { overflow = it }
                sheet.bitmap = { asset, index -> cache.get(sheet, asset, index, session.state.value.save == SaveState.SAVED) }
                val latest = session.state.value
                if (latest.page.id != page.id) return@AndroidView
                sheet.onImage = { selected ->
                  finish()
                  focus.clearFocus()
                  image = session.state.value.page.id to selected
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
                  onCopiedInk()
                  InkClipboard.fill(sheet.context, entry) { asset, file -> media.copyAsset(entry.noteId, asset, file) }
                }
                sheet.savedSelectionPageId = page.id
                sheet.savedSelection = savedSelection
                sheet.readingOnly = readingOnly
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
                // D54 / H11 · Una nota bloccata non mette PNG negli appunti e segna il testo copiato come sensibile.
                sheet.offersPicture = !info.locked
                sheet.editor.sensitiveClipboard = info.locked
                val activeTools = if (readingOnly) tools.copy(selected = EditorTool.PEN, drawWithFinger = false) else tools
                sheet.bind(
                  latest.document.pages,
                  latest.index,
                  activeTools,
                  dark,
                  latest.document.paginated,
                  horizontalPaging = pageScrollMode == PageScrollMode.HORIZONTAL,
                )
                val allowMediaLoad = latest.save == SaveState.SAVED
                val mediaBecameAllowed = allowMediaLoad && !lastAllowMediaLoad[0]
                lastAllowMediaLoad[0] = allowMediaLoad
                sheet.missingMedia = latest.document.missingMedia
                sheet.onMissingPdfDrawAttempt = { pageId -> missingPdfDrawPage = pageId }
                val visibleNow = sheet.visiblePages()
                cache.bindVisible(visibleNow, sheet.prefetchPages(), latest.document.missingMedia, sheet,
                  allowPrefetch = allowMediaLoad)
                if (mediaBecameAllowed && visibleNow.any { it.pdf != null || it.images.isNotEmpty() }) {
                  sheet.invalidate()
                }
                sheet.setWetHost(wetHostRef[0])
                sheet.listening.index = timeline
                sheet.listening.onJump = { choices ->
                  if (choices.size == 1) playLinked(choices.single()) else hits = choices
                }
                sheet.listening.onPan = { follow = false }
              },
              onReset = null,
              onRelease = {
                it.onHoverInvalidate = null
                it.onInteractingChange = {}
                it.wet.detach()
                it.setWetHost(null)
                sheetInteracting = false
                it.editor.finishEditing()
                canvas = null
              },
            )
            pasteOffer?.let { (_, at, screen) ->
              PasteOfferCapsule(screen, onPaste = { pasteInk(at) })
            }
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
        if (fullScreen && !reserveControls) FocusActions(
          voiceAction,
          ::toggleFullScreen,
          Modifier.align(if (physicalLeft) Alignment.TopStart else Alignment.TopEnd),
        )
        val showFloatingPagePill = note.paginated && (fullScreen || note.pages.size > 1)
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
        if (eyedropperActive && !readingOnly) {
          EyedropperHintCapsule(
            onCancel = { eyedropperActive = false },
            modifier = Modifier
              .align(Alignment.TopCenter)
              .padding(
                start = FluidMetrics.ScreenEdgeMargin,
                end = FluidMetrics.ScreenEdgeMargin,
                top = if (showFloatingPagePill) FluidMetrics.TouchTarget else FluidMetrics.GroupSpacing,
              ),
          )
        }
        shapeRevert?.let { (pid, raw, straight) ->
          if (!readingOnly && selection.isEmpty()) {
            val revertBottom = with(density) { dockHeight.toDp() } + FluidMetrics.GroupSpacing
            RevertShapeCapsule(
              modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = revertBottom),
              onRevert = {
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
              },
            )
          }
        }
        val busy = selectionWork.busy || slowSave && state.save == SaveState.SAVING
        // D40: la barra di avanzamento sta sopra il foglio, e lo strato bagnato sopra a tutto.
        LaunchedEffect(busy) { if (busy) canvas?.settleInk() }
        if (busy) {
          val saving = stringResource(if (selectionWork.busy) R.string.qn_working else R.string.qn_saving)
          LinearProgressIndicator(Modifier.fillMaxWidth().align(Alignment.TopCenter)
            .semantics { contentDescription = saving })
        }
        val dock = Modifier.align(Alignment.BottomCenter).onSizeChanged { dockHeight = it.height }
        when {
          readingOnly -> {
            val study = canvas?.study
            if (study != null && study.count > 0) {
              val revealed = study.revealed.size
              val total = study.count
              val allRevealed = revealed >= total
              FluidFloatingCapsule(
                modifier = dock.padding(bottom = FluidMetrics.GlassSpacing),
                label = stringResource(R.string.qlottoe_tape_reading_counter, revealed, total),
                placement = FluidFloatingCapsulePlacement.ReplacingTabBar,
              ) {
                Text(
                  text = stringResource(R.string.qlottoe_tape_reading_counter, revealed, total),
                  style = MaterialTheme.typography.labelLarge,
                  modifier = Modifier.padding(horizontal = FluidMetrics.GlassSpacing),
                )
                FluidCapsuleAction(
                  FluidIcons.SkipNext,
                  stringResource(R.string.qlottoe_tape_reading_next),
                  { study.next() },
                  enabled = !allRevealed,
                )
                FluidCapsuleAction(
                  if (allRevealed) FluidIcons.VisibilityOff else FluidIcons.Visibility,
                  stringResource(if (allRevealed) R.string.qlottoe_tape_reading_cover_all else R.string.qlottoe_tape_reading_reveal_all),
                  { if (allRevealed) study.coverAll() else study.revealAll() },
                )
              }
            }
          }
          selection.isNotEmpty() -> SelectionDock(note, page, selection, canvas?.selectedObjects()?.second,
            { asset, index -> canvas?.bitmap?.invoke(asset, index) }, dark && page.paperFollowsTheme,
            onChange = { requested, next ->
              val current = session.state.value
              if (current.page !== page || current.document.pages !== note.pages ||
                canvas?.selectedObjects()?.first != requested) onNotice(R.string.qn_selection_changed)
              else {
                canvas?.clearSelection()
                session.editFrom(page, next)
              }
            },
            onFailure = onNotice, dismiss = { canvas?.clearSelection() }, modifier = dock, work = selectionWork,
            onCopy = { cut -> canvas?.copySelection(cut) },
            recents = recentColors,
            onListen = if (note.draft == null && note.recordings.any { it.parts.isNotEmpty() }) ::playLinked else null,
            onShare = if (!info.locked && onShareSelection != null) ({
              val render = canvas?.captureSelectionBitmap()
              // M9 · Cancella la selezione solo se la condivisione è stata davvero accettata (non se `busy`).
              if (render != null && onShareSelection(render)) {
                canvas?.clearSelection()
              }
            }) else null,
            onTransfer = { requested, target, copy ->
              val latest = session.state.value
              if (latest.page !== page || latest.document.pages !== note.pages ||
                canvas?.selectedObjects()?.first != requested) onNotice(R.string.qn_selection_changed)
              else {
                follow = false
                selectionWork.transfer(scope, requested, {
                  session.transferSelectionAsync(page, it, target, copy)
                }) { success ->
                  if (success) canvas?.clearSelection() else onNotice(R.string.qn_page_transfer_refused)
                }
              }
            })
          else -> {
            val typing = tools.selected == EditorTool.TEXT
            val stack = typing && with(density) { availableHeight.toDp() >= 224.dp }
            val placement = FluidFloatingCapsulePlacement.ReplacingTabBar
            Column(
              modifier = if (!typing || stack) dock.fluidCapsuleInsets(placement, avoidKeyboard = true) else dock,
              horizontalAlignment = Alignment.CenterHorizontally,
              verticalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
            ) {
              if (!typing || stack) NotebookToolDock(
                tools, ::setTools, dark && page.paperFollowsTheme, state.canUndo, state.canRedo, undo, redo,
                onWheel = {
                  eyedropperActive = false
                  canvas?.eyedropperActive = false
                  canvas?.showWheel()
                }, study = canvas?.study,
                stacked = true, onKeyboard = { canvas?.editor?.focusForTyping() },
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
                onEyedropper = ::startEyedropper)
              if (typing) FormattingDock(
                canvas?.editor, formatting, dark && page.paperFollowsTheme,
                { setTools(tools.copy(selected = EditorTool.PEN)) }, undo, redo,
                state.canUndo, state.canRedo, Modifier, stacked = stack)
            }
          }
        }
        wheel?.let { placement ->
          Box(Modifier.matchParentSize().padding(horizontal = gutter)) {
            NotebookWheel(
              placement = placement,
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
                    } else {
                      session.insertVerticalSpace(state.index, page.height, 480f)
                    }
                  }
                }
              },
            )
          }
        }
      }
    }
  }

  NotebookFindPanel(
    note = note,
    session = session,
    visible = find && foreground,
    close = { find = false },
    pdfReader = cache.pdf,
    visitPdf = ::visitPdf,
    readingOnly = readingOnly,
    initialQuery = prefillFindQuery,
    initialPdf = prefillFindPdf,
    onSearchAllNotes = onSearchAllNotes,
    drafts = editorDrafts,
  ) { hit ->
    if (!find) return@NotebookFindPanel
    find = false
    finish()
    val candidate = session.state.value.document.pages.getOrNull(hit.index)
    if (candidate?.id != hit.pageId || candidate.text != hit.source) {
      onNotice(R.string.qn_find_changed)
      return@NotebookFindPanel
    }
    session.showPage(hit.index)
    if (!readingOnly) setTools(tools.copy(selected = EditorTool.TEXT))
    destination = hit
  }
  if (note.paginated) PageList(state, session, pageList, media, readingOnly = readingOnly, onNotice = onNotice,
    onJump = { index -> canvas?.scrollToPage(index) }) {
    pageList = false
  }
  if (page.pdf != null) PdfPagePanel(note, page, cache.pdf, readPdf && foreground, { readPdf = false }, ::visitPdf, sensitive = info.locked)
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
    onShareAudio = onShareAudio,
    onShareTranscript = onShareTranscript,
    loadWaveform = loadWaveform,
    queueStatuses = queueStatuses,
  )
  JumpToAudio(note, hits, { hits = emptyList() }, ::playLinked)
  WorkspaceMenu(menu, namespace, { menu = null }) {
    val add = buildList {
      if (!readingOnly) {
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
          createTable = true
        })
        if (InkClipboard.entry != null) add(NoteCommand(R.string.qn_paste_ink, FluidIcons.Inbox) { pasteInk(null) })
        add(NoteCommand(R.string.qn_paste_photo, FluidIcons.ContentCopy) {
          if (canvas?.editor?.pastePhoto() != true) onNotice(R.string.qn_paste_photo_hint)
        })
        add(NoteCommand(R.string.qn_add_pdf_note, FluidIcons.PictureAsPdf, onAddPdf))
        if (page.pdf == null) add(NoteCommand(R.string.qlottoe_insert_space, FluidIcons.UnfoldMore) {
          finish()
          focus.clearFocus()
          insertSpaceOpen = true
        })
        if (note.paginated) add(NoteCommand(R.string.qn_add_page, FluidIcons.Add) { session.insertPage() })
      }
    }
    if (menu == WorkspacePanel.Insert) listOf(add)
    else listOf(
      buildList {
        add(NoteCommand(R.string.qn_find, FluidIcons.Search, ::openSearch))
        add(NoteCommand(R.string.qn6b_outline, FluidIcons.FormatListBulleted) {
          finish()
          focus.clearFocus()
          follow = false
          outlineOpen = true
        })
        if (onSearchAllNotes != null) {
          add(NoteCommand(R.string.qsearch_all_notes, FluidIcons.Search) {
            finish()
            onSearchAllNotes(prefillFindQuery)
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
          follow = false
          readPdf = true
        })
        val editableImages = page.images.filterNot { page.isPaperBackgroundPhoto(it) }
        if (!readingOnly && editableImages.isNotEmpty()) {
          add(NoteCommand(R.string.qn_manage_photos, FluidIcons.PhotoLibrary) {
            finish()
            focus.clearFocus()
            val single = editableImages.singleOrNull()
            image = single?.let { page.id to it }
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
          if (onShowDetails != null) {
            add(NoteCommand(R.string.qlottoe_details_action, FluidIcons.Info) {
              finish()
              focus.clearFocus()
              onShowDetails()
            })
          }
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
        add(NoteCommand(if (dark) R.string.qn_light else R.string.qn_dark, FluidIcons.Nightlight) { dark = !dark })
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
    onJump = { item ->
      outlineOpen = false
      finish()
      focus.clearFocus()
      follow = false
      val liveDoc = session.state.value.document
      val targetPage = liveDoc.pages.getOrNull(item.pageIndex)
      if (targetPage != null && targetPage.id == item.pageId) {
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
      follow = false
      if (idx in session.state.value.document.pages.indices) {
        session.showPage(idx)
        canvas?.scrollToPage(idx)
      }
    },
    onJumpVoice = { anchor ->
      outlineOpen = false
      finish()
      focus.clearFocus()
      playAt(anchor, anchor.startMs)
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
      pageCount = note.pages.size,
      onGoToPage = { idx ->
        finish()
        focus.clearFocus()
        follow = false
        session.showPage(idx)
        canvas?.scrollToPage(idx)
      },
      onRetryConversion = onRetrySamsungConversion,
      onAttachImage = ::addPhoto,
      onAttachPdf = onAddPdf,
      onDismiss = { details = false },
    )
  }
  if (pictures) PagePictures(page, { pictures = false }) {
    pictures = false
    image = page.id to it
  }
  image?.let { (imagePageId, selected) ->
    val targetPage = note.pages.firstOrNull { it.id == imagePageId } ?: page
    val linked = targetPage.text.figures.any { it.imageId == selected.id }
    ImageEditorDialog(
      image = selected,
      noteId = info.id,
      media = media,
      following = linked,
      waiting = selected.asset.sha256 in note.missingMedia,
      onDismiss = { image = null },
      apply = { replacement, pin ->
        if (!session.reframePicture(targetPage.id, selected, replacement, pin)) onNotice(R.string.qn_photo_changed)
        image = null
      },
      onDuplicate = { sourceImg ->
        val latestDoc = session.state.value.document
        val latestPage = latestDoc.pages.firstOrNull { it.id == targetPage.id }
        if (latestPage != null) {
          if (latestPage.images.size >= 10_000) {
            onNotice(R.string.qn_photo_changed)
          } else {
            val maxLeft = (latestPage.width - sourceImg.width).coerceAtLeast(0f)
            val maxTop = if (latestDoc.paginated) {
              (latestPage.height - sourceImg.height).coerceAtLeast(0f)
            } else 9_999_000f
            val copyImg = sourceImg.copy(
              id = java.util.UUID.randomUUID().toString(),
              left = (sourceImg.left + 32f).coerceIn(0f, maxLeft),
              top = (sourceImg.top + 32f).coerceIn(0f, maxTop),
              locked = false,
            )
            session.editFrom(latestPage, latestPage.copy(images = latestPage.images + copyImg))
          }
        }
        image = null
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
        val fitsPaginated = !currentDoc.paginated || run {
          val regularFace = context.resources.getFont(dev.antigravity.fluidengine.ui.R.font.inter_regular)
          val boldFace = context.resources.getFont(dev.antigravity.fluidengine.ui.R.font.inter_bold)
          val availW = (currentPage.width - 2f * NotebookTextView.MARGIN).toInt().coerceAtLeast(120)
          val maxH = (currentPage.height - 2f * NotebookTextView.MARGIN).toInt()
          TextTableRenderer.measure(created, availW, regularFace, boldFace, dark = false).totalHeight <= maxH
        }
        if (!fitsPaginated) {
          createTable = false
          onNotice(R.string.qn_figure_too_tall)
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
  val activeTableEdit = editingTable?.let { (pid, tid) ->
    val targetPage = note.pages.firstOrNull { it.id == pid } ?: return@let null
    val targetTable = targetPage.text.tables.firstOrNull { it.id == tid } ?: return@let null
    targetPage to targetTable
  }
  // M5 / MEDIUM-5 · Pulisce `editingTable` e la bozza tabella in memoria se sparisce (Undo/conflitto) o in sola lettura.
  LaunchedEffect(activeTableEdit, readingOnly) {
    if (editingTable != null && (activeTableEdit == null || readingOnly)) {
      editingTable = null
      editorDrafts?.clearTable()
    }
  }
  TableEditSheet(
    table = activeTableEdit?.second?.takeUnless { readingOnly },
    onDismiss = { editingTable = null },
    drafts = editorDrafts,
    onSave = { rows, headerRow ->
      val ids = editingTable
      if (ids != null) {
        // H4 · Rilegge sempre pagina e tabella live da `session.state.value`, mai da uno snapshot Compose stantio.
        val liveDoc = session.state.value.document
        val livePage = liveDoc.pages.firstOrNull { it.id == ids.first }
        val liveTable = livePage?.text?.tables?.firstOrNull { it.id == ids.second }
        if (livePage != null && liveTable != null) {
          val outcome = runCatching {
            val textEditor = PageTextEditor(livePage.text)
            if (!textEditor.updateTable(liveTable.id, rows, headerRow)) return@runCatching true
            val updatedTable = textEditor.page.tables.firstOrNull { it.id == liveTable.id }
            if (liveDoc.paginated && updatedTable != null) {
              val regularFace = context.resources.getFont(dev.antigravity.fluidengine.ui.R.font.inter_regular)
              val boldFace = context.resources.getFont(dev.antigravity.fluidengine.ui.R.font.inter_bold)
              val availW = (livePage.width - 2f * NotebookTextView.MARGIN).toInt().coerceAtLeast(120)
              val maxH = (livePage.height - 2f * NotebookTextView.MARGIN).toInt()
              if (TextTableRenderer.measure(updatedTable, availW, regularFace, boldFace, dark = false).totalHeight > maxH) {
                onNotice(R.string.qn_figure_too_tall)
                return@runCatching false
              }
            }
            session.endTypingGroup()
            session.editFrom(livePage, livePage.copy(text = textEditor.page))
            session.endTypingGroup()
            true
          }
          if (outcome.isFailure) onNotice(R.string.qn_write_failed)
        }
      }
      editingTable = null
    },
    onDelete = {
      val ids = editingTable
      if (ids != null) {
        val livePage = session.state.value.document.pages.firstOrNull { it.id == ids.first }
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
        add(FluidAlertAction(stringResource(R.string.qn6_share_page), onClick = {
          shareSheet = false
          val band = if (!note.paginated) canvas?.visibleVerticalBand() else null
          if (band != null && onSharePageRegion != null) {
            onSharePageRegion(band.first, band.second)
          } else if (onSharePage != null) {
            onSharePage()
          } else {
            onSharePageRegion?.invoke(0f, page.height)
          }
        }))
      }
    },
  )
}

@Composable
internal fun EyedropperHintCapsule(onCancel: () -> Unit, modifier: Modifier = Modifier) {
  FluidGlassContainer(modifier = modifier) {
    Row(
      modifier = Modifier.padding(start = FluidMetrics.GroupSpacing, end = FluidMetrics.GlassSpacing / 2, top = 2.dp, bottom = 2.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
    ) {
      FluidIcon(InkSymbols.eyedropper, contentDescription = null)
      Text(
        text = stringResource(R.string.qlotto4_eyedropper_hint),
        modifier = Modifier.weight(1f, fill = false),
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.onSurface,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
      FluidBarAction(
        icon = FluidIcons.Close,
        contentDescription = stringResource(R.string.qlotto4_eyedropper_cancel),
        onClick = onCancel,
      )
    }
  }
}

@Composable
internal fun RevertShapeCapsule(onRevert: () -> Unit, modifier: Modifier = Modifier) {
  FluidGlassContainer(modifier = modifier) {
    FluidButton(
      text = stringResource(R.string.qn6b_revert_shape),
      onClick = onRevert,
      style = FluidButtonStyle.Tinted,
      leading = { FluidIcon(FluidIcons.Undo, contentDescription = null) },
    )
  }
}

@Composable
internal fun PasteOfferCapsule(at: ScreenPoint, onPaste: () -> Unit, modifier: Modifier = Modifier) {
  // N1, L10 · Sopra il punto in cui il lazo si è fermato (sotto se in cima non c'è posto), dentro i bordi, in misure
  // dell'engine e con coordinate fisiche perché `at` arriva da MotionEvent (sempre dal bordo sinistro, anche in RTL).
  val gap = FluidMetrics.ScreenEdgeMargin
  val margin = FluidMetrics.CapsuleSideMargin
  Layout(
    modifier = modifier.fillMaxSize(),
    content = {
      FluidGlassContainer {
        FluidCapsuleAction(FluidIcons.Inbox, stringResource(R.string.qn_paste_ink), onPaste)
      }
    },
  ) { measurables, constraints ->
    val capsule = measurables.single().measure(constraints.copy(minWidth = 0, minHeight = 0))
    val maxW = constraints.maxWidth
    val maxH = constraints.maxHeight
    val gapPx = gap.roundToPx()
    val marginPx = minOf(margin.roundToPx(), ((maxW - capsule.width) / 2).coerceAtLeast(0))
    val x = (at.x.roundToInt() - capsule.width / 2)
      .coerceIn(marginPx, (maxW - capsule.width - marginPx).coerceAtLeast(marginPx))
    val above = at.y.roundToInt() - capsule.height - gapPx
    val below = at.y.roundToInt() + gapPx
    val maxY = (maxH - capsule.height).coerceAtLeast(0)
    val y = (if (above >= 0) above else below).coerceIn(0, maxY)
    layout(maxW, maxH) {
      capsule.place(x, y)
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
) {
  val playback by player.state.collectAsStateWithLifecycle()
  if (playback.partId != null) {
    PlaybackBar(player, playback, follow, onToggleFollow, onAddBookmark, bookmarks, onJumpBookmark)
  }
}

@Composable
private fun PageStepper(
  index: Int,
  count: Int,
  bookmarked: Boolean = false,
  open: () -> Unit,
  onIndex: (Int) -> Unit,
) {
  Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
    FluidBarAction(FluidIcons.ChevronLeft, stringResource(R.string.qn_prev), { onIndex(index - 1) }, enabled = index > 0)
    val pageListLabel = stringResource(R.string.qn_page_list)
    Row(
      modifier = Modifier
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
    FluidBarAction(FluidIcons.ChevronRight, stringResource(R.string.qn_next), { onIndex(index + 1) }, enabled = index + 1 < count)
  }
}
