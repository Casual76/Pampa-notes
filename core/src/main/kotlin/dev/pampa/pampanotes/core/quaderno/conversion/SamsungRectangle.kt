package dev.pampa.pampanotes.core.quaderno.conversion

import dev.pampa.pampanotes.core.quaderno.samsung.Binary
import dev.pampa.pampanotes.core.quaderno.samsung.SamsungImage
import kotlin.math.abs

internal fun SamsungImage.isPlainRectangle(): Boolean {
  if (candidateOriginalId != null) return false
  val data = Binary(frames)
  val base = data.frame(0)
  val geometry = data.frame(6)
  val shape = data.frame(7)
  val image = data.frame(3)
  val plain = image.fields == 0L && image.flex.size == 0 && candidateCrop == null
  val cropped = image.fields == 0x20002L && image.flex.size == 48 && candidateCrop != null
  if ((!plain && !cropped) || image.properties != 0L || image.fixed.size != 0 ||
    shape.properties != 0L || geometry.properties != 0L || base.fixed.size != 87) return false
  base.fixed.skip(82)
  if (!base.fixed.zeros()) return false
  val fill = shape.flex
  if (fill.size < 10 || fill.int() != 62 || fill.short() != 2 || fill.int() != fillId) return false
  if (base.fields == 0L && base.properties == 0L && base.flex.size == 0 &&
    geometry.fields == 0L && geometry.flex.size == 0 && shape.fields == 32L) {
    return geometry.fixed.size == 8 && geometry.fixed.zeros() && shape.fixed.size == 14 &&
      shape.fixed.zeros() && fill.remaining == 56 && fill.zeros()
  }
  if (base.properties != 0x1bfL || geometry.fields != 12L || shape.fields != 0x1020L) return false
  if (base.fields == 0x10e000L && base.flex.size == 21) {
    base.flex.skip(17)
    if (!base.flex.zeros()) return false
  } else if (base.fields != 0xe000L || base.flex.size != 17) return false
  if (fill.size != 68 || !fill.zeros(24) || fill.int() != 100f.toBits() || fill.int() != 100f.toBits() ||
    !fill.zeros(21) || fill.byte() != 64 || fill.short() != 6 || fill.short() != 512) return false
  val options = geometry.flex
  if (options.size != 39 || options.int() != 19 || options.short() != 1 || options.int() != 2 ||
    options.int() != 255 || !options.zeros(9) || options.int() != 12 || !options.zeros()) return false
  val (l, t, r, b) = bounds
  val x = (l + r) / 2
  val y = (t + b) / 2
  val edges = geometry.fixed
  if (edges.size != 77 || edges.int() != 4 || !edges.point(x, t) || !edges.point(r, y) ||
    !edges.point(x, b) || !edges.point(l, y) || edges.int() != 4 || !edges.zeros()) return false
  val path = shape.fixed
  return path.size == 118 && path.int() == 4 && path.point(l, t) && path.point(r, b) &&
    path.int() == 0 && path.int() == 73 && path.int() == 5 && path.byte() == 1 && path.point(l, t) &&
    path.byte() == 2 && path.point(r, t) && path.byte() == 2 && path.point(r, b) &&
    path.byte() == 2 && path.point(l, b) && path.short() == 6
}

private fun Binary.point(x: Double, y: Double): Boolean =
  abs(Double.fromBits(long()) - x) <= .001 && abs(Double.fromBits(long()) - y) <= .001

private fun Binary.zeros(count: Int = remaining): Boolean {
  repeat(count) { if (byte() != 0) return false }
  return true
}
