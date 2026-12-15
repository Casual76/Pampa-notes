package dev.pampa.pampanotes.quaderno.editor

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import dev.antigravity.fluidengine.ui.fluid.FluidCapsuleShape
import dev.antigravity.fluidengine.ui.fluid.FluidMetrics
import dev.antigravity.fluidengine.ui.fluid.FluidMotion
import dev.antigravity.fluidengine.ui.fluid.LocalFluidMotionPolicy
import dev.pampa.pampanotes.R
import kotlinx.coroutines.delay

/**
 * N2a · «Pagina N di M» sopra il foglio di una nota a pagine: compare all'apertura e a ogni cambio di pagina, poi
 * svanisce. TalkBack lo legge senza spostare il fuoco (regione viva cortese). Sta sopra il foglio, non dentro.
 *
 * Recensione N2a · Il nodo resta sempre composto e svanisce solo la trasparenza: una regione viva ricreata a ogni
 * comparsa è un nodo nuovo, e TalkBack annuncia i cambi di una regione che conosce, non la nascita di una.
 */
@Composable
internal fun PageIndicator(
  index: Int,
  count: Int,
  modifier: Modifier = Modifier,
  showVisual: Boolean = true,
) {
  var shown by remember { mutableStateOf(false) }
  LaunchedEffect(index, count, showVisual) {
    if (!showVisual) {
      shown = false
      return@LaunchedEffect
    }
    shown = true
    delay(VISIBLE_MS)
    shown = false
  }
  val reduced = LocalFluidMotionPolicy.current.reducedMotion
  val alpha by animateFloatAsState(
    targetValue = if (shown && showVisual) 1f else 0f,
    animationSpec = if (reduced) FluidMotion.instant() else FluidMotion.standard(),
    label = "indicatore di pagina",
  )
  val label = stringResource(R.string.qn_page, index + 1, count)
  // Un solo nodo, letto come regione viva: il numeratore sotto il foglio resta il comando da toccare.
  Box(
    modifier
      .padding(FluidMetrics.GlassSpacing)
      .graphicsLayer { this.alpha = alpha }
      .clearAndSetSemantics {
        contentDescription = label
        liveRegion = LiveRegionMode.Polite
      },
  ) {
    Surface(shape = FluidCapsuleShape, color = MaterialTheme.colorScheme.inverseSurface) {
      Text(
        text = label,
        style = MaterialTheme.typography.labelLarge,
        color = MaterialTheme.colorScheme.inverseOnSurface,
        modifier = Modifier.padding(horizontal = FluidMetrics.GroupSpacing, vertical = FluidMetrics.GlassSpacing),
      )
    }
  }
}

/** Quanto resta in vista dopo l'ultimo cambio di pagina. */
internal const val VISIBLE_MS = 1_800L
