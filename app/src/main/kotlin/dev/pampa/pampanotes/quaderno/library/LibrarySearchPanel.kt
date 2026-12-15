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

/** Lotto E · Filtro per tipo di contenuto cercato nell'indice locale. */
internal enum class SearchFieldFilter {
  ALL,
  WRITTEN_ONLY,
  TRANSCRIPTS_ONLY,
  PDF_ONLY,
}

/** Lotto E · Filtro rapido temporale per la ricerca locale. */
internal enum class SearchDateFilter {
  ANY,
  LAST_7_DAYS,
  LAST_30_DAYS,
}

/** Lotto E · Filtri combinabili nella ricerca biblioteca (100% locali e D54-safe). */
internal data class LibrarySearchFilters(
  val hasVoice: Boolean = false,
  val pinnedOnly: Boolean = false,
  val field: SearchFieldFilter = SearchFieldFilter.ALL,
  val date: SearchDateFilter = SearchDateFilter.ANY,
  val tag: String? = null,
) {
  val isActive: Boolean
    get() = hasVoice || pinnedOnly || this.field != SearchFieldFilter.ALL || date != SearchDateFilter.ANY || tag != null

  fun searchFields(): Set<SearchFieldKind>? = when (this.field) {
    SearchFieldFilter.ALL -> null
    SearchFieldFilter.WRITTEN_ONLY -> setOf(SearchFieldKind.TITLE, SearchFieldKind.TAG, SearchFieldKind.TEXT, SearchFieldKind.PDF)
    SearchFieldFilter.TRANSCRIPTS_ONLY -> setOf(SearchFieldKind.TRANSCRIPT, SearchFieldKind.BOOKMARK)
    SearchFieldFilter.PDF_ONLY -> setOf(SearchFieldKind.PDF)
  }

  fun matchesNote(note: NoteInfo, hasAudio: Boolean, nowMs: Long): Boolean {
    if (hasVoice && !hasAudio) return false
    if (pinnedOnly && !note.pinned) return false
    if (tag != null && note.tags.none { canonicalTagKey(it) == canonicalTagKey(tag) }) return false
    when (date) {
      SearchDateFilter.ANY -> Unit
      SearchDateFilter.LAST_7_DAYS -> if (nowMs - note.updatedAt > 7L * 86_400_000L) return false
      SearchDateFilter.LAST_30_DAYS -> if (nowMs - note.updatedAt > 30L * 86_400_000L) return false
    }
    return true
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LibrarySearchScopeBar(
  scope: LibrarySearchScope,
  onScope: (LibrarySearchScope) -> Unit,
  modifier: Modifier = Modifier,
  showFolderScope: Boolean = true,
  filters: LibrarySearchFilters = LibrarySearchFilters(),
  availableTags: List<String> = emptyList(),
  onFilters: ((LibrarySearchFilters) -> Unit)? = null,
) {
  Column(
    modifier = modifier.fillMaxWidth(),
    verticalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
  ) {
    FlowRow(
      modifier = Modifier.fillMaxWidth(),
      horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
      verticalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
    ) {
      if (showFolderScope) {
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
      if (onFilters != null) {
        FluidChip(
          label = stringResource(R.string.qlottoe_filter_voice),
          selected = filters.hasVoice,
          onClick = { onFilters(filters.copy(hasVoice = !filters.hasVoice)) },
        )
        FluidChip(
          label = stringResource(R.string.qlottoe_filter_pdf),
          selected = filters.field == SearchFieldFilter.PDF_ONLY,
          onClick = {
            val next = if (filters.field == SearchFieldFilter.PDF_ONLY) SearchFieldFilter.ALL else SearchFieldFilter.PDF_ONLY
            onFilters(filters.copy(field = next))
          },
        )
        FluidChip(
          label = stringResource(R.string.qlottoe_filter_pinned),
          selected = filters.pinnedOnly,
          onClick = { onFilters(filters.copy(pinnedOnly = !filters.pinnedOnly)) },
        )
        FluidChip(
          label = stringResource(R.string.qlottoe_filter_written),
          selected = filters.field == SearchFieldFilter.WRITTEN_ONLY,
          onClick = {
            val next = if (filters.field == SearchFieldFilter.WRITTEN_ONLY) SearchFieldFilter.ALL else SearchFieldFilter.WRITTEN_ONLY
            onFilters(filters.copy(field = next))
          },
        )
        FluidChip(
          label = stringResource(R.string.qlottoe_filter_transcripts),
          selected = filters.field == SearchFieldFilter.TRANSCRIPTS_ONLY,
          onClick = {
            val next = if (filters.field == SearchFieldFilter.TRANSCRIPTS_ONLY) SearchFieldFilter.ALL else SearchFieldFilter.TRANSCRIPTS_ONLY
            onFilters(filters.copy(field = next))
          },
        )
        FluidChip(
          label = stringResource(R.string.qlottoe_filter_week),
          selected = filters.date == SearchDateFilter.LAST_7_DAYS,
          onClick = {
            val next = if (filters.date == SearchDateFilter.LAST_7_DAYS) SearchDateFilter.ANY else SearchDateFilter.LAST_7_DAYS
            onFilters(filters.copy(date = next))
          },
        )
        FluidChip(
          label = stringResource(R.string.qlottoe_filter_month),
          selected = filters.date == SearchDateFilter.LAST_30_DAYS,
          onClick = {
            val next = if (filters.date == SearchDateFilter.LAST_30_DAYS) SearchDateFilter.ANY else SearchDateFilter.LAST_30_DAYS
            onFilters(filters.copy(date = next))
          },
        )
        for (tag in availableTags.take(6)) {
          val selected = filters.tag != null && canonicalTagKey(filters.tag) == canonicalTagKey(tag)
          FluidChip(
            label = "#$tag",
            selected = selected,
            onClick = { onFilters(filters.copy(tag = if (selected) null else tag)) },
          )
        }
        if (filters.isActive) {
          FluidChip(
            label = stringResource(R.string.qlottoe_filter_clear),
            selected = false,
            onClick = { onFilters(LibrarySearchFilters()) },
          )
        }
      }
    }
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
