package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.*
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class TapeBlocksTest {
  @get:Rule val folder = TemporaryFolder()

  private val points = InkPoints.Builder().apply {
    add(10f, 20f, 0)
    add(210f, 22f, 40)
  }.build()
  private val plain = PenStroke("t", Brush.TAPE, 0xffdcd0f2.toInt(), 40f, points)
  private val pen = PenStroke("p", Brush.FOUNTAIN, 0xff000000.toInt(), 3.5f, points, AudioAnchor("part", 5, 9))
  private fun budget() = InkBlocks.Budget(100, 1000)
  private fun version(bytes: ByteArray) = java.nio.ByteBuffer.wrap(bytes).int

  @Test fun unstyledBlocksKeepTheFirstVersionByteForByte() {
    val before = InkBlocks.encode(listOf(plain, pen))
    assertEquals(1, version(before))
    // A default style and a style left on a pen add nothing.
    val after = InkBlocks.encode(listOf(plain.copy(tape = TapeStyle()), pen.copy(tape = TapeStyle(TapePattern.DOTS))))
    assertArrayEquals(before, after)
    assertEquals(listOf(plain, pen), InkBlocks.decode(before, budget()))
  }

  @Test fun patternAndFitSurviveARoundTripNextToOrdinaryInk() {
    val dotted = plain.copy(id = "d", tape = TapeStyle(TapePattern.DOTS, TapeFit.MIDDLE))
    val waves = plain.copy(id = "w", tape = TapeStyle(TapePattern.WAVES))
    val fitted = plain.copy(id = "f", tape = TapeStyle(fit = TapeFit.FULL))
    val strokes = listOf(pen, dotted, plain, waves, fitted)
    val bytes = InkBlocks.encode(strokes)
    assertEquals(2, version(bytes))
    assertEquals(strokes, InkBlocks.decode(bytes, budget()))
  }

  // What an older or newer writer could leave: a v1 block, and a v2 block with
  // attributes this reader does not know. Neither may stop the note from opening.
  @Test fun olderBlocksAndUnknownAttributesStillOpen() {
    fun block(version: Int, attributes: List<Pair<String, String>>?): ByteArray {
      val buffer = ByteArrayOutputStream()
      DataOutputStream(buffer).use { out ->
        out.writeInt(version)
        out.writeInt(2)
        for (id in listOf("a", "b")) {
          out.writeUTF(id)
          out.writeUTF("TAPE")
          out.writeInt(0x40c15e1a)
          out.writeFloat(64f)
          out.writeBoolean(false)
          out.writeInt(1)
          for (value in floatArrayOf(5f, 6f, 0f, Float.NaN, Float.NaN, Float.NaN)) out.writeFloat(value)
          if (attributes != null) {
            out.writeShort(attributes.size)
            for ((key, value) in attributes) {
              out.writeUTF(key)
              out.writeUTF(value)
            }
          }
        }
      }
      return buffer.toByteArray()
    }
    val old = InkBlocks.decode(block(1, null), budget())
    assertEquals(listOf("a", "b"), old.map { it.id })
    assertTrue(old.all { it.tape == null && it.color == 0x40c15e1a })
    val newer = InkBlocks.decode(block(2, listOf("tape.pattern" to "HEARTS", "tape.fit" to "MIDDLE",
      "tape.glitter" to "1")), budget())
    assertEquals(listOf("a", "b"), newer.map { it.id })
    assertTrue(newer.all { it.tape == TapeStyle(TapePattern.PLAIN, TapeFit.MIDDLE) })
    assertThrows(IllegalArgumentException::class.java) { InkBlocks.decode(block(3, emptyList()), budget()) }
  }

  @Test fun aStyledTapeIsReadBackFromTheStore() {
    val store = NotebookStore(folder.newFolder())
    val tape = plain.copy(tape = TapeStyle(TapePattern.CONFETTI, TapeFit.TOP))
    val ink = pen.copy(audio = null)
    val saved = store.save(NotebookDocument(pages = listOf(NotePage(strokes = listOf(ink, tape)))))
    assertEquals(listOf(ink, tape), store.load(saved.info.id).pages.single().strokes)
  }
}
