package dev.pampa.pampanotes.quaderno.tools

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import dev.antigravity.fluidengine.ui.fluid.FluidFloatingCapsule
import dev.antigravity.fluidengine.ui.fluid.FluidFloatingCapsuleDefaults
import dev.antigravity.fluidengine.ui.fluid.FluidFloatingCapsulePlacement
import dev.antigravity.fluidengine.ui.fluid.FluidGlassContentTransition

internal enum class DockKind { Tools, Formatting, Selection, Eyedropper, Reading }

/** Quello che la capsula in fondo al foglio porta adesso. Due volti dello stesso [kind] sono lo stesso, aggiornato. */
internal class DockFace(
  val kind: DockKind,
  /** Il nome che TalkBack dice quando la capsula cambia. */
  val label: String,
  val leading: (@Composable RowScope.() -> Unit)? = null,
  val trailing: (@Composable RowScope.() -> Unit)? = null,
  val content: @Composable RowScope.() -> Unit,
)

/**
 * La capsula in fondo al foglio è un vetro solo, che cambia larghezza e comandi: passando dagli strumenti alla
 * selezione non ne sparisce una e non ne compare un'altra. Con un [face] nullo si ritira come ogni capsula dell'engine.
 *
 * [face] è una lambda perché lo stato dei singoli dock (un pannello aperto, un lavoro in corso) ricomponga la capsula
 * e non la pagina che la contiene.
 */
@Composable
internal fun DockCapsule(
  modifier: Modifier = Modifier,
  placement: FluidFloatingCapsulePlacement = FluidFloatingCapsulePlacement.ReplacingTabBar,
  /** Nata a pagina già aperta: entra dal basso invece di esserci di colpo. */
  arrives: Boolean = false,
  face: @Composable () -> DockFace?,
) {
  var placed by remember { mutableStateOf(!arrives) }
  LaunchedEffect(Unit) { placed = true }
  val now = face().takeIf { placed }
  val last = remember { arrayOfNulls<DockFace>(1) }
  if (now != null) last[0] = now
  val shown = last[0]
  FluidFloatingCapsule(modifier = modifier, visible = now != null, placement = placement, label = shown?.label) {
    if (shown != null) DockContent(shown, live = now != null)
  }
}

/** Chi esce si sfoca mentre chi entra si fa nitido, e la capsula prende subito la misura di chi entra. */
@Composable
private fun DockContent(shown: DockFace, live: Boolean) {
  var width by remember { mutableIntStateOf(0) }
  FluidGlassContentTransition(
    targetState = shown,
    key = { it.kind },
    contentAlignment = Alignment.CenterStart,
    // Il cambio tiene insieme i due contenuti: senza, il più largo terrebbe aperta la capsula finché non è sparito.
    modifier = Modifier.layout { measurable, constraints ->
      val both = measurable.measure(constraints)
      layout(minOf(width, both.width), both.height) { both.placeRelative(0, 0) }
    },
  ) { face ->
    val arriving = face.kind == shown.kind
    Box(contentAlignment = Alignment.CenterStart) {
      Row(
        modifier = if (arriving) Modifier.layout { measurable, constraints ->
          val row = measurable.measure(constraints)
          width = row.width
          layout(row.width, row.height) { row.place(0, 0) }
        } else Modifier.clearAndSetSemantics { hideFromAccessibility() },
        horizontalArrangement = Arrangement.spacedBy(FluidFloatingCapsuleDefaults.Spacing),
        verticalAlignment = Alignment.CenterVertically,
      ) {
        face.leading?.invoke(this)
        face.content(this)
        face.trailing?.invoke(this)
      }
      // I comandi che se ne vanno sono ancora a schermo per un istante, ma parlano di uno stato che non c'è più.
      if (!arriving || !live) Spacer(Modifier.matchParentSize().pointerInput(Unit) {
        awaitEachGesture { awaitFirstDown(requireUnconsumed = false).consume() }
      })
    }
  }
}
