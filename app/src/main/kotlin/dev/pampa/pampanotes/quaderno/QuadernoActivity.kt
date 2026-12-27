package dev.pampa.pampanotes.quaderno

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.MotionEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.Surface
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.VerticalDivider
import androidx.compose.runtime.produceState
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import dev.pampa.pampanotes.core.quaderno.editing.EditingState
import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.editing.SaveState
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.booleanResource
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.FluidLanguage
import dev.antigravity.fluidengine.scan.FluidScanCamera
import dev.antigravity.fluidengine.security.FluidLockedContent
import dev.antigravity.fluidengine.ui.fluid.fluidFormatLocale
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.page.FluidBackSwipe
import dev.antigravity.fluidengine.ui.page.FluidPageHost
import dev.pampa.pampanotes.quaderno.capture.MicPhase
import dev.pampa.pampanotes.quaderno.capture.NotebookCapture
import dev.pampa.pampanotes.quaderno.oldlibrary.OldLibraryResultSheet
import dev.pampa.pampanotes.quaderno.oldlibrary.OldLibrarySheet
import dev.pampa.pampanotes.quaderno.output.NotebookPrint
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.backup.BackupReminder
import dev.pampa.pampanotes.core.quaderno.legacy.LegacyWarning
import dev.pampa.pampanotes.core.quaderno.model.ConversionNotice
import dev.pampa.pampanotes.core.quaderno.model.DocumentKind
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.transcription.LocalMode
import dev.pampa.pampanotes.quaderno.diagnostics.ObserveEditorFrameMetrics
import dev.pampa.pampanotes.quaderno.editor.BesideWords
import dev.pampa.pampanotes.quaderno.editor.FullScreenBars
import dev.pampa.pampanotes.quaderno.editor.LOW_WINDOW
import dev.pampa.pampanotes.quaderno.editor.NoteThumbnail
import dev.pampa.pampanotes.quaderno.aria.NotebookAriaPanel
import dev.pampa.pampanotes.quaderno.computer.ComputerPanel
import dev.pampa.pampanotes.quaderno.computer.computerStatus
import dev.pampa.pampanotes.quaderno.editor.NotebookEditor
import dev.pampa.pampanotes.quaderno.editor.PageFormatDialog
import dev.pampa.pampanotes.quaderno.editor.folderPaths
import dev.pampa.pampanotes.quaderno.editor.ReferenceNotePane
import dev.pampa.pampanotes.quaderno.library.BackupReminderAction
import dev.pampa.pampanotes.quaderno.library.shownTitle
import dev.pampa.pampanotes.quaderno.library.ResumeListening
import dev.pampa.pampanotes.quaderno.library.DocumentTypes
import dev.pampa.pampanotes.quaderno.library.LibraryExtras
import dev.pampa.pampanotes.quaderno.library.LibraryToolbarTouches
import dev.pampa.pampanotes.quaderno.library.NoteTemplateSheet
import dev.pampa.pampanotes.quaderno.library.NotebookLibrary
import dev.pampa.pampanotes.quaderno.library.libraryPreferences
import dev.pampa.pampanotes.quaderno.library.libraryToolbarHost
import dev.pampa.pampanotes.quaderno.media.QuadernoScanOverlay
import dev.pampa.pampanotes.quaderno.output.NotebookShare
import dev.pampa.pampanotes.quaderno.output.PdfPaginationPreviewSheet
import dev.pampa.pampanotes.quaderno.output.QuadernoExportSheet
import dev.pampa.pampanotes.ui.theme.PampaTheme

internal const val ACTION_QUADERNO_NEW_NOTE = "dev.pampa.pampanotes.quaderno.action.NEW_NOTE"
internal const val ACTION_QUADERNO_NEW_TEMPLATE = "dev.pampa.pampanotes.quaderno.action.NEW_TEMPLATE"
internal const val ACTION_QUADERNO_SEARCH = "dev.pampa.pampanotes.quaderno.action.SEARCH"

class QuadernoActivity : ComponentActivity() {
  private val model: QuadernoViewModel by viewModels()

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    enableEdgeToEdge()
    if (Build.VERSION.SDK_INT >= 29) window.isNavigationBarContrastEnforced = false
    setContent {
      QuadernoApp(model)
      PrintFromActivity(model)
    }
    if (savedInstanceState == null) handleIncomingIntent(intent)
  }

  override fun dispatchTouchEvent(event: MotionEvent): Boolean {
    if (event.actionMasked == MotionEvent.ACTION_CANCEL) model.session?.let(model.editorDrafts::cancelWheelPen)
    if (event.actionMasked == MotionEvent.ACTION_DOWN && event.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER &&
      !model.relocked && !model.busy) {
      val active = model.session
      val exit = if (active == null) null else model.editorDrafts.idleWheelExit(active, event.eventTime)
      if (exit != null) {
        try { super.dispatchGenericMotionEvent(exit) } finally { exit.recycle() }
      }
    }
    return super.dispatchTouchEvent(event)
  }

  override fun onTouchEvent(event: MotionEvent): Boolean {
    // A stationary MOVE may bypass the Compose command under the tip. It
    // can still report a side press while the user is touching that command.
    if (event.actionMasked == MotionEvent.ACTION_MOVE && event.pointerCount == 1 &&
      event.buttonState and MotionEvent.BUTTON_STYLUS_PRIMARY != 0 &&
      event.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS) {
      val active = model.session
      if (active != null && model.editorDrafts.pressedOnWheel(active, event.getPointerId(0))) return true
    }
    return super.onTouchEvent(event)
  }

  override fun onGenericMotionEvent(event: MotionEvent): Boolean {
    // Compose can coalesce a HOVER_MOVE at the same coordinates even when
    // the side button changes. Only the sheet that already saw this hover
    // may take that edge. All ordinary movement keeps the normal hit test.
    if (event.actionMasked == MotionEvent.ACTION_HOVER_MOVE && event.pointerCount == 1 &&
      event.getToolType(0) == MotionEvent.TOOL_TYPE_STYLUS && !model.relocked && !model.busy) {
      val active = model.session
      if (active != null && model.editorDrafts.stationaryButton(active, event)) return true
    }
    return super.onGenericMotionEvent(event)
  }

  override fun onWindowFocusChanged(hasFocus: Boolean) {
    super.onWindowFocusChanged(hasFocus)
    if (hasFocus) {
      NoteTextClipboard.retry(this)
      InkClipboard.retry(this)
    }
  }

  override fun onNewIntent(intent: Intent) {
    super.onNewIntent(intent)
    setIntent(intent)
    handleIncomingIntent(intent)
  }

  private fun handleIncomingIntent(intent: Intent?) {
    if (intent == null) return
    // M7 · Non ripete mai una scorciatoia o una condivisione alla riapertura da Recenti di Android.
    if ((intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0) return
    val action = intent.action ?: return
    when (action) {
      ACTION_QUADERNO_NEW_NOTE -> {
        intent.action = Intent.ACTION_MAIN
        runCatching { intent.replaceExtras(null as Bundle?) }
        intent.clipData = null
        model.createFromShortcut()
      }
      ACTION_QUADERNO_NEW_TEMPLATE -> {
        intent.action = Intent.ACTION_MAIN
        runCatching { intent.replaceExtras(null as Bundle?) }
        intent.clipData = null
        model.openTemplateFromShortcut()
      }
      ACTION_QUADERNO_SEARCH -> {
        intent.action = Intent.ACTION_MAIN
        runCatching { intent.replaceExtras(null as Bundle?) }
        intent.clipData = null
        model.openSearchFromShortcut()
      }
      Intent.ACTION_SEND, Intent.ACTION_SEND_MULTIPLE, Intent.ACTION_VIEW, Intent.ACTION_PROCESS_TEXT -> {
        val shared = readShared(intent, packageName)
        intent.action = Intent.ACTION_MAIN
        // H1-a · replaceExtras(null) evita BaseBundle.unparcel() su extra malformati su API 26–32.
        runCatching { intent.replaceExtras(null as Bundle?) }
        intent.clipData = null
        intent.data = null
        model.receiveShare(shared)
      }
    }
  }
}

