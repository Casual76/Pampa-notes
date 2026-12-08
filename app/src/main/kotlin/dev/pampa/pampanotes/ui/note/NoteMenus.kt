package dev.pampa.pampanotes.ui.note

import dev.antigravity.fluidengine.ui.fluid.FluidContextAction
import dev.antigravity.fluidengine.ui.fluid.icons.Add
import dev.antigravity.fluidengine.ui.fluid.icons.AutoAwesome
import dev.antigravity.fluidengine.ui.fluid.icons.CheckCircle
import dev.antigravity.fluidengine.ui.fluid.icons.CloudUpload
import dev.antigravity.fluidengine.ui.fluid.icons.Computer
import dev.antigravity.fluidengine.ui.fluid.icons.Delete
import dev.antigravity.fluidengine.ui.fluid.icons.DocumentScanner
import dev.antigravity.fluidengine.ui.fluid.icons.Download
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Insights
import dev.antigravity.fluidengine.ui.fluid.icons.Link
import dev.antigravity.fluidengine.ui.fluid.icons.Mic
import dev.antigravity.fluidengine.ui.fluid.icons.Palette
import dev.antigravity.fluidengine.ui.fluid.icons.PhoneAndroid
import dev.antigravity.fluidengine.ui.fluid.icons.Refresh
import dev.antigravity.fluidengine.ui.fluid.icons.Star
import dev.antigravity.fluidengine.ui.fluid.icons.Tune

/** Le parole dei menu della nota, gia' nella lingua dell'app (i menu si compongono fuori dalla composizione). */
data class NoteMenuLabels(
  val add: String,
  val record: String,
  val sketch: String,
  val scan: String,
  val importFile: String,
  val pin: String,
  val unpin: String,
  val stats: String,
  val tools: String,
  val repair: String,
  val rederive: String,
  val retranscribeAll: String,
  val chooseSessions: String,
  val delete: String,
  val shareLink: String,
  val sendToDevices: String,
  /** Wave C · «Continua su un altro dispositivo» (Pampa Store, «I tuoi dispositivi»); null: la voce non c'e'. */
  val continueOnDevice: String? = null,
)

/** Cosa si puo' fare adesso nel menu «⋯» della nota: le voci che non valgono non ci sono. */
data class NoteMenuState(
  val pinned: Boolean,
  /** «Solo sul computer», gia' composta da `ComputerOnlyControls.noteAction` (label, stato, azione). */
  val computerOnly: FluidContextAction?,
  val canRepair: Boolean,
  val canRederive: Boolean,
  val canRetranscribeAll: Boolean,
  val canChooseSessions: Boolean,
)

/** Le azioni dietro le voci del menu della nota. */
class NoteMenuCallbacks(
  val onRecord: () -> Unit,
  val onSketch: () -> Unit,
  val onScan: () -> Unit,
  val onImport: () -> Unit,
  val onTogglePinned: () -> Unit,
  val onStats: () -> Unit,
  val onRepair: () -> Unit,
  val onRederive: () -> Unit,
  val onRetranscribeAll: () -> Unit,
  val onChooseSessions: () -> Unit,
  val onDelete: () -> Unit,
)

/**
 * Il menu «⋯» della nota, a strati (menu 4.0): erano tredici voci in fila, con «Modifica» e «Registra» ripetute dalla
 * barra e «Esporta», «Condividi», «Invia» separate. Adesso:
 *
 * 1. **Aggiungi ›** — registra, nuovo schizzo, scansiona, importa (un sottomenu dentro lo stesso vetro);
 * 2. una sezione con fissa/togli, statistiche e «solo sul computer»;
 * 3. **Strumenti ›** — solo se c'e' qualcosa da riparare, ricavare o ritrascrivere;
 * 4. **Elimina**, distruttiva, in una sezione sua.
 *
 * Condividere sta nel tasto «Condividi» della barra ([noteShareMenu]), non qui: nessun doppione.
 */
fun noteOverflowMenu(
  labels: NoteMenuLabels,
  state: NoteMenuState,
  callbacks: NoteMenuCallbacks,
): List<FluidContextAction> = buildList {
  add(
    FluidContextAction(
      label = labels.add,
      icon = FluidIcons.Add,
      children = listOf(
        FluidContextAction(label = labels.record, icon = FluidIcons.Mic, onClick = callbacks.onRecord),
        FluidContextAction(label = labels.sketch, icon = FluidIcons.Palette, onClick = callbacks.onSketch),
        FluidContextAction(label = labels.scan, icon = FluidIcons.DocumentScanner, onClick = callbacks.onScan),
        FluidContextAction(label = labels.importFile, icon = FluidIcons.Download, onClick = callbacks.onImport),
      ),
      onClick = {},
    ),
  )
  add(
    FluidContextAction(
      label = if (state.pinned) labels.unpin else labels.pin,
      icon = if (state.pinned) FluidIcons.Filled.Star else FluidIcons.Star,
      startsSection = true,
      onClick = callbacks.onTogglePinned,
    ),
  )
  add(FluidContextAction(label = labels.stats, icon = FluidIcons.Insights, onClick = callbacks.onStats))
  state.computerOnly?.let { add(it.copy(icon = it.icon ?: FluidIcons.Computer)) }
  val tools = buildList {
    if (state.canRetranscribeAll) add(FluidContextAction(label = labels.retranscribeAll, icon = FluidIcons.Refresh, onClick = callbacks.onRetranscribeAll))
    if (state.canChooseSessions) add(FluidContextAction(label = labels.chooseSessions, icon = FluidIcons.CheckCircle, onClick = callbacks.onChooseSessions))
    if (state.canRepair) add(FluidContextAction(label = labels.repair, icon = FluidIcons.Refresh, onClick = callbacks.onRepair))
    if (state.canRederive) add(FluidContextAction(label = labels.rederive, icon = FluidIcons.AutoAwesome, onClick = callbacks.onRederive))
  }
  if (tools.isNotEmpty()) {
    add(FluidContextAction(label = labels.tools, icon = FluidIcons.Tune, startsSection = true, children = tools, onClick = {}))
  }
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

/**
 * Il menu del tasto «Condividi» della barra (tenendo premuto): il tocco esporta, il menu offre il link pubblico e
 * l'invio dei file agli altri dispositivi (il relay di sempre, `CloudRelaySheet`).
 *
 * Wave C · Con [onContinueOnDevice] e l'etichetta [NoteMenuLabels.continueOnDevice] c'e' anche «Continua su un altro
 * dispositivo»: l'indirizzo F8.12 della nota a «I tuoi dispositivi» di Pampa Store (`PampaPeople.sendToMyDevices`). E'
 * un'altra cosa dall'invio dei file e non lo sostituisce; senza Store (null) la voce non compare.
 */
fun noteShareMenu(
  labels: NoteMenuLabels,
  onShareLink: () -> Unit,
  onSendToDevices: () -> Unit,
  onContinueOnDevice: (() -> Unit)? = null,
): List<FluidContextAction> = buildList {
  add(FluidContextAction(label = labels.shareLink, icon = FluidIcons.Link, onClick = onShareLink))
  add(FluidContextAction(label = labels.sendToDevices, icon = FluidIcons.CloudUpload, onClick = onSendToDevices))
  val continueLabel = labels.continueOnDevice
  if (continueLabel != null && onContinueOnDevice != null) {
    add(FluidContextAction(label = continueLabel, icon = FluidIcons.PhoneAndroid, onClick = onContinueOnDevice))
  }
}
