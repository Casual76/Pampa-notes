package dev.pampa.pampanotes.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import java.util.UUID
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import dev.antigravity.fluidengine.ui.fluid.FluidAlert
import dev.antigravity.fluidengine.ui.fluid.FluidAlertAction
import dev.antigravity.fluidengine.ui.fluid.FluidBackHandler
import dev.antigravity.fluidengine.ui.fluid.FluidSelectionMark
import dev.antigravity.fluidengine.ui.fluid.FluidSelectionState
import dev.antigravity.fluidengine.ui.fluid.fluidLanguage
import dev.antigravity.fluidengine.ui.fluid.rememberFluidSelectionState
import dev.antigravity.fluidengine.ui.fluid.toolbar.FluidSelectionLabels
import dev.pampa.pampanotes.R

/**
 * Il segno di una riga in selezione multipla: `FluidSelectionMark` dell'engine (un nodo solo, la
 * spunta che si disegna, scura su un disco chiaro), con le parole di TalkBack nella lingua dell'app.
 */
@Composable
fun SelectionMark(selected: Boolean, tint: Color? = null) {
  FluidSelectionMark(
    selected = selected,
    tint = tint ?: Color.Unspecified,
    contentDescription = stringResource(if (selected) R.string.a11y_selected else R.string.a11y_not_selected),
  )
}

/**
 * La selezione multipla di una schermata, appoggiata a [FluidSelectionState] dell'engine per la
 * barra di selezione 4.0 (`FluidToolbarScope.selection`, capsula in basso al posto della tab bar,
 * «Seleziona tutto» / «Deseleziona tutto», conteggio animato e back predittivo D1).
 */
@Stable
class SelectionState internal constructor(
  val engineState: FluidSelectionState<String>,
  private val activeState: MutableState<Boolean>,
  private val snapshotTokenState: MutableState<String?>,
  private val snapshotIdsState: MutableState<Set<String>>,
) {
  var active: Boolean
    get() = activeState.value
    private set(value) {
      activeState.value = value
    }

  /** Vero se almeno un elemento e' selezionato (esplicito o «tutti tranne» sul taglio corrente). */
  val hasSelection: Boolean get() = engineState.isActive

  private fun belongsToSnapshot(id: String): Boolean {
    if (!engineState.isAllExcept) return true
    val token = snapshotTokenState.value ?: return false
    return engineState.snapshot == token && id in snapshotIdsState.value
  }

  operator fun contains(id: String): Boolean =
    engineState.isSelected(id, belongsToSnapshot = belongsToSnapshot(id))

  fun countIn(total: Int): Int {
    if (!engineState.isAllExcept) return engineState.countIn(total)
    val token = snapshotTokenState.value ?: return 0
    if (engineState.snapshot != token) return 0
    return snapshotIdsState.value.count { engineState.isSelected(it, belongsToSnapshot = true) }
  }

  /** Risolve gli id scelti dentro l'insieme visibile [allIds], ignorando righe arrivate dopo il taglio. */
  fun idsIn(allIds: Iterable<String>): Set<String> =
    allIds.filterTo(LinkedHashSet()) { contains(it) }

  /** Apre la selezione; con [first], quella riga e' gia' scelta (il «Seleziona» tenendola premuta). */
  fun start(first: String? = null) {
    active = true
    snapshotTokenState.value = null
    snapshotIdsState.value = emptySet()
    engineState.clear()
    if (first != null) engineState.select(first)
  }

  fun toggle(id: String) {
    if (engineState.isAllExcept) {
      val token = snapshotTokenState.value
      val inSnapshot = token != null && engineState.snapshot == token && id in snapshotIdsState.value
      if (!inSnapshot) {
        // Riga arrivata dopo «Seleziona tutto» (o prima nascosta): materializza la selezione corrente
        // in forma esplicita e include questa riga senza selezionare righe estranee.
        val kept = if (token != null && engineState.snapshot == token) {
          snapshotIdsState.value.filterTo(LinkedHashSet()) { engineState.isSelected(it, belongsToSnapshot = true) }
        } else {
          linkedSetOf()
        }
        snapshotTokenState.value = null
        snapshotIdsState.value = emptySet()
        engineState.clear()
        kept.forEach(engineState::select)
        engineState.select(id)
        return
      }
    }
    engineState.toggle(id)
  }

  /**
   * «Seleziona tutto» congelando esattamente gli id attualmente mostrati [displayedIds]: righe
   * filtrate, nascoste in sezioni chiuse o arrivate via sync dopo il tocco restano fuori.
   */
  fun selectAll(displayedIds: Collection<String>) {
    val frozen = displayedIds.toCollection(LinkedHashSet())
    active = true
    if (frozen.isEmpty()) {
      snapshotTokenState.value = null
      snapshotIdsState.value = emptySet()
      engineState.clear()
      return
    }
    val token = UUID.randomUUID().toString()
    snapshotTokenState.value = token
    snapshotIdsState.value = frozen
    engineState.selectAll(snapshot = token)
  }

  fun exit() {
    active = false
    snapshotTokenState.value = null
    snapshotIdsState.value = emptySet()
    engineState.clear()
  }
}

