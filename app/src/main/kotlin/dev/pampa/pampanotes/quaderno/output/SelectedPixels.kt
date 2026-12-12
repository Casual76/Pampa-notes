package dev.pampa.pampanotes.quaderno.output

import android.graphics.Bitmap
import dev.pampa.pampanotes.core.quaderno.aria.SheetArea
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Apply the authorized area before filtering, including the footprint of a rotated source pixel. */
internal class SelectedPixels(
  val area: SheetArea,
  left: Float,
  top: Float,
  private val width: Float,
  private val height: Float,
  angle: Float = 0f,
) {
  private val centerX = left + width * .5
  private val centerY = top + height * .5
  private val radians = Math.toRadians(angle.toDouble() % 360.0)
  private val c = cos(radians).let { if (abs(it) < 1e-12) 0.0 else it }
  private val s = sin(radians).let { if (abs(it) < 1e-12) 0.0 else it }
  private val radiusX = (abs(c) * width + abs(s) * height) * .5
  private val radiusY = (abs(c) * height + abs(s) * width) * .5
  val clipped = centerX - radiusX < area.left || centerY - radiusY < area.top ||
    centerX + radiusX > area.right || centerY + radiusY > area.bottom

  suspend fun apply(source: Bitmap) {
    if (!clipped) return
    require(source.isMutable)
    val ax = c * width / source.width
    val ay = s * width / source.width
    val bx = -s * height / source.height
    val by = c * height / source.height
    val halfX = (abs(ax) + abs(bx)) * .5
    val halfY = (abs(ay) + abs(by)) * .5
    val first = .5 - source.width * .5
    val line = IntArray(source.width)
    for (row in 0 until source.height) {
      if (row % 64 == 0) currentCoroutineContext().ensureActive()
      val v = row + .5 - source.height * .5
      val x0 = centerX + ax * first + bx * v
      val y0 = centerY + ay * first + by * v
      source.getPixels(line, 0, line.size, 0, row, line.size, 1)
      for (i in line.indices) {
        val x = x0 + ax * i
        val y = y0 + ay * i
        if (x - halfX < area.left || y - halfY < area.top ||
          x + halfX > area.right || y + halfY > area.bottom) line[i] = 0
      }
      source.setPixels(line, 0, line.size, 0, row, line.size, 1)
    }
  }
}
