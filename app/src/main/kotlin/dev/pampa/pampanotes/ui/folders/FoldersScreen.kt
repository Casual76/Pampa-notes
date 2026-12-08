package dev.pampa.pampanotes.ui.folders

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.antigravity.fluidengine.ui.fluid.FluidAlert
import dev.antigravity.fluidengine.ui.fluid.FluidAlertAction
import dev.antigravity.fluidengine.ui.fluid.FluidAmbient
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidContextAction
import dev.antigravity.fluidengine.ui.fluid.FluidHeroTone
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.FluidScreenDefaults
import dev.antigravity.fluidengine.ui.fluid.FluidVividCard
import dev.antigravity.fluidengine.ui.fluid.FluidVividEffect
import dev.antigravity.fluidengine.ui.fluid.fluidGridColumns
import dev.antigravity.fluidengine.ui.fluid.fluidGridItems
import dev.antigravity.fluidengine.ui.fluid.icons.Add
import dev.antigravity.fluidengine.ui.fluid.icons.CheckCircle
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.IosShare
import dev.antigravity.fluidengine.ui.fluid.rememberFluidScreenMetrics
import dev.antigravity.fluidengine.ui.fluid.toolbar.FluidSelectionBarPlacement
import dev.antigravity.fluidengine.ui.fluid.toolbar.selection
import dev.antigravity.fluidengine.ui.theme.FluidEmptyState
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.db.FolderRow
import dev.pampa.pampanotes.ui.common.FolderEditorSheet
import dev.pampa.pampanotes.ui.common.NavPreviewCache
import dev.pampa.pampanotes.ui.common.rememberComputerOnly
import dev.pampa.pampanotes.ui.common.rememberOnceOpened
import dev.pampa.pampanotes.ui.common.rememberPullToSync
import dev.pampa.pampanotes.ui.common.folderIconOf
import dev.pampa.pampanotes.ui.common.folderVividColors
import dev.pampa.pampanotes.ui.common.toneFromName
import dev.pampa.pampanotes.core.export.ExportScope
import dev.pampa.pampanotes.ui.export.ExportSheet
import dev.pampa.pampanotes.ui.common.SelectionMark
import dev.pampa.pampanotes.ui.common.rememberSelection
import dev.pampa.pampanotes.ui.common.rememberSelectionLabels
import dev.pampa.pampanotes.ui.folder.SectionMoveAlert

/**
 * Le cartelle, come tessere.
 *
 * Due per riga, ognuna con il suo colore pieno e la sua icona: una materia si riconosce prima di
 * aver letto il nome, ed e' l'unico punto dell'app in cui il colore sta su tutta la superficie
 * invece che sulla sola piastrella — una tessera e' un elemento separato, non una riga in un gruppo.
 */
