package dev.pampa.pampanotes.ui.recordings

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.antigravity.fluidengine.security.FluidLockedContent
import dev.antigravity.fluidengine.security.rememberFluidSystemAuthenticator
import dev.antigravity.fluidengine.vault.VaultAuthResult
import kotlinx.coroutines.launch
import dev.antigravity.fluidengine.ui.fluid.FluidAlert
import dev.antigravity.fluidengine.ui.fluid.FluidAlertAction
import dev.antigravity.fluidengine.ui.fluid.FluidAmbient
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidContextAction
import dev.antigravity.fluidengine.ui.fluid.FluidHero
import dev.antigravity.fluidengine.ui.fluid.FluidHeroMetric
import dev.antigravity.fluidengine.ui.fluid.FluidHeroTone
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.FluidSectionFootnote
import dev.antigravity.fluidengine.ui.fluid.FluidSectionHeader
import dev.antigravity.fluidengine.ui.fluid.icons.Add
import dev.antigravity.fluidengine.ui.fluid.icons.CheckCircle
import dev.antigravity.fluidengine.ui.fluid.icons.Computer
import dev.antigravity.fluidengine.ui.fluid.icons.Delete
import dev.antigravity.fluidengine.ui.fluid.icons.Description
import dev.antigravity.fluidengine.ui.fluid.icons.DriveFileMove
import dev.antigravity.fluidengine.ui.fluid.icons.Edit
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Folder
import dev.antigravity.fluidengine.ui.fluid.icons.GraphicEq
import dev.antigravity.fluidengine.ui.fluid.icons.IosShare
import dev.antigravity.fluidengine.ui.fluid.icons.Mic
import dev.antigravity.fluidengine.ui.fluid.icons.PhoneAndroid
import dev.antigravity.fluidengine.ui.fluid.icons.PlayArrow
import dev.antigravity.fluidengine.ui.fluid.icons.SwapHoriz
import dev.antigravity.fluidengine.ui.fluid.toolbar.FluidButtonRole
import dev.antigravity.fluidengine.ui.fluid.toolbar.FluidSelectionBarPlacement
import dev.antigravity.fluidengine.ui.fluid.toolbar.FluidToolbarPlacement
import dev.antigravity.fluidengine.ui.fluid.toolbar.selection
import dev.antigravity.fluidengine.ui.theme.FluidEmptyState
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.theme.FluidStatusBadge
import dev.antigravity.fluidengine.ui.theme.FluidTone
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.model.Dates
import dev.pampa.pampanotes.core.db.FolderRow
import dev.pampa.pampanotes.core.export.ExportScope
import dev.pampa.pampanotes.core.settings.TranscriptionProviderId
import dev.pampa.pampanotes.ui.common.ComputerOnlyConfirmAlert
import dev.pampa.pampanotes.core.stats.StatsFormat
import dev.pampa.pampanotes.ui.common.FolderEditorSheet
import dev.pampa.pampanotes.ui.common.Formats
import dev.pampa.pampanotes.ui.common.folderIconOf
import dev.pampa.pampanotes.ui.common.jobBadgeLabel
import dev.pampa.pampanotes.ui.common.rememberPullToSync
import dev.pampa.pampanotes.ui.common.toneFromName
import dev.pampa.pampanotes.ui.export.ExportSheet
import dev.pampa.pampanotes.ui.common.SelectionMark
import dev.pampa.pampanotes.ui.common.rememberSelection
import dev.pampa.pampanotes.ui.common.rememberSelectionLabels
import dev.pampa.pampanotes.ui.folder.SectionMoveAlert

import dev.antigravity.fluidengine.ui.fluid.FluidTextField
import dev.antigravity.fluidengine.ui.fluid.fluidGlassGroups
import dev.pampa.pampanotes.core.repo.PersonalScope
import dev.pampa.pampanotes.ui.common.FolderPickerSheet
import dev.pampa.pampanotes.ui.common.rememberComputerOnly
import dev.pampa.pampanotes.ui.common.rememberOnceOpened

