package dev.pampa.pampanotes.quaderno

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import dev.antigravity.fluidengine.ui.fluid.FluidBackHandler
import dev.antigravity.fluidengine.ui.fluid.FluidButton
import dev.antigravity.fluidengine.ui.fluid.FluidButtonStyle
import dev.antigravity.fluidengine.ui.fluid.FluidGlassSheet
import dev.antigravity.fluidengine.ui.fluid.FluidMetrics
import dev.antigravity.fluidengine.ui.fluid.FluidSheetScaffold
import dev.antigravity.fluidengine.ui.fluid.fluidFormatLocale
import dev.antigravity.fluidengine.ui.theme.FluidInlineMessage
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidTone
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.storage.ConflictDiffSummary
import java.text.DateFormat
import java.util.Date

/**
 * Q9c + Lotto F (`SYNC.md`) · Foglio esplicito di risoluzione conflitto con confronto Sessione vs Disco:
 * - «Tieni entrambe» (copia separata del lavoro corrente + ricarica disco),
 * - «Mantieni versione di questa sessione» (sovrascrive su disco),
 * - «Carica la versione aggiornata su disco» (scarta modifiche correnti).
 */
private enum class ConflictLoss { OTHER, MINE }

@Composable
internal fun ConflictResolutionSheet(
  visible: Boolean,
  noteTitle: String,
  onKeepLocal: () -> Unit,
  onKeepBoth: () -> Unit,
  onUseDisk: () -> Unit,
  onDismiss: () -> Unit,
  diff: ConflictDiffSummary? = null,
  loadingDiff: Boolean = false,
) {
  val title = stringResource(R.string.qlottob_conflict_title)
  // Lotto BL · Two of the three answers throw something away for good: they say what, and ask once more.
  var asking by remember(visible, noteTitle) { mutableStateOf<ConflictLoss?>(null) }
  FluidGlassSheet(
    visible = visible,
    onDismissRequest = onDismiss,
    paneTitle = title,
  ) {
    val safeTitle = noteTitle.trim().let { if (it.length > 48) it.take(47).trimEnd { c -> c.isHighSurrogate() } + "…" else it }
    asking?.let { loss ->
      FluidBackHandler { asking = null }
      FluidSheetScaffold(
        title = stringResource(if (loss == ConflictLoss.OTHER) R.string.qlottob_conflict_keep_local else R.string.qlottob_conflict_use_disk),
        message = stringResource(if (loss == ConflictLoss.OTHER) R.string.qlottobl_conflict_lose_other else R.string.qlottobl_conflict_lose_mine),
      ) {
        FluidButton(
          text = stringResource(if (loss == ConflictLoss.OTHER) R.string.qlottobl_conflict_replace else R.string.qlottobl_conflict_discard),
          onClick = if (loss == ConflictLoss.OTHER) onKeepLocal else onUseDisk,
          style = FluidButtonStyle.Destructive,
          fillWidth = true,
          modifier = Modifier.testTag("qconflict:confirm"),
        )
        FluidButton(stringResource(R.string.qn_cancel), { asking = null }, style = FluidButtonStyle.Plain, fillWidth = true)
      }
      return@FluidGlassSheet
    }
    val gone = diff?.diskMissing == true
    FluidSheetScaffold(
      title = if (safeTitle.isEmpty()) title else "$title · $safeTitle",
      message = stringResource(R.string.qlottob_conflict_message),
      actions = {
        FluidButton(
          text = stringResource(R.string.qn_cancel),
          onClick = onDismiss,
          style = FluidButtonStyle.Plain,
          fillWidth = true,
        )
      },
    ) {
      if (loadingDiff && diff == null) {
        Text(stringResource(R.string.qn_working), style = MaterialTheme.typography.bodySmall)
      } else if (diff != null) {
        ConflictDiffCard(diff)
      }
      FluidButton(
        text = stringResource(if (gone) R.string.qlottobl_conflict_save_new else R.string.qlottob_conflict_keep_both),
        onClick = onKeepBoth,
        fillWidth = true,
        modifier = Modifier.testTag("qconflict:keep_both"),
      )
      // Without the other version there is nothing to replace, and nothing to go back to.
      if (!gone) FluidButton(
        text = stringResource(R.string.qlottob_conflict_keep_local),
        onClick = { asking = ConflictLoss.OTHER },
        style = FluidButtonStyle.Tinted,
        fillWidth = true,
        modifier = Modifier.testTag("qconflict:keep_local"),
      )
      if (!gone) FluidButton(
        text = stringResource(R.string.qlottob_conflict_use_disk),
        onClick = { asking = ConflictLoss.MINE },
        style = FluidButtonStyle.Tinted,
        fillWidth = true,
        modifier = Modifier.testTag("qconflict:use_disk"),
      )
    }
  }
}

