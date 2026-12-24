package dev.pampa.pampanotes.quaderno

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import dev.antigravity.fluidengine.ink.FluidInk
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.quaderno.ink.NotebookInkRenderer
import org.junit.Assert.*
import org.junit.Test

class LottoBRPenDeviceTest : LongNoteDeviceBench() {
  /** The native ink refuses a sample repeated in the same instant and an orientation a hair below zero: the stroke must not notice. */
  @Test fun br01AStrokeKeepsItsShapeWhenThePenRests() = probe("BR01", generate = false) {
    fun stroke(rests: Boolean) = PenStroke(brush = Brush.MONOLINE, color = Color.BLACK, width = 9f,
      points = InkPoints.Builder().apply {
        for (i in 0..30) {
          val y = 200f + 60f * kotlin.math.sin(i / 4f)
          add(60f + i * 12f, y, i * 8, .5f, .2f, if (rests) -1e-8f else 0f)
          if (rests && i % 5 == 0) add(60f + i * 12f, y, i * 8, .9f, .4f, 0f)
        }
      }.build())
    fun drawn(stroke: PenStroke): Bitmap = Bitmap.createBitmap(480, 400, Bitmap.Config.ARGB_8888).also {
      it.eraseColor(Color.WHITE)
      NotebookInkRenderer().draw(Canvas(it), listOf(stroke), Matrix(), dark = false)
    }
    val plain = drawn(stroke(rests = false))
    val rested = drawn(stroke(rests = true))
    var different = 0
    for (y in 0 until 400) for (x in 0 until 480) if (plain.getPixel(x, y) != rested.getPixel(x, y)) different++
    assertTrue(plain.getPixel(60, 200) != Color.WHITE)
    report("phase=verified native=${FluidInk.nativeAvailable} different=$different")
    // The marker does not look at the pressure: with the native ink the two are the same picture.
    if (FluidInk.nativeAvailable) assertEquals(0, different)
  }
}
