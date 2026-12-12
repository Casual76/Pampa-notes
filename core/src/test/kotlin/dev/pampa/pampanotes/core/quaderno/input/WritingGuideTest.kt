package dev.pampa.pampanotes.core.quaderno.input

import org.junit.Assert.*
import org.junit.Test

class WritingGuideTest {
  private val guide = WritingGuide()

  private fun down(x: Double, y: Double, page: Double = 1080.0, tip: Double = 3.0) =
    guide.begin(x, y, page, tip)
  private fun letter(x: Double, bottom: Double, height: Double = 20.0): Double {
    down(x, bottom - height)
    guide.sample(x + 1, bottom)
    guide.sample(x + height * .35, bottom - height * .65)
    guide.finish()
    return guide.line
  }

  @Test fun anUpturnLocatesOneLineUnderTheFirstLetterBeforeLifting() {
    down(100.0, 100.0)
    assertTrue(guide.line.isNaN())
    guide.sample(103.0, 120.0)
    guide.sample(107.0, 112.0)
    val line = guide.line
    assertTrue(line in 121.5..125.0)
    // A long cursive word ends in a descending loop.
    for (i in 0..1200) {
      guide.sample(107.0 + i / 3.0, 112.0 + 17 * kotlin.math.sin(i / 16.0))
      assertEquals(line, guide.line, 0.0)
    }
    guide.finish()
    assertEquals(line, guide.line, 0.0)
  }

  @Test fun aSimpleDownstrokeIsEnoughAndDotsAndCrossbarsAloneAreNot() {
    for (i in 0..5) {
      down(12.0, 28.0)
      guide.sample(12.0 + i * 20, 29.0)
      guide.finish()
      assertTrue(guide.line.isNaN())
    }
    down(100.0, 300.0)
    guide.sample(100.0, 313.0)
    guide.finish()
    assertTrue(guide.line in 314.5..318.0)
  }

  @Test fun punctuationAccentsDescendersAndSlantedWritingCannotDragTheLine() {
    val line = letter(82.0, 105.0)
    for ((x,y) in listOf(134.0 to 66.0, 98.0 to 76.0, 224.0 to 105.0)) {
      down(x, y)
      guide.sample(x + 3, y + 2)
      guide.finish()
      assertEquals(line, guide.line, 0.0)
    }
    for (i in 1..36) {
      val height = if (i % 5 == 0) 37.0 else 20.0
      val descender = if (i % 3 == 0) 12.0 else 0.0
      assertEquals(line, letter(100.0 + i * 20, 105.0 + descender + i / 9.0, height + descender), 0.0)
    }
  }

  @Test fun bothWritingDirectionsAndShortIndentedLinesHaveRealLineBreaks() {
    for (direction in listOf(-1, 1)) {
      guide.reset()
      val first = letter(540.0, 200.0)
      assertEquals(first, letter(540.0 + direction * 240, 203.0), 0.0)
      val second = letter(540.0, 232.0)
      assertTrue(second in 233.5..237.0)
      val third = letter(540.0 + direction * 18, 262.0)
      assertTrue(third in 263.5..267.0)
      val fourth = letter(540.0 + direction * 18, 296.0)
      assertTrue(fourth in 297.5..301.0)
    }
  }

  @Test fun newRowCanStartWithAnAscenderAtTheLevelOfThePreviousLine() {
    val a = letter(94.0, 170.0)
    assertEquals(a, letter(720.0, 170.0), 0.0)
    val b = letter(95.0, 201.0, 33.0)
    assertTrue(b in 202.5..206.0)
    assertEquals(b, letter(125.0, 200.0), 0.0)
  }

  @Test fun writingBesideAnEarlierAnswerWorksInEitherVerticalDirection() {
    val first = letter(320.0, 170.0)
    val below = letter(115.0, 1250.0)
    assertTrue(below in 1251.5..1255.0)
    assertEquals(first, letter(320.0, 170.0), 0.0)
  }

  @Test fun cancelledContactNeverCommitsANewReference() {
    val old = letter(100.0, 114.0)
    down(90.0, 152.0)
    assertTrue(guide.line.isNaN())
    guide.sample(90.0, 177.0)
    guide.sample(98.0, 155.0)
    assertTrue(guide.line > 177.0)
    guide.cancel()
    assertEquals(old, guide.line, 0.0)
    guide.reset()
    assertTrue(guide.line.isNaN())
  }

