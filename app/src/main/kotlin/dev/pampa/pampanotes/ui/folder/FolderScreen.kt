package dev.pampa.pampanotes.ui.folder

import dev.pampa.pampanotes.ui.common.jobBadgeLabel
import dev.pampa.pampanotes.core.db.JobEntity
import androidx.compose.foundation.layout.fillMaxWidth
import dev.pampa.pampanotes.ui.common.ComputerOnlyViewModel
import dev.pampa.pampanotes.core.repo.PersonalScope
import dev.pampa.pampanotes.ui.common.FolderPickerSheet
import dev.pampa.pampanotes.ui.common.SelectionMark
import dev.pampa.pampanotes.ui.common.ConfirmDeleteNotes
import dev.pampa.pampanotes.ui.common.rememberSelection
import dev.pampa.pampanotes.ui.common.rememberSelectionLabels
import dev.pampa.pampanotes.ui.common.rememberComputerOnly
import dev.pampa.pampanotes.ui.common.rememberPullToSync
import dev.pampa.pampanotes.core.transcription.NoteTranscribingElsewhere
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.antigravity.fluidengine.ui.fluid.FluidAlert
import dev.antigravity.fluidengine.ui.fluid.FluidAlertAction
import dev.antigravity.fluidengine.ui.fluid.FluidAmbient
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidContextAction
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.FluidSectionHeader
import dev.antigravity.fluidengine.ui.fluid.FluidTextField
import dev.antigravity.fluidengine.ui.fluid.icons.Add
import dev.antigravity.fluidengine.ui.fluid.icons.CheckCircle
import dev.antigravity.fluidengine.ui.fluid.icons.Cloud
import dev.antigravity.fluidengine.ui.fluid.icons.Computer
import dev.antigravity.fluidengine.ui.fluid.icons.Delete
import dev.antigravity.fluidengine.ui.fluid.icons.Download
import dev.antigravity.fluidengine.ui.fluid.icons.DriveFileMove
import dev.antigravity.fluidengine.ui.fluid.icons.Edit
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Folder
import dev.antigravity.fluidengine.ui.fluid.icons.IosShare
import dev.antigravity.fluidengine.ui.fluid.icons.Mic
import dev.antigravity.fluidengine.ui.fluid.icons.MoreHoriz
import dev.antigravity.fluidengine.ui.fluid.icons.SwapHoriz
import dev.antigravity.fluidengine.ui.fluid.toolbar.FluidButtonRole
import dev.antigravity.fluidengine.ui.fluid.toolbar.FluidSelectionBarPlacement
import dev.antigravity.fluidengine.ui.fluid.toolbar.FluidToolbarPlacement
import dev.antigravity.fluidengine.ui.fluid.toolbar.selection
import dev.antigravity.fluidengine.ui.theme.FluidEmptyState
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.theme.FluidStatusBadge
import dev.antigravity.fluidengine.ui.theme.FluidTone
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.export.ExportScope
import dev.pampa.pampanotes.ui.export.ExportSheet
import dev.pampa.pampanotes.core.db.FolderRow
import dev.pampa.pampanotes.core.db.NoteRow
import dev.pampa.pampanotes.ui.common.FolderEditorSheet
import dev.pampa.pampanotes.ui.common.Formats
import dev.pampa.pampanotes.ui.common.NavPreviewCache
import dev.pampa.pampanotes.ui.common.ReportSubject
import dev.pampa.pampanotes.ui.common.rememberOnceOpened
import dev.pampa.pampanotes.ui.common.asSubject
import dev.pampa.pampanotes.ui.common.ambientToneOf
import dev.pampa.pampanotes.ui.common.folderIconOf
import dev.pampa.pampanotes.ui.common.toneFromName
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaHomeMark
import dev.antigravity.fluidengine.aiui.aria.FluidAskAriaStrings
import dev.antigravity.fluidengine.aiui.aria.rememberFluidAskAriaState
import dev.antigravity.fluidengine.ui.fluid.fluidLanguage
import dev.pampa.pampanotes.ui.aria.AskAriaSession
import dev.pampa.pampanotes.ui.aria.PampaAriaPages
import dev.pampa.pampanotes.ui.aria.PampaAskAriaOverlay
import dev.pampa.pampanotes.ui.aria.rememberAriaUnavailable

