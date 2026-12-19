package dev.pampa.pampanotes.quaderno.media

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.unit.IntSize
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidPageTextLayout
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PrintedWordsTest {
  private val a4 = IntSize(595, 842)
  private val broken = "Rig\r\na\r\n1\r\n7\r\n5 le\r\nzio\r\nn\r\ne"

  /** Boxes in sheet units for the fourteen visible characters of the last A4 in AP01. */
  private val row = listOf(
    Rect(2.46f, -20.37f, 17.17f, 0f), Rect(19.70f, -21.04f, 23.13f, 0f),
    Rect(26.42f, -15.48f, 40.01f, 6.04f), Rect(43.23f, -15.48f, 55.56f, .36f),
    Rect(67.31f, -20.37f, 74.93f, 0f), Rect(78.34f, -20.37f, 91.51f, 0f),
    Rect(94.75f, -20.37f, 107.94f, .27f), Rect(120.16f, -20.37f, 122.62f, 0f),
    Rect(126.42f, -15.48f, 139.96f, .33f), Rect(142.72f, -15.29f, 154.74f, 0f),
    Rect(157.70f, -21.04f, 161.13f, 0f), Rect(164.42f, -15.48f, 178.37f, .33f),
    Rect(182.16f, -15.48f, 194.38f, 0f), Rect(198.42f, -15.48f, 211.96f, .33f),
  )

  private fun layout(text: String, glyphs: List<Rect>, size: IntSize = a4): FluidPageTextLayout {
    val boxes = FloatArray(text.length * 4)
    val next = glyphs.iterator()
    for (i in text.indices) {
      if (text[i].isWhitespace()) continue
      val r = next.next()
      boxes[4 * i] = r.left / size.width
      boxes[4 * i + 1] = r.top / size.height
      boxes[4 * i + 2] = r.right / size.width
      boxes[4 * i + 3] = r.bottom / size.height
    }
    assertFalse(next.hasNext())
    return FluidPageTextLayout(text, boxes)
  }

  private fun boxes(page: FluidPageTextLayout) = page.text.indices.mapNotNull { page.box(it) }

  @Test fun theSparsePageKeepsAllWordsAndTheSameGlyphBoxes() = runBlocking {
    val source = listOf(broken, broken.replace("7\r\n5", "8\r\n0")).joinToString("\r\n")
    for (size in listOf(a4, IntSize(842, 595), IntSize(480, 2000), IntSize(1400, 360))) {
      val original = layout(source, row.map { it.translate(32f, 40f) } + row.map { it.translate(32f, 74f) }, size)
      val restored = original.printedWords { size }
      assertEquals("Riga 175 lezione\r\nRiga 180 lezione", restored.text)
      assertEquals(source, original.text)
      assertEquals(boxes(original), boxes(restored))
      assertNull(restored.box(4))
      val at = restored.text.indexOf("180")
      assertEquals(at..at + 2, restored.wordAt(at + 1))
      assertEquals(restored.text.indices.filter { restored.box(it) != null }, restored.text.indices.filterNot {
        restored.text[it].isWhitespace()
      })
      assertSame(restored, restored.printedWords { size })
    }
  }

  @Test fun preserveSeparateLinesColumnsAndIsolatedBreaks() = runBlocking {
    for (step in listOf(0f to 24f, 2f to 18f, 14f to 19f, 100f to 0f, 0f to 0f)) {
      val glyphs = List(8) { i -> Rect(10f, 10f, 21f, 26f).translate(step.first * i, step.second * i) }
      val page = layout("A\r\nB\r\nC\r\nD\r\nE\r\nF\r\nG\r\nH", glyphs)
      assertSame(page, page.printedWords { a4 })
    }
    val isolated = layout("A\r\nB", listOf(Rect(10f, 10f, 20f, 26f), Rect(22f, 10f, 32f, 26f)))
    assertSame(isolated, isolated.printedWords { a4 })
  }

  @Test fun aNormalPageDoesNotRequireASecondCallToTheReader() = runBlocking {
    val lines = List(500) { it.toString().padStart(3, '0') }
    val rows = lines.indices.flatMap { i -> List(3) { j -> Rect(10f, 10f, 20f, 22f).translate(12f * j, 20f * i) } }
    val page = layout(lines.joinToString("\r\n"), rows, IntSize(595, 12_000))
    assertSame(page, page.printedWords { error("Size requested on normal page") })
    val empty = FluidPageTextLayout.Empty
    assertSame(empty, empty.printedWords { error("Empty page") })
  }

  @Test fun italicWordSpacesAreNotLostEvenWhenTheSameRowHasFragmentedDigits() = runBlocking {
    val first = listOf(
      Rect(24.77f, 32.84f, 36.89f, 50f), Rect(41.12f, 36.80f, 54.50f, 50f),
      Rect(54.29f, 36.90f, 68.70f, 50f), Rect(68.89f, 36.77f, 81.30f, 50.20f),
      Rect(82.12f, 36.76f, 95.09f, 50.20f), Rect(95.45f, 36.90f, 107.44f, 50f),
      Rect(106.68f, 36.80f, 120.06f, 50f), Rect(123.90f, 36.80f, 137.28f, 50f),
      Rect(137.10f, 36.90f, 148.92f, 50f), Rect(149.19f, 36.90f, 161.32f, 50f),
      Rect(161.53f, 36.90f, 173.53f, 50f), Rect(175.17f, 36.90f, 186.16f, 50f),
      Rect(183.89f, 36.80f, 197.27f, 50f),
    )
    val label = "È\r\nANCORA\r\nAPERTA"
    val plain = layout(label, first)
    assertSame(plain, plain.printedWords { a4 })
    val digits = List(3) { Rect(207f, 36.8f, 216f, 50f).translate(11f * it, 0f) }
    val mixed = layout(label + " 1\r\n7\r\n5", first + digits)
    val result = mixed.printedWords { a4 }
    assertEquals("È ANCORA APERTA 175", result.text.replace("\r\n", " "))
    assertEquals(0..0, result.wordAt(0))
    assertEquals(boxes(mixed), boxes(result))
  }

  @Test fun aRepeatedBreakBetweenIndividualGlyphsCanHaveAWiderGap() = runBlocking {
    val number = layout("1\r\n1\r\n7\r\n5", listOf(
      Rect(27.44f, 35.16f, 34.88f, 50f), Rect(40.17f, 35.16f, 47.61f, 50f),
      Rect(52.13f, 35.42f, 61.73f, 50f), Rect(64.87f, 35.14f, 74.36f, 50f),
    ))
    val mono = layout("a\r\nn\r\nn\r\no", listOf(
      Rect(26.25f, 39.24f, 36.33f, 50.2f), Rect(38.75f, 39.24f, 47.25f, 50f),
      Rect(50.75f, 39.24f, 59.25f, 50f), Rect(62.28f, 39.24f, 71.72f, 50.2f),
    ))
    assertEquals("1175", number.printedWords { a4 }.text)
    assertEquals("anno", mono.printedWords { a4 }.text)
  }

  @Test fun unrelatedIsolatedBreaksDoNotCountAsRepeatedFragmentation() = runBlocking {
    val first = listOf(Rect(10f, 10f, 20f, 26f), Rect(22f, 10f, 32f, 26f))
    for (separator in listOf("\n", "\r", "\t")) {
      val source = "A\r\nB" + separator + "C\r\nD"
      val layout = layout(source, first + first.map { it.translate(0f, 40f) })
      assertSame(layout, layout.printedWords { a4 })
    }
  }

  @Test fun onlyRepairTheRunWithMultipleGapsOnTheSamePhysicalRow() = runBlocking {
    val partial = "A\r\nB C\r\nD\r\nE"
    val first = listOf(Rect(10f, 10f, 20f, 26f), Rect(22f, 10f, 32f, 26f))
    val next = List(3) { Rect(10f, 65f, 20f, 81f).translate(12f * it, 0f) }
    val page = layout(partial, first + next)
    assertEquals("A\r\nB CDE", page.printedWords { a4 }.text)
  }

  @Test fun keepMissingGlyphsPunctuationAndUserWhitespace() = runBlocking {
    val text = "a\r\nb\r\nc\r\n\r\nX\r\nY\r\nZ\t1\n2\r\n.\r\n3"
    val line = List(10) { i -> if (i == 1) Rect.Zero else Rect(10f, 10f, 20f, 26f).translate(12f * i, 0f) }
    val page = layout(text, line)
    val result = page.printedWords { a4 }
    assertEquals("a\r\nb\r\nc\r\n\r\nXYZ\t1\n2\r\n.\r\n3", result.text)
    assertEquals(boxes(page), boxes(result))
  }
}