  @Test fun veryTallFormulasAndRulingsDoNotSetTheWritingHeight() {
    down(17.0, 156.0)
    guide.sample(500.0, 642.0)
    guide.finish()
    assertTrue(guide.line.isNaN())
    val a = letter(100.0, 580.0)
    down(150.0, 655.0)
    guide.sample(980.0, 653.0)
    guide.finish()
    assertEquals(a, letter(200.0, 581.0), 0.0)
  }

  @Test fun smallScriptAndLargeHeadersWorkOnTheSameSheet() {
    val title = letter(160.0, 120.0, 51.0)
    assertTrue(title in 121.5..127.0)
    val small = letter(138.0, 158.0, 8.0)
    assertTrue(small in 159.5..162.0)
    assertEquals(small, letter(151.0, 159.0, 12.0), 0.0)
    assertTrue(letter(142.0, 171.0, 8.0) in 172.5..175.0)
  }

  @Test fun scaleBelongsToThePageAndNeverToTheViewport() {
    for (scale in listOf(.5, 1.0, 3.0, 16.0)) {
      guide.reset()
      val y = 9_970_000.0
      down(60 * scale, y - 18 * scale, 1080 * scale, 3 * scale)
      guide.sample(69 * scale, y)
      guide.finish()
      assertTrue((guide.line - y) / scale in 1.5..5.0)
    }
  }

  @Test fun anExistingLineAlsoLocksDuringASingleLongWord() {
    val first = letter(30.0, 100.0)
    letter(500.0, 100.0)
    down(35.0, 94.0)
    guide.sample(132.0, 101.0)
    guide.sample(137.0, 98.0)
    assertEquals(first, guide.line, 0.0)
    guide.sample(140.0, 125.0)
    guide.sample(157.0, 90.0)
    guide.finish()
    assertEquals(first, guide.line, 0.0)
  }

  @Test fun isolatedMarksElsewhereDoNotFlashTheOldGuide() {
    val before = letter(304.0, 427.0)
    down(400.0, 840.0)
    guide.finish()
    assertTrue(guide.line.isNaN())
    assertEquals(before, letter(333.0, 425.5), 0.0)
  }

  @Test fun aWordStartingAtTheBottomDoesNotMistakeAnEarlyUpstrokeForALineBreak() {
    down(90.0, 103.0)
    guide.sample(93.0, 92.0)
    guide.sample(97.0, 114.0)
    guide.sample(100.0, 102.0)
    val line = guide.line
    assertTrue(line in 115.5..119.0)
    guide.finish()
    assertEquals(line, guide.line, 0.0)
  }

  @Test fun cursiveStartingAtTheBaseLocatesTheOriginalBaselineBeforeTheFirstDescender() {
    for (back in listOf(200.0, 199.0, 198.0)) {
      guide.reset()
      down(180.0, 200.0)
      guide.sample(187.0, 180.0)
      assertTrue(guide.line.isNaN())
      guide.sample(191.0, back)
      guide.sample(198.0, 185.0)
      val line = guide.line
      assertTrue("turn $back, guide $line", line in 201.5..205.0)
      guide.sample(209.0, 199.0)
      guide.sample(223.0, 180.0)
      guide.sample(229.0, 215.0)
      guide.finish()
      assertEquals(line, guide.line, 0.0)
    }
  }

  @Test fun firstBodyLetterJustUnderATitleGetsItsOwnGuide() {
    letter(160.0, 120.0, 51.0)
    val line = letter(138.0, 136.0, 8.0)
    assertTrue(line in 137.5..140.0)
    assertEquals(line, letter(149.0, 137.0, 9.0), 0.0)
  }

  @Test fun dottingAnEarlierIAndIndentingDoNotPreventWrappingAtAnAscender() {
    for (direction in listOf(-1, 1)) for (indent in listOf(0.0, 60.0)) {
      guide.reset()
      val first = 540.0 - 400.0 * direction
      val a = letter(first, 200.0)
      assertEquals(a, letter(first + 400 * direction, 200.0), 0.0)
      down(first + 2, 183.0)
      guide.finish()
      assertEquals(a, guide.line, 0.0)
      assertTrue(letter(first + indent * direction, 231.0, 33.0) in 232.5..236.0)
    }
  }
}
