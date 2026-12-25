package dev.pampa.pampanotes.quaderno.editor

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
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
import dev.antigravity.fluidengine.ui.fluid.FluidSheetScaffoldDefaults
import dev.antigravity.fluidengine.ui.fluid.fluidGroupedItems
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.GraphicEq
import dev.antigravity.fluidengine.ui.fluid.icons.Mic
import dev.antigravity.fluidengine.ui.fluid.icons.PictureAsPdf
import dev.antigravity.fluidengine.ui.fluid.icons.Star
import dev.antigravity.fluidengine.ui.fluid.icons.Visibility
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.AudioAnchor
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.Recording
import dev.pampa.pampanotes.core.quaderno.text.DocumentOutline
import dev.pampa.pampanotes.core.quaderno.text.OutlineItem
import dev.pampa.pampanotes.core.quaderno.text.handouts
import dev.pampa.pampanotes.core.quaderno.timeline.SpokenChapter
import dev.pampa.pampanotes.core.quaderno.timeline.chapters
import dev.pampa.pampanotes.core.transcription.TranscriptParagraphs
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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
  /** The page which is open, to say which copy of a handout is the nearest. */
  from: Int = 0,
  onHandout: ((String) -> Unit)? = null,
  onJumpPage: ((Int) -> Unit)? = null,
  onJumpVoice: ((AudioAnchor) -> Unit)? = null,
) {
  val title = stringResource(R.string.qlottoe_nav_title)
  val showPages = note.paginated && note.pages.size > 1
  FluidGlassSheet(visible = visible, onDismissRequest = onDismiss, paneTitle = title) {
    val nav = remember(note.pages, note.recordings) { DocumentOutline.extractNavigator(note) }
    val gap = FluidSheetScaffoldDefaults.BodyGap
    val voiceParts = remember(note.recordings) { note.recordings.flatMap { it.parts }.associateBy { it.id } }
    val showBookmarks = onJumpPage != null && nav.pageBookmarks.isNotEmpty()
    val showTapes = onJumpPage != null && nav.tapePages.isNotEmpty()
    val showVoice = onJumpVoice != null && nav.voiceBookmarks.isNotEmpty()
    val handouts = remember(note.pages, from, onHandout == null) { if (onHandout == null) emptyList() else note.handouts(from) }
    // Long recordings only: where somebody speaks, and how it begins.
    val spoken by produceState(emptyList<Pair<Recording, List<SpokenChapter>>>(), note.recordings, onJumpVoice == null) {
      if (onJumpVoice != null) value = withContext(Dispatchers.Default) { note.recordings.map { it to it.chapters() }.filter { it.second.isNotEmpty() } }
    }
    val empty = (spoken.isEmpty() || onJumpVoice == null) && nav.headings.isEmpty() && !showBookmarks && !showTapes && !showVoice && handouts.isEmpty()
    FluidSheetScaffold(
      title = title,
      message = if (empty) stringResource(R.string.qlottoe_nav_empty) else null,
      scrollable = false,
    ) {
      // A book of three hundred pages has hundreds of them.
      LazyColumn(Modifier.fillMaxWidth()) {
        if (nav.headings.isNotEmpty()) {
          item { FluidSectionHeader(
            stringResource(R.string.qlottoe_nav_section_headings),
            modifier = Modifier.semantics { heading() },
          ) }
          fluidGroupedItems(nav.headings, animateItems = false) { item ->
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
          item { Spacer(Modifier.height(gap)) }
        }
        // The outline which came with a handout. From a page of exercises between two slides it is still the one to look at.
        if (handouts.isNotEmpty()) {
          item { FluidSectionHeader(stringResource(R.string.qlottocm_handouts), modifier = Modifier.semantics { heading() }) }
          fluidGroupedItems(handouts, animateItems = false) { handout ->
            FluidListRow(
              title = stringResource(R.string.qlottocm_handout),
              subtitle = if (handout.first == handout.last) stringResource(R.string.qlottoe_nav_page_label, handout.first + 1)
                else stringResource(R.string.qlottocm_handout_pages, handout.first + 1, handout.last + 1),
              leading = { Icon(FluidIcons.PictureAsPdf, contentDescription = null) },
              modifier = Modifier.testTag("qnav:handout:${handout.first}"),
              onClick = { onHandout?.invoke(handout.nearest) },
            )
          }
          item { Spacer(Modifier.height(gap)) }
        }
        if (showBookmarks) {
          item { FluidSectionHeader(
            stringResource(R.string.qlottoe_nav_section_page_bookmarks),
            modifier = Modifier.semantics { heading() },
          ) }
          fluidGroupedItems(nav.pageBookmarks, animateItems = false) { bm ->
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
          item { Spacer(Modifier.height(gap)) }
        }
        if (showTapes) {
          item { FluidSectionHeader(
            stringResource(R.string.qlottoe_nav_section_tapes),
            modifier = Modifier.semantics { heading() },
          ) }
          fluidGroupedItems(nav.tapePages, animateItems = false) { entry ->
            FluidListRow(
              title = stringResource(R.string.qlottoe_nav_page_label, entry.pageIndex + 1),
              subtitle = pluralStringResource(R.plurals.qlottoe_nav_tape_count, entry.tapeCount, entry.tapeCount),
              leading = { Icon(FluidIcons.Visibility, contentDescription = null) },
              disclosure = false,
              modifier = Modifier.testTag("qnav:tape-page:${entry.pageIndex}"),
              onClick = { onJumpPage?.invoke(entry.pageIndex) },
            )
          }
          item { Spacer(Modifier.height(gap)) }
        }
        if (onJumpVoice != null) for (chapters in spoken) {
          item { FluidSectionHeader(chapters.first.title.ifBlank { stringResource(R.string.qlottocs_chapters) }, modifier = Modifier.semantics { heading() }) }
          fluidGroupedItems(chapters.second, animateItems = false) { chapter ->
            FluidListRow(
              title = "“\u2068${chapter.quote}\u2069”",
              subtitle = elapsedLabel(note.heardTime(chapters.first, chapter.at)) + " · " +
                stringResource(R.string.qlottocs_spoken, TranscriptParagraphs.silenceDuration(chapter.speechMs)),
              leading = { Icon(FluidIcons.GraphicEq, contentDescription = null) },
              disclosure = false,
              modifier = Modifier.testTag("qnav:chapter:${chapter.at.partId}:${chapter.at.startMs}"),
              onClick = { onJumpVoice(chapter.at) },
            )
          }
          item { Spacer(Modifier.height(gap)) }
        }
        if (showVoice) {
          item { FluidSectionHeader(
            stringResource(R.string.qlottoe_nav_section_voice_bookmarks),
            modifier = Modifier.semantics { heading() },
          ) }
          fluidGroupedItems(nav.voiceBookmarks, animateItems = false) { vb ->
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
          item { Spacer(Modifier.height(gap)) }
        }
      }
    }
  }
}
