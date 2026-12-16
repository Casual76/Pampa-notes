package dev.pampa.pampanotes.quaderno.ink

import android.graphics.Paint
import android.graphics.Path
import dev.pampa.pampanotes.core.quaderno.ink.tipRadius
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.InkPoints
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import kotlin.math.abs
import kotlin.math.sqrt

internal class InkPaths {
  private val centerLine = Path()
  private val outline = Paint(Paint.ANTI_ALIAS_FLAG).apply {
    style = Paint.Style.STROKE
    strokeJoin = Paint.Join.ROUND
    strokeCap = Paint.Cap.ROUND
  }

  fun build(stroke: PenStroke, runs: List<IntRange>, path: Path) {
    path.rewind()
    path.fillType = Path.FillType.WINDING
    when (stroke.brush) {
      Brush.MONOLINE -> uniformRound(stroke, runs, path)
      Brush.HIGHLIGHTER, Brush.TAPE -> addSquareSweep(stroke.points, runs, stroke.width / 2f, path)
      Brush.FOUNTAIN, Brush.PENCIL, Brush.BRUSH -> runs.forEach { sweep(stroke, it, path) }
    }
  }

  private fun uniformRound(stroke: PenStroke, runs: List<IntRange>, path: Path) {
    val p = stroke.points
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
      if (!moved) path.addCircle(x, y, r, Path.Direction.CW)
    }
    if (centerLine.isEmpty) return
    outline.strokeWidth = stroke.width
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
    var radius = stroke.tipRadius(run.first)
    path.addCircle(x, y, radius, Path.Direction.CW)
    for (i in run.first + 1..run.last) {
      val nextX = p.x(i)
      val nextY = p.y(i)
      val nextRadius = stroke.tipRadius(i)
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
}

/**
 * Exact Minkowski sweep of an upright, non-rotating axis-aligned square `[-radius, +radius]^2`
 * along each polyline run. Every emitted contour is a strictly convex clockwise 4- or 6-vertex
 * polygon so `Path.FillType.WINDING` renders crossings at single-pass opacity with zero cap spin.
 * Returns the count of moving segments added to [out].
 */
internal fun addSquareSweep(
  points: InkPoints,
  runs: List<IntRange>,
  radius: Float,
  out: Path,
  minStep: Float = 0f,
): Int {
  if (!radius.isFinite() || radius <= 0f) return 0
  var movingSegments = 0
  for (run in runs) {
    if (run.isEmpty()) continue
    val count = squareSteps(points, run, minStep) { a, b ->
      addSquareSegment(points.x(a), points.y(a), points.x(b), points.y(b), radius, out)
    }
    movingSegments += count
    if (count == 0) {
      val x = points.x(run.first)
      val y = points.y(run.first)
      out.addRect(x - radius, y - radius, x + radius, y + radius, Path.Direction.CW)
    }
  }
  return movingSegments
}

/** Il confronto è sempre con l'ultimo campione accettato, anche per la scelta dell'unione. */
internal inline fun squareSteps(points: InkPoints, run: IntRange, minStep: Float, emit: (Int, Int) -> Unit): Int {
  var last = run.first
  var count = 0
  for (i in run.first + 1..run.last) {
    if (abs(points.x(i) - points.x(last)) <= minStep && abs(points.y(i) - points.y(last)) <= minStep) continue
    emit(last, i)
    last = i
    count++
  }
  return count
}

internal fun addSquareSegment(x0: Float, y0: Float, x1: Float, y1: Float, r: Float, out: Path) {
  val ax: Float
  val ay: Float
  val bx: Float
  val by: Float
  if (x0 <= x1) {
    ax = x0; ay = y0; bx = x1; by = y1
  } else {
    ax = x1; ay = y1; bx = x0; by = y0
  }
  when {
    ax == bx -> out.addRect(ax - r, minOf(ay, by) - r, ax + r, maxOf(ay, by) + r, Path.Direction.CW)
    ay == by -> out.addRect(ax - r, ay - r, bx + r, ay + r, Path.Direction.CW)
    ay < by -> {
      out.moveTo(ax - r, ay - r)
      out.lineTo(ax + r, ay - r)
      out.lineTo(bx + r, by - r)
      out.lineTo(bx + r, by + r)
      out.lineTo(bx - r, by + r)
      out.lineTo(ax - r, ay + r)
      out.close()
    }
    else -> {
      out.moveTo(ax - r, ay - r)
      out.lineTo(bx - r, by - r)
      out.lineTo(bx + r, by - r)
      out.lineTo(bx + r, by + r)
      out.lineTo(ax + r, ay + r)
      out.lineTo(ax - r, ay + r)
      out.close()
    }
  }
}
