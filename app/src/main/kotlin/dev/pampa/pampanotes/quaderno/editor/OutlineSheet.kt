package dev.pampa.pampanotes.quaderno.editor

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.FluidGlassSheet
import dev.antigravity.fluidengine.ui.fluid.FluidSectionHeader
import dev.antigravity.fluidengine.ui.fluid.FluidSheetScaffold
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Mic
import dev.antigravity.fluidengine.ui.fluid.icons.Star
import dev.antigravity.fluidengine.ui.fluid.icons.Visibility
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.AudioAnchor
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.text.DocumentOutline
import dev.pampa.pampanotes.core.quaderno.text.OutlineItem

/**
 * N6b + Lotto E · Navigatore unificato del documento: mostra titoli (H1/H2/H3), pagine contrassegnate da segnalibro,
 * pagine con nastri di studio e segnalibri vocali. Un tocco salta direttamente al punto scelto.
 */
@Composable
internal fun OutlineSheet(
  visible: Boolean,
  note: NotebookDocument,
  onJump: (OutlineItem) -> Unit,
  onDismiss: () -> Unit,
  onJumpPage: ((Int) -> Unit)? = null,
  onJumpVoice: ((AudioAnchor) -> Unit)? = null,
) {
  val title = stringResource(R.string.qlottoe_nav_title)
  val showPages = note.paginated && note.pages.size > 1
  FluidGlassSheet(visible = visible, onDismissRequest = onDismiss, paneTitle = title) {
    val nav = remember(note.pages, note.recordings) { DocumentOutline.extractNavigator(note) }
    val voiceParts = remember(note.recordings) { note.recordings.flatMap { it.parts }.associateBy { it.id } }
    val showBookmarks = onJumpPage != null && nav.pageBookmarks.isNotEmpty()
    val showTapes = onJumpPage != null && nav.tapePages.isNotEmpty()
    val showVoice = onJumpVoice != null && nav.voiceBookmarks.isNotEmpty()
    val empty = nav.headings.isEmpty() && !showBookmarks && !showTapes && !showVoice
    FluidSheetScaffold(
      title = title,
      message = if (empty) stringResource(R.string.qlottoe_nav_empty) else null,
    ) {
      if (nav.headings.isNotEmpty()) {
        FluidSectionHeader(
          stringResource(R.string.qlottoe_nav_section_headings),
          modifier = Modifier.semantics { heading() },
        )
        FluidListGroup {
          nav.headings.forEachIndexed { index, item ->
            if (index > 0) FluidListDivider()
            val indent = when (item.level) {
              1 -> 0.dp
              2 -> 14.dp
              else -> 28.dp
            }
            FluidListRow(
              title = item.title,
              subtitle = "",
              modifier = Modifier.padding(start = indent),
              disclosure = false,
              badge = if (showPages) ({
                Text(
                  text = stringResource(R.string.qn6b_outline_page, item.pageIndex + 1),
                  style = MaterialTheme.typography.labelMedium,
                  color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
              }) else null,
              onClick = { onJump(item) },
            )
          }
        }
      }
      if (showBookmarks) {
        FluidSectionHeader(
          stringResource(R.string.qlottoe_nav_section_page_bookmarks),
          modifier = Modifier.semantics { heading() },
        )
        FluidListGroup {
          nav.pageBookmarks.forEachIndexed { index, bm ->
            if (index > 0) FluidListDivider()
            val pageLabel = stringResource(R.string.qlottoe_nav_page_label, bm.pageIndex + 1)
            FluidListRow(
              title = bm.label ?: pageLabel,
              subtitle = if (bm.label != null) pageLabel else "",
              leading = { Icon(FluidIcons.Star, contentDescription = null) },
              disclosure = false,
              modifier = Modifier.testTag("qnav:page-bm:${bm.pageIndex}"),
              onClick = { onJumpPage?.invoke(bm.pageIndex) },
            )
          }
        }
      }
      if (showTapes) {
        FluidSectionHeader(
          stringResource(R.string.qlottoe_nav_section_tapes),
          modifier = Modifier.semantics { heading() },
        )
        FluidListGroup {
          nav.tapePages.forEachIndexed { index, entry ->
            if (index > 0) FluidListDivider()
            FluidListRow(
              title = stringResource(R.string.qlottoe_nav_page_label, entry.pageIndex + 1),
              subtitle = pluralStringResource(R.plurals.qlottoe_nav_tape_count, entry.tapeCount, entry.tapeCount),
              leading = { Icon(FluidIcons.Visibility, contentDescription = null) },
              disclosure = false,
              modifier = Modifier.testTag("qnav:tape-page:${entry.pageIndex}"),
              onClick = { onJumpPage?.invoke(entry.pageIndex) },
            )
          }
        }
      }
      if (showVoice) {
        FluidSectionHeader(
          stringResource(R.string.qlottoe_nav_section_voice_bookmarks),
          modifier = Modifier.semantics { heading() },
        )
        FluidListGroup {
          nav.voiceBookmarks.forEachIndexed { index, vb ->
            if (index > 0) FluidListDivider()
            val time = elapsedLabel(voiceParts[vb.partId]?.heardAt(vb.timeMs) ?: vb.timeMs)
            FluidListRow(
              title = vb.label.ifBlank { time },
              subtitle = "${vb.recordingTitle.ifBlank { stringResource(R.string.qn_voice) }} · $time",
              leading = { Icon(FluidIcons.Mic, contentDescription = null) },
              disclosure = false,
              modifier = Modifier.testTag("qnav:voice-bm:${vb.bookmarkId}"),
              onClick = { onJumpVoice?.invoke(AudioAnchor(vb.partId, vb.timeMs)) },
            )
          }
        }
      }
    }
  }
}
