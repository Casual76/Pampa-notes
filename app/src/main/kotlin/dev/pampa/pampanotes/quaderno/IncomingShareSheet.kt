package dev.pampa.pampanotes.quaderno

import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import dev.antigravity.fluidengine.ui.fluid.FluidGlassSheet
import dev.antigravity.fluidengine.ui.fluid.FluidSectionHeader
import dev.antigravity.fluidengine.ui.fluid.FluidSheetScaffold
import dev.antigravity.fluidengine.ui.fluid.fluidFormatLocale
import dev.antigravity.fluidengine.ui.fluid.icons.Add
import dev.antigravity.fluidengine.ui.fluid.icons.Description
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.model.PageText
import java.io.File
import java.text.DateFormat
import java.util.Date

/**
 * N4b · Foto e testo condivisi da un'altra app. Le foto sono già copiate nella cache privata prima che scada il permesso
 * dell'URI. [title] vale solo per una nota nuova, [skipped] conta quello che non si è potuto ricevere.
 */
internal data class IncomingPhotoShare(
  val batchDir: File,
  val files: List<File>,
  val openNote: NoteInfo?,
  val targets: List<NoteInfo>,
  val text: PageText? = null,
  val title: String = "",
  val skipped: Int = 0,
  /** Two shares in a row, without a choice in between. */
  val together: Boolean = false,
  /** One of the files left out is a PDF which opens only with its password. */
  val password: Boolean = false,
)

/**
 * N4b · Foglio di scelta destinazione per foto e testo condivisi verso Quaderno («Nuova nota», «Nota aperta» se
 * l'editor è già aperto, oppure una delle note recenti/classificate).
 */
@Composable
internal fun IncomingShareSheet(
  share: IncomingPhotoShare?,
  onNewNote: () -> Unit,
  onPickNote: (String) -> Unit,
  onDismiss: () -> Unit,
) {
  val title = stringResource(R.string.qnav_share_title)
  FluidGlassSheet(visible = share != null, onDismissRequest = onDismiss, paneTitle = title) {
    val active = share ?: return@FluidGlassSheet
    val untitled = stringResource(R.string.qlibrary_untitled)
    val locale = fluidFormatLocale()
    val format = remember(locale) { DateFormat.getDateInstance(DateFormat.MEDIUM, locale) }
    FluidSheetScaffold(
      title = title,
      message = listOfNotNull(
        if (active.together) stringResource(R.string.qnav_share_together) else null,
        if (active.skipped == 0) null else pluralStringResource(R.plurals.qnav_share_skipped, active.skipped, active.skipped),
        if (active.password) stringResource(R.string.qlottobq_pdf_password) else null,
      ).joinToString("\n").ifEmpty { null },
    ) {
      FluidListGroup {
        FluidListRow(
          title = stringResource(R.string.qnav_share_new_note),
          subtitle = stringResource(R.string.qnav_share_new_note_detail),
          leading = { Icon(FluidIcons.Add, contentDescription = null) },
          onClick = onNewNote,
        )
        active.openNote?.let { open ->
          FluidListDivider()
          FluidListRow(
            title = open.title.ifBlank { untitled },
            subtitle = stringResource(R.string.qnav_share_current_note),
            leading = { Icon(FluidIcons.Description, contentDescription = null) },
            onClick = { onPickNote(open.id) },
          )
        }
      }
      if (active.targets.isNotEmpty()) {
        FluidSectionHeader(stringResource(R.string.qnav_share_other_notes))
        FluidListGroup {
          active.targets.forEachIndexed { index, note ->
            if (index > 0) FluidListDivider()
            FluidListRow(
              title = note.title.ifBlank { untitled },
              subtitle = format.format(Date(note.updatedAt)),
              onClick = { onPickNote(note.id) },
            )
          }
        }
      }
    }
  }
}
