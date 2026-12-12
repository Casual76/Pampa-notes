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

  private fun paint(token: WetToken) {
    scene.draw(Canvas(pixels ?: scratch), token)
    scene.presented()
  }

  override fun clear() {
    clears++
    retained.clear()
    waiting.clear()
    pixels?.eraseColor(0)
  }

  override fun release() {
    released = true
  }
}