/** The same session-first library at the root and inside an optional personal folder. */
@Composable
fun RecordingsRoute(
  onOpenFolder: (String) -> Unit,
  onOpenNote: (String) -> Unit,
  onListenSession: (String) -> Unit,
  onImportInto: (String) -> Unit,
  onRecordVoice: (folderId: String?, folderName: String?) -> Unit = { _, _ -> },
  onBack: (() -> Unit)? = null,
  viewModel: RecordingsViewModel = hiltViewModel(),
) {
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  val recordingsUnlocked by viewModel.recordingsUnlocked.collectAsStateWithLifecycle()
  val sectionLocked = state.lockRecordingsSection && !recordingsUnlocked
  val authenticator = rememberFluidSystemAuthenticator()
  val authScope = rememberCoroutineScope()
  var authError by remember { mutableStateOf<String?>(null) }
  val transcribeAllAsk by viewModel.transcribeAllAsk.collectAsStateWithLifecycle()
  val computerOnlyAsk by viewModel.computerOnlyAsk.collectAsStateWithLifecycle()
  var editing by remember { mutableStateOf<RecordingsFolderEdit?>(null) }
  var pendingFolderDelete by remember { mutableStateOf<FolderRow?>(null) }
  var movingOut by remember { mutableStateOf<FolderRow?>(null) }
  var exporting by remember { mutableStateOf<ExportScope?>(null) }
  var deleting by remember { mutableStateOf<Set<String>?>(null) }
  var moving by remember { mutableStateOf(false) }
  var moveTarget by remember { mutableStateOf<String?>(null) }
  val selection = rememberSelection()
  val selectionLabels = rememberSelectionLabels()
  val selecting = selection.active && !sectionLocked
  LaunchedEffect(sectionLocked) {
    if (sectionLocked) {
      selection.exit()
      editing = null
      pendingFolderDelete = null
      movingOut = null
      exporting = null
      deleting = null
      moving = false
      moveTarget = null
    } else {
      authError = null
    }
  }
  val visible = remember(state.recordings, state.query) {
    state.recordings.filter {
      state.query.isBlank() || it.session.session.title.contains(state.query, true) ||
        it.note.title.contains(state.query, true) || it.session.session.date.contains(state.query, true)
    }
  }
  val visibleRecordingIds = remember(visible) { visible.map { it.id } }
  val selected = RecordingCatalog.selected(selection.idsIn(visibleRecordingIds), visibleRecordingIds)
  val pull = rememberPullToSync()
  val computerOnly = rememberComputerOnly()
  val newFolderLabel = stringResource(R.string.rv2_new_folder)
  val importLabel = stringResource(R.string.rv2_import)
  val recordLabel = stringResource(R.string.recorder_action_record)
  val defaultFolderName = stringResource(R.string.recordings_title)
  val authFailedLabel = stringResource(R.string.security_auth_failed)
  val authUnavailableLabel = stringResource(R.string.security_recordings_unavailable)
  val screenTitle = state.folder?.name ?: defaultFolderName
  val editLabel = stringResource(R.string.action_edit)
  val exportLabel = stringResource(R.string.action_export)
  val deleteLabel = stringResource(R.string.action_delete)
  val materialLabel = stringResource(R.string.rv2_associated_material)
  val transcribeLabel = stringResource(R.string.selection_transcribe)
  val moveLabel = stringResource(R.string.selection_move)
  val toSchoolLabel = stringResource(R.string.recordings_move_out)
  val keepHereLabel = stringResource(R.string.recordings_keep_here)
  val computerOnlyLabel = stringResource(R.string.recordings_computer_only)
  val selectLabel = stringResource(R.string.action_select)
  val anyPending = visible.any { it.id in selected && it.worthTranscribing > 0 && it.job == null }
  val importAction = { viewModel.prepareImport(defaultFolderName, onImportInto) }
  val materials = state.materials.filter { state.query.isBlank() || it.note.title.contains(state.query, true) || it.note.body.contains(state.query, true) }

  val folderComputerAction = state.folder?.let { computerOnly.folderAction(it.id, it.name) }

  FluidScreen(
    title = if (sectionLocked) defaultFolderName else screenTitle,
    subtitle = null,
    onBack = onBack,
    ambient = FluidAmbient(tone = FluidHeroTone.Secondary),
    isRefreshing = pull.isRefreshing && !sectionLocked,
    onRefresh = pull.onRefresh.takeUnless { selecting || sectionLocked },
    toolbar = {
      if (sectionLocked) {
        // Sezione protetta: nessuna azione visibile prima dello sblocco.
      } else if (selecting) {
        selection(
          state = selection.engineState,
          count = selected.size,
          onSelectAll = if (visibleRecordingIds.isNotEmpty()) ({ selection.selectAll(visibleRecordingIds) }) else null,
          onDone = selection::exit,
          placement = FluidSelectionBarPlacement.ReplacingTabBar,
          labels = selectionLabels,
        ) {
          button(
            id = "export",
            icon = FluidIcons.IosShare,
            label = exportLabel,
            caption = exportLabel,
            enabled = selected.isNotEmpty(),
            onClick = {
              exporting = ExportScope.Sessions(selected.toList(), defaultFolderName)
              selection.exit()
            },
          )
          if (anyPending) {
            button(
              id = "transcribe",
              icon = FluidIcons.Mic,
              label = transcribeLabel,
              caption = transcribeLabel,
              onClick = {
                viewModel.askTranscribe(selected)
                selection.exit()
              },
            )
          }
          button(
            id = "move",
            icon = FluidIcons.DriveFileMove,
            label = moveLabel,
            caption = moveLabel,
            enabled = selected.isNotEmpty(),
            onClick = { moving = true },
          )
          button(
            id = "delete",
            icon = FluidIcons.Delete,
            label = deleteLabel,
            caption = deleteLabel,
            role = FluidButtonRole.Destructive,
            placement = FluidToolbarPlacement.BottomBar,
            enabled = selected.isNotEmpty(),
            onClick = { deleting = selected },
          )
        }
      } else {
        button(
          id = "record",
          icon = FluidIcons.Mic,
          label = recordLabel,
          onClick = { onRecordVoice(state.folder?.id, state.folder?.name) },
        )
        button(id = "import", icon = FluidIcons.Add, label = importLabel, onClick = importAction)
        overflow {
          button(id = "new-folder", icon = FluidIcons.Folder, label = newFolderLabel, onClick = { editing = RecordingsFolderEdit.New })
          if (state.recordings.isNotEmpty()) {
            button(id = "select", icon = FluidIcons.CheckCircle, label = selectLabel, onClick = { selection.start() })
          }
          state.folder?.let { folder ->
            button(id = "edit", icon = FluidIcons.Edit, label = editLabel, onClick = { editing = RecordingsFolderEdit.Existing(FolderRow(folder, 0, 0)) })
            button(id = "export", icon = FluidIcons.IosShare, label = exportLabel, onClick = { exporting = ExportScope.Folder(folder.id) })
            folderComputerAction?.let { action ->
              button(id = "computer-only", icon = FluidIcons.Computer, label = action.label, enabled = action.enabled, onClick = action.onClick)
            }
            if (folder.parentId == null) {
              button(id = "move-out", icon = FluidIcons.SwapHoriz, label = toSchoolLabel, onClick = { movingOut = FolderRow(folder, 0, 0) })
            }
            button(
              id = "delete-folder",
              icon = FluidIcons.Delete,
              label = deleteLabel,
              role = FluidButtonRole.Destructive,
              onClick = { pendingFolderDelete = FolderRow(folder, 0, 0) },
            )
          }
          if (state.folder == null && !state.mirror) {
            if (state.keepHere) {
              button(
                id = "computer-only-root",
                icon = FluidIcons.Computer,
                label = computerOnlyLabel,
                enabled = state.hasComputer,
                onClick = viewModel::askComputerOnly,
              )
            } else {
              button(id = "keep-here", icon = FluidIcons.PhoneAndroid, label = keepHereLabel, onClick = viewModel::keepHere)
            }
          }
        }
      }
    },
  ) {
    if (sectionLocked) {
      item(key = "recordings-locked") {
        FluidLockedContent(
          unlocked = false,
          title = defaultFolderName,
          message = authError,
          onView = {
            val auth = authenticator
            if (auth == null) {
              authError = authUnavailableLabel
              return@FluidLockedContent
            }
            authScope.launch {
              authError = null
              viewModel.recordingsLock.allowLeaving()
              when (val res = auth.authenticateUser(title = defaultFolderName, subtitle = null, fallback = null)) {
                VaultAuthResult.Success -> {
                  viewModel.recordingsLock.cancelLeaving()
                  viewModel.recordingsLock.unlock()
                }
                VaultAuthResult.Cancelled -> {
                  viewModel.recordingsLock.cancelLeaving()
                }
                is VaultAuthResult.Failed -> {
                  viewModel.recordingsLock.cancelLeaving()
                  authError = res.message.ifBlank { authFailedLabel }
                }
                is VaultAuthResult.Unavailable -> {
                  viewModel.recordingsLock.cancelLeaving()
                  authError = authUnavailableLabel
                }
                VaultAuthResult.Fallback -> {
                  viewModel.recordingsLock.cancelLeaving()
                }
              }
            }
          },
        ) {}
      }
      return@FluidScreen
    }
    if (!selecting && viewModel.folderId == null && state.stats.recordedMs > 0) item(key = "hero") { RecordingsHero(state.stats) }
    if (!selecting && (state.recordings.isNotEmpty() || state.materials.isNotEmpty() || state.query.isNotBlank())) item(key = "search") {
      FluidTextField(value = state.query, onValueChange = viewModel::setQuery, placeholder = stringResource(R.string.rv2_search), modifier = Modifier.fillMaxWidth())
    }
    if (visible.isNotEmpty()) {
      item(key = "recordings-header") { FluidSectionHeader(title = stringResource(R.string.recordings_section_list)) }
      fluidGlassGroups(items = visible, key = "recordings") { item ->
        val checked = item.id in selected
        FluidListRow(
          title = item.session.session.title.ifBlank { item.note.title },
          subtitle = computerOnly.noteSubtitle(item.note.id, item.note.folderId, recordingSubtitle(item)),
          badge = recordingBadge(item),
          tone = if (checked) FluidTone.Primary else FluidTone.Neutral,
          leading = {
            if (selecting) SelectionMark(checked)
            else Icon(imageVector = if (item.session.parts.isEmpty()) FluidIcons.Description else FluidIcons.Filled.PlayArrow, contentDescription = stringResource(R.string.rv2_open_recording))
          },
          onClick = { if (selecting) selection.toggle(item.id) else onListenSession(item.id) },
          contextActions = if (selecting) null else ({
            buildList {
              add(FluidContextAction(label = materialLabel) { onOpenNote(item.note.id) })
              add(FluidContextAction(label = selectLabel) { selection.start(item.id) })
              add(FluidContextAction(label = moveLabel) { selection.start(item.id); moving = true })
              if (item.toTranscribe > 0 && item.job == null) add(FluidContextAction(label = transcribeLabel) { viewModel.askTranscribe(setOf(item.id)) })
              add(FluidContextAction(label = exportLabel) {
                exporting = ExportScope.Sessions(listOf(item.id), item.session.session.title.ifBlank { item.note.title })
              })
              add(FluidContextAction(label = deleteLabel, destructive = true) { deleting = setOf(item.id) })
            }
          }),
        )
      }
    }
    if (!selecting && state.canTranscribeAll) item(key = "transcribe-all") {
      FluidButton(text = stringResource(R.string.home_todo_transcribe_all), onClick = viewModel::askTranscribeAll,
        style = FluidButtonStyle.Tinted, fillWidth = true, leading = { Icon(FluidIcons.Mic, contentDescription = null) })
    }
    if (!selecting && materials.isNotEmpty()) {
      item(key = "material-header") { FluidSectionHeader(title = stringResource(R.string.rv2_materials)) }
      fluidGlassGroups(items = materials, key = "materials") { row ->
        FluidListRow(
          title = row.note.title,
          // Il numero vero delle fonti, non la stessa frase su ogni riga.
          subtitle = if (row.sourceCount > 0) pluralStringResource(R.plurals.note_source_count, row.sourceCount, row.sourceCount) else "",
          leading = { Icon(FluidIcons.Description, contentDescription = null) },
          onClick = { onOpenNote(row.note.id) },
        )
      }
    }
    if (!selecting && state.folders.isNotEmpty()) {
      item(key = "folders-header") { FluidSectionHeader(title = stringResource(R.string.rv2_optional_folders)) }
      fluidGlassGroups(items = state.folders, key = "folders") { row ->
        FluidListRow(
          title = row.folder.name,
          subtitle = pluralStringResource(R.plurals.folder_note_count, row.noteCount, row.noteCount),
          tone = toneFromName(row.folder.tone),
          leading = { Icon(folderIconOf(row.folder.icon), contentDescription = null) },
          onClick = { onOpenFolder(row.folder.id) },
          contextActions = {
            buildList {
              add(FluidContextAction(label = importLabel) { onImportInto(row.folder.id) })
              add(FluidContextAction(label = editLabel) { editing = RecordingsFolderEdit.Existing(row) })
              add(FluidContextAction(label = exportLabel) { exporting = ExportScope.Folder(row.folder.id) })
              add(computerOnly.folderAction(row.folder.id, row.folder.name))
              if (row.folder.parentId == null) add(FluidContextAction(label = toSchoolLabel) { movingOut = row })
              add(FluidContextAction(label = deleteLabel, destructive = true) { pendingFolderDelete = row })
            }
          },
        )
      }
    }
    if (!selecting && !state.loading && visible.isEmpty() && materials.isEmpty()) {
      item(key = "empty") {
        if (state.query.isBlank()) {
          // L'azione dentro lo stato vuoto (registra); importare sta gia' nella barra.
          FluidEmptyState(
            title = stringResource(R.string.recordings_none_title),
            detail = stringResource(R.string.rv2_empty_detail),
            actionLabel = recordLabel,
            onAction = { onRecordVoice(state.folder?.id, state.folder?.name) },
          )
        } else {
          FluidEmptyState(
            title = stringResource(R.string.search_no_results, state.query),
            detail = stringResource(R.string.rv2_empty_detail),
          )
        }
      }
    }
    if (!selecting) item(key = "where") {
      FluidSectionFootnote(text = stringResource(when (state.where) {
        RecordingsWhere.MIRROR -> R.string.recordings_footnote_mirror
        RecordingsWhere.HERE -> R.string.recordings_footnote_here
        RecordingsWhere.COMPUTER -> R.string.recordings_footnote_computer
        RecordingsWhere.NO_ARCHIVE -> R.string.recordings_footnote_no_archive
        RecordingsWhere.NO_COMPUTER -> R.string.recordings_footnote_no_computer
      }))
    }
  }

  if (!sectionLocked) transcribeAllAsk?.let { ask ->
    val custom = ask.provider == TranscriptionProviderId.CUSTOM
    val provider = stringResource(when (ask.provider.id) {
      "custom" -> R.string.provider_custom
      "openrouter" -> R.string.provider_openrouter
      "mistral" -> R.string.provider_mistral
      else -> R.string.provider_groq
    })
    FluidAlert(
      onDismissRequest = viewModel::dismissTranscribeAll,
      title = pluralStringResource(R.plurals.recordings_transcribe_all_title, ask.sessionIds.size, ask.sessionIds.size),
      message = listOfNotNull(
        stringResource(R.string.rv2_transcribe_message, Formats.durationShort(ask.durationMs), provider),
        if (custom) null else stringResource(R.string.recordings_transcribe_all_cloud),
        if (ask.skippedSilent > 0) stringResource(R.string.recordings_transcribe_all_skipped) else null,
      ).joinToString(" "),
      actions = listOf(
        FluidAlertAction(label = transcribeLabel, emphasis = FluidAlertAction.Emphasis.Preferred, onClick = viewModel::confirmTranscribeAll),
        FluidAlertAction(label = stringResource(R.string.action_cancel), onClick = viewModel::dismissTranscribeAll),
      ),
    )
  }
  if (!sectionLocked) computerOnlyAsk?.let { preview ->
    ComputerOnlyConfirmAlert(title = stringResource(R.string.computer_only_confirm_title, stringResource(R.string.recordings_title)),
      preview = preview, onConfirm = viewModel::confirmComputerOnly, onDismiss = viewModel::dismissComputerOnly, confirmLabel = computerOnlyLabel)
  }
  var lastEditing by remember { mutableStateOf(editing) }
  if (editing != null) lastEditing = editing
  val shownExisting = (lastEditing as? RecordingsFolderEdit.Existing)?.row?.folder
  FolderEditorSheet(
    title = if (shownExisting == null) newFolderLabel else editLabel,
    initialName = shownExisting?.name.orEmpty(),
    initialTone = shownExisting?.tone,
    initialIcon = shownExisting?.icon,
    visible = editing != null,
    placeholder = stringResource(R.string.recordings_folder_placeholder),
    onDismiss = { editing = null },
    onConfirm = { name, tone, icon ->
      if (shownExisting == null) viewModel.createFolder(name, tone, icon) else viewModel.updateFolder(shownExisting.id, name, tone, icon)
      editing = null
    },
  )
  if (rememberOnceOpened(exporting != null)) {
    ExportSheet(scope = exporting, onDismiss = { exporting = null })
  }
  deleting?.let { ids ->
    FluidAlert(onDismissRequest = { deleting = null }, title = stringResource(R.string.rv2_delete_title),
      message = pluralStringResource(R.plurals.rv2_delete_message, ids.size, ids.size),
      actions = listOf(
        FluidAlertAction(label = deleteLabel, emphasis = FluidAlertAction.Emphasis.Destructive, onClick = {
          viewModel.deleteRecordings(ids); deleting = null; selection.exit()
        }),
        FluidAlertAction(label = stringResource(R.string.action_cancel), onClick = { deleting = null }),
      ))
  }
  FolderPickerSheet(
    title = moveLabel,
    folders = state.allFolders,
    excludeId = state.folder?.id,
    visible = moving,
    personalFolderIds = PersonalScope.folderIds(state.allFolders),
    onDismiss = { moving = false },
    onPick = { target -> moving = false; moveTarget = target },
  )
  moveTarget?.let { target ->
    RecordingMoveAlert(name = state.allFolders.firstOrNull { it.id == target }?.name.orEmpty(),
      toPersonal = PersonalScope.isPersonal(target, state.allFolders), count = selected.size,
      onDismiss = { moveTarget = null }, onConfirm = {
        viewModel.moveRecordings(selected, target); moveTarget = null; selection.exit()
      })
  }
  movingOut?.let { row ->
    SectionMoveAlert(name = row.folder.name, toPersonal = false, onDismiss = { movingOut = null }, onConfirm = {
      viewModel.moveToSchool(row.folder.id); movingOut = null
      if (row.folder.id == viewModel.folderId) onBack?.invoke()
    })
  }
  pendingFolderDelete?.let { row ->
    FluidAlert(onDismissRequest = { pendingFolderDelete = null }, title = stringResource(R.string.folder_delete_title, row.folder.name),
      message = stringResource(R.string.rv2_delete_folder_message), actions = listOf(
        FluidAlertAction(label = deleteLabel, emphasis = FluidAlertAction.Emphasis.Destructive, onClick = {
          viewModel.deleteFolder(row.folder.id); pendingFolderDelete = null
          if (row.folder.id == viewModel.folderId) onBack?.invoke()
        }),
        FluidAlertAction(label = stringResource(R.string.action_cancel), onClick = { pendingFolderDelete = null }),
      ))
  }
}

