package dev.pampa.pampanotes.quaderno.library

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import dev.antigravity.fluidengine.ui.fluid.*
import dev.antigravity.fluidengine.ui.fluid.icons.AutoAwesome
import dev.antigravity.fluidengine.ui.fluid.icons.Check
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.theme.FluidListDivider
import dev.antigravity.fluidengine.ui.theme.FluidListGroup
import dev.antigravity.fluidengine.ui.theme.FluidListRow
import dev.antigravity.fluidengine.ui.theme.FluidTone
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.library.FolderColor
import dev.pampa.pampanotes.core.quaderno.library.LibraryFolder
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.model.Paper
import dev.pampa.pampanotes.core.quaderno.model.PaperSpacing
import dev.pampa.pampanotes.core.quaderno.model.PaperTemplate
import dev.pampa.pampanotes.core.quaderno.model.PaperTint
import dev.pampa.pampanotes.quaderno.editor.spacingLabel
import dev.pampa.pampanotes.ui.common.FolderIcon
import dev.pampa.pampanotes.ui.common.folderAccent
import dev.pampa.pampanotes.ui.common.label

internal enum class LibrarySheet(val title: Int) {
  Create(R.string.qlibrary_new_folder),
  Edit(R.string.qlibrary_rename),
  Move(R.string.qlibrary_move),
  MoveNotes(R.string.qlibrary_move_notes),
  Paper(R.string.qlibrary_paper),
}

private val subjects = listOf(
  FolderIcon.Folder, FolderIcon.Book, FolderIcon.Calculate, FolderIcon.Science,
  FolderIcon.History, FolderIcon.Geography, FolderIcon.Language, FolderIcon.Art,
  FolderIcon.Music, FolderIcon.Code, FolderIcon.Philosophy, FolderIcon.Law,
)

internal fun subjectIcon(key: String?, name: String): FolderIcon {
  val icon = if (key == null) FolderIcon.guessFrom(name) else FolderIcon.fromKey(key)
  return when (icon) {
    FolderIcon.Maths -> FolderIcon.Calculate
    FolderIcon.Biology -> FolderIcon.Science
    FolderIcon.Theatre -> FolderIcon.Art
    FolderIcon.Work, FolderIcon.Sport -> FolderIcon.Folder
    else -> icon
  }
}

internal fun FolderIcon.tone(): FluidTone = when (this) {
  FolderIcon.Calculate, FolderIcon.Code -> FluidTone.Info
  FolderIcon.Science, FolderIcon.Geography -> FluidTone.Success
  FolderIcon.History, FolderIcon.Law -> FluidTone.Warning
  FolderIcon.Art, FolderIcon.Music -> FluidTone.Danger
  FolderIcon.Folder -> FluidTone.Neutral
  else -> FluidTone.Primary
}

/** Lotto 4 (NUCLEO §1.5) · Risolve la chiave colore manuale in [FluidTone], o `null` per automatico/chiavi future. */
internal fun folderColorTone(key: String?): FluidTone? = when (key) {
  FolderColor.PRIMARY -> FluidTone.Primary
  FolderColor.INFO -> FluidTone.Info
  FolderColor.SUCCESS -> FluidTone.Success
  FolderColor.WARNING -> FluidTone.Warning
  FolderColor.DANGER -> FluidTone.Danger
  FolderColor.NEUTRAL -> FluidTone.Neutral
  else -> null
}

/** Tinta effettiva della cartella: scelta manuale se presente e nota, altrimenti automatica dall'icona. */
internal fun LibraryFolder.resolvedTone(name: String): FluidTone =
  folderColorTone(color) ?: subjectIcon(icon, name).tone()

private fun folderColorLabelRes(key: String): Int = when (key) {
  FolderColor.PRIMARY -> R.string.qlotto4_folder_color_primary
  FolderColor.INFO -> R.string.qlotto4_folder_color_info
  FolderColor.SUCCESS -> R.string.qlotto4_folder_color_success
  FolderColor.WARNING -> R.string.qlotto4_folder_color_warning
  FolderColor.DANGER -> R.string.qlotto4_folder_color_danger
  else -> R.string.qlotto4_folder_color_neutral
}

