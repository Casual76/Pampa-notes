package dev.pampa.pampanotes.quaderno.ink

import android.graphics.Paint
import android.graphics.Path
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import dev.pampa.pampanotes.core.quaderno.ink.tipRadius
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
