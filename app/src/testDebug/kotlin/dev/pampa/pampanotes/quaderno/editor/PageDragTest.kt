package dev.pampa.pampanotes.quaderno.editor

import org.junit.Assert.*
import org.junit.Test

/** N2a · Il trascinamento nella griglia: le altre pagine fanno posto, e al rilascio c'è un solo spostamento. */
class PageDragTest {
  private val ids = List(15) { "p$it" }

  @Test fun aPageCarriedFromTwelveToThreeReflowsTheOthersAndMovesOnce() {
    val drag = PageDrag(ids)
    assertTrue(drag.start("p11"))
    assertTrue(drag.hover("p8"))
    assertEquals(listOf("p7", "p11", "p8"), drag.order.subList(7, 10))
    assertTrue(drag.hover("p2"))
    assertEquals(listOf("p0", "p1", "p11", "p2", "p3"), drag.order.take(5))
    assertFalse(drag.hover("p11"))
    assertEquals("p11" to 2, drag.finish())
    assertNull(drag.dragged)
  }

  @Test fun aPageBroughtBackWhereItWasDoesNotMove() {
    val drag = PageDrag(ids)
    drag.start("p4")
    drag.hover("p6")
    drag.hover("p3")
    // Ora p4 sta al terzo posto e p3 al quarto: ripassarci sopra la riporta al suo.
    drag.hover("p3")
    assertEquals(ids, drag.order)
    assertNull(drag.finish())
  }

  @Test fun cancellingRestoresTheOrderAndUnknownPagesAreIgnored() {
    val drag = PageDrag(ids)
    assertFalse(drag.start("absent"))
    assertFalse(drag.hover("p1"))
    drag.start("p0")
    drag.hover("p9")
    drag.cancel(ids)
    assertEquals(ids, drag.order)
    assertNull(drag.finish())
  }
}