@Composable
fun FoldersRoute(
  onOpenFolder: (String) -> Unit,
  onImport: () -> Unit,
  viewModel: FoldersViewModel = hiltViewModel(),
) {
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  var editing by remember { mutableStateOf<FolderEdit?>(null) }
  var pendingDelete by remember { mutableStateOf<FolderRow?>(null) }
  var movingToRecordings by remember { mutableStateOf<FolderRow?>(null) }
  val computerOnly = rememberComputerOnly()
  // Tirando giu' la griglia si sincronizza: vedi PullToSync.
  val pull = rememberPullToSync()

  val newLabel = stringResource(R.string.home_new_folder)
  val editLabel = stringResource(R.string.action_edit)
  val deleteLabel = stringResource(R.string.action_delete)
  val exportLabel = stringResource(R.string.action_export)
  val toRecordingsLabel = stringResource(R.string.recordings_move_in)
  val selectLabel = stringResource(R.string.action_select)

  // La selezione delle materie: Storia e Filosofia in un pacchetto solo, ognuna con le sue
  // sottocartelle (`ExportScope.Folders`). Aperta, il tocco su una tessera la sceglie e il segno sta
  // nell'angolo; indietro la chiude.
  val selection = rememberSelection()
  val selectionLabels = rememberSelectionLabels()
  val selecting = selection.active
  val allFolderIds = remember(state.folders) { state.folders.map { it.folder.id } }
  val selectedIds = selection.idsIn(allFolderIds)
  val selectedCount = selectedIds.size
  val subjectsCountLabel = pluralStringResource(R.plurals.selection_export_subjects, selectedCount, selectedCount)
  var activeExportScope by remember { mutableStateOf<ExportScope?>(null) }
  var exitSelectionAfterExport by remember { mutableStateOf(false) }

  // Le colonne dalla misura reale della colonna di contenuto (`FluidScreenMetrics` + `fluidGridItems`),
  // con stima sincrona al primo frame da `BoxWithConstraints` per evitare il flash a 1 colonna.
  val metrics = rememberFluidScreenMetrics()

  BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
    val initialWidth = (maxWidth - 32.dp).coerceAtMost(FluidScreenDefaults.ContentMaxWidth).coerceAtLeast(0.dp)
    val effectiveWidth = if (metrics.contentWidth != Dp.Unspecified) metrics.contentWidth else initialWidth
    val columns = fluidGridColumns(effectiveWidth)

    FluidScreen(
    title = stringResource(R.string.folders_title),
    subtitle = if (selecting) null else stringResource(R.string.folders_subtitle),
    ambient = FluidAmbient(tone = FluidHeroTone.Primary),
    isRefreshing = pull.isRefreshing,
    onRefresh = pull.onRefresh.takeUnless { selecting },
    metrics = metrics,
    toolbar = {
      if (selecting) {
        selection(
          state = selection.engineState,
          count = selectedCount,
          onSelectAll = if (allFolderIds.isNotEmpty()) ({ selection.selectAll(allFolderIds) }) else null,
          onDone = selection::exit,
          placement = FluidSelectionBarPlacement.ReplacingTabBar,
          labels = selectionLabels,
        ) {
          button(
            id = "export",
            icon = FluidIcons.IosShare,
            label = exportLabel,
            caption = exportLabel,
            enabled = selectedCount > 0,
            onClick = {
              // Il nome del pacchetto dice le materie finche' si leggono in una riga («Storia, Filosofia»);
              // oltre, quante sono. Congelato al tocco per non riavviare l'export su sync/riordino.
              val names = state.folders.filter { it.folder.id in selectedIds }.map { it.folder.name }
              val label = if (names.size in 1..3) names.joinToString(", ") else subjectsCountLabel
              exitSelectionAfterExport = true
              activeExportScope = ExportScope.Folders(selectedIds.toList(), label)
            },
          )
        }
      } else {
        button(id = "new-folder", icon = FluidIcons.Add, label = newLabel, onClick = { editing = FolderEdit.New })
        if (!state.isEmpty) {
          overflow {
            button(id = "select", icon = FluidIcons.CheckCircle, label = selectLabel, onClick = { selection.start() })
          }
        }
      }
    },
  ) {
    if (state.isEmpty) {
      item {
        FluidEmptyState(
          title = stringResource(R.string.home_empty_title),
          detail = stringResource(R.string.home_empty_detail),
        )
      }
      item {
        FluidButton(
          text = newLabel,
          onClick = { editing = FolderEdit.New },
          style = FluidButtonStyle.Tinted,
          fillWidth = true,
          modifier = Modifier.fillMaxWidth(),
        )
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
    } else {
      fluidGridItems(
        items = state.folders,
        columns = columns,
        key = { it.folder.id },
        spacing = 12.dp,
      ) { row ->
        FolderTile(
          row = row,
          onComputer = if (computerOnly.folderMarked(row.folder.id)) computerOnly.marker else null,
          modifier = Modifier.fillMaxWidth(),
          selected = if (selecting) row.folder.id in selection else null,
          onClick = {
            if (selecting) selection.toggle(row.folder.id)
            else {
              NavPreviewCache.putFolder(row.folder, personal = false)
              onOpenFolder(row.folder.id)
            }
          },
          contextActions = if (selecting) null else ({
            listOf(
              FluidContextAction(label = editLabel) { editing = FolderEdit.Existing(row) },
              FluidContextAction(label = selectLabel) { selection.start(row.folder.id) },
              // Dove uno lo cerca: tenendo premuta la materia da dare all'assistente.
              FluidContextAction(label = exportLabel) {
                exitSelectionAfterExport = false
                activeExportScope = ExportScope.Folder(row.folder.id)
              },
              computerOnly.folderAction(row.folder.id, row.folder.name),
              // Una cartella che non e' una materia — un viaggio, delle interviste — va nella
              // scheda Registrazioni, con tutto quello che ha dentro.
              FluidContextAction(label = toRecordingsLabel) { movingToRecordings = row },
              FluidContextAction(label = deleteLabel, destructive = true) { pendingDelete = row },
            )
          }),
        )
      }
    }
  }
  }

  movingToRecordings?.let { row ->
    SectionMoveAlert(
      name = row.folder.name,
      toPersonal = true,
      onConfirm = {
        viewModel.moveToRecordings(row.folder.id)
        movingToRecordings = null
      },
      onDismiss = { movingToRecordings = null },
    )
  }

  if (rememberOnceOpened(activeExportScope != null)) {
    ExportSheet(
      scope = activeExportScope,
      onDismiss = {
        val shouldExit = exitSelectionAfterExport
        activeExportScope = null
        exitSelectionAfterExport = false
        if (shouldExit) selection.exit()
      },
    )
  }

  var lastEditing by remember { mutableStateOf(editing) }
  if (editing != null) lastEditing = editing
  val shownExisting = (lastEditing as? FolderEdit.Existing)?.row?.folder
  FolderEditorSheet(
    title = if (shownExisting == null) newLabel else editLabel,
    initialName = shownExisting?.name.orEmpty(),
    initialTone = shownExisting?.tone,
    initialIcon = shownExisting?.icon,
    visible = editing != null,
    onDismiss = { editing = null },
    onConfirm = { name, tone, icon ->
      if (shownExisting == null) viewModel.create(name, tone, icon) else viewModel.update(shownExisting.id, name, tone, icon)
      editing = null
    },
  )

  pendingDelete?.let { row ->
    FluidAlert(
      onDismissRequest = { pendingDelete = null },
      title = stringResource(R.string.folder_delete_title, row.folder.name),
      message = stringResource(R.string.folder_delete_message),
      actions = listOf(
        FluidAlertAction(
          label = deleteLabel,
          emphasis = FluidAlertAction.Emphasis.Destructive,
          onClick = {
            viewModel.delete(row.folder.id)
            pendingDelete = null
          },
        ),
        FluidAlertAction(label = stringResource(R.string.action_cancel), onClick = { pendingDelete = null }),
      ),
    )
  }
}

