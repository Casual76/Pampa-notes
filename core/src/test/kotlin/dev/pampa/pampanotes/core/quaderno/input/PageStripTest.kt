package dev.pampa.pampanotes.core.quaderno.input

import dev.pampa.pampanotes.core.quaderno.model.NotePage
import org.junit.Assert.*
import org.junit.Test

class PageStripTest {
  @Test fun singlePageAndContinuousNoteDegenerateToIdentityCoordinates() {
    val page = NotePage(id = "p1", width = 1080f, height = 2200f)
    for (paginated in listOf(false, true)) {
      val strip = PageStrip(listOf(page), paginated = paginated)
      assertFalse(strip.continuous)
      assertEquals(0.0, strip.gap, 0.0)
      assertEquals(1080.0, strip.width, 0.0)
      assertEquals(2200.0, strip.height, 0.0)
      val slot = strip.slot(0)
      assertEquals(0.0, slot.top, 0.0)
      assertEquals(2200.0, slot.bottom, 0.0)
      assertEquals(1.0, slot.scale, 0.0)
      val local = SheetPoint(312.5, 987.25)
      assertEquals(local, slot.toStrip(local))
      assertEquals(local, slot.toPage(local))
    }
  }

  @Test fun mixedPortraitLandscapeAndPdfPagesFitUniformWidthWithExactRoundTrip() {
    val portrait = NotePage(id = "a4v", width = 1080f, height = 1528f)
    val landscape = NotePage(id = "a4h", width = 1528f, height = 1080f)
    val pdf = NotePage(id = "pdf", width = 595f, height = 842f)
    val strip = PageStrip(listOf(portrait, landscape, pdf), paginated = true)
    assertTrue(strip.continuous)
    assertEquals(1080.0, strip.width, 0.0)
    assertEquals(27.0, strip.gap, 1e-6)

    val s0 = strip.slot(0)
    val s1 = strip.slot(1)
    val s2 = strip.slot(2)
    assertEquals(0.0, s0.top, 1e-6)
    assertEquals(1528.0, s0.bottom, 1e-6)
    assertEquals(1555.0, s1.top, 1e-6)
    assertEquals(1080.0 / 1528.0, s1.scale, 1e-9)
    assertEquals(1555.0 + 1080.0 * (1080.0 / 1528.0), s1.bottom, 1e-6)
    assertEquals(s1.bottom + 27.0, s2.top, 1e-6)
    assertEquals(1080.0 / 595.0, s2.scale, 1e-9)
    assertEquals(s2.bottom, strip.height, 1e-6)

    for (slot in strip.slots) {
      val pt = SheetPoint(slot.pageWidth * 0.37, slot.pageHeight * 0.61)
      val roundTrip = slot.toPage(slot.toStrip(pt))
      assertEquals(pt.x, roundTrip.x, 1e-6)
      assertEquals(pt.y, roundTrip.y, 1e-6)
    }
  }

  @Test fun binarySearchVisibleRangeAndHitTestsScaleToLargePdf() {
    val pages = List(200) { NotePage(id = "p$it", width = 595f, height = 842f) }
    val strip = PageStrip(pages, paginated = true)
    // First viewport shows page 0 and top of page 1
    assertEquals(0..1, strip.visibleRange(0.0, 900.0))
    // Viewport inside gap only returns empty range
    val gapStart = strip.slot(10).bottom + 1.0
    val gapEnd = strip.slot(11).top - 1.0
    assertTrue(strip.visibleRange(gapStart, gapEnd).isEmpty())
    assertNull(strip.pageAt((gapStart + gapEnd) / 2.0))
    // Nearest page splits gap at midpoint
    assertEquals(10, strip.nearestPage(strip.slot(10).bottom + strip.gap * 0.25).index)
    assertEquals(11, strip.nearestPage(strip.slot(10).bottom + strip.gap * 0.75).index)
    // Middle of page 120
    val s120 = strip.slot(120)
    assertEquals(120, strip.pageAt((s120.top + s120.bottom) / 2.0)?.index)
    assertEquals(119..121, strip.visibleRange(s120.top - 50.0, s120.bottom + 50.0))
    // Last page
    val last = strip.slot(199)
    assertEquals(199..199, strip.visibleRange(last.top + 10.0, last.bottom + 500.0))
  }

  @Test fun activeIndexTracksCenterAndReachesExtremesOnShortLandscapePages() {
    val pages = List(5) { NotePage(id = "l$it", width = 1528f, height = 1080f) }
    val strip = PageStrip(pages, paginated = true)
    // Tall viewport (2200 units) shows ~2.5 landscape pages at once.
    assertEquals(0, strip.activeIndex(0.0, 2200.0, preferred = 1))
    assertEquals(4, strip.activeIndex(strip.height - 2200.0, strip.height, preferred = 3))
    // In the middle, page crossing viewport center wins.
    val s2 = strip.slot(2)
    val midTop = (s2.top + s2.bottom) / 2.0 - 500.0
    assertEquals(2, strip.activeIndex(midTop, midTop + 1000.0, preferred = 1))
    // When viewport center falls in the gap between page 1 and 2, equal visibility keeps preferred.
    val gapCenter = (strip.slot(1).bottom + strip.slot(2).top) / 2.0
    assertEquals(1, strip.activeIndex(gapCenter - 400.0, gapCenter + 400.0, preferred = 1))
    assertEquals(2, strip.activeIndex(gapCenter - 400.0, gapCenter + 400.0, preferred = 2))
  }

  @Test fun anchorPreservesExactLocalReadingPointAcrossPageReorder() {
    val pages = List(10) { NotePage(id = "p$it", width = 1080f, height = 1528f) }
    val before = PageStrip(pages, paginated = true)
    val viewport = Viewport(1080.0, 1400.0)
    val targetLocal = SheetPoint(410.0, 620.0)
    val oldView = SheetTransform(before.width, before.height, viewport, zoom = 1.5,
      readingPoint = before.slot(4).toStrip(targetLocal))

    // Move page 4 from index 4 to index 8
    val reordered = pages.toMutableList().apply { add(8, removeAt(4)) }
    val after = PageStrip(reordered, paginated = true)
    val anchored = requireNotNull(after.anchorFrom(before, oldView, "p4"))
    assertEquals(1.5, anchored.zoom, 1e-6)
    val actualLocal = after.slotById("p4")!!.toPage(anchored.toSheet(viewport.center))
    assertEquals(targetLocal.x, actualLocal.x, 0.5)
    assertEquals(targetLocal.y, actualLocal.y, 0.5)
  }

  @Test fun readingPointForTopAlignsRequestedPageToViewportTop() {
    val pages = List(10) { NotePage(id = "p$it", width = 1080f, height = 1528f) }
    val strip = PageStrip(pages, paginated = true)
    val viewport = Viewport(1080.0, 1200.0)
    val base = SheetTransform(strip.width, strip.height, viewport, zoom = 1.25)
    val jumpPoint = strip.readingPointForTop(5, viewport.heightPx / base.scale)
    val jumped = SheetTransform(strip.width, strip.height, viewport, zoom = 1.25, readingPoint = jumpPoint)
    val slot5TopScreen = jumped.toScreen(SheetPoint(0.0, strip.slot(5).top)).y
    assertEquals(0.0, slot5TopScreen, 1e-3)
  }
}
