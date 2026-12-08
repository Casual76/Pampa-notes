package dev.pampa.pampanotes.ui.search

import androidx.compose.runtime.remember
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.antigravity.fluidengine.ui.fluid.FluidAmbient
import dev.antigravity.fluidengine.ui.fluid.FluidHeroTone
import dev.antigravity.fluidengine.ui.fluid.FluidScreen
import dev.antigravity.fluidengine.ui.fluid.FluidSpinner
import dev.antigravity.fluidengine.ui.fluid.FluidTextField
import dev.antigravity.fluidengine.ui.fluid.icons.CheckCircle
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.GraphicEq
import dev.antigravity.fluidengine.ui.fluid.icons.IosShare
import dev.antigravity.fluidengine.ui.fluid.icons.Search
import dev.antigravity.fluidengine.ui.fluid.toolbar.FluidSelectionBarPlacement
import dev.antigravity.fluidengine.ui.fluid.toolbar.selection
import dev.antigravity.fluidengine.ui.theme.FluidEmptyState
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.model.Dates
import dev.pampa.pampanotes.core.repo.SearchResult
import dev.pampa.pampanotes.core.repo.TranscriptSnippet
import dev.pampa.pampanotes.ui.common.Formats
import dev.pampa.pampanotes.ui.common.SelectionMark
import dev.pampa.pampanotes.ui.common.rememberOnceOpened
import dev.pampa.pampanotes.ui.common.rememberSelection
import dev.pampa.pampanotes.ui.common.rememberSelectionLabels
import dev.pampa.pampanotes.ui.common.selectedNotesLabel
import dev.pampa.pampanotes.core.export.ExportScope
import dev.pampa.pampanotes.ui.export.ExportSheet
import dev.antigravity.fluidengine.ui.fluid.FluidContextAction
import dev.antigravity.fluidengine.ui.theme.FluidTone
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

@Composable
fun SearchRoute(
  onBack: () -> Unit,
  onOpenNote: (String) -> Unit,
  /** Una registrazione nel momento in cui si dice quello che si e' cercato (vedi `Routes.SESSION`). */
  onOpenMoment: (sessionId: String, atMs: Long?, query: String) -> Unit,
  viewModel: SearchViewModel = hiltViewModel(),
) {
  val state by viewModel.uiState.collectAsStateWithLifecycle()
  val moments by viewModel.moments.collectAsStateWithLifecycle()
  // Si apre la ricerca per scrivere: il campo prende il fuoco da solo. Solo se e' vuoto — tornando
  // indietro da un risultato la tastiera non deve coprire l'elenco che si stava guardando.
  val focus = remember { FocusRequester() }
  LaunchedEffect(Unit) { if (state.query.isBlank()) runCatching { focus.requestFocus() } }

  // La selezione: note trovate in materie diverse, da esportare insieme — «tutto quello che ho su
  // Kant» senza passare cartella per cartella. Aperta, restano le sole righe delle note, ognuna col
  // suo segno; il campo sparisce, perche' cambiare ricerca a meta' cambierebbe le righe sotto il dito.
  val selection = rememberSelection()
  val selectionLabels = rememberSelectionLabels()
  val selecting = selection.active
  val resultIds = remember(state.results) { state.results.map { it.note.id } }
  val selectedIds = selection.idsIn(resultIds)
  val selectedCount = selectedIds.size
  val selectionExportTitle = selectedNotesLabel(selectedCount)
  var activeExportScope by remember { mutableStateOf<ExportScope?>(null) }
  val selectLabel = stringResource(R.string.action_select)
  val exportLabel = stringResource(R.string.action_export)

  FluidScreen(
    title = stringResource(R.string.search_title),
    onBack = onBack,
    ambient = FluidAmbient(tone = FluidHeroTone.Secondary),
    toolbar = {
      if (selecting) {
        selection(
          state = selection.engineState,
          count = selectedCount,
          onSelectAll = if (resultIds.isNotEmpty()) ({ selection.selectAll(resultIds) }) else null,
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
            onClick = { activeExportScope = ExportScope.Notes(selectedIds.toList(), selectionExportTitle) },
          )
        }
      } else if (state.results.isNotEmpty()) {
        overflow {
          button(id = "select", icon = FluidIcons.CheckCircle, label = selectLabel, onClick = { selection.start() })
        }
      }
    },
  ) {
    if (!selecting) item {
      FluidTextField(
        value = state.query,
        onValueChange = viewModel::setQuery,
        placeholder = stringResource(R.string.search_placeholder),
        leading = { Icon(FluidIcons.Search, contentDescription = null) },
        modifier = Modifier.fillMaxWidth().focusRequester(focus),
      )
    }

    when {
      state.query.isBlank() -> item {
        FluidEmptyState(
          title = stringResource(R.string.search_empty_title),
          detail = stringResource(R.string.search_empty_detail),
        )
      }

      state.searching && state.results.isEmpty() -> item { FluidSpinner() }

      state.results.isEmpty() -> item {
        FluidEmptyState(
          title = stringResource(R.string.search_no_results, state.query),
          detail = stringResource(R.string.search_no_results_detail),
        )
      }

      // Un gruppo per nota, e un elemento della lista per gruppo: e' la lista a decidere quali
      // gruppi comporre, e quindi di quali registrazioni cercare il minuto (vedi `lookUp`).
      else -> items(state.results, key = { it.note.id }) { result ->
        FluidListGroup {
          val checked = result.note.id in selection
          FluidListRow(
            title = result.note.title,
            subtitle = noteSubtitle(result),
            eyebrow = result.folderPath.takeIf { it.isNotBlank() },
            tone = if (checked) FluidTone.Primary else FluidTone.Neutral,
            leading = if (selecting) ({ SelectionMark(checked) }) else null,
            onClick = { if (selecting) selection.toggle(result.note.id) else onOpenNote(result.note.id) },
            contextActions = if (selecting) null else ({
              listOf(FluidContextAction(label = selectLabel) { selection.start(result.note.id) })
            }),
          )
          if (!selecting) result.transcriptHits.forEach { hit ->
            FluidListDivider()
            val lookup = moments[viewModel.momentKey(hit.sessionId, state.resultsFor)]
            // La riga chiede il suo momento quando compare: solo le registrazioni che si vedono.
            LaunchedEffect(hit.sessionId, state.resultsFor) { viewModel.lookUp(hit.sessionId) }
            TranscriptHitRow(
              hit = hit,
              atMs = lookup?.moment?.timeMs,
              onClick = { viewModel.openMoment(hit.sessionId, onOpenMoment) },
            )
          }
        }
      }
    }
  }

  if (rememberOnceOpened(activeExportScope != null)) {
    ExportSheet(
      scope = activeExportScope,
      onDismiss = {
        activeExportScope = null
        selection.exit()
      },
    )
  }
}

