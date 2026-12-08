package dev.pampa.pampanotes.ui.nav

import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.FluidHairline
import dev.antigravity.fluidengine.ui.fluid.FluidSidebar
import dev.antigravity.fluidengine.ui.fluid.FluidSidebarRow
import dev.antigravity.fluidengine.ui.fluid.FluidSidebarSection
import dev.antigravity.fluidengine.ui.fluid.GlassBackdropState
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.GraphicEq
import dev.antigravity.fluidengine.ui.fluid.icons.GridView
import dev.antigravity.fluidengine.ui.fluid.icons.Home
import dev.antigravity.fluidengine.ui.fluid.icons.MoreHoriz
import dev.antigravity.fluidengine.ui.fluid.icons.Search
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.ui.common.NavPreviewCache
import dev.pampa.pampanotes.ui.common.folderAccent
import dev.pampa.pampanotes.ui.common.folderIconOf
import dev.pampa.pampanotes.ui.common.toneFromName
import dev.pampa.pampanotes.ui.folders.FoldersViewModel

/**
 * La barra laterale del tablet: la Home, le materie, Registrazioni, e in fondo quello che stava
 * dietro «Altro».
 *
 * Le materie sono la ragione per cui esiste: su una pagina larga si passa da Storia a Filosofia
 * con un tocco, senza tornare all'indice. Ogni materia porta il suo colore sulla piastrella, e la
 * riga scelta e' quella della pagina che si sta guardando. Registrazioni ha una sezione sua sotto le
 * materie, una riga sola e senza colore: e' un'altra sezione, non un'altra materia (vedi
 * `FoldersViewModel`).
 */
@Composable
fun PampaSidebar(
  selectedRoute: String?,
  selectedFolderId: String?,
  backdrop: GlassBackdropState,
  onHome: () -> Unit,
  onFolder: (String) -> Unit,
  onAllFolders: () -> Unit,
  onRecordings: () -> Unit,
  onSearch: () -> Unit,
  onMore: () -> Unit,
  viewModel: FoldersViewModel = hiltViewModel(),
) {
  val state by viewModel.uiState.collectAsStateWithLifecycle()

  FluidSidebar(
    backdrop = backdrop,
    header = {
      Text(
        text = stringResource(R.string.app_name),
        style = MaterialTheme.typography.titleLarge,
        color = MaterialTheme.colorScheme.onSurface,
      )
    },
    footer = {
      FluidSidebarRow(
        label = stringResource(R.string.search_title),
        selected = selectedRoute == Routes.SEARCH,
        icon = FluidIcons.Search,
        onClick = onSearch,
      )
      FluidSidebarRow(
        label = stringResource(R.string.tab_more),
        selected = selectedRoute == Routes.MORE || selectedRoute == Routes.JOBS || selectedRoute == Routes.SETTINGS,
        icon = FluidIcons.MoreHoriz,
        onClick = onMore,
      )
    },
  ) {
    item {
      FluidSidebarRow(
        label = stringResource(R.string.tab_home),
        selected = selectedRoute == Routes.HOME,
        icon = FluidIcons.Home,
        onClick = onHome,
      )
    }
    item { FluidSidebarSection(title = stringResource(R.string.sidebar_subjects)) }
    items(state.folders, key = { it.folder.id }) { row ->
      FluidSidebarRow(
        label = row.folder.name,
        selected = row.folder.id == selectedFolderId,
        icon = folderIconOf(row.folder.icon),
        tint = folderAccent(toneFromName(row.folder.tone)),
        detail = row.noteCount.takeIf { it > 0 }?.toString(),
        onClick = {
          NavPreviewCache.putFolder(row.folder, personal = false)
          onFolder(row.folder.id)
        },
      )
    }
    item {
      FluidSidebarRow(
        label = stringResource(R.string.sidebar_all_folders),
        selected = selectedRoute == Routes.FOLDERS,
        icon = FluidIcons.GridView,
        onClick = onAllFolders,
      )
    }
    // Staccata dalle materie, non una riga in coda: Registrazioni e' un'altra cosa, e sotto «Materie»
    // sembrava la materia che non c'e'. Un filo e non un titolo: un titolo «Registrazioni» sopra una
    // riga sola «Registrazioni» diceva la stessa parola due volte. Resta accesa anche dentro una sua
    // cartella, come una materia resta accesa dentro se stessa.
    item { FluidHairline(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) }
    item {
      FluidSidebarRow(
        label = stringResource(R.string.tab_recordings),
        selected = selectedRoute == Routes.RECORDINGS || (selectedFolderId != null && selectedFolderId in state.personalFolderIds),
        icon = FluidIcons.GraphicEq,
        onClick = onRecordings,
      )
    }
  }
}
