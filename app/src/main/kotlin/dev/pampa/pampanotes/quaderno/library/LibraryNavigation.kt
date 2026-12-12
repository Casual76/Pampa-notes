package dev.pampa.pampanotes.quaderno.library

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import dev.antigravity.fluidengine.ui.fluid.FluidContextAction
import dev.antigravity.fluidengine.ui.fluid.FluidFloatingTabBar
import dev.antigravity.fluidengine.ui.fluid.FluidFloatingTabBarDefaults
import dev.antigravity.fluidengine.ui.fluid.FluidFloatingTabBarScrollConnection
import dev.antigravity.fluidengine.ui.fluid.FluidSidebarDefaults
import dev.antigravity.fluidengine.ui.fluid.FluidSidebarRow
import dev.antigravity.fluidengine.ui.fluid.FluidSidebarSection
import dev.antigravity.fluidengine.ui.fluid.FluidTabItem
import dev.antigravity.fluidengine.ui.fluid.GlassBackdropState
import dev.antigravity.fluidengine.ui.fluid.icons.Add
import dev.antigravity.fluidengine.ui.fluid.icons.Delete
import dev.antigravity.fluidengine.ui.fluid.icons.Description
import dev.antigravity.fluidengine.ui.fluid.icons.Download
import dev.antigravity.fluidengine.ui.fluid.icons.DriveFileMove
import dev.antigravity.fluidengine.ui.fluid.icons.Edit
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Folder
import dev.antigravity.fluidengine.ui.fluid.icons.Mic
import dev.antigravity.fluidengine.ui.fluid.icons.Settings
import dev.antigravity.fluidengine.ui.fluid.icons.Star
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.ui.common.folderAccent

/** Una riga dell'albero delle cartelle nel cassetto: la cartella e quanto è annidata (0 = sotto «Note»). */
internal data class FolderRow(val id: String, val level: Int)

/** L'albero intero, in profondità, con le sorelle in ordine di nome. Solo le cartelle mostrabili (`forDisplay`). */
internal fun folderRows(library: LibraryPreferences, names: Map<String, String>): List<FolderRow> {
  val children = library.folders.entries.groupBy({ it.value.parentId }, { it.key })
  val rows = mutableListOf<FolderRow>()
  val visited = hashSetOf(NoteInfo.ROOT)
  fun visit(parent: String, level: Int) {
    for (id in children[parent].orEmpty().sortedBy { names[it].orEmpty().lowercase() }) {
      if (!visited.add(id)) continue
      rows += FolderRow(id, level)
      visit(id, level + 1)
    }
  }
  visit(NoteInfo.ROOT, 1)
  return rows
}

/** Cosa si può fare su una cartella dal cassetto, tenendola premuta. */
internal enum class FolderCommand { Rename, Move, Delete }

/**
 * Quello che il cassetto (telefono, tablet in verticale) e la barra laterale (tablet in orizzontale) mostrano: le
 * stesse righe, così passare da uno all'altra ruotando non sposta niente (D55).
 */
internal class LibraryPlaces(
  val view: LibraryView,
  val current: String,
  val filtered: Boolean,
  val library: LibraryPreferences,
  val names: Map<String, String>,
  val counts: Map<String, Int>,
  val all: Int,
  val favorites: Int?,
  val recordings: Int,
  val trash: Int?,
  val canEditFolders: Boolean,
)