@Composable
internal fun LibraryFolderSheet(
  sheet: LibrarySheet?,
  library: LibraryPreferences,
  names: Map<String, String>,
  onDismiss: () -> Unit,
  onPaper: (Paper) -> Unit,
  onFolder: (LibraryFolder) -> Unit,
  selectedFolders: Set<String>,
  onMoveNotes: (String) -> Unit,
  /** N2a · Il passo delle righe per le note nuove della cartella. */
  onSpacing: (Int) -> Unit = {},
  /** N4b · Carta e passo di serie delle Impostazioni per le cartelle senza scelta propria. */
  defaultPaper: Paper = Paper.PLAIN,
  defaultSpacing: Int = PaperSpacing.DEFAULT,
  onTint: ((PaperTint) -> Unit)? = null,
  onTemplate: ((PaperTemplate) -> Unit)? = null,
  folderId: String? = null,
) {
  FluidGlassModalPortal(
    item = sheet,
    onDismissRequest = onDismiss,
    presentation = FluidGlassModalPresentation.Sheet,
    paneTitle = sheet?.let { stringResource(it.title) },
  ) { mode ->
    val title = stringResource(mode.title)
    val current = folderId ?: library.currentId
    when (mode) {
      LibrarySheet.Create, LibrarySheet.Edit -> {
        val existing = if (mode == LibrarySheet.Edit) library.folders[current] else null
        var name by rememberSaveable(mode, current) { mutableStateOf(existing?.name.orEmpty()) }
        var icon by rememberSaveable(mode, current) { mutableStateOf(existing?.icon) }
        var color by rememberSaveable(mode, current) { mutableStateOf(existing?.color) }
        val subject = subjectIcon(icon, name)
        val dotBorder = MaterialTheme.colorScheme.outline.copy(alpha = 0.55f)
        FluidSheetScaffold(title = title) {
          FluidTextField(
            value = name,
            onValueChange = { name = it },
            label = stringResource(R.string.qlibrary_folder_name),
            modifier = Modifier.fillMaxWidth(),
          )
          Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
          ) {
            subjects.forEach { option ->
              FluidGlassIconButton(
                onClick = { icon = option.key },
                selected = option == subject,
                modifier = Modifier.semantics { selected = option == subject },
                grip = FluidPressGrip.YieldsToScroll,
              ) {
                Icon(option.icon, contentDescription = option.label())
              }
            }
          }
          val folderColorDesc = stringResource(R.string.qlotto4_folder_color)
          Row(
            modifier = Modifier
              .fillMaxWidth()
              .horizontalScroll(rememberScrollState())
              .selectableGroup()
              .semantics { contentDescription = folderColorDesc },
            horizontalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
            verticalAlignment = Alignment.CenterVertically,
          ) {
            val autoSelected = folderColorTone(color) == null
            FluidGlassIconButton(
              onClick = { color = null },
              selected = autoSelected,
              modifier = Modifier.semantics { selected = autoSelected },
              grip = FluidPressGrip.YieldsToScroll,
            ) {
              Icon(
                FluidIcons.AutoAwesome,
                contentDescription = stringResource(R.string.qlotto4_folder_color_auto),
                tint = folderAccent(subject.tone()),
              )
            }
            FolderColor.ALL.forEach { key ->
              val tone = folderColorTone(key) ?: FluidTone.Primary
              val dotColor = folderAccent(tone)
              val chosen = color == key
              FluidColorDot(
                color = dotColor,
                selected = chosen,
                label = stringResource(folderColorLabelRes(key)),
                onClick = { color = key },
                modifier = Modifier.drawWithContent {
                  drawContent()
                  drawCircle(dotBorder, radius = 15.dp.toPx(), style = Stroke(1.dp.toPx()))
                },
              )
            }
          }
          FluidButton(
            text = stringResource(R.string.qlibrary_save),
            fillWidth = true,
            enabled = sheet == mode && name.isNotBlank(),
            onClick = {
              val saved = existing?.copy(name = name.trim(), icon = subject.key, color = color)
                ?: LibraryFolder(name.trim(), current, subject.key, color = color)
              onFolder(saved)
            },
          )
        }
      }
      LibrarySheet.Move, LibrarySheet.MoveNotes -> {
        val movingNotes = mode == LibrarySheet.MoveNotes
        val source = if (movingNotes) null else (library.folders[current] ?: return@FluidGlassModalPortal)
        // The current folder can change under a multi-selection. Keep the chosen destination.
        var target by rememberSaveable(mode, source?.let { current }) { mutableStateOf(NoteInfo.ROOT) }
        val validTarget = target == NoteInfo.ROOT || target in library.folders
        LaunchedEffect(validTarget) { if (!validTarget && sheet == mode) onDismiss() }
        val destination = target.takeIf { validTarget } ?: NoteInfo.ROOT
        val canMove = validTarget && if (movingNotes) selectedFolders.any { it != destination }
          else destination != source?.parentId && current !in library.pathTo(destination)
        val choices = library.folders.filter { (id, folder) -> (movingNotes || id != current) && folder.parentId == destination }
          .keys.sortedBy { names.getValue(it).lowercase() }
        FluidSheetScaffold(
          title = title,
          actions = {
            FluidButton(
              text = stringResource(R.string.qlibrary_move_here),
              fillWidth = true,
              enabled = sheet == mode && canMove,
              onClick = {
                if (source == null) onMoveNotes(destination)
                else onFolder(source.copy(name = names.getValue(current), parentId = destination))
              },
            )
          },
        ) {
          LibraryBreadcrumb(library.pathTo(destination), names, sheet == mode) { target = it }
          if (choices.isNotEmpty()) {
            FluidListGroup {
              choices.forEachIndexed { index, id ->
                if (index > 0) FluidListDivider()
                val name = names.getValue(id)
                val folder = library.folders.getValue(id)
                val subject = subjectIcon(folder.icon, name)
                FluidListRow(
                  title = name,
                  subtitle = "",
                  tone = folder.resolvedTone(name),
                  leading = { Icon(subject.icon, contentDescription = null) },
                  onClick = { target = id },
                )
              }
            }
          }
        }
      }
      LibrarySheet.Paper -> {
        // D65 · Resta aperto dopo ogni scelta: carta e passo delle righe insieme, poi «Fine».
        FluidSheetScaffold(
          title = title,
          actions = {
            FluidButton(text = stringResource(R.string.qpage_done), fillWidth = true, onClick = onDismiss)
          },
        ) {
          val effectivePaper = library.paper(current, defaultPaper)
          val effectiveSpacing = library.spacing(current, defaultSpacing)
          val effectiveTint = library.tint(current)
          val effectiveTemplate = library.template(current)
          PaperChoices(effectivePaper, sheet == mode, onPaper)
          if (effectivePaper != Paper.PLAIN || effectiveTemplate != PaperTemplate.STANDARD) {
            FluidSectionHeader(stringResource(R.string.qpage_spacing))
            FluidListGroup {
              PaperSpacing.STEPS.forEachIndexed { index, step ->
                if (index > 0) FluidListDivider()
                val chosen = effectiveSpacing == step
                FluidListRow(
                  title = stringResource(spacingLabel(step)),
                  subtitle = "",
                  selected = chosen,
                  disclosure = false,
                  badge = if (chosen) ({ Icon(FluidIcons.Check, contentDescription = null) }) else null,
                  onClick = { if (sheet == mode) onSpacing(step) },
                )
              }
            }
          }
          if (onTint != null) {
            FluidSectionHeader(stringResource(R.string.qlottoe_folder_paper_tint))
            FluidListGroup {
              PaperTint.entries.forEachIndexed { index, tint ->
                if (index > 0) FluidListDivider()
                val chosen = effectiveTint == tint
                val labelRes = when (tint) {
                  PaperTint.WHITE -> R.string.qn6b_tint_white
                  PaperTint.CREAM -> R.string.qn6b_tint_cream
                  PaperTint.SAGE -> R.string.qn6b_tint_sage
                  PaperTint.SKY -> R.string.qn6b_tint_sky
                  PaperTint.SAND -> R.string.qn6b_tint_sand
                  PaperTint.GRAY -> R.string.qn6b_tint_gray
                }
                FluidListRow(
                  title = stringResource(labelRes),
                  subtitle = "",
                  selected = chosen,
                  disclosure = false,
                  badge = if (chosen) ({ Icon(FluidIcons.Check, contentDescription = null) }) else null,
                  onClick = { if (sheet == mode) onTint(tint) },
                )
              }
            }
          }
          if (onTemplate != null) {
            FluidSectionHeader(stringResource(R.string.qlottoe_folder_paper_template))
            FluidListGroup {
              PaperTemplate.entries.forEachIndexed { index, template ->
                if (index > 0) FluidListDivider()
                val chosen = effectiveTemplate == template
                val labelRes = when (template) {
                  PaperTemplate.STANDARD -> R.string.qlotto4_template_standard
                  PaperTemplate.CORNELL -> R.string.qlotto4_template_cornell
                  PaperTemplate.STAFF -> R.string.qlotto4_template_staff
                  PaperTemplate.ISOMETRIC -> R.string.qlotto4_template_isometric
                  PaperTemplate.WIDE_MARGIN -> R.string.qlotto4_template_wide_margin
                }
                FluidListRow(
                  title = stringResource(labelRes),
                  subtitle = "",
                  selected = chosen,
                  disclosure = false,
                  badge = if (chosen) ({ Icon(FluidIcons.Check, contentDescription = null) }) else null,
                  onClick = { if (sheet == mode) onTemplate(template) },
                )
              }
            }
          }
        }
      }
    }
  }
}

@Composable
private fun PaperChoices(effectivePaper: Paper, active: Boolean, onPaper: (Paper) -> Unit) {
  FluidListGroup {
    Paper.entries.forEachIndexed { index, paper ->
      if (index > 0) FluidListDivider()
      val chosen = effectivePaper == paper
      val label = when (paper) {
        Paper.PLAIN -> R.string.qlibrary_plain
        Paper.RULED -> R.string.qlibrary_ruled
        Paper.GRID -> R.string.qlibrary_grid
        Paper.DOTS -> R.string.qlibrary_dots
      }
      FluidListRow(
        title = stringResource(label),
        subtitle = "",
        selected = chosen,
        disclosure = false,
        badge = if (chosen) ({ Icon(FluidIcons.Check, contentDescription = null) }) else null,
        onClick = { if (active) onPaper(paper) },
      )
    }
  }
}
