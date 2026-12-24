package dev.pampa.pampanotes.quaderno

import android.graphics.Color
import dev.antigravity.fluidengine.ink.FluidInk
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.quaderno.ink.NotebookInkRenderer
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class LottoBRPenDeviceTest : LongNoteDeviceBench() {
  /**
   * The native ink refuses a whole stroke for a sample repeated in the same instant, or for an orientation a hair below
   * zero. Refused, the finished stroke is drawn in another way than the one under the pen, and changes shape.
   */
  @Test fun br01TheNativeInkTakesAStrokeInWhichThePenRests() = probe("BR01", generate = false) {
    assumeTrue(FluidInk.nativeAvailable)
    fun inputs(orientation: Float = 0f, rests: Boolean = false): Int {
      val points = InkPoints.Builder().apply {
        for (i in 0..30) {
          val y = 200f + 60f * kotlin.math.sin(i / 4f)
          add(60f + i * 12f, y, i * 8, .5f, .2f, orientation)
          if (rests && i % 5 == 0) add(60f + i * 12f, y, i * 8, .9f, .4f, orientation)
        }
      }.build()
      val stroke = PenStroke(brush = Brush.MONOLINE, color = Color.BLACK, width = 9f, points = points)
      return requireNotNull(NotebookInkRenderer().nativeStroke(stroke, Color.BLACK)).inputs.size
    }
    val plain = inputs()
    assertEquals(31, plain)
    assertEquals(plain, inputs(rests = true))
    assertEquals(plain, inputs(orientation = -1e-8f))
    assertEquals(plain, inputs(orientation = -1.2f))
    report("phase=verified inputs=$plain")
  }
}