@Composable
fun FolderRoute(
  folderId: String,
  onBack: () -> Unit,
  onOpenFolder: (String) -> Unit,
  onOpenNote: (String) -> Unit,
  onImport: () -> Unit,
  onOpenEditor: (String) -> Unit = {},
  /** A2 · «+»: l'editor di una nota nuova in questa cartella, che nasce solo se ci si scrive qualcosa. */
  onNewNote: (folderId: String) -> Unit = {},
  /** Importa dentro questa cartella: e' quello che fa «Importa» in una cartella di Registrazioni. */
  onImportInto: (String) -> Unit = {},
  onListenSession: (String) -> Unit = {},
  onRecordVoice: (folderId: String, folderName: String, personal: Boolean) -> Unit = { _, _, _ -> },
  viewModel: FolderViewModel = hiltViewModel(),
) {
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  if (state.personal) {
    dev.pampa.pampanotes.ui.recordings.RecordingsRoute(
      onOpenFolder = onOpenFolder,
      onOpenNote = onOpenNote,
      onListenSession = onListenSession,
      onImportInto = onImportInto,
      onRecordVoice = { id, name ->
        onRecordVoice(id ?: folderId, name ?: state.folder?.name.orEmpty(), true)
      },
      onBack = onBack,
    )
    return
  }
  val preview = remember(folderId) { NavPreviewCache.folder(folderId) }
  androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
    viewModel.aria.refreshStatus()
  }
  FolderScreen(
    state = state,
    preview = preview,
    ariaSession = viewModel.aria,
    onBack = onBack,
    onOpenFolder = onOpenFolder,
    onOpenNote = onOpenNote,
    // In Registrazioni si importa dove si e': il wizard non propone le materie, e un audio lungo
    // finito in Storia per un tocco distratto sarebbe da ritrovare e spostare.
    onImport = if (state.personal) ({ onImportInto(folderId) }) else onImport,
    onRecordVoice = {
      onRecordVoice(folderId, state.folder?.name.orEmpty(), state.personal)
    },
    onQueryChange = viewModel::setQuery,
    onCreateSubfolder = viewModel::createSubfolder,
    // A2 · Una nota nuova si apre per scriverci, ma nasce solo con la prima riga: un «+» toccato per sbaglio e
    // indietro non lasciano una nota vuota nella cartella, nel database ne' nel sync.
    onCreateNote = { _ -> onNewNote(folderId) },
    onUpdateFolder = viewModel::updateFolder,
    onDeleteFolder = viewModel::deleteFolder,
    onDeleteNote = viewModel::deleteNote,
    onTogglePinned = viewModel::togglePinned,
    onDeleteNotes = viewModel::deleteNotes,
    onMoveNotes = viewModel::moveNotes,
    onTranscribePending = viewModel::transcribePending,
    onSetPersonal = viewModel::setPersonal,
  )
}