/**
 * H1 · Estrae in sicurezza solo URI `content://` esterni da una condivisione o da «Apri con», senza mai crashare su
 * `BadParcelableException` / `ClassCastException` da intent malformati su API 26–32.
 */
internal fun extractSharedUris(intent: Intent, ownPackageName: String = ""): List<Uri> =
  sharedUris(intent, ownPackageName).filter { isAllowedShareUri(it, ownPackageName) }.take(MAX_SHARED_FILES)

/** Gli extra, o gli elementi del `ClipData` se negli extra non c'è niente che si possa aprire. */
@Suppress("DEPRECATION")
private fun sharedUris(intent: Intent, ownPackageName: String): Set<Uri> {
  val extras = runCatching {
    val found: List<Any?> = when (intent.action) {
      Intent.ACTION_VIEW -> listOf(intent.data)
      Intent.ACTION_SEND -> listOf(if (Build.VERSION.SDK_INT >= 33) {
        intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java)
      } else {
        intent.getParcelableExtra<android.os.Parcelable>(Intent.EXTRA_STREAM)
      })
      Intent.ACTION_SEND_MULTIPLE -> if (Build.VERSION.SDK_INT >= 33) {
        intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri::class.java)
      } else {
        intent.getParcelableArrayListExtra<android.os.Parcelable>(Intent.EXTRA_STREAM)
      }.orEmpty()
      else -> emptyList()
    }
    found.filterIsInstance<Uri>().toSet()
  }.getOrDefault(emptySet())
  if (extras.any { isAllowedShareUri(it, ownPackageName) }) return extras
  // Next to a text, the `ClipData` only has its small preview: Chrome adds one to a link.
  if (extras.isEmpty() && intent.type?.startsWith("text/") == true &&
    runCatching { intent.hasExtra(Intent.EXTRA_TEXT) }.getOrDefault(false)) return extras
  val clip = runCatching { intent.clipData?.let { clip -> List(clip.itemCount) { clip.getItemAt(it)?.uri } } }.getOrNull()
  return clip.orEmpty().filterNotNullTo(linkedSetOf()).ifEmpty { extras }
}

/** Ogni extra si legge da solo: uno malformato non si porta via gli altri. */
internal fun readShared(intent: Intent, ownPackageName: String = ""): SharedContent {
  // Some words chosen in another app: only those, whatever else comes with them.
  if (intent.action == Intent.ACTION_PROCESS_TEXT) return SharedContent(emptyList(), 0, runCatching { intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT) }.getOrNull())
  val uris = extractSharedUris(intent, ownPackageName)
  val refused = sharedUris(intent, ownPackageName).size - uris.size
  if (intent.action == Intent.ACTION_VIEW) return SharedContent(uris, refused)
  val text = runCatching { intent.getCharSequenceExtra(Intent.EXTRA_TEXT) }.getOrNull()
    ?: runCatching { intent.getCharSequenceArrayListExtra(Intent.EXTRA_TEXT)?.joinToString("\n") }.getOrNull()
    ?: runCatching { intent.clipData?.getItemAt(0)?.text }.getOrNull()
  return SharedContent(uris, refused, text,
    subject = runCatching { intent.getCharSequenceExtra(Intent.EXTRA_SUBJECT) }.getOrNull())
}

@Composable
internal fun QuadernoApp(
  model: QuadernoViewModel,
  authenticator: NoteAuthenticator = rememberNoteAuthenticator(),
  scanCamera: FluidScanCamera? = null,
  onShareIntent: ((Intent) -> Unit)? = null,
  onOpenLink: ((String) -> Unit)? = null,
) {
  val english = booleanResource(R.bool.fluid_labels_english)
  val context = LocalContext.current
  val resources = LocalResources.current
  // N6 · Consegna i file preparati in chiaro tramite `ACTION_SEND` (PDF, pagina PNG, selezione PNG).
  LaunchedEffect(model.pendingShare) {
    val prepared = model.consumeShare() ?: return@LaunchedEffect
    val intent = try {
      NotebookShare.buildChooserIntent(context, prepared, resources.getString(R.string.qn6_share_title))
    } catch (_: Exception) {
      withContext(Dispatchers.IO) { prepared.delete() }
      model.message = resources.getString(R.string.qn6_share_failed)
      return@LaunchedEffect
    }
    if (onShareIntent != null) {
      onShareIntent(intent)
    } else {
      runCatching { context.startActivity(intent) }.onFailure {
        withContext(Dispatchers.IO) { prepared.delete() }
        model.message = resources.getString(R.string.qn6_share_failed)
      }
    }
  }
  // D54 / H1 / H2 · Protegge le note bloccate (anche durante la chiusura animata) da catture schermo e Recenti Android.
  val secure = model.secureScreen
  DisposableEffect(secure) {
    val window = context.findActivity()?.window
    if (window != null && secure) {
      window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }
    onDispose {
      if (window != null && secure) {
        window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
      }
    }
  }
  LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
    model.onAppBackground()
  }
  LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
    model.onAppResume()
  }
  PampaTheme(EngineSettings(themeMode = model.device.theme.toEngineMode(), reducedMotion = model.device.reducedMotion)) {
    val host = rememberFluidGlassModalHostState()
    val notices = rememberFluidNotificationHostState()
    var fingerNotice by rememberSaveable { mutableStateOf(false) }
    val backdrop = rememberGlassBackdrop()
    CompositionLocalProvider(
      LocalFluidLanguage provides if (english) FluidLanguage.English else FluidLanguage.Italian,
      LocalFluidLabels provides if (english) FluidLabels.english() else FluidLabels(),
      LocalFluidGlassModalHostState provides host,
      LocalFluidNotificationHostState provides notices,
    ) {
      DropWindow(noteOpen = model.session != null, receive = model::receiveShare) {
        val review by model.aria.state.collectAsStateWithLifecycle()
        Box(Modifier.fillMaxSize().glassBackdropSource(backdrop)) {
          NotebookPages(model, review != null, authenticator, onOpenLink, onFingerScrolls = {
            if (model.device.offerFingerDrawing()) fingerNotice = true
          })
          QuadernoScanOverlay(
            visible = model.scanTarget != null,
            busy = model.busy,
            pendingChoice = model.pendingScanChoice,
            onOfferChoice = model::offerScanChoice,
            onCancel = model::dismissScan,
            onAccept = model::applyScanResult,
            camera = scanCamera,
            photo = (model.scanTarget as? QuadernoViewModel.ScanTarget.IntoOpenNote)?.photo == true,
            onPhoto = model::photoTaken,
            photosOnly = model::scansOnlyPhotos,
          )
        }
        val sheets by NotebookPrint.written.collectAsStateWithLifecycle()
        if (model.busy) {
          val loading = stringResource(R.string.qn_working)
          val (done, total) = sheets?.takeIf { it.second > LONG_PDF } ?: (0 to 0)
          val place = Modifier.align(Alignment.TopCenter).statusBarsPadding()
          if (total == 0) LinearProgressIndicator(place.fillMaxWidth().semantics { contentDescription = loading })
          else Column(place.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            LinearProgressIndicator({ done / total.toFloat() }, Modifier.fillMaxWidth().semantics { contentDescription = loading })
            // A whole handout takes a minute: it is said how far it is.
            Surface(Modifier.padding(FluidMetrics.GlassSpacing), shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.inverseSurface) {
              Text(stringResource(R.string.qlottocg_writing, done, total), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.inverseOnSurface, modifier = Modifier.padding(FluidMetrics.GlassSpacing))
            }
          }
        }
        NotebookDialogs(model, authenticator)
        review?.let {
          NotebookAriaPanel(
            state = it,
            select = model.aria::select,
            search = model.aria::search,
            open = model::openAriaResult,
            toggleImage = model.aria::toggleImage,
            dismiss = model.aria::dismiss,
            onRefreshContext = model.aria::refreshAfterChange,
            onRecordTurn = { model.aria.recordCurrentTurn() },
            onReadTranscript = model.aria::requestTranscript,
            onAcceptGrammar = { id -> model.aria.acceptGrammarEdit(id) },
            onIgnoreGrammar = model.aria::ignoreGrammarEdit,
            onAcceptAllGrammar = { model.aria.acceptAllGrammarEdits() },
            loadThumbnail = model.aria::loadRegionThumbnail,
          )
        }
        FluidGlassModalHost(state = host, backdrop = backdrop)
        FluidNotificationHost(state = notices, backdrop = backdrop)
        UndoNotice(model, notices)
        PassingNotice(model, notices)
        SentPagesNotice(model, notices) { if (model.session != null) model.switchTo(it, authenticator, carry = false) else model.open(it, authenticator) }
        AddedPdfNotice(model, notices, authenticator)
        if (fingerNotice) FingerNotice(notices, { model.device.chooseDrawWithFinger(true) }) { fingerNotice = false }
      }
    }
  }
}

