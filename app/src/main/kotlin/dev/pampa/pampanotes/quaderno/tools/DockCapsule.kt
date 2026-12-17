package dev.pampa.pampanotes.quaderno.tools

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import dev.antigravity.fluidengine.ui.fluid.FluidMetrics

internal enum class DockKind { Tools, Formatting, Selection, Eyedropper, Reading }

/** Quello che la capsula in fondo al foglio porta adesso. Due volti dello stesso [kind] sono lo stesso, aggiornato. */
internal class DockFace(
  val kind: DockKind,
  /** Il nome che TalkBack dice quando la capsula cambia; nullo se la pagina lo annuncia già per conto suo. */
  val label: String?,
  val leading: (@Composable RowScope.() -> Unit)? = null,
  val trailing: (@Composable RowScope.() -> Unit)? = null,
  val content: @Composable RowScope.() -> Unit,
)

/**
 * Le capsule in fondo al foglio. [lower] non si muove mai: quando c'è posto per due, [upper] spunta da dietro di lei e
 * ci rientra.
 */
@Composable
internal fun DockStack(
  modifier: Modifier = Modifier,
  upper: @Composable () -> DockFace?,
  lower: @Composable () -> DockFace?,
) {
  Column(
    modifier = modifier,
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(FluidMetrics.GlassSpacing),
  ) {
    DockCapsule(placement = FluidFloatingCapsulePlacement.Free, face = upper)
    DockCapsule(placement = FluidFloatingCapsulePlacement.Free, face = lower)
  }
}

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
  face: @Composable () -> DockFace?,
) {
  val now = face()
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
  // Tornando a un volto che sta ancora uscendo, l'engine ne apre uno strato nuovo: di due uguali vale l'ultimo.
  val changes = remember { intArrayOf(0) }
  val latest = remember(shown.kind) { ++changes[0] }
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
    val arriving = remember(face.kind) { latest } == latest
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