@Composable
private fun FolderScreen(
  state: FolderUiState,
  preview: NavPreviewCache.FolderPreview?,
  ariaSession: AskAriaSession,
  onBack: () -> Unit,
  onOpenFolder: (String) -> Unit,
  onOpenNote: (String) -> Unit,
  onImport: () -> Unit,
  onRecordVoice: () -> Unit,
  onQueryChange: (String) -> Unit,
  onCreateSubfolder: (String, String?, String?) -> Unit,
  onCreateNote: (String) -> Unit,
  onUpdateFolder: (String, String, String?, String?) -> Unit,
  onDeleteFolder: (String) -> Unit,
  onDeleteNote: (String) -> Unit,
  onTogglePinned: (String, Boolean) -> Unit,
  onDeleteNotes: (Collection<String>) -> Unit,
  onMoveNotes: (Collection<String>, String) -> Unit,
  onTranscribePending: (Collection<String>) -> Unit,
  onSetPersonal: (Boolean) -> Unit,
) {
  var creatingFolder by remember { mutableStateOf(false) }
  var cloudSettings by remember { mutableStateOf(false) }
  val cloudSettingsLabel = stringResource(R.string.cloud_folder_title)
  if (rememberOnceOpened(cloudSettings && state.folder != null)) {
    dev.pampa.pampanotes.ui.cloudcost.FolderCloudSheet(
      folderId = state.folder?.id,
      visible = cloudSettings && state.folder != null,
      onDismiss = { cloudSettings = false },
    )
  }
  // «Sposta in Registrazioni» / «Sposta fra le materie»: il valore e' la sezione di arrivo.
  var movingSection by remember { mutableStateOf<Boolean?>(null) }
  // La selezione delle note: la barra in alto diventa quella della selezione, le sottocartelle e
  // la ricerca spariscono, ogni nota e' una riga con il suo segno. Indietro la chiude.
  val selection = rememberSelection()
  val selectionLabels = rememberSelectionLabels()
  val selecting = selection.active
  val visibleNoteIds = remember(state.visibleNotes) { state.visibleNotes.map { it.note.id } }
  val selected = selection.idsIn(visibleNoteIds)
  var pendingDeleteSelection by remember { mutableStateOf<Set<String>?>(null) }
  var movingMany by remember { mutableStateOf(false) }
  // La cartella di arrivo, quando e' dell'altra sezione: si conferma prima di spostare.
  var movingAcross by remember { mutableStateOf<String?>(null) }
  var activeExportScope by remember { mutableStateOf<ExportScope?>(null) }
  var exitSelectionAfterExport by remember { mutableStateOf(false) }
  val exitSelection: () -> Unit = selection::exit
  var renaming by remember { mutableStateOf<FolderRow?>(null) }
  var pendingFolderDelete by remember { mutableStateOf<FolderRow?>(null) }
  var pendingNoteDelete by remember { mutableStateOf<NoteRow?>(null) }
  val computerOnly = rememberComputerOnly()
  // Tirando giu' l'elenco si sincronizza (vedi PullToSync); con la selezione aperta no.
  val pull = rememberPullToSync()

  // Le etichette dei menu si leggono qui: le lambda che le ricevono non sono composable.
  val renameLabel = stringResource(R.string.action_rename)
  val deleteLabel = stringResource(R.string.action_delete)
  val editFolderLabel = stringResource(R.string.folder_edit_this)
  val deleteFolderLabel = stringResource(R.string.folder_delete_this)
  val pinLabel = stringResource(R.string.note_pin)
  val unpinLabel = stringResource(R.string.note_unpin)
  val newNoteLabel = stringResource(R.string.folder_new_note)
  val newSubfolderLabel = stringResource(R.string.folder_new_subfolder)
  val recordLabel = stringResource(R.string.recorder_action_record)
  val importLabel = stringResource(R.string.action_import)
  val exportLabel = stringResource(R.string.action_export)
  val selectLabel = stringResource(R.string.action_select)
  val moveLabel = stringResource(R.string.selection_move)
  val transcribeLabel = stringResource(R.string.selection_transcribe)
  val toRecordingsLabel = stringResource(R.string.recordings_move_in)
  val toSchoolLabel = stringResource(R.string.recordings_move_out)
  val moreLabel = stringResource(R.string.action_more)
  val menuLabels = FolderMenuLabels(
    add = stringResource(R.string.note_menu_add),
    record = recordLabel,
    importFile = importLabel,
    newSubfolder = newSubfolderLabel,
    select = selectLabel,
    folder = stringResource(R.string.folder_menu_folder),
    edit = editFolderLabel,
    cloud = cloudSettingsLabel,
    toRecordings = toRecordingsLabel,
    toSchool = toSchoolLabel,
    delete = deleteFolderLabel,
  )

  val effectivePreview = preview?.takeIf { state.loading && state.folder == null && !state.personal }
  val folderTone = toneFromName(state.folder?.tone ?: effectivePreview?.tone)
  // Entrando in Storia l'app diventa del colore di Storia fin dal fotogramma 1 (senza flash viola).
  // Una cartella di Registrazioni non e' una materia: resta dell'accento dell'app.
  val subject = state.folder?.takeUnless { state.personal }?.asSubject() ?: effectivePreview?.asSubject()
  ReportSubject(subject)

  val selectedRows = state.notes.filter { it.note.id in selected }
  // Quelle che un altro dispositivo sta gia' trascrivendo non contano: «Trascrivi» le salterebbe.
  val anyPending = selectedRows.any { state.toTranscribe(it) > 0 }
  val selectionComputerToggle = if (selecting) computerOnly.selectionToggle(selected, state.folder?.id, afterClick = exitSelection) else null
  val folderComputerAction = state.folder?.let { computerOnly.folderAction(it.id, it.name) }

  // Wave C · «Chiedi ad Aria» sulla materia: nome, numeri e titoli delle note recenti. Mai per una cartella di
  // Registrazioni bloccata (qui non ci arriva, `FolderRoute` la manda a Registrazioni: la regola sta comunque nella pagina).
  val aria = rememberFluidAskAriaState()
  val ariaStatus by ariaSession.status.collectAsStateWithLifecycle()
  val ariaUnavailable = rememberAriaUnavailable(ariaStatus, ariaSession)
  val ariaLanguage = fluidLanguage()
  val ariaStrings = FluidAskAriaStrings.of(ariaLanguage)
  val recordingsLock = dev.pampa.pampanotes.security.LocalRecordingsLock.current
  val personalContentLocked = dev.pampa.pampanotes.security.LocalPersonalContentLocked.current
  val recordingsUnlocked = recordingsLock?.unlocked?.collectAsStateWithLifecycle()?.value == true
  val folderLocked = state.personal && (personalContentLocked || !recordingsUnlocked)
  val ariaPageAt: (() -> dev.antigravity.fluidengine.ai.bridge.assist.AiAssistPage?)? =
    if (state.folder != null && !folderLocked) {
      {
        val liveLocked = state.personal && (personalContentLocked || recordingsLock?.isEffectivelyUnlocked() != true)
        state.folder?.let { folder ->
          PampaAriaPages.forFolder(
            name = folder.name,
            parentPath = state.path.dropLast(1).joinToString(" / ") { it.name },
            noteCount = state.notes.size,
            subfolderCount = state.subfolders.size,
            recentNotes = state.notes.map { PampaAriaPages.FolderNote(it.note.title, it.sessionCount, it.note.updatedAt) },
            personal = state.personal,
            recordingsLocked = liveLocked,
            language = ariaLanguage.tag,
          )
        }
      }
    } else {
      null
    }
  val ariaSuggestions = listOf(
    stringResource(R.string.aria_suggest_folder_recent),
    stringResource(R.string.aria_suggest_folder_plan),
    stringResource(R.string.aria_suggest_folder_gaps),
  )

  FluidScreen(
    title = state.folder?.name ?: effectivePreview?.name ?: if (state.loading) "" else stringResource(R.string.folder_loading),
    subtitle = if (selecting) null else state.path.dropLast(1).joinToString(" / ") { it.name }.takeIf { it.isNotEmpty() },
    onBack = onBack,
    // Il fondale prende il colore della cartella: la pagina e la sua tessera si somigliano.
    ambient = FluidAmbient(tone = ambientToneOf(folderTone)),
    isRefreshing = pull.isRefreshing,
    onRefresh = pull.onRefresh.takeUnless { selecting },
    extraBottomPadding = if (!selecting && aria.isOpen) with(LocalDensity.current) { aria.occupiedHeightPx.toDp() } else 0.dp,
    toolbar = {
      if (selecting) {
        selection(
          state = selection.engineState,
          count = selected.size,
          onSelectAll = if (visibleNoteIds.isNotEmpty()) ({ selection.selectAll(visibleNoteIds) }) else null,
          onDone = exitSelection,
          placement = FluidSelectionBarPlacement.ReplacingTabBar,
          labels = selectionLabels,
        ) {
          if (anyPending) {
            button(
              id = "transcribe",
              icon = FluidIcons.Mic,
              label = transcribeLabel,
              caption = transcribeLabel,
              onClick = { onTranscribePending(selected); exitSelection() },
            )
          }
          button(
            id = "move",
            icon = FluidIcons.DriveFileMove,
            label = moveLabel,
            caption = moveLabel,
            enabled = selected.isNotEmpty(),
            onClick = { movingMany = true },
          )
          button(
            id = "export",
            icon = FluidIcons.IosShare,
            label = exportLabel,
            caption = exportLabel,
            enabled = selected.isNotEmpty(),
            onClick = {
              state.folder?.let { folder ->
                exitSelectionAfterExport = true
                activeExportScope = ExportScope.Notes(selected.toList(), folder.name)
              }
            },
          )
          selectionComputerToggle?.let { toggle ->
            button(
              id = "computer-only",
              icon = FluidIcons.Computer,
              label = toggle.label,
              enabled = toggle.enabled,
              onClick = toggle.onClick,
            )
          }
          button(
            id = "delete",
            icon = FluidIcons.Delete,
            label = deleteLabel,
            caption = deleteLabel,
            role = FluidButtonRole.Destructive,
            placement = FluidToolbarPlacement.BottomBar,
            enabled = selected.isNotEmpty(),
            onClick = { pendingDeleteSelection = selected.toSet() },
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
        // «+» crea la nota e apre subito l'editor: il titolo viene dalla prima riga (`EditorTitles`), senza
        // un avviso che chiede il nome prima di lasciar scrivere.
        button(id = "new-note", icon = FluidIcons.Add, label = newNoteLabel, onClick = { onCreateNote("") })
        // «Esporta» in vista: e' quello che si fa con una materia intera.
        button(
          id = "export",
          icon = FluidIcons.IosShare,
          label = exportLabel,
          onClick = {
            state.folder?.let { folder ->
              exitSelectionAfterExport = false
              activeExportScope = ExportScope.Folder(folder.id)
            }
          },
        )
        // Il resto nel menu «⋯» a strati (`folderOverflowMenu`): Aggiungi ›, Seleziona, Cartella ›, Elimina.
        action(id = "folder-menu", icon = FluidIcons.MoreHoriz, label = moreLabel) {
          folderOverflowMenu(
            labels = menuLabels,
            state = FolderMenuState(
              hasFolder = state.folder != null,
              hasNotes = state.notes.isNotEmpty(),
              personal = state.personal,
              canChangeSection = state.canChangeSection,
              computerOnly = folderComputerAction,
            ),
            callbacks = FolderMenuCallbacks(
              onRecord = onRecordVoice,
              onImport = onImport,
              onNewSubfolder = { creatingFolder = true },
              onSelect = { selection.start() },
              onEdit = { state.folder?.let { renaming = FolderRow(it, 0, 0) } },
              onCloud = { cloudSettings = true },
              onMoveSection = { movingSection = !state.personal },
              onDelete = { state.folder?.let { pendingFolderDelete = FolderRow(it, 0, 0) } },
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
      item {
        FluidListGroup {
          state.visibleNotes.forEachIndexed { index, row ->
            if (index > 0) FluidListDivider()
            val checked = row.note.id in selected
            FluidListRow(
              title = row.note.title,
              subtitle = computerOnly.noteSubtitle(row.note.id, row.note.folderId, noteSubtitle(row)),
              meta = Formats.relativeDate(row.note.updatedAt),
              badge = noteBadge(state.toTranscribe(row), state.elsewhere[row.note.id], state.jobs[row.note.id]),
              tone = if (checked) FluidTone.Primary else FluidTone.Neutral,
              leading = { SelectionMark(checked) },
              onClick = { selection.toggle(row.note.id) },
            )
          }
        }
      }
      return@FluidScreen
    }

    if (state.notes.size >= SEARCH_THRESHOLD) {
      item {
        FluidTextField(
          value = state.query,
          onValueChange = onQueryChange,
          placeholder = stringResource(R.string.folder_search_placeholder),
          modifier = Modifier.fillMaxWidth(),
        )
      }
    }

    if (state.subfolders.isNotEmpty()) {
      item { FluidSectionHeader(title = stringResource(R.string.home_section_folders)) }
      item {
        FluidListGroup {
          state.subfolders.forEachIndexed { index, row ->
            if (index > 0) FluidListDivider()
            FluidListRow(
              title = row.folder.name,
              subtitle = computerOnly.folderSubtitle(row.folder.id, folderSubtitle(row)),
              tone = toneFromName(row.folder.tone),
              onClick = {
                NavPreviewCache.putFolder(row.folder, personal = state.personal)
                onOpenFolder(row.folder.id)
              },
              contextActions = {
                listOf(
                  FluidContextAction(label = renameLabel) { renaming = row },
                  FluidContextAction(label = exportLabel) {
                    exitSelectionAfterExport = false
                    activeExportScope = ExportScope.Folder(row.folder.id)
                  },
                  computerOnly.folderAction(row.folder.id, row.folder.name),
                  FluidContextAction(label = deleteLabel, destructive = true) { pendingFolderDelete = row },
                )
              },
            )
          }
        }
      }
    }

    val notes = state.visibleNotes
    if (notes.isNotEmpty()) {
      if (state.subfolders.isNotEmpty()) {
        item { FluidSectionHeader(title = stringResource(R.string.folder_section_notes)) }
      }
      item {
        FluidListGroup {
          notes.forEachIndexed { index, row ->
            if (index > 0) FluidListDivider()
            FluidListRow(
              title = row.note.title,
              subtitle = computerOnly.noteSubtitle(row.note.id, row.note.folderId, noteSubtitle(row)),
              eyebrow = if (row.note.pinned) stringResource(R.string.note_pinned) else null,
              meta = Formats.relativeDate(row.note.updatedAt),
              badge = noteBadge(state.toTranscribe(row), state.elsewhere[row.note.id], state.jobs[row.note.id]),
              onClick = {
                NavPreviewCache.putNote(row.note, state.folder, personal = state.personal)
                onOpenNote(row.note.id)
              },
              contextActions = {
                listOf(
                  FluidContextAction(label = if (row.note.pinned) unpinLabel else pinLabel) {
                    onTogglePinned(row.note.id, !row.note.pinned)
                  },
                  FluidContextAction(label = selectLabel) { selection.start(row.note.id) },
                  FluidContextAction(label = exportLabel) {
                    exitSelectionAfterExport = false
                    activeExportScope = ExportScope.Note(row.note.id)
                  },
                  computerOnly.noteAction(row.note.id, row.note.folderId, row.note.title),
                  FluidContextAction(label = deleteLabel, destructive = true) { pendingNoteDelete = row },
                )
              },
            )
          }
        }
      }
    }

    if (state.subfolders.isEmpty() && notes.isEmpty() && !state.loading) {
      item {
        if (state.query.isBlank()) {
          // L'azione dentro lo stato vuoto: una nota nuova, aperta subito. Importare sta in «⋯ › Aggiungi».
          FluidEmptyState(
            title = stringResource(R.string.folder_empty_title),
            detail = stringResource(R.string.folder_empty_detail),
            actionLabel = newNoteLabel,
            onAction = { onCreateNote("") },
          )
        } else {
          FluidEmptyState(
            title = stringResource(R.string.search_no_results, state.query),
            detail = stringResource(R.string.folder_empty_detail),
          )
        }
      }
    }
  }

  movingSection?.let { toPersonal ->
    SectionMoveAlert(
      name = state.folder?.name.orEmpty(),
      toPersonal = toPersonal,
      onConfirm = {
        onSetPersonal(toPersonal)
        movingSection = null
      },
      onDismiss = { movingSection = null },
    )
  }

  FolderEditorSheet(
    title = stringResource(R.string.folder_new_subfolder),
    initialName = "",
    initialTone = null,
    initialIcon = null,
    visible = creatingFolder,
    placeholder = if (state.personal) stringResource(R.string.recordings_folder_placeholder) else null,
    onDismiss = { creatingFolder = false },
    onConfirm = { name, tone, icon ->
      onCreateSubfolder(name, tone, icon)
      creatingFolder = false
    },
  )

  if (rememberOnceOpened(activeExportScope != null)) {
    ExportSheet(
      scope = activeExportScope,
      onDismiss = {
        val shouldExit = exitSelectionAfterExport
        activeExportScope = null
        exitSelectionAfterExport = false
        if (shouldExit) exitSelection()
      },
    )
  }

  val personalIds = remember(state.allFolders) { PersonalScope.folderIds(state.allFolders) }
  FolderPickerSheet(
    title = moveLabel,
    folders = state.allFolders,
    excludeId = state.folder?.id,
    visible = movingMany,
    personalFolderIds = personalIds,
    onDismiss = { movingMany = false },
    onPick = { target ->
      movingMany = false
      // Da una sezione all'altra si chiede, come per una cartella: le note escono dalla home (o ci
      // tornano) e i loro file cambiano posto.
      if ((target in personalIds) != state.personal) {
        movingAcross = target
      } else {
        onMoveNotes(selected, target)
        exitSelection()
      }
    },
  )

  movingAcross?.let { target ->
    SectionMoveAlert(
      name = state.allFolders.firstOrNull { it.id == target }?.name.orEmpty(),
      toPersonal = !state.personal,
      noteCount = selected.size,
      onConfirm = {
        movingAcross = null
        onMoveNotes(selected, target)
        exitSelection()
      },
      onDismiss = { movingAcross = null },
    )
  }

  pendingDeleteSelection?.let { ids ->
    ConfirmDeleteNotes(
      count = ids.size,
      onConfirm = {
        onDeleteNotes(ids)
        exitSelection()
      },
      onDismiss = { pendingDeleteSelection = null },
    )
  }

  var lastRenaming by remember { mutableStateOf(renaming) }
  if (renaming != null) lastRenaming = renaming
  FolderEditorSheet(
    title = renameLabel,
    initialName = lastRenaming?.folder?.name.orEmpty(),
    initialTone = lastRenaming?.folder?.tone,
    initialIcon = lastRenaming?.folder?.icon,
    visible = renaming != null,
    onDismiss = { renaming = null },
    onConfirm = { name, tone, icon ->
      lastRenaming?.let { row -> onUpdateFolder(row.folder.id, name, tone, icon) }
      renaming = null
    },
  )

  pendingFolderDelete?.let { row ->
    FluidAlert(
      onDismissRequest = { pendingFolderDelete = null },
      title = stringResource(R.string.folder_delete_title, row.folder.name),
      message = stringResource(R.string.folder_delete_message),
      actions = listOf(
        FluidAlertAction(
          label = deleteLabel,
          emphasis = FluidAlertAction.Emphasis.Destructive,
          onClick = {
            onDeleteFolder(row.folder.id)
            pendingFolderDelete = null
            // La cartella che si sta guardando: dopo, qui non c'e' piu' niente da vedere.
            if (row.folder.id == state.folder?.id) onBack()
          },
        ),
        FluidAlertAction(label = stringResource(R.string.action_cancel), onClick = { pendingFolderDelete = null }),
      ),
    )
  }

  pendingNoteDelete?.let { row ->
    FluidAlert(
      onDismissRequest = { pendingNoteDelete = null },
      title = stringResource(R.string.note_delete_title, row.note.title),
      message = stringResource(R.string.note_delete_message),
      actions = listOf(
        FluidAlertAction(
          label = deleteLabel,
          emphasis = FluidAlertAction.Emphasis.Destructive,
          onClick = {
            onDeleteNote(row.note.id)
            pendingNoteDelete = null
          },
        ),
        FluidAlertAction(label = stringResource(R.string.action_cancel), onClick = { pendingNoteDelete = null }),
      ),
    )
  }
}

/**
 * La conferma di un cambio di sezione: dice dove va la cartella e cosa cambia per i suoi file, che
 * in Registrazioni stanno di serie solo sul computer. Anche da `FoldersScreen` e dalla scheda.
 *
 * Quello che dice dei file dev'essere vero su questo dispositivo: la regola di serie non vale se le
 * Registrazioni si tengono qui, con «tieni tutto anche qui», o senza un computer (vedi
 * `ComputerOnlyScope.personalByDefault`). E vale anche sugli altri dispositivi, che la cartella
 * spostata raggiunge col sync: la frase lo dice, perche' lo spostamento li' non chiede niente.
 */
@Composable
internal fun SectionMoveAlert(
  name: String,
  toPersonal: Boolean,
  onConfirm: () -> Unit,
  onDismiss: () -> Unit,
  /** Note spostate in una cartella dell'altra sezione, invece di una cartella intera: [name] e' quella di arrivo. */
  noteCount: Int = 0,
) {
  val where by hiltViewModel<ComputerOnlyViewModel>().state.collectAsStateWithLifecycle()
  val files = when {
    toPersonal && !where.available -> stringResource(R.string.recordings_move_in_files_no_computer)
    toPersonal && where.mirror -> stringResource(R.string.recordings_move_in_files_mirror)
    toPersonal && where.keepPersonal -> stringResource(R.string.recordings_move_in_files_kept_here)
    toPersonal -> stringResource(R.string.recordings_move_in_files_leave)
    where.personalOnComputer -> stringResource(R.string.recordings_move_out_files)
    else -> null
  }
  val notes = noteCount > 0
  val base = when {
    notes -> stringResource(if (toPersonal) R.string.notes_move_in_message else R.string.notes_move_out_message, name)
    else -> stringResource(if (toPersonal) R.string.recordings_move_in_message else R.string.recordings_move_out_message)
  }
  val title = when {
    notes -> pluralStringResource(if (toPersonal) R.plurals.notes_move_in_title else R.plurals.notes_move_out_title, noteCount, noteCount, name)
    else -> stringResource(if (toPersonal) R.string.recordings_move_in_title else R.string.recordings_move_out_title, name)
  }
  FluidAlert(
    onDismissRequest = onDismiss,
    title = title,
    message = listOfNotNull(base, files).joinToString(" "),
    actions = listOf(
      FluidAlertAction(
        label = when {
          notes -> stringResource(R.string.selection_move)
          else -> stringResource(if (toPersonal) R.string.recordings_move_in else R.string.recordings_move_out)
        },
        emphasis = FluidAlertAction.Emphasis.Preferred,
        onClick = onConfirm,
      ),
      FluidAlertAction(label = stringResource(R.string.action_cancel), onClick = onDismiss),
    ),
  )
}

/** Sopra questa soglia la cartella si cerca invece di scorrerla. */
private const val SEARCH_THRESHOLD = 8

@Composable
private fun folderSubtitle(row: FolderRow): String {
  val parts = buildList {
    if (row.noteCount > 0) add(pluralStringResource(R.plurals.folder_note_count, row.noteCount, row.noteCount))
    if (row.childCount > 0) add(pluralStringResource(R.plurals.folder_child_count, row.childCount, row.childCount))
  }
  return if (parts.isEmpty()) stringResource(R.string.folder_empty_meta) else parts.joinToString(" · ")
}

@Composable
private fun noteSubtitle(row: NoteRow): String {
  val parts = buildList {
    if (row.audioCount > 0) add(Formats.durationShort(row.audioDurationMs))
    if (row.sourceCount > 0) add(pluralStringResource(R.plurals.note_source_count, row.sourceCount, row.sourceCount))
  }
  return if (parts.isEmpty()) stringResource(R.string.note_text_only) else parts.joinToString(" · ")
}

/**
 * «Da trascrivere» se resta qualcosa che nessuno sta trascrivendo; se tutto quello che mancava lo
 * sta trascrivendo un altro dispositivo, dove — e' in corso, non da fare.
 */
@Composable
private fun noteBadge(toTranscribe: Int, elsewhere: NoteTranscribingElsewhere?, job: JobEntity?): (@Composable () -> Unit)? {
  val (label, tone) = when {
    // Un lavoro in coda o in corso qui: «Da trascrivere» diceva di fare una cosa gia' fatta.
    job != null -> jobBadgeLabel(job) to dev.antigravity.fluidengine.ui.theme.FluidTone.Primary
    toTranscribe > 0 -> stringResource(R.string.note_to_transcribe) to dev.antigravity.fluidengine.ui.theme.FluidTone.Warning
    elsewhere != null && elsewhere.untranscribed > 0 ->
      stringResource(R.string.transcribing_elsewhere, elsewhere.device) to dev.antigravity.fluidengine.ui.theme.FluidTone.Primary
    else -> return null
  }
  return {
    dev.antigravity.fluidengine.ui.theme.FluidStatusBadge(label = label, tone = tone)
  }
}
