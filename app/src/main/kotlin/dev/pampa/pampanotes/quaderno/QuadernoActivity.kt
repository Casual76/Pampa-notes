package dev.pampa.pampanotes.quaderno

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.*
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.Surface
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import kotlinx.coroutines.launch
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.booleanResource
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import dev.antigravity.fluidengine.foundation.EngineSettings
import dev.antigravity.fluidengine.foundation.FluidLanguage
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.page.FluidBackSwipe
import dev.antigravity.fluidengine.ui.page.FluidPageHost
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.legacy.LegacyWarning
import dev.pampa.pampanotes.core.quaderno.model.ConversionNotice
import dev.pampa.pampanotes.quaderno.editor.NoteThumbnail
import dev.pampa.pampanotes.quaderno.aria.NotebookAriaPanel
import dev.pampa.pampanotes.quaderno.editor.NotebookEditor
import dev.pampa.pampanotes.quaderno.editor.PageFormatDialog
import dev.pampa.pampanotes.quaderno.library.DocumentTypes
import dev.pampa.pampanotes.quaderno.library.LibraryExtras
import dev.pampa.pampanotes.quaderno.library.NotebookLibrary
import dev.pampa.pampanotes.ui.theme.PampaTheme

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
  }
}

@Composable
internal fun QuadernoApp(model: QuadernoViewModel) {
  val english = booleanResource(R.bool.fluid_labels_english)
  PampaTheme(EngineSettings()) {
    val host = rememberFluidGlassModalHostState()
    val notices = rememberFluidNotificationHostState()
    val backdrop = rememberGlassBackdrop()
    CompositionLocalProvider(
      LocalFluidLanguage provides if (english) FluidLanguage.English else FluidLanguage.Italian,
      LocalFluidLabels provides if (english) FluidLabels.english() else FluidLabels(),
      LocalFluidGlassModalHostState provides host,
      LocalFluidNotificationHostState provides notices,
    ) {
      Box(Modifier.fillMaxSize()) {
        val review by model.aria.state.collectAsStateWithLifecycle()
        Box(Modifier.fillMaxSize().glassBackdropSource(backdrop)) { NotebookPages(model, review != null) }
        if (model.busy) {
          val loading = stringResource(R.string.qn_working)
          LinearProgressIndicator(Modifier.align(Alignment.TopCenter).statusBarsPadding().fillMaxWidth()
            .semantics { contentDescription = loading })
        }
        model.addedPdf?.let { id ->
          LaunchedEffect(id) {
            kotlinx.coroutines.delay(5000L)
            model.clearPdfNotice(id)
          }
          Surface(Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(FluidScreenDefaults.HorizontalPadding),
            shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.inverseSurface) {
            Text(stringResource(R.string.qn_pdf_in_folder), style = MaterialTheme.typography.bodyMedium,
              color = MaterialTheme.colorScheme.inverseOnSurface, modifier = Modifier.padding(FluidMetrics.GlassSpacing)
                .semantics { liveRegion = LiveRegionMode.Polite })
          }
        }
        NotebookDialogs(model)
        review?.let {
          NotebookAriaPanel(it, model.aria::select, model.aria::search, model::openAriaResult,
            model.aria::toggleImage, model.aria::dismiss)
        }
        FluidGlassModalHost(state = host, backdrop = backdrop)
        FluidNotificationHost(state = notices, backdrop = backdrop)
        UndoNotice(model, notices)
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

private const val UNDO_SECONDS = 8

@Composable
private fun NotebookPages(model: QuadernoViewModel, ariaVisible: Boolean) {
  val select = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments(), model::chooseMany)
  val image = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), model::insertImage)
  val pdf = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument(), model::addPdf)
  val scope = rememberCoroutineScope()
  val context = LocalContext.current
  val resources = LocalResources.current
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
  val active = model.session
  val id = active?.noteId
  val stack = quadernoStack(id, model.settingsOpen)
  var switching by rememberSaveable { mutableStateOf(false) }
  // N2a · «Nuova nota a pagine» chiede prima il formato.
  PageFormatDialog(visible = model.pagedRequest != null, current = null,
    onPick = { model.choosePagedFormat(it) }, onDismiss = { model.choosePagedFormat(null) })
  RecentNotesSheet(
    visible = switching && id != null,
    load = model::recentNotes,
    onPick = { picked ->
      switching = false
      model.switchTo(picked)
    },
    onDismiss = { switching = false },
  )
  // Indietro (D55): la nota torna a chi l'ha aperta, le Impostazioni alla biblioteca; la biblioteca risale da sé.
  FluidPageHost(stack = stack, onBack = { if (model.session != null) model.close() else model.closeSettings() },
    modifier = Modifier.fillMaxSize(), backSwipe = { FluidBackSwipe.Off }, onSettled = model::settled) { key ->
    if (key == SETTINGS_PAGE) {
      QuadernoSettingsPage(
        previewTypes = model.device.previewTypes,
        onPreviewTypes = model.device::showPreviewTypes,
        onClose = model::closeSettings,
      )
    } else if (key == LIBRARY_PAGE) {
      val catalog = model.catalog
      val index = remember(catalog) { catalog.notes.associateBy { it.id } }
      NotebookLibrary(
        catalog = catalog,
        onNew = model::create, onOpen = model::open, onCover = model::cover, onExport = model::startExport,
        onNewPaged = model::requestPaged, onManage = model::manage, search = model::search,
        onAria = model::ariaFromLibrary,
        onTranscribe = if (model.canTranscribe) model::reviewTranscription else null,
        onImport = { folder ->
          model.importFolder = folder
          select.launch(arrayOf("*/*"))
        },
        preview = { noteId ->
          val info = index[noteId]
          val revision = catalog.revisions[noteId]
          if (info != null && revision != null) NoteThumbnail(info, revision, model.store, model.media)
        },
        extras = LibraryExtras(
          opened = model.device.opened.at,
          recordings = model.recordingsOnly,
          types = DocumentTypes.available(model.device.previewTypes),
          onSettings = model::openSettings,
          onDeleteFolder = model::deleteFolder,
          onRestoreFolder = model::restoreFolder,
          onEmptyTrash = model::emptyTrash,
          trashDaysLeft = model.trashDaysLeft,
        ),
      )
    } else {
      (active?.takeIf { key == "editor:${it.noteId}" } ?: model.closing?.takeIf { key == "editor:${it.noteId}" })?.let { session ->
        NotebookEditor(
          session = session,
          reading = model.reading,
          media = model.media,
          player = model.player,
          voiceEdits = model.voiceEdits,
          onRecord = {
            model.requestRecordingPermission()
            if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
              allowed = true
            } else {
              val requested = if (Build.VERSION.SDK_INT >= 33)
                arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS)
              else arrayOf(Manifest.permission.RECORD_AUDIO)
              permission.launch(requested)
            }
          },
          onRecover = model::recoverRecording,
          onKeepLocal = model::keepLocalCopy,
          onBack = model::close,
          onEditorInput = model::editorInput,
          onAddPdf = { scope.launch {
            if (model.expectPdf()) {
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
          onImage = { center ->
            model.expectImage(center)
            image.launch(arrayOf("image/*"))
          },
          onIncomingPhoto = model::receivePhoto,
          onNotice = { model.message = resources.getString(it) },
          onNoticeText = { model.message = it },
          onExport = { model.startExport(listOf(session.state.value.document.info.id)) },
          onPrint = model::preparePrint,
          onAria = model::ariaFromPage,
          ariaVisible = ariaVisible,
          onTranscribe = if (model.canTranscribe) model::transcribeAll else null,
          onSwitch = { switching = true },
        )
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

@Composable
private fun NotebookDialogs(model: QuadernoViewModel) {
  val createPn = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(NotebookFormat.PN.mime), model::write)
  val createPdf = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(NotebookFormat.PDF.mime), model::write)
  val createWord = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(NotebookFormat.WORD.mime), model::write)
  val folder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree(), model::write)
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
    orders != null -> TranscriptionReviewPanel(orders, model.busy, model::dismissTranscription,
      { model.reviewTranscription(orders.noteIds) }, { model.confirmTranscription(orders, it) })
    progress != null -> FluidAlert(
      onDismissRequest = model::stopPreparing,
      title = stringResource(R.string.qn_batch_check),
      message = stringResource(R.string.qn_batch_progress, progress.first, progress.second),
      actions = listOf(FluidAlertAction(cancel, model::stopPreparing)),
    )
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
      val dismiss = { model.savingIds = null }
      var format by rememberSaveable(pending) { mutableStateOf<NotebookFormat?>(null) }
      var order by rememberSaveable(pending) { mutableStateOf(false) }
      val selected = format
      val uncertain = model.catalog.notes.any { it.id in pending && it.conversion != null }
      fun save(type: NotebookFormat, separate: Boolean) {
        val name = model.prepareExport(type, separate)
        if (separate) folder.launch(null)
        else when (type) {
          NotebookFormat.PN -> createPn.launch(name)
          NotebookFormat.PDF -> createPdf.launch(name)
          NotebookFormat.WORD -> createWord.launch(name)
        }
      }
      if (selected == null) {
        FluidAlert(
          onDismissRequest = dismiss, title = stringResource(R.string.qn_save_as),
          message = if (uncertain) stringResource(R.string.qn_delivery_incomplete) else null,
          actions = NotebookFormat.entries.map { type ->
            FluidAlertAction(stringResource(type.label), { format = type })
          } + FluidAlertAction(cancel, dismiss),
        )
      } else if (order) {
        DeliveryOrder(pending, model.catalog.notes, { order = false }) {
          model.orderExport(it)
          save(selected, false)
        }
      } else {
        val previous = { format = null }
        FluidAlert(
          onDismissRequest = previous, title = stringResource(selected.label),
          message = stringResource(selected.description),
          actions = buildList {
            add(FluidAlertAction(stringResource(if (multiple) R.string.qn_separate else R.string.qn_save_as), {
              save(selected, multiple)
            }, FluidAlertAction.Emphasis.Preferred))
            if (multiple && selected != NotebookFormat.WORD) {
              add(FluidAlertAction(stringResource(R.string.qn_join), { order = true }))
            }
            add(FluidAlertAction(cancel, previous))
          },
        )
      }
    }
  }
}