/**
 * Una registrazione in cui si dice quello che si e' cercato: quale (titolo e giorno della sessione),
 * il frammento, e «Al minuto 1:04:12». Il tocco apre la registrazione in quel momento, col lettore
 * pronto li' e la parola evidenziata. Finche' il minuto non e' arrivato — o se la grezza non contiene
 * la parola, perche' il risultato veniva da una versione ripulita — la riga dice solo «Nella
 * registrazione», della stessa altezza, e il tocco apre la sessione con la ricerca gia' scritta.
 */
@Composable
private fun TranscriptHitRow(hit: TranscriptSnippet, atMs: Long?, onClick: () -> Unit) {
  FluidListRow(
    title = sessionHeading(hit.sessionTitle, hit.sessionDate),
    subtitle = cleanSnippet(hit.snippet) ?: stringResource(R.string.search_moment_somewhere),
    meta = if (atMs != null) {
      stringResource(R.string.session_at, Formats.duration(atMs))
    } else {
      stringResource(R.string.search_moment_somewhere)
    },
    leading = { Icon(FluidIcons.GraphicEq, contentDescription = null) },
    onClick = onClick,
  )
}

/** La riga della nota: il frammento degli appunti, o dove altro e' stata trovata. */
@Composable
private fun noteSubtitle(result: SearchResult): String =
  cleanSnippet(result.noteSnippet)
    ?: if (result.transcriptHits.isNotEmpty()) {
      pluralStringResource(R.plurals.search_in_transcripts, result.transcriptHits.size, result.transcriptHits.size)
    } else {
      stringResource(R.string.search_match_in_title)
    }

@Composable
private fun sessionHeading(title: String, date: String): String {
  val pretty = Dates.parseOrNull(date)?.let { Formats.relativeDate(it) } ?: date
  return when {
    title.isNotBlank() && pretty.isNotBlank() -> "$title · $pretty"
    title.isNotBlank() -> title
    pretty.isNotBlank() -> pretty
    else -> stringResource(R.string.search_moment_session)
  }
}

/**
 * Il frammento trovato, ripulito.
 *
 * FTS4 restituisce la parola fra parentesi quadre: qui si tolgono, perche' una riga di lista non ha
 * modo di mostrare il grassetto e "[Kant]" scritto cosi' sembra un errore.
 */
private fun cleanSnippet(raw: String?): String? =
  raw?.replace("[", "")?.replace("]", "")?.replace(Regex("\\s+"), " ")?.trim()?.takeIf { it.isNotBlank() }
