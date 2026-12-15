package dev.pampa.pampanotes.quaderno.editor

import android.animation.ValueAnimator
import android.os.Build
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.TargetBasedAnimation
import androidx.compose.animation.core.VectorConverter

/**
 * Una molla di FluidMotion letta come funzione del tempo, per il foglio che si ridisegna da sé e
 * non è Compose. Segue la scala delle animazioni di sistema; con le animazioni spente (movimento
 * ridotto) è subito alla fine.
 */
internal class FluidCurve(spec: FiniteAnimationSpec<Float>) {
  private val animation = TargetBasedAnimation(spec, Float.VectorConverter, 0f, 1f)
  private val duration = animation.durationNanos

  /** From 0 at the start to 1 at rest. */
  fun at(elapsedMs: Long, reducedMotion: Boolean = false): Float {
    if (reducedMotion) return 1f
    val nanos = scaled(elapsedMs) ?: return 1f
    return when {
      nanos <= 0L -> 0f
      nanos >= duration -> 1f
      else -> animation.getValueFromNanos(nanos)
    }
  }

  fun running(elapsedMs: Long, reducedMotion: Boolean = false): Boolean {
    if (reducedMotion) return false
    val nanos = scaled(elapsedMs) ?: return false
    return nanos < duration
  }

  private fun scaled(elapsedMs: Long): Long? {
    if (!ValueAnimator.areAnimatorsEnabled()) return null
    // The scale itself is public from Android 13; before, only «off» is known.
    val scale = if (Build.VERSION.SDK_INT >= 33) ValueAnimator.getDurationScale() else 1f
    if (scale <= 0f) return null
    return (maxOf(0L, elapsedMs) * 1_000_000.0 / scale).toLong()
  }
}
