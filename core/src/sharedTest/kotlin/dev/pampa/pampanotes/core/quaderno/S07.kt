package dev.pampa.pampanotes.core.quaderno

import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.PageImage
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import kotlin.math.sin

/** Campione sintetico condiviso fra le prove JVM e Android. Solo la prova su dispositivo genera i PNG. */
object S07 {
  const val WIDTH = 1600f
  const val HEIGHT = 38_454f
  const val STROKES = 5_533
  const val SAMPLES = 680_481
  const val IMAGES = 55
  const val CROSSING_Y = 2_400
  const val CROSSING_X = 800
  private const val SHORT = 5_525

  fun page(images: List<PageImage> = emptyList()) = NotePage(
    id = "s07-page", width = WIDTH, height = HEIGHT, images = images,
    strokes = List(STROKES) { i ->
      when {
        i < SHORT - formula.size -> shortStroke(i)
        i < SHORT -> formulaStroke(i - (SHORT - formula.size))
        else -> crossing(i - SHORT)
      }
    },
  )

  private fun shortStroke(i: Int): PenStroke {
    val count = if (i < 3_756) 122 else 121
    val left = 20f + (i % 10) * 157f
    val top = 40f + (i / 10) * 69f
    val brush = when {
      i % 97 == 0 -> Brush.TAPE
      i % 13 == 0 -> Brush.HIGHLIGHTER
      i % 3 == 0 -> Brush.MONOLINE
      else -> Brush.FOUNTAIN
    }
    val flat = brush == Brush.TAPE || brush == Brush.HIGHLIGHTER
    val points = InkPoints.Builder(count)
    repeat(count) { j ->
      val wave = sin((j + i % 11) * .17).toFloat()
      points.add(left + j, top + (if (flat) 0f else 13f * wave), j * 4, .55f + .3f * wave, .3f, .8f)
    }
    return PenStroke(id = "s07-$i", brush = brush, width = if (flat) 16f else 3.5f, points = points.buildOwned())
  }

  private fun crossing(i: Int): PenStroke {
    val points = InkPoints.Builder(1_025)
    repeat(1_025) { j ->
      points.add(CROSSING_X + i * 6f, CROSSING_Y + i * 4800f + (j - 512) * 3f, j * 4, .65f)
    }
    return PenStroke(id = "cross-$i", brush = Brush.MONOLINE, points = points.buildOwned())
  }

  // x² = 4, sette tratti di 121 campioni. La formula fa parte del conteggio e resta visibile a 3×.
  private val formula = listOf(
    listOf(0 to 30, 55 to 92), listOf(0 to 92, 55 to 30),
    listOf(62 to 8, 78 to 0, 94 to 8, 62 to 35, 94 to 35),
    listOf(115 to 48, 170 to 48), listOf(115 to 70, 170 to 70),
    listOf(225 to 20, 190 to 70, 250 to 70), listOf(235 to 20, 235 to 95),
  )

  private fun formulaStroke(i: Int): PenStroke {
    val path = formula[i]
    val points = InkPoints.Builder(121)
    repeat(121) { j ->
      val progress = j * path.lastIndex / 120f
      val segment = minOf(progress.toInt(), path.lastIndex - 1)
      val t = progress - segment
      val (x, y) = path[segment]
      val (endX, endY) = path[segment + 1]
      points.add(675f + x + (endX - x) * t, HEIGHT - 160f + y + (endY - y) * t, j * 4, .8f)
    }
    return PenStroke(id = "formula-$i", brush = Brush.MONOLINE, points = points.buildOwned())
  }
}
