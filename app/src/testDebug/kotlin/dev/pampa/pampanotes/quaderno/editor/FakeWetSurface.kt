package dev.pampa.pampanotes.quaderno.editor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import dev.pampa.pampanotes.quaderno.ink.WetScene
import dev.pampa.pampanotes.quaderno.ink.WetToken

/**
 * Uno strato bagnato finto per la JVM. Come `ParamQueue` di graphics-core trattiene ogni gettone finché lo strato non
 * si svuota; disegna subito ([drawNow]) come uno strato veloce, o solo a [flush] come uno che resta indietro.
 */
internal class FakeWetSurface(
  context: Context,
  private val scene: WetScene,
  private val pixels: Bitmap? = null,
) : WetSurface {
  override val view = View(context)
  var isValid = true
  override val valid: Boolean get() = isValid
  val retained = ArrayList<WetToken>()
  var drawNow = true
  var released = false
  var clears = 0
  var supportsAtomicHandoff = false
  var completeClearImmediately = true
  var atomicHides = 0
  private var pendingCommit: (() -> Unit)? = null
  private var pendingClear: (() -> Unit)? = null
  override var onReset: (() -> Unit)? = null
  private val waiting = ArrayList<WetToken>()
  private val scratch by lazy { Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888) }

  override fun render(token: WetToken) {
    retained += token
    if (drawNow) paint(token) else waiting += token
  }

  fun flush() {
    waiting.forEach(::paint)
    waiting.clear()
  }

  override fun hideForHandoff(hostView: View, handoffEpoch: Int, onCommitted: () -> Unit): Boolean {
    if (!supportsAtomicHandoff) return false
    atomicHides++
    pendingCommit = {
      scene.markHandoffCommitted(handoffEpoch)
      onCommitted()
    }
    return true
  }

  fun commitAtomicHandoff() {
    val cb = pendingCommit ?: return
    pendingCommit = null
    cb()
  }

  private fun paint(token: WetToken) {
    scene.draw(Canvas(pixels ?: scratch), token)
    if (!scene.shouldHideLayer()) scene.presented()
  }

  override fun clear(onCleared: (() -> Unit)?) {
    clears++
    retained.clear()
    waiting.clear()
    if (pixels?.isRecycled == false) pixels.eraseColor(0)
    if (onCleared != null) {
      if (completeClearImmediately) onCleared() else pendingClear = onCleared
    }
  }

  fun completeAtomicClear() {
    val cb = pendingClear ?: return
    pendingClear = null
    cb()
  }

  override fun release() {
    released = true
  }
}
