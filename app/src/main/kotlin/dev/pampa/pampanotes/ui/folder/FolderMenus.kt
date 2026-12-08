package dev.pampa.pampanotes.ui.folder

import dev.antigravity.fluidengine.ui.fluid.FluidContextAction
import dev.antigravity.fluidengine.ui.fluid.icons.Add
import dev.antigravity.fluidengine.ui.fluid.icons.CheckCircle
import dev.antigravity.fluidengine.ui.fluid.icons.Cloud
import dev.antigravity.fluidengine.ui.fluid.icons.Computer
import dev.antigravity.fluidengine.ui.fluid.icons.Delete
import dev.antigravity.fluidengine.ui.fluid.icons.Download
import dev.antigravity.fluidengine.ui.fluid.icons.Edit
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Folder
import dev.antigravity.fluidengine.ui.fluid.icons.Mic
import dev.antigravity.fluidengine.ui.fluid.icons.SwapHoriz

/** Le parole del menu della cartella, gia' nella lingua dell'app. */
data class FolderMenuLabels(
  val add: String,
  val record: String,
  val importFile: String,
  val newSubfolder: String,
  val select: String,
  val folder: String,
  val edit: String,
  val cloud: String,
  val toRecordings: String,
  val toSchool: String,
  val delete: String,
)

/** Cosa vale adesso nel menu della cartella. */
data class FolderMenuState(
  /** La cartella e' caricata: senza, le voci sulla cartella non ci sono. */
  val hasFolder: Boolean,
  val hasNotes: Boolean,
  val personal: Boolean,
  val canChangeSection: Boolean,
  /** «Solo sul computer», gia' composta da `ComputerOnlyControls.folderAction`. */
  val computerOnly: FluidContextAction?,
)

class FolderMenuCallbacks(
  val onRecord: () -> Unit,
  val onImport: () -> Unit,
  val onNewSubfolder: () -> Unit,
  val onSelect: () -> Unit,
  val onEdit: () -> Unit,
  val onCloud: () -> Unit,
  val onMoveSection: () -> Unit,
  val onDelete: () -> Unit,
)

/**
 * Il menu «⋯» della cartella, a strati (menu 4.0). Erano dieci voci in fila; adesso al primo livello:
 *
 * 1. **Aggiungi ›** — registra, importa, nuova sottocartella;
 * 2. **Seleziona** (se ci sono note);
 * 3. **Cartella ›** — modifica, trascrizione nel cloud, solo sul computer, sposta fra le sezioni;
 * 4. **Elimina cartella**, distruttiva, in una sezione sua.
 *
 * «Esporta» sta in vista nella barra; la nota nuova e' il «+». Nessuna voce e' ripetuta.
 */
fun folderOverflowMenu(
  labels: FolderMenuLabels,
  state: FolderMenuState,
  callbacks: FolderMenuCallbacks,
): List<FluidContextAction> = buildList {
  add(
    FluidContextAction(
      label = labels.add,
      icon = FluidIcons.Add,
      children = listOf(
        FluidContextAction(label = labels.record, icon = FluidIcons.Mic, onClick = callbacks.onRecord),
        FluidContextAction(label = labels.importFile, icon = FluidIcons.Download, onClick = callbacks.onImport),
        FluidContextAction(label = labels.newSubfolder, icon = FluidIcons.Folder, onClick = callbacks.onNewSubfolder),
      ),
      onClick = {},
    ),
  )
  if (state.hasNotes) {
    add(FluidContextAction(label = labels.select, icon = FluidIcons.CheckCircle, onClick = callbacks.onSelect))
  }
  if (!state.hasFolder) return@buildList
  val folderItems = buildList {
    add(FluidContextAction(label = labels.edit, icon = FluidIcons.Edit, onClick = callbacks.onEdit))
    add(FluidContextAction(label = labels.cloud, icon = FluidIcons.Cloud, onClick = callbacks.onCloud))
    state.computerOnly?.let { add(it.copy(icon = it.icon ?: FluidIcons.Computer)) }
    if (state.canChangeSection) {
      add(
        FluidContextAction(
          label = if (state.personal) labels.toSchool else labels.toRecordings,
          icon = FluidIcons.SwapHoriz,
          onClick = callbacks.onMoveSection,
        ),
      )
    }
  }
  add(FluidContextAction(label = labels.folder, icon = FluidIcons.Folder, startsSection = true, children = folderItems, onClick = {}))
  add(
    FluidContextAction(
      label = labels.delete,
      icon = FluidIcons.Delete,
      destructive = true,
      startsSection = true,
      onClick = callbacks.onDelete,
    ),
  )
}