@Composable
private fun ConflictDiffCard(diff: ConflictDiffSummary) {
  val locale = fluidFormatLocale()
  val timeFormat = remember(locale) { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, locale) }
  fun fmtTime(ms: Long): String = if (ms > 0L) timeFormat.format(Date(ms)) else "—"

  Text(
    text = stringResource(R.string.qlottof_conflict_diff_title),
    style = MaterialTheme.typography.titleSmall,
    modifier = Modifier.semantics { heading() },
  )
  when {
    diff.diskMissing -> {
      FluidInlineMessage(
        message = stringResource(R.string.qlottof_conflict_disk_missing),
        tone = FluidTone.Warning,
        modifier = Modifier.testTag("qconflict:disk_missing"),
      )
    }
    diff.contentProtected -> {
      FluidInlineMessage(
        message = stringResource(R.string.qlottof_conflict_protected),
        tone = FluidTone.Info,
        modifier = Modifier.testTag("qconflict:protected"),
      )
      FluidListGroup {
        DiffTableHeader()
        FluidListDivider()
        DiffTableRow(
          label = stringResource(R.string.qlottof_conflict_row_updated),
          sessionVal = fmtTime(diff.session.updatedAt),
          diskVal = fmtTime(diff.disk?.updatedAt ?: 0L),
        )
      }
    }
    else -> {
      val disk = diff.disk
      FluidListGroup(modifier = Modifier.testTag("qconflict:diff")) {
        DiffTableHeader()
        FluidListDivider()
        DiffTableRow(
          label = stringResource(R.string.qlottof_conflict_row_updated),
          sessionVal = fmtTime(diff.session.updatedAt),
          diskVal = fmtTime(disk?.updatedAt ?: 0L),
        )
        FluidListDivider()
        DiffTableRow(
          label = stringResource(R.string.qlottof_conflict_row_pages),
          sessionVal = diff.session.pageCount.toString(),
          diskVal = (disk?.pageCount ?: 0).toString(),
          changed = disk != null && diff.session.pageCount != disk.pageCount,
        )
        FluidListDivider()
        DiffTableRow(
          label = stringResource(R.string.qlottof_conflict_row_words),
          sessionVal = diff.session.wordCount.toString(),
          diskVal = (disk?.wordCount ?: 0).toString(),
          changed = disk != null && diff.session.wordCount != disk.wordCount,
        )
        FluidListDivider()
        DiffTableRow(
          label = stringResource(R.string.qlottof_conflict_row_strokes),
          sessionVal = diff.session.strokeCount.toString(),
          diskVal = (disk?.strokeCount ?: 0).toString(),
          changed = disk != null && diff.session.strokeCount != disk.strokeCount,
        )
        FluidListDivider()
        DiffTableRow(
          label = stringResource(R.string.qlottof_conflict_row_voice),
          sessionVal = diff.session.recordingCount.toString(),
          diskVal = (disk?.recordingCount ?: 0).toString(),
          changed = disk != null && diff.session.recordingCount != disk.recordingCount,
        )
      }
    }
  }
}

@Composable
private fun DiffTableHeader() {
  Row(
    modifier = Modifier.fillMaxWidth().padding(horizontal = FluidMetrics.GlassSpacing, vertical = FluidMetrics.GlassSpacing / 2),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
  ) {
    Text("", Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
    Text(
      stringResource(R.string.qlottof_conflict_col_session),
      Modifier.weight(1f),
      style = MaterialTheme.typography.labelMedium,
      fontWeight = FontWeight.SemiBold,
      textAlign = TextAlign.End,
    )
    Text(
      stringResource(R.string.qlottof_conflict_col_disk),
      Modifier.weight(1f),
      style = MaterialTheme.typography.labelMedium,
      fontWeight = FontWeight.SemiBold,
      textAlign = TextAlign.End,
    )
  }
}

@Composable
private fun DiffTableRow(
  label: String,
  sessionVal: String,
  diskVal: String,
  changed: Boolean = false,
) {
  val valueColor = if (changed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface
  Row(
    modifier = Modifier.fillMaxWidth().padding(horizontal = FluidMetrics.GlassSpacing, vertical = FluidMetrics.GlassSpacing / 2),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
  ) {
    Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(
      sessionVal,
      Modifier.weight(1f),
      style = MaterialTheme.typography.bodySmall,
      fontWeight = if (changed) FontWeight.SemiBold else FontWeight.Normal,
      color = valueColor,
      textAlign = TextAlign.End,
    )
    Text(
      diskVal,
      Modifier.weight(1f),
      style = MaterialTheme.typography.bodySmall,
      fontWeight = if (changed) FontWeight.SemiBold else FontWeight.Normal,
      color = valueColor,
      textAlign = TextAlign.End,
    )
  }
}
