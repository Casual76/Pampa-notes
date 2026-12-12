package dev.pampa.pampanotes.core.quaderno.ink

import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import kotlin.math.sin
import org.junit.Assert.*
import org.junit.Test

class TapePlacementTest {
  private fun points(vararg xy: Float) = InkPoints.Builder().apply {
    for (i in xy.indices step 2) add(xy[i], xy[i + 1], i * 8, .5f)
  }.build()

  @Test fun straightStripsAreLevelledOnlyWhenTheyWereAlmostLevel() {
    val wobbly = TapePlacement.straighten(points(80f, 86f, 127f, 103f, 180f, 90f, 254f, 94f))
    assertEquals(2, wobbly.size)
    assertEquals(80f, wobbly.x(0), 0f)
    assertEquals(254f, wobbly.x(1), 0f)
    assertEquals(90f, wobbly.y(0), 0f)
    assertEquals(90f, wobbly.y(1), 0f)
    val diagonal = TapePlacement.straighten(points(80f, 86f, 120f, 140f, 254f, 260f))
    assertEquals(86f, diagonal.y(0), 0f)
    assertEquals(260f, diagonal.y(1), 0f)
    val dot = points(40f, 40f)
    assertSame(dot, TapePlacement.straighten(dot))
  }

  @Test fun aFreeStripLosesTheTremorButKeepsItsShapeAndEnds() {
    val builder = InkPoints.Builder()
    // A hand going right and then down, with a 0.6 unit tremor on every sample.
    for (i in 0..200) builder.add(100f + i, 100f + .6f * sin(i * 1.7f), i)
    for (i in 1..120) builder.add(300f + .6f * sin(i * 2.3f), 100f + i, 200 + i)
    val drawn = builder.build()
    val smooth = TapePlacement.smooth(drawn, 40f)
    assertTrue("${smooth.size} samples", smooth.size in 3..12)
    assertEquals(drawn.x(0), smooth.x(0), 0f)
    assertEquals(drawn.y(drawn.size - 1), smooth.y(smooth.size - 1), 0f)
    assertTrue((0 until smooth.size).any { smooth.x(it) > 296f && smooth.y(it) < 104f })
    for (i in 1 until smooth.size) assertTrue(smooth.timeMs(i) >= smooth.timeMs(i - 1))
    // Distinct turns are kept exactly, and short gestures are left alone.
    val turn = points(80f, 86f, 127f, 112f, 254f, 86f)
    assertEquals(turn, TapePlacement.smooth(turn, 40f))
    val dot = points(5f, 5f)
    assertSame(dot, TapePlacement.smooth(dot, 40f))
  }
}