private sealed interface RecordingsFolderEdit {
  data object New : RecordingsFolderEdit
  data class Existing(val row: FolderRow) : RecordingsFolderEdit
}

@Composable
private fun RecordingMoveAlert(name: String, toPersonal: Boolean, count: Int, onConfirm: () -> Unit, onDismiss: () -> Unit) {
  val where by hiltViewModel<dev.pampa.pampanotes.ui.common.ComputerOnlyViewModel>().state.collectAsStateWithLifecycle()
  FluidAlert(onDismissRequest = onDismiss, title = stringResource(R.string.selection_move),
    message = listOfNotNull(
      pluralStringResource(R.plurals.rv2_move_message, count, count, name),
      if (toPersonal) null else stringResource(R.string.rv2_move_school),
      if (!toPersonal && where.personalOnComputer) stringResource(R.string.recordings_move_out_files) else null,
    ).joinToString(" "),
    actions = listOf(
      FluidAlertAction(label = stringResource(R.string.selection_move), emphasis = FluidAlertAction.Emphasis.Preferred, onClick = onConfirm),
      FluidAlertAction(label = stringResource(R.string.action_cancel), onClick = onDismiss),
    ))
}

/**
 * I numeri della sezione: il grande e' quanto si e' registrato, perche' qui l'audio viene prima del
 * testo; sotto quanto e' gia' trascritto, le parole e la velocita'. Una tessera senza niente di vero
 * da dire non c'e', come nella home.
 */
