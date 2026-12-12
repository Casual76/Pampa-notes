package dev.pampa.pampanotes.core.quaderno.input

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * One temporary writing line, in paper units. The first downstroke or loop sets
 * its position. Subsequent samples never pull the line along with the hand.
 * No document, ink history, viewport scale or script recognition is involved.
 */
class WritingGuide {
  /** NaN while there is no useful reference. */
  var line = Double.NaN
    private set

  private var row = Double.NaN
  private var bottomOfLetters = 0.0
  private var letterHeight = 0.0
  private var previousX = 0.0
  private var minX = 0.0
  private var maxX = 0.0

  private var startX = 0.0
  private var lastX = 0.0
  private var lastY = 0.0
  private var high = 0.0
  private var low = 0.0
  private var lowX = 0.0
  private var unit = 0.0
  private var nib = 0.0
  private var active = false
  private var descending = false
  private var located = false
  private var continuing = false
  private var newBottom = 0.0
  private var newHeight = 0.0

  fun begin(x: Double, y: Double, paperWidth: Double, penWidth: Double) {
    require(x.isFinite() && y.isFinite() && paperWidth.isFinite() && paperWidth > 0 &&
      penWidth.isFinite() && penWidth > 0)
    active = true
    located = false
    continuing = false
    descending = false
    startX = x
    lastX = x
    lastY = y
    lowX = x
    high = y
    low = y
    unit = paperWidth / 54.0
    nib = penWidth
    line = if (y in (bottomOfLetters - 2.4 * letterHeight)..(bottomOfLetters + .3 * letterHeight)) row
      else Double.NaN
  }

  fun sample(x: Double, y: Double) {
    if (!active || !x.isFinite() || !y.isFinite()) return
    lastX = x
    if (located || continuing) return
    if (y < high) high = y
    low = max(low, y)
    // Cursive can start right on the baseline, rise, then return to it
    // without setting a fresh maximum. Allow a small mismatch on that return.
    if (y > lastY && low - y <= .16 * (low - high)) {
      lowX = x
      descending = true
    }
    lastY = y
    // A continuous word should get its guide as soon as the first letter turns
    // upwards, without waiting for pen-up. A dot cannot set the next baseline.
    if (descending && (low - y >= .24 * (low - high) || abs(x - lowX) >= .5 * (low - high))) locate()
  }

  private fun locate() {
    val height = low - high
    if (height < max(unit * .16, nib * .85) || height > unit * 3.5) return
    val h = letterHeight
    val topDelta = high - bottomOfLetters
    val bottomDelta = low - bottomOfLetters
    val span = maxX - minX
    val margin = max(h, span * .4)
    val returned = span > 2.0 * h &&
      ((previousX - startX > 1.5 * h && startX - minX < margin) ||
        (startX - previousX > 1.5 * h && maxX - startX < margin))
    val below = topDelta > .1 * h && bottomDelta > max(.35 * h, .55 * min(height, h))
    val tallInitial = returned && topDelta > -.42 * h && bottomDelta > .85 * h
    if (row.isFinite() && !below && !tallInitial && bottomDelta >= -1.65 * h) {
      continuing = true
      line = row
      return
    }
    newBottom = low
    newHeight = min(height, unit * 1.5)
    line = newBottom + max(nib * .8, newHeight * .11)
    located = true
  }

  fun finish() {
    if (!active) return
    if (!located && !continuing) locate()
    if (located) {
      row = line
      bottomOfLetters = newBottom
      letterHeight = newHeight
      minX = min(startX, lastX)
      maxX = max(startX, lastX)
    } else if (continuing) {
      minX = min(minX, min(startX, lastX))
      maxX = max(maxX, max(startX, lastX))
    }
    // A return to dot an earlier letter is not the end of the row.
    if (located || continuing) previousX = lastX
    active = false
  }

  fun cancel() {
    active = false
    line = row
  }

  fun reset() {
    row = Double.NaN
    cancel()
  }
}