/** N3 · «Annulla» subito dopo un'eliminazione: la card della notifica, l'azione del modello. */
@Composable
private fun UndoNotice(model: QuadernoViewModel, notices: FluidNotificationHostState) {
  val offer = model.undo ?: return
  LaunchedEffect(offer) {
    var undone = false
    val notice = FluidNotification.undo(title = offer.title, seconds = UNDO_SECONDS, onUndo = { undone = true })
    notices.showForResult(notice)
    model.settleUndo(offer, undone)
  }
}

@Composable
private fun PassingNotice(model: QuadernoViewModel, notices: FluidNotificationHostState) {
  val said = model.passing ?: return
  LaunchedEffect(said) {
    // The last one takes the place of the one before, instead of waiting for its turn.
    val id = "quaderno-said-${said.number}"
    try {
      notices.showForResult(FluidNotification(id = id, title = "", message = said.text, durationMillis = 3_000L, replaceGroup = "quaderno-said"))
    } finally {
      // It goes with its note, and a rotation does not say it again.
      notices.cancel(id)
      model.forgetPassing(said)
    }
  }
}

@Composable
private fun SentPagesNotice(model: QuadernoViewModel, notices: FluidNotificationHostState, open: (String) -> Unit) {
  val sent = model.sentPages ?: return
  val message = pluralStringResource(if (sent.moved) R.plurals.qlottoby_moved else R.plurals.qlottoby_copied, sent.count, sent.count, sent.title) +
    if (sent.voice) "\n" + stringResource(R.string.qlottocj_voice_too) else ""
  val action = stringResource(R.string.qlottoby_open)
  LaunchedEffect(sent) {
    notices.showForResult(FluidNotification(id = "quaderno-pages", title = "", message = message, durationMillis = 6_000L,
      inlineActions = listOf(FluidNotificationAction(action) { open(sent.noteId) })))
    model.forgetSentPages(sent)
  }
}

/**
 * The PDF which arrived while writing or recording is in the folder, and the note stays. While the lesson is recorded it can only be
 * put beside it, where there is room: to open it would end the recording. It says what can be done now, also when that changes.
 */
@Composable
private fun AddedPdfNotice(model: QuadernoViewModel, notices: FluidNotificationHostState, authenticator: NoteAuthenticator) {
  val id = model.addedPdf ?: return
  // Before the cover of a note, or with something else to answer, it waits.
  if (model.relocked || model.incomingShare != null) return
  val message = stringResource(R.string.qn_pdf_in_folder)
  val mic by NotebookCapture.state.collectAsStateWithLifecycle()
  val recording = mic.partId != null && model.isActiveRecording()
  val beside = recording && rememberSplitRoom()
  val label = if (beside) stringResource(R.string.qlottodk_beside) else if (recording) null else stringResource(R.string.qlottoby_open)
  LaunchedEffect(id, label) {
    val notice = "quaderno-pdf-$id-$label"
    try {
      notices.showForResult(FluidNotification(id = notice, title = "", message = message, durationMillis = 8_000L, replaceGroup = "quaderno-pdf",
        inlineActions = listOfNotNull(label?.let { FluidNotificationAction(it) {
          if (beside) model.openReference(id, authenticator)
          else if (model.session != null) model.switchTo(id, authenticator, carry = false)
          else model.open(id, authenticator)
        } })))
      model.clearPdfNotice(id)
    } finally {
      notices.cancel(notice)
    }
  }
}

/** A finger went over the sheet with a pen in hand, and the sheet scrolled: how to write with it is said once on a device. */
@Composable
private fun FingerNotice(notices: FluidNotificationHostState, draw: () -> Unit, done: () -> Unit) {
  val message = stringResource(R.string.qlottobv_finger_hint)
  val action = stringResource(R.string.qtools_draw_with_finger)
  LaunchedEffect(Unit) {
    notices.showForResult(FluidNotification(id = "quaderno-finger", title = "", message = message, durationMillis = 10_000L,
      inlineActions = listOf(FluidNotificationAction(action, draw))))
    done()
  }
}

private const val UNDO_SECONDS = 8
/** Shorter than the shortest wait before a screen goes off. */
private const val LONG_WORK_MS = 5_000L
/** A lesson left in the middle is offered again for two weeks. */
private const val RESUME_DAYS = 14L
private val BACKUP_TYPES = arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream")
/** Fewer sheets than these are ready before one has read how many they are. */
private const val LONG_PDF = 20

private fun formatBackupDay(atMs: Long, nowMs: Long, locale: java.util.Locale): String {
  val zone = java.time.ZoneId.systemDefault()
  val thenDate = java.time.Instant.ofEpochMilli(atMs).atZone(zone)
  val nowDate = java.time.Instant.ofEpochMilli(nowMs).atZone(zone)
  val skeleton = if (thenDate.year == nowDate.year) "dMMMM" else "dMMMMy"
  val pattern = android.text.format.DateFormat.getBestDateTimePattern(locale, skeleton)
  return thenDate.format(java.time.format.DateTimeFormatter.ofPattern(pattern, locale))
}

/** A phone in landscape is as wide as a small tablet, but there two notes would each have a strip of a sheet. */
@Composable
private fun rememberSplitRoom(): Boolean {
  val size = LocalWindowInfo.current.containerSize
  return with(LocalDensity.current) { size.width.toDp() >= 720.dp && size.height.toDp() >= LOW_WINDOW }
}