@Composable
private fun RecordingsHero(stats: RecordingsStats) {
  val transcription = stats.transcription
  FluidHero(
    tone = FluidHeroTone.Secondary,
    eyebrow = stringResource(R.string.recordings_hero_eyebrow),
    value = Formats.durationShort(stats.recordedMs),
    title = stringResource(R.string.recordings_hero_title),
    description = if (transcription.lessons > 0) {
      pluralStringResource(
        R.plurals.recordings_hero_description,
        transcription.lessons,
        Formats.durationShort(transcription.transcribedMs),
        transcription.lessons,
      )
    } else {
      stringResource(R.string.recordings_hero_description_none)
    },
    icon = FluidIcons.GraphicEq,
    metrics = buildList {
      if (transcription.transcribedMs > 0) {
        add(FluidHeroMetric(label = stringResource(R.string.recordings_metric_transcribed), value = Formats.durationShort(transcription.transcribedMs)))
      }
      if (stats.words > 0) {
        add(FluidHeroMetric(label = stringResource(R.string.home_metric_words), value = Formats.compact(stats.words)))
      }
      transcription.speed?.let { speed ->
        add(FluidHeroMetric(label = stringResource(R.string.home_stats_speed_label), value = StatsFormat.factor(speed.average)))
      }
    },
  )
}

