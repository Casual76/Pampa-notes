package dev.pampa.pampanotes.core.quaderno.ink

import dev.pampa.pampanotes.core.quaderno.model.*
import kotlin.math.sqrt
import org.junit.Assert.*
import org.junit.Test

/** N1 · Le maniglie sul foglio: scala attorno a un angolo, rotazione, allungamento su un asse. */
class SelectionGripsTest {
  private fun line(id: String, vararg xy: Float) = PenStroke(id, Brush.FOUNTAIN, 0xff2050a0.toInt(), 4f,
    InkPoints.Builder().apply { for (i in xy.indices step 2) add(xy[i], xy[i + 1], i * 10, .5f, .2f, .3f) }.build(),
    storedAttributes = listOf("x-futuro" to "1"))

  private val a = line("a", 100f, 100f, 200f, 100f)
  private val b = line("b", 100f, 200f, 200f, 200f)
  private val other = line("other", 600f, 600f, 700f, 650f)
  private val photo = PageImage("photo", Asset("a".repeat(64), 100, "image/png"), 300f, 100f, 100f, 50f)
  private val page = NotePage(strokes = listOf(a, b, other), images = listOf(photo))

  @Test fun scalingAroundACornerKeepsThatCornerAndTheProportions() {
    val result = SelectionEdits.transformAround(page, setOf("a", "b", "photo"), 2f, 0f, 100.0, 100.0)!!
    val scaled = result.strokes.single { it.id == "b" }
    assertEquals(100f, scaled.points.x(0), 1e-4f)
    assertEquals(300f, scaled.points.y(0), 1e-4f)
    assertEquals(300f, scaled.points.x(1), 1e-4f)
    assertEquals(8f, scaled.width, 0f)
    assertEquals(result.strokes.single { it.id == "a" }.points.x(0), 100f, 1e-4f)
    val image = result.images.single()
    assertEquals(500f, image.left, 1e-3f)
    assertEquals(100f, image.top, 1e-3f)
    assertEquals(200f, image.width, 1e-3f)
    assertSame(other, result.strokes.single { it.id == "other" })
    // Gli attributi di uno scrittore più nuovo, l'ora e la pressione restano.
    assertEquals(b.storedAttributes, scaled.storedAttributes)
    assertEquals(b.points.pressure(1), scaled.points.pressure(1))
  }

  @Test fun rotatingAroundTheCentreTurnsPointsAndPhotos() {
    val result = SelectionEdits.transformAround(page, setOf("a"), 1f, 90f, 150.0, 100.0)!!
    val turned = result.strokes.single { it.id == "a" }
    assertEquals(150f, turned.points.x(0), 1e-4f)
    assertEquals(50f, turned.points.y(0), 1e-4f)
    assertEquals(150f, turned.points.x(1), 1e-4f)
    assertEquals(150f, turned.points.y(1), 1e-4f)
    assertEquals(4f, turned.width, 0f)
  }

  @Test fun stretchingOneAxisMovesOnlyThatAxisAndKeepsAMeanThickness() {
    val result = SelectionEdits.stretch(page, setOf("a", "b", "photo"), 2f, 1f, 100.0, 100.0)!!
    val stretched = result.strokes.single { it.id == "b" }
    assertEquals(300f, stretched.points.x(1), 1e-4f)
    assertEquals(200f, stretched.points.y(1), 1e-4f)
    assertEquals(4f * sqrt(2f), stretched.width, 1e-4f)
    val image = result.images.single()
    assertEquals(500f, image.left, 1e-3f)
    assertEquals(200f, image.width, 1e-3f)
    assertEquals(50f, image.height, 1e-3f)
    assertNull(SelectionEdits.stretch(page, setOf("a"), 0f, 1f, 0.0, 0.0))
    assertSame(page, SelectionEdits.stretch(page, setOf("a"), 1f, 1f, 0.0, 0.0))
  }

  // Revisione M2: ruotata vicino al bordo, la selezione resta tutta sul foglio (o la rotazione si rifiuta).
  @Test fun rotatingNearTheTopStaysOnTheSheetOrIsRefused() {
    val long = line("long", 100f, 20f, 700f, 20f)
    val photo = PageImage("p", Asset("b".repeat(64), 100, "image/png"), 900f, 10f, 150f, 30f)
    val near = NotePage(strokes = listOf(long, other), images = listOf(photo))
    val turned = requireNotNull(SelectionEdits.rotateAround(near, setOf("long", "p"), 90f, 400.0, 20.0))
    val stroke = turned.strokes.single { it.id == "long" }
    for (i in 0 until stroke.points.size) {
      assertTrue(stroke.points.y(i) - stroke.width / 2 >= -1e-3f)
      assertTrue(stroke.points.y(i) + stroke.width / 2 <= near.height + 1e-3f)
      assertTrue(stroke.points.x(i) in 0f..near.width)
    }
    val image = turned.images.single()
    assertEquals(90f, image.rotation, 1e-3f)
    assertTrue(image.top + image.height / 2 - image.width / 2 >= -1e-3f)
    assertSame(other, turned.strokes.single { it.id == "other" })
    // L'anteprima sposta come il risultato: lo stesso scarto per tenerla sul foglio.
    val frame = requireNotNull(SelectionEdits.rotationFrame(near, setOf("long", "p")))
    val shift = requireNotNull(frame.offset(90f, 400.0, 20.0, near.width, near.height))
    val plain = requireNotNull(SelectionEdits.transformAround(near, setOf("long", "p"), 1f, 90f, 400.0, 20.0))
    assertEquals(plain.strokes.single { it.id == "long" }.points.y(0) + shift[1], stroke.points.y(0), 1e-3f)
    assertEquals(plain.strokes.single { it.id == "long" }.points.x(0) + shift[0], stroke.points.x(0), 1e-3f)
    // Più lunga del foglio è alto: non si ruota.
    val short = near.copy(height = 300f)
    assertNull(SelectionEdits.rotateAround(short, setOf("long"), 90f, 400.0, 20.0))
    assertNull(SelectionEdits.rotationFrame(short, setOf("long"))?.offset(90f, 400.0, 20.0, short.width, short.height))
  }

  @Test fun stretchingCanOnlyUseTheAxesOfTheRotatedPicture() {
    for (rotation in listOf(45f, -23f, 89.99f, 911f)) {
      val turned = page.copy(images = listOf(photo.copy(rotation = rotation)))
      val ids = setOf("a", "photo")
      assertNull(SelectionEdits.stretch(turned, ids, 2f, 1f, 100.0, 100.0))
      assertNull(SelectionEdits.stretch(turned, ids, 1f, .8f, 100.0, 100.0))
      assertNotNull(SelectionEdits.stretch(turned, ids, 1.25f, 1.25f, 100.0, 100.0))
      assertNotNull(SelectionEdits.stretch(turned, setOf("a"), 1.5f, 1f, 100.0, 100.0))
    }
    for (rotation in listOf(0f, 90f, -90f, 180f, 270f, 360f, 450f)) {
      val turned = page.copy(images = listOf(photo.copy(rotation = rotation)))
      val changed = requireNotNull(SelectionEdits.stretch(turned, setOf("a", "photo"), 2f, 1f, 100.0, 100.0))
      val swap = rotation % 180f != 0f
      assertEquals(if (swap) 100f else 200f, changed.images.single().width, .001f)
      assertEquals(if (swap) 100f else 50f, changed.images.single().height, .001f)
    }
  }
}