@Composable
private fun NotebookPages(
  model: QuadernoViewModel,
  ariaVisible: Boolean,
  authenticator: NoteAuthenticator,
  onOpenLink: ((String) -> Unit)? = null,
  onFingerScrolls: () -> Unit = {},
) {
  val select = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), model::chooseMany)
  val selectTree = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree(), model::chooseFolder)
  val image = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), model::insertImage)
  val pdf = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), model::addPdf)
  val old = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), model::chooseOldLibrary)
  val scope = rememberCoroutineScope()
  val context = LocalContext.current
  val resources = LocalResources.current
  val openOldLibrary = {
    try {
      old.launch(BACKUP_TYPES)
    } catch (_: ActivityNotFoundException) {
      model.message = resources.getString(R.string.qn_import_failed)
    }
  }
  val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
  var allowed by rememberSaveable { mutableStateOf(false) }
  val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
    if (result[Manifest.permission.RECORD_AUDIO] == true) allowed = true
    else model.permissionResult(false)
  }
  LaunchedEffect(lifecycle, allowed) {
    if (allowed && lifecycle == Lifecycle.State.RESUMED) {
      allowed = false
      model.permissionResult(true)
    }
  }
  fun launchMicPermission() {
    if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
      allowed = true
    } else {
      val requested = if (Build.VERSION.SDK_INT >= 33)
        arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
      else arrayOf(Manifest.permission.RECORD_AUDIO)
      permission.launch(requested)
    }
  }
  val active = model.session
  val unsupported = model.unsupportedOpen
  val id = active?.noteId
  val stack = quadernoStack(id ?: unsupported?.info?.id, model.settingsOpen)
  val splitAllowed = rememberSplitRoom()
  // One owner for the window: during a swap two editors are on screen, and the first must not bring the bars back.
  FullScreenBars(model.fullScreen && !model.relocked)
  // MEDIUM-1 · Un singolo listener FrameMetrics per tutta la sessione editor attiva (nessun doppio conteggio in transizione).
  ObserveEditorFrameMetrics(enabled = active != null && !model.relocked)
  var switching by rememberSaveable { mutableStateOf(false) }
  var pickingReference by rememberSaveable { mutableStateOf(false) }
  // The pages which wait for a note to go to, and whether they leave this one.
  var sendingPages by rememberSaveable(id, stateSaver = PagesToSend) { mutableStateOf<Pair<Set<String>, Boolean>?>(null) }
  // M9 / H7 / MEDIUM-4 · Chiude i selettori ⇄ e Affianca al cambio nota, riblocco o restringimento sotto 720 dp.
  // Not at a rotation, which draws all of this again for the same note.
  var pickingFor by rememberSaveable { mutableStateOf("") }
  LaunchedEffect(id, model.relocked, splitAllowed) {
    val now = "$id ${model.relocked}"
    if (pickingFor != now) {
      switching = false
      pickingReference = false
      if (pickingFor.isNotEmpty()) sendingPages = null
      pickingFor = now
    }
    if (!splitAllowed) pickingReference = false
  }
  // N2a · «Nuova nota a pagine» chiede prima il formato.
  PageFormatDialog(
    visible = model.pagedRequest != null && id == null && unsupported == null,
    current = null,
    lastUsed = model.device.lastPagedFormat,
    onPick = { model.choosePagedFormat(it) },
    onDismiss = { model.choosePagedFormat(null) },
  )
  // Lotto 5 · Galleria dei modelli pronti di nota (da biblioteca o widget).
  NoteTemplateSheet(
    visible = model.templateFolder != null && id == null && unsupported == null,
    onPick = model::chooseTemplate,
    onDismiss = model::dismissTemplate,
  )
  RecentNotesSheet(
    visible = switching && id != null && !model.relocked,
    load = model::recentNotes,
    loadFolder = model::folderNotes,
    loadAll = model::allNotes,
    durations = model.catalog.durations,
    loadFolders = model::folderNames,
    activeNoteId = id,
    onPick = { picked ->
      switching = false
      model.switchTo(picked, authenticator)
    },
    onDismiss = { switching = false },
  )
  RecentNotesSheet(
    visible = pickingReference && id != null && !model.relocked && splitAllowed,
    load = model::referenceRecentNotes,
    loadFolder = model::referenceFolderNotes,
    loadAll = model::referenceAllNotes,
    durations = model.catalog.durations,
    loadFolders = model::folderNames,
    activeNoteId = id,
    title = stringResource(R.string.qlotto6_split_picker_title),
    onPick = { picked ->
      pickingReference = false
      model.openReference(picked, authenticator)
    },
    onItself = ({ pickingReference = false; model.openBesideItself() }).takeIf { model.ownPlaces == null },
    onDismiss = { pickingReference = false },
  )
  val sending = sendingPages
  RecentNotesSheet(
    visible = sending != null && id != null && !model.relocked,
    load = model::recentPageTargets,
    loadFolder = model::folderPageTargets,
    loadAll = model::allPageTargets,
    durations = model.catalog.durations,
    loadFolders = model::folderNames,
    activeNoteId = id,
    title = pluralStringResource(if (sending?.second == true) R.plurals.qlottoby_move_title else R.plurals.qlottoby_copy_title,
      sending?.first?.size ?: 1, sending?.first?.size ?: 1),
    onNew = { sendingPages = null; sending?.let { (pages, move) -> model.sendPages(pages, null, move) } },
    onPick = { picked -> sendingPages = null; sending?.let { (pages, move) -> model.sendPages(pages, picked, move) } },
    onDismiss = { sendingPages = null },
  )
  IncomingShareSheet(
    share = model.incomingShare,
    onNewNote = model::applyIncomingShareToNewNote,
    onPickNote = model::applyIncomingShareToNote,
    onDismiss = model::dismissIncomingShare,
  )
  // Indietro (D55 / NUCLEO §5.4): la nota o il documento non apribile torna a chi l'ha aperto, le Impostazioni alla biblioteca.
  val libraryToolbar = remember { LibraryToolbarTouches() }
  val locale = fluidFormatLocale()
  FluidPageHost(
    stack = stack,
    onBack = {
      when {
        model.session != null -> model.close()
        model.unsupportedOpen != null -> model.closeUnsupported()
        else -> model.closeSettings()
      }
    },
    modifier = Modifier.fillMaxSize().fluidGlassModalObscured(descendants = true)
      .libraryToolbarHost(libraryToolbar.takeIf { stack.last() == LIBRARY_PAGE }),
    backSwipe = { FluidBackSwipe.Off }, onSettled = model::settled,
  ) { key ->
    if (key == SETTINGS_PAGE) {
      QuadernoSettingsPage(
        previewTypes = model.device.previewTypes,
        onPreviewTypes = model.device::showPreviewTypes,
        onClose = model::closeSettings,
        theme = model.device.theme,
        onTheme = model.device::chooseTheme,
        defaultDrawWithFinger = model.device.defaultDrawWithFinger,
        onDefaultDrawWithFinger = model.device::chooseDrawWithFinger,
        defaultPaper = model.device.defaultPaper,
        onDefaultPaper = model.device::chooseDefaultPaper,
        defaultSpacing = model.device.defaultSpacing,
        onDefaultSpacing = model.device::chooseDefaultSpacing,
        onClearRecentsAndPositions = model::clearRecentsAndPositions,
        pageScrollMode = model.device.pageScrollMode,
        onPageScrollMode = model.device::choosePageScrollMode,
        fingerTapUndo = model.device.fingerTapUndo,
        onFingerTapUndo = model.device::chooseFingerTapUndo,
        leftHanded = model.device.leftHanded,
        onLeftHanded = model.device::chooseLeftHanded,
        reducedMotion = model.device.reducedMotion,
        onReducedMotion = model.device::chooseReducedMotion,
        lastBackupLabel = model.device.lastBackupVerified,
        onOpenBackupFolder = model::requestBackupFolderPicker,
        onOpenOldLibrary = openOldLibrary,
        wheelQuickAction = model.device.wheelQuickAction,
        onWheelQuickAction = model.device::chooseWheelQuickAction,
        computerStatus = { computerStatus(model.computerLink.linked, model.computerWork.state.collectAsState().value) },
        onComputer = if (model.computerLink.possible) ({ model.showComputer(true) }) else null,
        transcribeLocalMode = model.device.transcribeLocalMode,
        // Nothing on the device can transcribe yet. Whoever had asked for it can still take it back.
        onTranscribeLocalMode = (model.device::chooseTranscribeLocalMode).takeUnless { model.computerLink.possible && model.device.transcribeLocalMode == LocalMode.OFF },
        transcribeOnPc = model.device.transcribeOnPc,
        onTranscribeOnPc = (model.device::chooseTranscribeOnPc).takeUnless { model.computerLink.possible },
        readPurgedCount = model::readPurgedCount,
        onCompactPurged = model::compactPurgedTombstones,
        onRebuildSearchIndex = model::rebuildSearchIndex,
        onRunSelfCheck = model::runSelfCheck,
      )
    } else if (key == LIBRARY_PAGE) {
      val catalog = model.catalog
      val index = remember(catalog) { catalog.notes.associateBy { it.id } }
      // Only whether: the seconds of a recording must not write the library again.
      val recordingActive by remember {
        NotebookCapture.state.map { it.partId != null && it.phase !in setOf(MicPhase.IDLE, MicPhase.STOPPED, MicPhase.FAILED) }.distinctUntilChanged()
      }.collectAsStateWithLifecycle(initialValue = model.isActiveRecording())
      val lastBackupAt = model.device.lastBackupAt
      val hasLegacyBackupLabel = !model.device.lastBackupVerified.isNullOrBlank()
      val snoozedUntil = model.device.backupReminderSnoozedUntil
      NotebookLibrary(
        catalog = catalog,
        onNew = model::create,
        onOpen = { noteId -> model.open(noteId, authenticator) },
        onCover = model::cover,
        onExport = model::startExport,
        onNewPaged = model::requestPaged,
        onManage = { ids, action -> model.manage(ids, action, authenticator) },
        search = model::search,
        onAria = model::ariaFromLibrary,
        onTranscribe = if (model.canTranscribe) model::reviewTranscription else null,
        onImport = { folder ->
          model.importFolder = folder
          try {
            select.launch(arrayOf("*/*"))
          } catch (_: ActivityNotFoundException) {
            model.message = resources.getString(R.string.qn_import_failed)
          }
        },
        preview = { noteId ->
          val info = index[noteId]
          val revision = catalog.revisions[noteId]
          if (info != null && revision != null) {
            NoteThumbnail(
              info = info,
              revision = revision,
              store = model.store,
              media = model.media,
              unsupported = noteId in catalog.unsupported || !DocumentKind.isSupported(info.kind),
            )
          }
        },
        extras = LibraryExtras(
          read = model.libraryRead,
          navigation = model.libraryNavigation,
          toolbar = libraryToolbar,
          opened = model.device.opened.at,
          recordings = model.recordingsOnly,
          resume = remember(catalog) { System.currentTimeMillis() - RESUME_DAYS * 86_400_000L }.let { since -> { shown ->
            model.leftListening(since, shown)?.let { (note, place) ->
              ResumeListening(note.shownTitle(resources, locale, voice = true), place.heardMs) { model.resumeListening(place, authenticator) }
            }
          } },
          backupReminder = if (recordingActive) null else { activeNotes ->
            val nowMs = model.currentTimeMillis()
            when (val reminder = BackupReminder.evaluate(activeNotes, lastBackupAt, hasLegacyBackupLabel, snoozedUntil, nowMs)) {
              null -> null
              is BackupReminder.Outdated -> BackupReminderAction(
                title = resources.getString(R.string.qlottodq_backup_outdated_title, formatBackupDay(reminder.lastBackupAt, nowMs, locale)),
                subtitle = resources.getQuantityString(R.plurals.qlottodq_backup_outdated_subtitle, reminder.changedNotes, reminder.changedNotes),
                open = model::requestBackupFolderPicker,
                snooze = model::snoozeBackupReminder,
              )
              BackupReminder.NeverBackedUp -> BackupReminderAction(
                title = resources.getString(R.string.qlottodq_backup_never_title),
                subtitle = resources.getString(R.string.qlottodq_backup_never_subtitle),
                open = model::requestBackupFolderPicker,
                snooze = model::snoozeBackupReminder,
              )
            }
          },
          waitingInk = model.waitingInkNotes,
          now = model::currentTimeMillis,
          onOldLibrary = openOldLibrary,
          types = DocumentTypes.available(model.device.previewTypes),
          onSettings = model::openSettings,
          onDeleteFolder = model::deleteFolder,
          onRestoreFolder = model::restoreFolder,
          onEmptyTrash = model::emptyTrash,
          trashDaysLeft = model.trashDaysLeft,
          layout = model.device.layout,
          onLayout = model.device::chooseLayout,
          collapsedFolders = model.device.collapsedFolders,
          onToggleCollapse = model.device::toggleFolderCollapsed,
          onExpandAncestors = model.device::expandAncestors,
          defaultPaper = model.device.defaultPaper,
          defaultSpacing = model.device.defaultSpacing,
          searchDetailed = model::searchDetailed,
          searchDetailedFiltered = model::searchDetailedFiltered,
          searchRevision = model.searchRevision,
          onOpenSearchHit = { jump -> model.openFromSearch(jump, authenticator) },
          initialSearchQuery = model.pendingLibrarySearch,
          initialSearchReading = model.pendingSearchReading,
          onConsumeInitialSearch = { model.consumeLibrarySearch() },
          onScan = model::startScanInFolder,
          onImportFolder = { folder ->
            model.importFolder = folder
            try {
              selectTree.launch(null)
            } catch (_: ActivityNotFoundException) {
              model.message = resources.getString(R.string.qn_import_failed)
            }
          },
          onShare = model::shareNotePdf,
          onShareMany = model::shareNotes,
          onJoin = model::joinNotes,
          onNewTemplate = model::requestTemplate,
          onNewWith = model::createWith,
          viewSort = model.device.viewSort,
          viewSortReversed = model.device.viewSortReversed,
          onViewSort = model.device::chooseViewSort,
          onRename = model::renameNote,
          onRecord = { folder ->
            if (model.requestNewVoiceNote(folder)) launchMicPermission()
          },
          unsupported = catalog.unsupported,
          onDetails = model::openNoteDetails,
          onBatchUpdateTags = model::batchUpdateTags,
          onRenameTag = { from, to, onDone -> model.renameTagGlobally(from, to, onDone) },
          onDeleteTag = { tag, onDone -> model.deleteTagGlobally(tag, onDone) },
        ),
      )
    } else {
      val sessionForKey = active?.takeIf { key == editorPage(it.noteId) }
        ?: model.closing?.takeIf { key == editorPage(it.noteId) }
      val unsupportedForKey = unsupported?.takeIf { key == editorPage(it.info.id) }
        ?: model.closingUnsupported?.takeIf { key == editorPage(it.info.id) }
      if (sessionForKey != null) {
        val session = sessionForKey
        // Only the lock and the title are wanted here: a stroke changes neither, and must not ask the whole screen, with
        // the note at its side, to be written again.
        val editorState = session.state.collectAsStateWithLifecycle()
        val editorLocked by remember(editorState) { derivedStateOf { editorState.value.document.info.locked } }
        val editorTitle by remember(editorState) { derivedStateOf { editorState.value.document.info.title } }
        // H2 · Copre la nota bloccata sia da ribloccata sia durante tutta l'animazione di chiusura (`session !== active`).
        val lockedNow = if (session === active) model.relocked
        else editorLocked || model.closingLocked
        val lockedTitle = editorTitle.ifBlank { stringResource(R.string.note_untitled) }
        // BLOCKER-1 · Usa `visibleReferenceDoc` (verifica `unlockedNoteIds`) + `referenceVisible` reale per inset/chiusura.
        val refDoc = model.visibleReferenceDoc?.takeIf {
          session === active && splitAllowed && !lockedNow && it.info.id != session.noteId
        }
        val ownPlaces = model.ownPlaces?.takeIf { refDoc == null && session === active && splitAllowed && !lockedNow }
        val besideOpen = refDoc != null || ownPlaces != null
        val moveCandidates by produceState<List<NoteInfo>>(
          emptyList(),
          model.catalog,
          session.noteId,
          editorLocked,
        ) {
          value = model.moveRecordingCandidates(session.noteId, editorLocked)
        }
        // A note on its way out keeps its own layout until the animation ends.
        val wholeScreen = remember(session) { booleanArrayOf(model.fullScreen) }
        if (session === active) wholeScreen[0] = model.fullScreen
        val initialDark = when (model.device.theme) {
          ThemeChoice.SYSTEM -> null
          ThemeChoice.LIGHT -> false
          ThemeChoice.DARK -> true
        }
        // A file which cannot be read leaves only the first level, as everywhere else: see notebookFolders().
        val stored = LocalContext.current.libraryPreferences.data
        val readable = remember(stored) {
          stored.catch { if (it is java.io.IOException) emit(dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences()) else throw it }
        }
        val foldersState by readable.collectAsStateWithLifecycle(
          initialValue = dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences(),
        )
        val folderPaths = remember(foldersState) { foldersState.folderPaths() }
        val allLibraryTags = remember(model.catalog, foldersState) { model.allUnlockedTags(foldersState) }
        val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
        var splitWidthPx by remember { mutableIntStateOf(0) }
        var dragRatio by remember { mutableFloatStateOf(model.device.splitRatio) }
        LaunchedEffect(model.device.splitRatio) { dragRatio = model.device.splitRatio }
        val splitResizeCd = stringResource(R.string.qlottoe_split_resize_cd)
        val splitWiderMain = stringResource(R.string.qlottoe_split_wider_main)
        val splitWiderRef = stringResource(R.string.qlottoe_split_wider_ref)
        val splitResetLabel = stringResource(R.string.qlottoe_split_reset)
        FluidLockedContent(
          unlocked = !lockedNow,
          title = lockedTitle,
          onView = { model.unlockActiveNote(authenticator) },
          modifier = Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()),
        ) {
          val beside = remember { BesideWords() }
          Row(Modifier.fillMaxSize().onSizeChanged { splitWidthPx = it.width }) {
            Box(Modifier.weight(if (besideOpen) dragRatio.coerceIn(0.35f, 0.65f) else 1f).fillMaxHeight()) {
              NoteClipboardScope(
                session.noteId, protected = { !model.acceptsClipboard(session, false) },
                allowed = { model.acceptsClipboard(session, editorLocked) },
              ) {
                // The page belongs to the note, its editor to one opening of it. A note which returns while its page
                // still leaves needs a new sheet: the one on screen writes to the session already closed.
                key(session) {
                  NotebookEditor(
                    session = session,
                    reading = model.reading,
                    media = model.media,
                    player = model.player,
                    voiceEdits = model.voiceEdits,
                    listeningPlaces = model.listeningPlaces,
                    onRecord = {
                      model.requestRecordingPermission()
                      launchMicPermission()
                    },
                    onAppendRecording = { recordingId ->
                      model.requestRecordingPermission(appendToRecordingId = recordingId)
                      launchMicPermission()
                    },
                    onMoveRecording = { recordingId, targetNoteId ->
                      model.moveRecording(recordingId, targetNoteId, authenticator)
                    },
                    moveRecordingCandidates = moveCandidates,
                    moveRecordingFolders = folderPaths,
                    onRetrySamsungConversion = model::retrySamsungConversion,
                    onRecover = model::recoverRecording,
                    onKeepLocal = model::keepLocalCopy,
                    onResolveConflict = model::openConflictResolution,
                    onBack = model::close,
                    onEditorInput = model::editorInput,
                    onAddPdf = { here -> scope.launch {
                      if (model.expectPdf(here)) {
                        try {
                          pdf.launch(arrayOf("application/pdf"))
                        } catch (_: android.content.ActivityNotFoundException) {
                          model.addPdf(null)
                          model.message = resources.getString(R.string.qn_import_failed)
                        }
                      }
                    } },
                    onPaper = model::paper,
                    onSpacing = model::spacing,
                    onPaperTint = model::paperTint,
                    onPaperTemplate = model::paperTemplate,
                    pageScrollMode = model.device.pageScrollMode,
                    onPageScrollMode = model.device::choosePageScrollMode,
                    fingerTapUndo = model.device.fingerTapUndo,
                    leftHanded = model.device.leftHanded,
                    onImage = { center ->
                      model.expectImage(center)
                      try {
                        image.launch(arrayOf("image/*"))
                      } catch (_: ActivityNotFoundException) {
                        model.insertImage(null)
                        model.message = resources.getString(R.string.qn_photo_failed)
                      }
                    },
                    onIncomingPhoto = model::receivePhoto,
                    onDroppedFiles = model::receiveShare,
                    onNotice = model::say,
                    onNoticeText = { model.message = it },
                    onExport = { model.startExport(listOf(session.state.value.document.info.id)) },
                    onPrint = model::preparePrint,
                    onAria = model::ariaFromPage,
                    ariaVisible = ariaVisible,
                    onTranscribe = if (model.canTranscribe) model::transcribeAll else null,
                    onSwitch = { switching = true },
                    initialDark = initialDark,
                    defaultDrawWithFinger = model.device.defaultDrawWithFinger,
                    onDrawWithFinger = model.device::chooseDrawWithFinger,
                    textHighlight = model.device.textHighlight,
                    onTextHighlight = model.device::chooseTextHighlight,
                    printedHighlight = model.device.printedHighlight,
                    onPrintedHighlight = model.device::choosePrintedHighlight,
                    beside = beside,
                    onFingerScrolls = onFingerScrolls,
                    onPen = model.device::fingerExplained,
                    searchJump = model.pendingSearchJump,
                    canVisitSearchJump = { model.canVisit(session, it) },
                    onConsumeSearchJump = model::consumeSearchJump,
                    onSearchAllNotes = model::searchAllNotesFromEditor,
                    onToggleLock = { model.toggleActiveNoteLock(authenticator) },
                    acceptsClipboard = { model.acceptsClipboard(session, it) },
                    onScan = model::startScanInEditor,
                    onTakePhoto = model::takePhoto,
                    onSharePdf = model::shareActivePdf,
                    onSharePage = { model.shareActivePage() },
                    onSharePageRegion = { seen -> model.shareActivePage(seen) },
                    onShareSelection = model::shareSelection,
                    onOpenLink = onOpenLink,
                    referenceOpen = model.referenceDoc != null || model.ownPlaces != null,
                    referenceVisible = besideOpen,
                    splitAvailable = splitAllowed,
                    onOpenReference = { pickingReference = true },
                    onSendPages = { pages, move -> sendingPages = pages to move },
                    onSharePages = model::sharePages,
                    onCloseReference = model::closeReference,
                    editorDrafts = model.editorDrafts,
                    place = model.editorPlace.takeIf { session === active },
                    wheelQuickAction = model.device.wheelQuickAction,
                    allLibraryTags = allLibraryTags,
                    onShowDetails = { model.openNoteDetails(session.noteId) },
                    onShareAudio = model::shareRecordingAudio,
                    onShareTranscript = model::shareRecordingTranscript,
                    loadWaveform = model::loadRecordingWaveform,
                    loadQueueStatuses = model::recordingQueueStatuses,
                    queueVersion = model.transcriptionQueueVersion,
                    computer = model.computerWork.state.takeIf { model.computerLink.linked != null },
                    windowFullScreen = wholeScreen[0],
                    onFullScreen = { model.showFullScreen(session, it) },
                  )
                }
              }
            }
            if (besideOpen) {
              Box(
                modifier = Modifier
                  .width(24.dp)
                  .fillMaxHeight()
                  .semantics {
                    contentDescription = splitResizeCd
                    customActions = listOf(
                      CustomAccessibilityAction(splitWiderMain) {
                        val next = (dragRatio + 0.05f).coerceIn(0.35f, 0.65f)
                        dragRatio = next
                        model.device.chooseSplitRatio(next)
                        true
                      },
                      CustomAccessibilityAction(splitWiderRef) {
                        val next = (dragRatio - 0.05f).coerceIn(0.35f, 0.65f)
                        dragRatio = next
                        model.device.chooseSplitRatio(next)
                        true
                      },
                      CustomAccessibilityAction(splitResetLabel) {
                        dragRatio = 0.56f
                        model.device.chooseSplitRatio(0.56f)
                        true
                      },
                    )
                  }
                  .pointerInput(isRtl) {
                    detectHorizontalDragGestures(
                      onDragEnd = { model.device.chooseSplitRatio(dragRatio) },
                      onDragCancel = { model.device.chooseSplitRatio(dragRatio) },
                    ) { change, dragAmount ->
                      change.consume()
                      val total = splitWidthPx.takeIf { it > 0 }?.toFloat() ?: return@detectHorizontalDragGestures
                      val signed = if (isRtl) -dragAmount else dragAmount
                      dragRatio = (dragRatio + signed / total).coerceIn(0.35f, 0.65f)
                    }
                  }
                  .pointerInput(Unit) {
                    detectTapGestures(onDoubleTap = {
                      dragRatio = 0.56f
                      model.device.chooseSplitRatio(0.56f)
                    })
                  },
                contentAlignment = Alignment.Center,
              ) {
                VerticalDivider(thickness = 1.dp, color = MaterialTheme.colorScheme.outlineVariant)
              }
              Box(Modifier.weight((1f - dragRatio).coerceIn(0.35f, 0.65f)).fillMaxHeight()) {
                val pane: @Composable (NotebookDocument, Boolean) -> Unit = { shown, settled ->
                  ReferenceNotePane(
                    document = shown,
                    reading = ownPlaces ?: model.reading,
                    clipboardAllowed = {
                      if (ownPlaces != null) model.ownPlaces === ownPlaces && model.acceptsClipboard(session, shown.info.locked)
                      else model.visibleReferenceDoc === refDoc && !model.relocked
                    },
                    words = beside,
                    media = model.media,
                    dark = model.referenceDark ?: initialDark ?: isSystemInDarkTheme(),
                    onDark = model::chooseReferenceDark,
                    pageScrollMode = model.device.pageScrollMode,
                    leftHanded = model.device.leftHanded,
                    onSwap = { if (ownPlaces == null) model.swapWithReference(authenticator) else beside.swapPlaces() },
                    onClose = model::closeReference,
                    onNotice = model::say,
                    onOpenLink = onOpenLink,
                    onPickAnother = { pickingReference = true },
                    revealedTapes = model.referenceTapes,
                    onRevealedTapes = { model.keepReferenceTapes(shown.info.id, it) },
                    itself = ownPlaces != null,
                    canRead = if (ownPlaces != null) session::canRead else ({ true }),
                    settled = settled,
                  )
                }
                if (refDoc != null) pane(refDoc, true) else key(session, ownPlaces) { AsItIsWritten(session, pane) }
              }
            }
          }
        }
      } else if (unsupportedForKey != null) {
        // BLOCKER #1 / D54 · Anche i documenti futuri bloccati restano coperti da FluidLockedContent (riblocco + chiusura).
        val lockedNow = unsupportedForKey.info.locked && (model.unsupportedRelocked || unsupportedForKey !== unsupported)
        val lockedTitle = unsupportedForKey.info.title.ifBlank { stringResource(R.string.note_untitled) }
        FluidLockedContent(
          unlocked = !lockedNow,
          title = lockedTitle,
          onView = { model.unlockUnsupportedDocument(authenticator) },
          modifier = Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()),
        ) {
          UnsupportedDocumentPage(
            document = unsupportedForKey,
            onBack = model::closeUnsupported,
          )
        }
      }
    }
  }
  BackHandler(model.busy) {}
}