private val SnapshotIdsSaver: Saver<MutableState<Set<String>>, Any> = Saver(
  save = { state ->
    val ids = state.value
    if (ids.size > FluidSelectionState.DefaultMaxSavedKeys) ArrayList<String>() else ArrayList(ids)
  },
  restore = { raw ->
    val list = (raw as? List<*>)?.filterIsInstance<String>().orEmpty()
    mutableStateOf(list.toCollection(LinkedHashSet()))
  },
)

/**
 * Una selezione che sopravvive alla rotazione e al cambio di regime dei pannelli.
 *
 * Con `FluidToolbarScope.selection(...)` il back predittivo lo registra gia' la barra; passa
 * [handleBack] = true solo dove la schermata non dichiara una `selection { }`.
 */
@Composable
fun rememberSelection(handleBack: Boolean = false): SelectionState {
  val engineState = rememberFluidSelectionState<String>()
  val activeState = rememberSaveable { mutableStateOf(false) }
  val snapshotTokenState = rememberSaveable { mutableStateOf<String?>(null) }
  val snapshotIdsState = rememberSaveable(saver = SnapshotIdsSaver) { mutableStateOf(emptySet()) }
  val state = remember(engineState, activeState, snapshotTokenState, snapshotIdsState) {
    SelectionState(engineState, activeState, snapshotTokenState, snapshotIdsState)
  }
  if (handleBack) {
    FluidBackHandler(enabled = state.active) { state.exit() }
  }
  return state
}

/** Le parole della barra di selezione 4.0 nella lingua dell'app. */
@Composable
fun rememberSelectionLabels(): FluidSelectionLabels {
  val language = fluidLanguage()
  return remember(language) { FluidSelectionLabels.of(language) }
}

/** Il nome del pacchetto di un export di note scelte a mano da piu' materie: «4 note». */
@Composable
fun selectedNotesLabel(count: Int): String = pluralStringResource(R.plurals.selection_export_notes, count, count)

/** La conferma prima di eliminare le note scelte: con loro se ne vanno registrazioni e originali. */
@Composable
fun ConfirmDeleteNotes(count: Int, onConfirm: () -> Unit, onDismiss: () -> Unit) {
  FluidAlert(
    onDismissRequest = onDismiss,
    title = stringResource(R.string.selection_delete_title),
    message = pluralStringResource(R.plurals.selection_delete_notes_message, count, count),
    actions = listOf(
      FluidAlertAction(
        label = stringResource(R.string.action_delete),
        emphasis = FluidAlertAction.Emphasis.Destructive,
        onClick = {
          onDismiss()
          onConfirm()
        },
      ),
      FluidAlertAction(label = stringResource(R.string.action_cancel), onClick = onDismiss),
    ),
  )
}