/** Le righe del cassetto. [go] chiude il cassetto prima di eseguire. */
internal fun LazyListScope.libraryPlaces(
  places: LibraryPlaces,
  go: (() -> Unit) -> Unit,
  onView: (LibraryView) -> Unit,
  onFolder: (String) -> Unit,
  onCommand: (String, FolderCommand) -> Unit,
  onNewFolder: (() -> Unit)?,
  onImport: (() -> Unit)?,
) {
  val comfortable = FluidSidebarDefaults.ComfortableRowHeight
  fun selected(view: LibraryView) = !places.filtered && places.view == view
  item("all") {
    FluidSidebarRow(
      label = stringResource(R.string.qnav_all),
      selected = selected(LibraryView.All),
      onClick = { go { onView(LibraryView.All) } },
      icon = FluidIcons.Description,
      detail = places.all.toString(),
      minHeight = comfortable,
    )
  }
  places.favorites?.let { count ->
    item("favorites") {
      FluidSidebarRow(
        label = stringResource(R.string.qlibrary_favorites),
        selected = selected(LibraryView.Favorites),
        onClick = { go { onView(LibraryView.Favorites) } },
        icon = FluidIcons.Star,
        detail = count.toString(),
        minHeight = comfortable,
      )
    }
  }
  item("folders") { FluidSidebarSection(stringResource(R.string.qlibrary_folders)) }
  item("folder-root") {
    FluidSidebarRow(
      label = places.names.getValue(NoteInfo.ROOT),
      selected = selected(LibraryView.Folder) && places.current == NoteInfo.ROOT,
      onClick = { go { onFolder(NoteInfo.ROOT) } },
      icon = FluidIcons.Folder,
      detail = (places.counts[NoteInfo.ROOT] ?: 0).toString(),
      minHeight = comfortable,
    )
  }
  val rows = folderRows(places.library, places.names)
  items(rows.size, key = { "folder-${rows[it].id}" }) { index ->
    val row = rows[index]
    val name = places.names.getValue(row.id)
    val subject = subjectIcon(places.library.folders.getValue(row.id).icon, name)
    val rename = stringResource(R.string.qlibrary_rename)
    val move = stringResource(R.string.qlibrary_move)
    val delete = stringResource(R.string.qnav_delete_folder)
    FluidSidebarRow(
      label = name,
      selected = selected(LibraryView.Folder) && places.current == row.id,
      onClick = { go { onFolder(row.id) } },
      icon = subject.icon,
      tint = folderAccent(subject.tone()),
      detail = (places.counts[row.id] ?: 0).toString(),
      level = row.level,
      minHeight = comfortable,
      contextActions = if (!places.canEditFolders) null else ({
        listOf(
          FluidContextAction(rename, icon = FluidIcons.Edit) { go { onCommand(row.id, FolderCommand.Rename) } },
          FluidContextAction(move, icon = FluidIcons.DriveFileMove) { go { onCommand(row.id, FolderCommand.Move) } },
          FluidContextAction(delete, icon = FluidIcons.Delete, destructive = true, startsSection = true) {
            go { onCommand(row.id, FolderCommand.Delete) }
          },
        )
      }),
    )
  }
  if (onNewFolder != null) {
    item("new-folder") {
      FluidSidebarRow(
        label = stringResource(R.string.qlibrary_new_folder),
        selected = false,
        onClick = { go(onNewFolder) },
        icon = FluidIcons.Add,
        minHeight = comfortable,
      )
    }
  }
  // D51 · In piccolo, dopo le cartelle: le registrazioni senza appunti e il cestino.
  item("places-other") { FluidSidebarSection(stringResource(R.string.qlibrary_more)) }
  item("recordings") {
    FluidSidebarRow(
      label = stringResource(R.string.qnav_recordings),
      selected = selected(LibraryView.Recordings),
      onClick = { go { onView(LibraryView.Recordings) } },
      icon = FluidIcons.Mic,
      detail = places.recordings.toString(),
      minHeight = comfortable,
    )
  }
  places.trash?.let { count ->
    item("trash") {
      FluidSidebarRow(
        label = stringResource(R.string.qlibrary_trash),
        selected = selected(LibraryView.Trash),
        onClick = { go { onView(LibraryView.Trash) } },
        icon = FluidIcons.Delete,
        detail = count.toString(),
        minHeight = comfortable,
      )
    }
  }
  if (onImport != null) {
    item("import") {
      FluidSidebarRow(
        label = stringResource(R.string.qnav_import),
        selected = false,
        onClick = { go(onImport) },
        icon = FluidIcons.Download,
        minHeight = comfortable,
      )
    }
  }
}

/** Il piede fermo del cassetto e della barra laterale: «Impostazioni». */
@Composable
internal fun LibrarySettingsRow(go: (() -> Unit) -> Unit, onSettings: () -> Unit) {
  FluidSidebarRow(
    label = stringResource(R.string.qnav_settings),
    selected = false,
    onClick = { go(onSettings) },
    icon = FluidIcons.Settings,
    minHeight = FluidSidebarDefaults.ComfortableRowHeight,
  )
}

/** La testa del cassetto: il nome della biblioteca, per sapere dove si è. */
@Composable
internal fun LibraryDrawerTitle() {
  Text(
    text = stringResource(R.string.qnav_drawer),
    style = MaterialTheme.typography.titleLarge,
    color = MaterialTheme.colorScheme.onSurface,
  )
}

/**
 * D55 · La pillola in basso cambia solo il tipo di documento. Compare con più di un tipo: oggi c'è solo «Documenti»,
 * e la pillola resta nascosta.
 */
@Composable
internal fun LibraryTypePill(
  types: List<DocumentType>,
  selected: DocumentType,
  onSelect: (DocumentType) -> Unit,
  scroll: FluidFloatingTabBarScrollConnection,
  backdrop: GlassBackdropState,
  modifier: Modifier = Modifier,
) {
  if (types.size < 2) return
  val items = types.map { FluidTabItem(route = it.key, label = stringResource(it.label), icon = it.icon) }
  Box(
    modifier = modifier
      .navigationBarsPadding()
      .padding(
        horizontal = FluidFloatingTabBarDefaults.HorizontalMargin,
        vertical = FluidFloatingTabBarDefaults.BottomMargin,
      ),
    contentAlignment = Alignment.BottomCenter,
  ) {
    FluidFloatingTabBar(
      items = items,
      selectedRoute = selected.key,
      onSelect = { item -> types.firstOrNull { it.key == item.route }?.let(onSelect) },
      scrollConnection = scroll,
      backdrop = backdrop,
    )
  }
}