@Composable
internal fun conversionMessage(notice: ConversionNotice, hasSource: Boolean): String {
  val lines = mutableListOf(stringResource(if (hasSource) R.string.qn_uncertain else R.string.qn_conversion_without_source))
  if (notice.missingImages > 0 || notice.skippedObjects > 0) {
    lines += stringResource(R.string.qn_skipped, notice.missingImages, notice.skippedObjects)
  }
  if (notice.uncertainTiming) lines += stringResource(R.string.qn_times_unconfirmed)
  return lines.joinToString("\n\n")
}

/**
 * The open note, for whoever only looks at it, and whether its file has all of it. Every word which is typed changes it: a few times a
 * second are enough, and a save which changes nothing is not one of them.
 */
@Composable
private fun AsItIsWritten(session: NotebookSession, content: @Composable (NotebookDocument, Boolean) -> Unit) {
  fun EditingState.settled() = save == SaveState.SAVED || save == SaveState.FAILED
  var shown by remember(session) { mutableStateOf(session.state.value.let { it.document to it.settled() }) }
  LaunchedEffect(session) {
    session.state.collect { latest ->
      val (before, settled) = shown
      val now = latest.document
      if (now.pages === before.pages && now.info == before.info && now.missingMedia == before.missingMedia && latest.settled() == settled) return@collect
      shown = now to latest.settled()
      delay(150)
    }
  }
  content(shown.first, shown.second)
}

