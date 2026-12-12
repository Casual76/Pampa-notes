package dev.pampa.pampanotes.quaderno.ink

import android.graphics.Paint
import android.graphics.Path
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sin
import kotlin.math.sqrt

internal class InkPaths {
  private val centerLine = Path()
  private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeJoin = Paint.Join.ROUND
  }

  fun build(stroke: PenStroke, runs: List<IntRange>, path: Path) {
    path.rewind()
    when (stroke.brush) {
      Brush.MONOLINE, Brush.HIGHLIGHTER, Brush.TAPE -> uniform(stroke, runs, path)
      Brush.FOUNTAIN, Brush.PENCIL, Brush.BRUSH -> runs.forEach { sweep(stroke, it, path) }
    }
  }

  private fun uniform(stroke: PenStroke, runs: List<IntRange>, path: Path) {
    val p = stroke.points
    val flat = stroke.brush != Brush.MONOLINE
    val r = stroke.width / 2f
    centerLine.rewind()
    for (run in runs) {
      val x = p.x(run.first)
      val y = p.y(run.first)
      var moved = false
      for (i in run.first + 1..run.last) {
        if (p.x(i) == p.x(i - 1) && p.y(i) == p.y(i - 1)) continue
        if (!moved) centerLine.moveTo(x, y)
        moved = true
        centerLine.lineTo(p.x(i), p.y(i))
      }
      if (!moved) {
        if (flat) path.addRect(x - r, y - r, x + r, y + r, Path.Direction.CW)
        else path.addCircle(x, y, r, Path.Direction.CW)
      }
    }
    if (centerLine.isEmpty) return
    outline.strokeWidth = stroke.width
    outline.strokeCap = if (flat) Paint.Cap.SQUARE else Paint.Cap.ROUND
    if (path.isEmpty) {
      outline.getFillPath(centerLine, path)
    } else {
      val contours = Path()
      outline.getFillPath(centerLine, contours)
      path.addPath(contours)
    }
  }

  private fun sweep(stroke: PenStroke, run: IntRange, path: Path) {
    val p = stroke.points
    var x = p.x(run.first)
    var y = p.y(run.first)
    var radius = tipRadius(stroke, run.first)
    path.addCircle(x, y, radius, Path.Direction.CW)
    for (i in run.first + 1..run.last) {
      val nextX = p.x(i)
      val nextY = p.y(i)
      val nextRadius = tipRadius(stroke, i)
      val dx = nextX - x
      val dy = nextY - y
      val dr = radius - nextRadius
      val d2 = dx * dx + dy * dy
      if (d2 > dr * dr) {
        val tangent = sqrt(d2 - dr * dr)
        val ax = (dx * dr + dy * tangent) / d2
        val ay = (dy * dr - dx * tangent) / d2
        val bx = (dx * dr - dy * tangent) / d2
        val by = (dy * dr + dx * tangent) / d2
        path.moveTo(x + radius * ax, y + radius * ay)
        path.lineTo(nextX + nextRadius * ax, nextY + nextRadius * ay)
        path.lineTo(nextX + nextRadius * bx, nextY + nextRadius * by)
        path.lineTo(x + radius * bx, y + radius * by)
        path.close()
      }
      if (d2 > 0f || nextRadius > radius) path.addCircle(nextX, nextY, nextRadius, Path.Direction.CW)
      x = nextX
      y = nextY
      radius = nextRadius
    }
  }

  private fun tipRadius(stroke: PenStroke, i: Int): Float {
    val p = stroke.points
    val pressure = p.pressure(i) ?: 0.5f
    val incline = sin(p.tilt(i) ?: 0f)
    val gain = when (stroke.brush) {
      Brush.FOUNTAIN -> {
        val before = maxOf(0, i - 1)
        val after = minOf(p.size - 1, i + 1)
        val direction = atan2(p.y(after) - p.y(before), p.x(after) - p.x(before))
        val nib = p.orientation(i) ?: (-PI / 4).toFloat()
        val broadside = abs(sin(direction - nib))
        (0.5f + pressure) * (0.78f + 0.31f * broadside + 0.18f * incline)
      }
      Brush.PENCIL -> (0.75f + 0.5f * pressure) * (1f + 0.9f * incline)
      Brush.BRUSH -> (0.16f + 1.68f * pressure) * (1f + 0.24f * incline)
      else -> 1f
    }
    return stroke.width * 0.5f * gain
  }
}