private sealed interface FolderEdit {
  data object New : FolderEdit
  data class Existing(val row: FolderRow) : FolderEdit
}

@Composable
private fun FolderTile(
  row: FolderRow,
  /** «sul computer» in coda al sottotitolo, se una regola la copre. */
  onComputer: String?,
  modifier: Modifier = Modifier,
  /** In selezione, se e' scelta; `null` fuori dalla selezione, e il segno non c'e'. */
  selected: Boolean? = null,
  onClick: () -> Unit,
  contextActions: (() -> List<FluidContextAction>)?,
) {
  val colors = folderVividColors(toneFromName(row.folder.tone))

  FluidVividCard(
    colors = colors,
    modifier = modifier.aspectRatio(1.15f),
    // Le righe del quaderno su tutte, perche' non sono una decorazione: sono quello che una materia
    // e', un raccoglitore di appunti. Il luccichio invece su tutte sarebbe carta da parati.
    effect = FluidVividEffect.Ruled,
    onClick = onClick,
    contextActions = contextActions,
  ) {
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
      Icon(
        imageVector = folderIconOf(row.folder.icon),
        contentDescription = null,
        tint = colors.content,
        modifier = Modifier.size(30.dp),
      )
      // Il segno nel colore del testo della tessera: l'accento dell'app sopra un colore pieno non si
      // leggerebbe, e ogni tessera ha gia' il suo.
      if (selected != null) {
        Box(modifier = Modifier.weight(1f))
        SelectionMark(selected, tint = colors.content)
      }
    }
    Box(modifier = Modifier.weight(1f))
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
      Text(
        text = row.folder.name,
        style = MaterialTheme.typography.titleMedium,
        color = colors.content,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
      )
      Text(
        text = tileSubtitle(row).let { if (onComputer != null) "$it · $onComputer" else it },
        style = MaterialTheme.typography.labelMedium,
        color = colors.content.copy(alpha = 0.86f),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    }
  }
}

@Composable
private fun tileSubtitle(row: FolderRow): String {
  val parts = buildList {
    if (row.noteCount > 0) add(pluralStringResource(R.plurals.folder_note_count, row.noteCount, row.noteCount))
    if (row.childCount > 0) add(pluralStringResource(R.plurals.folder_child_count, row.childCount, row.childCount))
  }
  return if (parts.isEmpty()) stringResource(R.string.folder_empty_meta) else parts.joinToString(" · ")
}
