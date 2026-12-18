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
  private var priorBottom = Double.NaN
  private var letterHeight = 0.0
  private var previousX = 0.0
  private var minX = 0.0
  private var maxX = 0.0

  private var startX = 0.0
  private var startY = 0.0
  private var lastX = 0.0
  private var lastY = 0.0
  private var high = 0.0
  private var low = 0.0
  private var lowX = 0.0
  private var unit = 0.0
  private var nib = 0.0
  private var active = false
  private var descent = 0.0
  private var smallTurn = Double.NaN
  private var smallHeight = 0.0
  private var liftedFromTurn = false
  private var advance = false
  private var located = false
  private var continuing = false
  private var linkTop = Double.NaN
  private var possibleReturn = false
  private var newBottom = 0.0
  private var newHeight = 0.0

  fun begin(x: Double, y: Double, paperWidth: Double, penWidth: Double) {
    require(x.isFinite() && y.isFinite() && paperWidth.isFinite() && paperWidth > 0 &&
      penWidth.isFinite() && penWidth > 0)
    active = true
    located = false
    continuing = false
    possibleReturn = false
    linkTop = Double.NaN
    descent = 0.0
    smallTurn = Double.NaN
    advance = false
    startX = x
    startY = y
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
    if (located) return
    if (continuing) {
      if (linkTop.isFinite()) followLink(x, y)
      if (possibleReturn) {
        if (y > low + .25 * unit) possibleReturn = false
        else if (abs(x - startX) >= .55 * unit) anchor()
      }
      return
    }
    if (smallTurn.isFinite()) {
      // A bowl inside the letter rises above its starting point. Otherwise the next descent
      // returning to this same bottom confirms a tiny first letter before a tail can pull it down.
      if (y < smallTurn - 1.25 * smallHeight) {
        smallTurn = Double.NaN
      } else if (y < smallTurn - .3 * smallHeight) {
        liftedFromTurn = true
      } else if (liftedFromTurn && y >= smallTurn - .1 * smallHeight) {
        locate(lifted = false)
        if (located || continuing) return
      }
    }
    if (y < high) high = y
    low = max(low, y)
    // Cursive can start right on the baseline, rise, then return to it
    // without setting a fresh maximum. Allow a small mismatch on that return.
    val height = low - high
    if (y > lastY && low - y <= .16 * height) {
      lowX = x
      // Only a downstroke counts. A tiny initial hook must not grow into a letter on the upstroke.
      descent = y - high
    }
    lastY = y
    if (descent < minimumHeight() || low - y < .24 * height && abs(x - lowX) < .5 * height) return

    // A small first eye may be inside the letter. For very small cursive wait for one more
    // bottom turn at the same height. A short individual mark is still resolved at pen-up.
    if (descent >= unit * .34) {
      locate(lifted = false)
    } else if (y >= low - 1.25 * descent) {
      smallTurn = low
      smallHeight = descent
      liftedFromTurn = y < low - .3 * descent
    }
    descent = 0.0
  }

  private fun minimumHeight() = max(unit * .16, nib * .85)

  private fun locate(lifted: Boolean) {
    val height = low - high
    if (height < minimumHeight() || height > unit * 3.5) return
    val h = letterHeight
    val topDelta = high - bottomOfLetters
    val bottomDelta = low - bottomOfLetters
    val span = maxX - minX
    val margin = max(h, span * .4)
    // A forward gap at the end of a word is not a return in the opposite writing direction.
    val returned = span > 2.0 * h &&
      ((previousX - minX > h && previousX - startX > 1.5 * h && startX - minX < margin) ||
        (maxX - previousX > h && startX - previousX > 1.5 * h && maxX - startX < margin))
    val aboveMark = height < .55 * h && bottomDelta < -.4 * h && startX in minX - h..maxX + h
    val belowMark = lifted && height < .5 * h && topDelta in 0.0..(.2 * h) && abs(startX - previousX) < 1.5 * h
    val below = topDelta > .1 * h && bottomDelta > max(.35 * h, .55 * min(height, h))
    // Returning to the low starting point after a high ascending loop also works on short lines
    // and after an indent, where a horizontal return alone cannot identify the next row.
    val lowStart = startY > bottomOfLetters + .85 * h && low - startY < .2 * height && height > .7 * h
    val couldBeInitial = topDelta > -.42 * h && bottomDelta > .85 * h
    val tallInitial = (returned || lowStart) && couldBeInitial
    // A close previous row may be inside the accent band. A whole letter, or a word
    // that develops sideways, can return there. A short isolated accent stays here.
    if (bottomDelta < -.8 * min(h, unit) && abs(low - priorBottom) <= .25 * unit) {
      if (height >= .6 * unit || abs(lastX - startX) >= .55 * unit) {
        anchor()
      } else {
        continuing = true
        possibleReturn = !lifted
        line = row
      }
      return
    }
    if (row.isFinite() && (belowMark || !below && !tallInitial && bottomDelta >= -1.65 * h)) {
      // An accent may preserve the writing direction only after deciding this is still the same row.
      continuing = true
      advance = !aboveMark && !belowMark
      // On a short row or after a deep indent a tall initial can start near the old baseline.
      // Keep that line until a second connected letter reaches the same lower baseline.
      if (!lifted && couldBeInitial) linkTop = lastY
      line = row
      return
    }
    anchor()
  }

  private fun followLink(x: Double, y: Double) {
    val h = letterHeight
    linkTop = min(linkTop, y)
    if (linkTop <= bottomOfLetters + .2 * h || y > low + .2 * h) {
      // A descender has risen back to the existing row or continued down past this turn.
      linkTop = Double.NaN
    } else if (low - linkTop >= .4 * h && abs(x - lowX) >= .45 * h && y >= low - .1 * h) {
      anchor()
    }
  }

  private fun anchor() {
    newBottom = low
    newHeight = min(low - high, unit * 1.5)
    line = newBottom + max(nib * .8, newHeight * .11)
    located = true
  }

  fun finish() {
    if (!active) return
    if (!located && !continuing) locate(lifted = true)
    if (located) {
      priorBottom = if (row.isFinite()) bottomOfLetters else Double.NaN
      row = line
      bottomOfLetters = newBottom
      letterHeight = newHeight
      minX = min(startX, lastX)
      maxX = max(startX, lastX)
    } else if (advance) {
      minX = min(minX, min(startX, lastX))
      maxX = max(maxX, max(startX, lastX))
    }
    // A return to dot an earlier letter is not the end of the row.
    if (located || advance) previousX = lastX
    active = false
  }

  fun cancel() {
    active = false
    line = row
  }

  fun reset() {
    row = Double.NaN
    priorBottom = Double.NaN
    cancel()
  }
}