private val PagesToSend = Saver<Pair<Set<String>, Boolean>?, ArrayList<String>>(
  save = { it?.let { (pages, move) -> ArrayList(listOf(move.toString()) + pages) } },
  restore = { it.drop(1).toSet() to it.first().toBoolean() },
)

@Composable
private fun NotebookDialogs(model: QuadernoViewModel, authenticator: NoteAuthenticator) {
  val createPn = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(NotebookFormat.PN.mime), model::write)
  val createPdf = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(NotebookFormat.PDF.mime), model::write)
  val createWord = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(NotebookFormat.WORD.mime), model::write)
  val createZip = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(NotebookFormat.ASSISTANT.mime), model::write)
  val createMarkdown = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(NotebookFormat.MARKDOWN.mime), model::write)
  val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree(), model::write)
  val backupTree = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
    model.onBackupFolderPicked(uri)
  }
  val backupFailedText = stringResource(R.string.qlottob_backup_failed)
  LaunchedEffect(model.pendingBackupFolderPicker) {
    if (model.consumeBackupFolderPicker()) {
      try {
        backupTree.launch(null)
      } catch (_: ActivityNotFoundException) {
        model.dismissLocalBackupSheet()
        model.message = backupFailedText
      }
    }
  }
  LocalBackupSheet(
    visible = model.activeBackupTreeUri != null,
    lastVerifiedLabel = model.device.lastBackupVerified,
    busy = model.busy,
    onRunAction = { action, passphrase ->
      model.executeLocalBackup(action, passphrase, authenticator)
    },
    onDismiss = model::dismissLocalBackupSheet,
    folderLabel = model.device.backupTreeLabel,
    catalog = model.backupCatalog,
    selectedGenerationId = model.selectedBackupGenerationId,
    onSelectGeneration = model::selectBackupGeneration,
    onListGenerations = model::loadBackupGenerations,
    onChangeFolder = model::changeBackupFolder,
    onForgetFolder = model::forgetBackupFolder,
  )
  ComputerPanel(
    visible = model.computerShown,
    link = model.computerLink,
    doing = model.computerWork.state,
    automatic = model.device.transcribeOnPc,
    onAutomatic = model.device::chooseTranscribeOnPc,
    onChanged = model.computerWork::look,
    onDismiss = { model.showComputer(false) },
  )
  val details = model.visibleNoteDetails
  NoteDetailsSheet(
    summary = details?.first,
    folderName = details?.second.orEmpty(),
    onDismiss = model::dismissNoteDetails,
  )
  if (model.conflictPromptOpen) {
    val activeState = model.session?.state?.collectAsStateWithLifecycle()?.value
    val activeTitle = activeState?.document?.info?.title.orEmpty()
    ConflictResolutionSheet(
      visible = true,
      noteTitle = activeTitle,
      onKeepLocal = { model.resolveConflictKeepLocal(authenticator) },
      onKeepBoth = model::resolveConflictKeepBoth,
      onUseDisk = { model.resolveConflictUseDisk(authenticator) },
      onDismiss = model::dismissConflictResolution,
      diff = model.conflictDiff,
      loadingDiff = model.conflictDiffLoading,
    )
  }
  // A backup, a hundred files, a long PDF: they take minutes, and a phone which falls asleep would stop them. Who is asked for a
  // fingerprint is awake, or has gone away.
  val working = model.busy && !model.authenticating
  val long by produceState(false, working) {
    value = false
    if (working) {
      kotlinx.coroutines.delay(LONG_WORK_MS)
      value = true
    }
  }
  if (long) {
    val view = LocalView.current
    DisposableEffect(view) {
      view.keepScreenOn = true
      onDispose { view.keepScreenOn = false }
    }
  }
  val message = model.message
  val group = model.batch
  val orders = model.transcriptionReview
  val progress = model.importProgress
  val route = model.transcriptionRoute
  val importing = model.preview
  val comparing = model.samsungReview
  val pending = model.savingIds
  val cancel = stringResource(R.string.qn_cancel)
  when {
    message != null -> FluidAlert(
      onDismissRequest = model::dismissMessage,
      title = if (model.retryDelivery == null) message else stringResource(R.string.qn_save_as),
      message = message.takeIf { model.retryDelivery != null },
      actions = buildList {
        if (model.canRetryPdf) add(FluidAlertAction(stringResource(R.string.qn_retry), model::retryPdf))
        if (model.retryDelivery != null) {
          add(FluidAlertAction(stringResource(R.string.qn_retry_files), model::tryDeliveryAgain))
        }
        add(FluidAlertAction(if (model.retryDelivery == null && !model.canRetryPdf)
          stringResource(R.string.qn_ok) else cancel, model::dismissMessage))
      },
    )
    model.separateInk != null && !model.busy && !model.relocked && !model.activeLocked -> FluidAlert(
      onDismissRequest = model::postponeInk,
      title = stringResource(R.string.qn_ink_copy_prompt),
      message = stringResource(R.string.qn_ink_copy_detail),
      actions = listOf(
        FluidAlertAction(stringResource(R.string.qn_ink_copy_later), model::postponeInk),
        FluidAlertAction(stringResource(R.string.qn_ink_copy_save), model::keepInk, FluidAlertAction.Emphasis.Preferred),
      ),
    )
    orders != null -> TranscriptionReviewPanel(orders, model.busy, model::dismissTranscription,
      { model.reviewTranscription(orders.noteIds) }, { model.confirmTranscription(orders, it) })
    progress != null -> FluidAlert(
      // A touch beside it does not stop what has been going on for minutes.
      onDismissRequest = { if (!model.bringing) model.stopPreparing() },
      title = stringResource(if (model.bringing) R.string.qlottocu_bringing else R.string.qn_batch_check),
      message = stringResource(if (model.bringing) R.string.qlottocu_progress else R.string.qn_batch_progress, progress.first, progress.second),
      actions = listOf(FluidAlertAction(cancel, model::stopPreparing)),
    )
    model.oldLibraryResult != null -> model.oldLibraryResult?.let { OldLibraryResultSheet(it, model::closeOldLibraryResult) }
    model.oldLibrary != null && !model.busy -> model.oldLibrary?.let { OldLibrarySheet(it.second, model::bringOldLibrary, model::closeOldLibrary) }
    group != null && !model.busy ->
      BatchReviewPanel(group, route != null, model::cancelBatch, { model.confirmBatch(it, route) }, route)
    model.comparing -> FluidAlert(
      onDismissRequest = model::stopPreparing,
      title = stringResource(R.string.qn_samsung_compare),
      message = stringResource(R.string.qn_working),
      actions = listOf(FluidAlertAction(cancel, model::stopPreparing)),
    )
    importing != null && comparing != null && !model.busy -> SamsungReviewPanel(
      comparing, { model.compareSamsung(importing, it) }, model::leaveComparison, { model.createUpdatedSamsung(comparing) },
    )
    importing != null && !model.busy -> {
      val compare = model.canCompareSamsung(importing)
      val warnings = importing.legacyWarnings
      val summary = when (importing.kind) {
        IncomingKind.SAMSUNG -> conversionMessage(requireNotNull(importing.documents.single().info.conversion),
          hasSource = importing.documents.single().originals.any { it.mime == "application/sdocx" })
        IncomingKind.VOICE -> stringResource(R.string.qn_voice_intro, importing.documents.single().info.title)
        IncomingKind.PORTABLE -> {
          val count = stringResource(R.string.qn_legacy_count, importing.documents.size)
          if (importing.documents.none { it.info.conversion != null }) count
          else count + "\n\n" + stringResource(R.string.qn_conversion_without_source)
        }
        IncomingKind.LEGACY -> {
          val lines = mutableListOf(stringResource(R.string.qn_legacy_count, importing.documents.size),
            stringResource(R.string.qn_legacy_warning))
          if (LegacyWarning.SECTION_UNKNOWN in warnings) lines += stringResource(R.string.qn_legacy_unknown)
          if (LegacyWarning.SOURCES_MISSING in warnings) lines += stringResource(R.string.qn_legacy_sources)
          if (LegacyWarning.AUDIO_DURATION_UNKNOWN in warnings || LegacyWarning.TIMINGS_PRIVATE_ONLY in warnings) {
            lines += stringResource(R.string.qn_legacy_audio)
          }
          lines.joinToString("\n\n")
        }
        IncomingKind.PUBLISHED -> return
      }
      val details = listOfNotNull(summary,
        if (importing.samsungCheckFailed) stringResource(R.string.qn_source_unknown) else null,
        if (importing.unverifiedRecordings > 0) stringResource(R.string.qn_audio_check) else null,
      ).joinToString("\n\n")
      val confirm = stringResource(if (importing.samsungCheckFailed) R.string.qn_copy_anyway else R.string.qn_copy)
      val title = stringResource(when (importing.kind) {
        IncomingKind.SAMSUNG -> R.string.qn_import_samsung
        IncomingKind.VOICE -> R.string.qn_import_voice
        IncomingKind.PORTABLE -> R.string.qn_import_portable
        else -> R.string.qn_import_legacy
      })
      val count = importing.documents.sumOf { note ->
        note.recordings.count { it.canTranscribe }
      }
      if (compare || route != null && count > 0) FluidGlassSheet(visible = true, onDismissRequest = model::cancelImport, paneTitle = title) {
        var consent by remember(importing, route) { mutableStateOf(false) }
        FluidSheetScaffold(title = title, message = details) {
          if (route != null && count > 0) {
            TranscriptionDestination(count, route)
            FluidToggleRow(title = stringResource(R.string.qn_batch_transcribe), checked = consent,
              onCheckedChange = { consent = it })
          }
          FluidButton(confirm, { model.confirmImport(consent, route) }, fillWidth = true,
            grip = FluidPressGrip.YieldsToScroll)
          if (compare) FluidButton(stringResource(R.string.qn_samsung_compare), { model.compareSamsung(importing) },
            style = FluidButtonStyle.Tinted, fillWidth = true, grip = FluidPressGrip.YieldsToScroll)
          FluidButton(cancel, model::cancelImport, style = FluidButtonStyle.Plain, fillWidth = true,
            grip = FluidPressGrip.YieldsToScroll)
        }
      } else FluidAlert(
        onDismissRequest = model::cancelImport,
        title = title,
        message = details,
        actions = listOf(
          FluidAlertAction(cancel, model::cancelImport),
          FluidAlertAction(confirm, { model.confirmImport() }, FluidAlertAction.Emphasis.Preferred),
        ),
      )
    }
    pending != null -> {
      val multiple = pending.size > 1
      var order by rememberSaveable(pending) { mutableStateOf(false) }
      var paginationPreview by rememberSaveable(pending) { mutableStateOf(false) }
      var previewSheets by remember(pending) {
        mutableStateOf<List<dev.pampa.pampanotes.quaderno.output.ContinuousSheetInfo>>(emptyList())
      }
      val selected = model.exportFormat
      LaunchedEffect(selected, model.exportPreflightError) {
        if (selected != NotebookFormat.PDF || model.exportPreflightError != null) {
          paginationPreview = false
        }
      }
      LaunchedEffect(model.exportPreflight) {
        model.exportPreflight?.continuousSheets?.takeIf { it.isNotEmpty() }?.let {
          previewSheets = it
        }
      }
      val effectiveSeparate = selected.separate(pending.size, model.exportSeparate)
      val exportFailedText = stringResource(R.string.qn_export_failed)
      fun save(type: NotebookFormat, separate: Boolean) {
        val name = model.prepareExport(type, separate) ?: return
        try {
          if (separate) folder.launch(null)
          else when (type) {
            NotebookFormat.PN -> createPn.launch(name)
            NotebookFormat.PDF -> createPdf.launch(name)
            NotebookFormat.WORD -> createWord.launch(name)
            NotebookFormat.MARKDOWN -> createMarkdown.launch(name)
            NotebookFormat.ASSISTANT -> createZip.launch(name)
          }
        } catch (_: ActivityNotFoundException) {
          model.write(null)
          model.message = exportFailedText
        }
      }
      if (order) {
        DeliveryOrder(pending, model.catalog.notes, { order = false }) {
          model.orderExport(it)
          order = false
        }
      } else if (paginationPreview && previewSheets.isNotEmpty()) {
        PdfPaginationPreviewSheet(
          sheets = previewSheets,
          manualBreaks = model.exportPageBreaks,
          onUpdateBreaks = model::updateExportBreaks,
          onResetBreaks = model::resetExportBreaks,
          onDone = { paginationPreview = false },
        )
      } else {
        QuadernoExportSheet(
          ids = pending,
          format = selected,
          separate = effectiveSeparate,
          preflight = model.exportPreflight,
          loading = model.exportPreflightLoading,
          oversizedPolicy = model.exportOversizedPolicy,
          onSelectFormat = model::selectExportFormat,
          onSelectSeparate = model::selectExportSeparate,
          onSelectOversizedPolicy = model::selectExportOversizedPolicy,
          onOpenOrder = { order = true },
          onOpenPaginationPreview = {
            previewSheets = model.exportPreflight?.continuousSheets.orEmpty()
            if (previewSheets.isNotEmpty()) paginationPreview = true
          },
          onConfirm = { save(selected, effectiveSeparate) },
          onDismiss = model::dismissExport,
          preflightError = model.exportPreflightError,
          onShare = model::shareForAssistant,
          onCopyText = model::copyForAssistant,
        )
      }
    }
  }
}
