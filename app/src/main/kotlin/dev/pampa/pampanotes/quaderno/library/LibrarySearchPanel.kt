package dev.pampa.pampanotes.quaderno.library

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.fluid.icons.*
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.search.SearchFieldKind
import dev.pampa.pampanotes.core.quaderno.search.SearchHit
import dev.pampa.pampanotes.ui.common.Formats
import java.text.DateFormat
import java.util.Date

/** N5 · Ambito della ricerca nella biblioteca: tutte le note oppure solo la cartella corrente (e sottocartelle). */
internal enum class LibrarySearchScope {
  ALL,
  CURRENT_FOLDER,
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LibrarySearchScopeBar(
  scope: LibrarySearchScope,
  onScope: (LibrarySearchScope) -> Unit,
  modifier: Modifier = Modifier,
) {
  FlowRow(
    modifier = modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
    verticalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
  ) {
    FluidChip(
      label = stringResource(R.string.qsearch_scope_all),
      selected = scope == LibrarySearchScope.ALL,
      onClick = { onScope(LibrarySearchScope.ALL) },
    )
    FluidChip(
      label = stringResource(R.string.qsearch_scope_folder),
      selected = scope == LibrarySearchScope.CURRENT_FOLDER,
      onClick = { onScope(LibrarySearchScope.CURRENT_FOLDER) },
    )
  }
}

/**
 * N5 · Riga di risultato con estratto evidenziato, badge del campo (es. «Pagina 7», «PDF · Pagina 7», «Trascrizione»),
 * cartella e salto diretto al punto trovato.
 */
@Composable
internal fun LibrarySearchHitRow(
  hit: SearchHit,
  note: NoteInfo,
  location: String,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val title = note.title.ifBlank { stringResource(R.string.qlibrary_untitled) }
  val locale = fluidFormatLocale()
  val date = remember(locale, note.updatedAt) {
    DateFormat.getDateInstance(DateFormat.MEDIUM, locale).format(Date(note.updatedAt))
  }
  val badge = when (hit.field) {
    SearchFieldKind.TITLE -> stringResource(R.string.qsearch_badge_title)
    SearchFieldKind.TAG -> stringResource(R.string.qsearch_badge_tag)
    SearchFieldKind.TEXT -> hit.pageIndex?.let { stringResource(R.string.qsearch_badge_page, it + 1) }
      ?: stringResource(R.string.qsearch_section_notes)
    SearchFieldKind.PDF -> hit.pageIndex?.let { stringResource(R.string.qsearch_badge_pdf_page, it + 1) }
      ?: stringResource(R.string.qn_pdf_label)
    SearchFieldKind.BOOKMARK -> {
      val base = stringResource(R.string.qsearch_badge_bookmark)
      hit.timeMs?.let { "$base · ${Formats.duration(it)}" } ?: base
    }
    SearchFieldKind.TRANSCRIPT -> stringResource(R.string.qsearch_badge_transcript)
  }
  val highlightBg = MaterialTheme.colorScheme.primaryContainer
  val highlightFg = MaterialTheme.colorScheme.onPrimaryContainer
  val annotated = remember(hit.snippet, highlightBg, highlightFg) {
    buildAnnotatedString {
      append(hit.snippet.text)
      if (hit.snippet.highlightEnd > hit.snippet.highlightStart) {
        addStyle(
          SpanStyle(
            fontWeight = FontWeight.SemiBold,
            background = highlightBg,
            color = highlightFg,
          ),
          start = hit.snippet.highlightStart,
          end = hit.snippet.highlightEnd,
        )
      }
    }
  }
  val shape = ContinuousCornerShape(FluidRadius.Card)
  Row(
    modifier = modifier
      .fillMaxWidth()
      .fluidPressable(onClick = onClick, role = Role.Button, focusShape = shape)
      .background(MaterialTheme.colorScheme.surfaceContainerLow, shape)
      .padding(FluidMetrics.GlassSpacing * 1.5f),
    horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
    verticalAlignment = Alignment.Top,
  ) {
    Icon(
      imageVector = when (hit.field) {
        SearchFieldKind.PDF -> FluidIcons.PictureAsPdf
        SearchFieldKind.TRANSCRIPT, SearchFieldKind.BOOKMARK -> FluidIcons.Mic
        SearchFieldKind.TAG -> FluidIcons.Label
        else -> FluidIcons.Description
      },
      contentDescription = null,
      tint = MaterialTheme.colorScheme.primary,
      modifier = Modifier.padding(top = 2.dp).size(FluidMetrics.MenuIconSize),
    )
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
      Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        Text(
          text = title,
          style = MaterialTheme.typography.titleMedium,
          color = MaterialTheme.colorScheme.onSurface,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.weight(1f),
        )
        Text(
          text = badge,
          style = MaterialTheme.typography.labelSmall,
          color = MaterialTheme.colorScheme.primary,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
          modifier = Modifier.widthIn(max = 156.dp),
        )
      }
      if (annotated.isNotEmpty() && hit.field != SearchFieldKind.TITLE) {
        Text(
          text = annotated,
          style = MaterialTheme.typography.bodyMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 2,
          overflow = TextOverflow.Ellipsis,
        )
      }
      Text(
        text = "$location · $date",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
      )
    }
  }
}
