package dev.pampa.pampanotes.core.quaderno.ink

import dev.pampa.pampanotes.core.quaderno.model.PenStroke
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/**
 * The round-ended segment test already covers the strip up to each joint. A square
 * end adds a rectangle facing *out* of the path, not a larger disk around the vertex.
 */
internal class TapeCap(stroke: PenStroke, val atStart: Boolean) {
  private val endpoint = if (atStart) 0 else stroke.points.size - 1
  private val r = stroke.width * .5
  private val x = stroke.points.x(endpoint).toDouble()
  private val y = stroke.points.y(endpoint).toDouble()
  private val neighbor: Int
  private val length: Double
  private val u: Double
  private val v: Double
  val dot get() = length == 0.0
  private val back get() = if (dot) -r else 0.0

  init {
    val step = if (atStart) 1 else -1
    val p = stroke.points
    var i = endpoint + step
    while (i in 0 until p.size && p.x(i).toDouble() == x && p.y(i).toDouble() == y) i += step
    neighbor = if (i in 0 until p.size) i else endpoint
    val dx = x - p.x(neighbor)
    val dy = y - p.y(neighbor)
    length = hypot(dx, dy)
    u = if (dot) 1.0 else dx / length
    v = if (dot) 0.0 else dy / length
  }

  val left get() = x + min(u * back, u * r) - abs(v * r)
  val right get() = x + max(u * back, u * r) + abs(v * r)
  val top get() = y + min(v * back, v * r) - abs(u * r)
  val bottom get() = y + max(v * back, v * r) + abs(u * r)

  /** The parameter of the new endpoint on the first or last moving segment. */
  fun inset(distance: Double): Double {
    if (distance <= 0.0 || dot) return endpoint.toDouble()
    val t = (distance / length).coerceAtMost(1.0)
    return if (atStart) neighbor - 1.0 + t else neighbor + 1.0 - t
  }

  /** Project the part of a gesture in the end rectangle plus the eraser's circular footprint. */
  fun contact(edges: EdgeIndex, radius: Double, contained: Boolean = false): Double {
    var reach = 0.0
    val edge = if (contained) r - 1e-8 else r
    val low = if (dot) -edge else 0.0
    edges.any(left - radius, top - radius, right + radius, bottom + radius) { e ->
      val ax = e.a.x - x
      val ay = e.a.y - y
      val sx = ax * u + ay * v
      val sy = ay * u - ax * v
      val dx = e.dx * u + e.dy * v
      val dy = e.dy * u - e.dx * v
      fun add(a: Double, b: Double): Boolean {
        reach = max(reach, max(1e-8, edge + radius - sx - min(a * dx, b * dx)))
        return radius == 0.0 || dot
      }
      if (clipBox(sx, sy, dx, dy, low - radius, edge + radius, -edge, edge, ::add)) return@any true
      if (radius == 0.0) return@any false
      clipBox(sx, sy, dx, dy, low, edge, -edge - radius, edge + radius, ::add) ||
        clipDisk(sx - low, sy + edge, dx, dy, radius, ::add) ||
        clipDisk(sx - low, sy - edge, dx, dy, radius, ::add) ||
        clipDisk(sx - edge, sy + edge, dx, dy, radius, ::add) ||
        clipDisk(sx - edge, sy - edge, dx, dy, radius, ::add)
    }
    return reach
  }
}