@Composable
private fun recordingSubtitle(item: RecordingItem): String = buildList {
  // Il giorno detto come si dice («ieri», «12 mar»), non la data ISO salvata.
  val date = item.session.session.date
  add(Dates.parseOrNull(date)?.let { Formats.relativeDate(it) } ?: date)
  item.folder?.name?.let(::add)
  if (item.session.parts.isNotEmpty()) add(Formats.durationShort(item.session.durationMs))
}.joinToString(" · ")

@Composable
private fun recordingBadge(item: RecordingItem): (@Composable () -> Unit)? {
  val (label, tone) = when {
    item.job != null -> jobBadgeLabel(item.job) to FluidTone.Primary
    item.elsewhere != null -> stringResource(R.string.transcribing_elsewhere, item.elsewhere.device) to FluidTone.Primary
    item.toTranscribe > 0 && item.failed?.errorCode == "no_speech" -> stringResource(R.string.recordings_silent) to FluidTone.Neutral
    item.toTranscribe > 0 && item.failed != null -> stringResource(R.string.recordings_failed) to FluidTone.Danger
    item.toTranscribe > 0 -> stringResource(R.string.note_to_transcribe) to FluidTone.Warning
    item.session.session.activeTranscriptId != null -> stringResource(R.string.recordings_transcribed) to FluidTone.Success
    else -> return null
  }
  return { FluidStatusBadge(label = label, tone = tone) }
}
