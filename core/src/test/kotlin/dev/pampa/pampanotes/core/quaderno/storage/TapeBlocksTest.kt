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

  private fun newer(attributes: List<Pair<String, String>>): ByteArray {
    val buffer = ByteArrayOutputStream()
    DataOutputStream(buffer).use { out ->
      out.writeInt(2)
      out.writeInt(2)
      for ((index, id) in listOf("a", "b").withIndex()) {
        out.writeUTF(id)
        out.writeUTF("TAPE")
        out.writeInt(0x40c15e1a)
        out.writeFloat(64f)
        out.writeBoolean(false)
        out.writeInt(1)
        for (value in floatArrayOf(5f, 6f, 0f, Float.NaN, Float.NaN, Float.NaN)) out.writeFloat(value)
        val own = if (index == 0) attributes else emptyList()
        out.writeShort(own.size)
        for ((key, value) in own) {
          out.writeUTF(key)
          out.writeUTF(value)
        }
      }
    }
    return buffer.toByteArray()
  }

  // L5: a block of the base branch, written by an independent implementation of the documented
  // v1 layout (core/src/test/resources/quaderno/ink-block-v1.bin), not by the encoder under test.
  @Test fun theFirstVersionStillMatchesTheReferenceBlock() {
    val reference = requireNotNull(javaClass.getResourceAsStream("/quaderno/ink-block-v1.bin")).use { it.readBytes() }
    val digest = java.security.MessageDigest.getInstance("SHA-256").digest(reference).joinToString("") { "%02x".format(it) }
    assertEquals("f73d2d2c43670702c0b63f69f244fcf8a0801e0ea8373e5de4af90fb837eccfe", digest)
    assertArrayEquals(reference, InkBlocks.encode(listOf(plain, pen)))
    assertEquals(listOf(plain, pen), InkBlocks.decode(reference, budget()))
  }

  // M1: what a newer writer stored comes back untouched, even keys and values unknown here.
  @Test fun unknownAttributesAndValuesAreWrittenBackUnchanged() {
    val block = newer(listOf("tape.glitter" to "1", "tape.pattern" to "FUTURE_PATTERN_V99", "pen.texture" to "ruvido"))
    val strokes = InkBlocks.decode(block, budget())
    assertEquals(TapePattern.PLAIN, strokes[0].tape?.pattern ?: TapePattern.PLAIN)
    assertArrayEquals(block, InkBlocks.encode(strokes))
    // A moved stroke keeps them too.
    val moved = strokes.map { it.copy(points = it.points.translated(3f, 4f)) }
    val again = InkBlocks.decode(InkBlocks.encode(moved), budget())
    assertArrayEquals(block, InkBlocks.encode(again.map { it.copy(points = it.points.translated(-3f, -4f)) }))
  }

  @Test fun reopeningAndEditingOnlyTheTextKeepsTheInkBlockAndItsUnknownAttributes() {
    val directory = folder.newFolder()
    val block = newer(listOf("tape.glitter" to "1", "tape.pattern" to "DOTS"))
    val strokes = InkBlocks.decode(block, budget())
    val first = NotebookStore(directory).save(NotebookDocument(pages = listOf(NotePage(strokes = strokes))))
    val path = java.io.File(directory, first.info.id + ".pn")
    fun blobs() = java.util.zip.ZipFile(path).use { zip ->
      zip.entries().asSequence().map { it.name }.filter { it.startsWith("blobs/") }.toSet()
    }
    val before = blobs()
    val reopened = NotebookStore(directory)
    val loaded = reopened.load(first.info.id)
    reopened.save(loaded.copy(pages = listOf(loaded.pages.single().copy(text = PageText("Solo il testo")))))
    // The body changes with the text; the one ink block must be the same blob.
    assertEquals("$before / ${blobs()}", 1, blobs().intersect(before).size)
    val back = NotebookStore(directory).load(first.info.id).pages.single().strokes
    assertArrayEquals(block, InkBlocks.encode(back))
  }

  // L6: fitting only moves and resizes a strip; a plain fitted tape stays a v1 block.
  @Test fun aFittedPlainTapeStaysInTheFirstVersion() {
    val fitted = dev.pampa.pampanotes.core.quaderno.ink.TapeFitting.fit(plain,
      dev.pampa.pampanotes.core.quaderno.ink.TapeBand(10f, 30f), plain.width)
    assertEquals(1, version(InkBlocks.encode(listOf(fitted))))
  }

  @Test fun unstyledBlocksKeepTheFirstVersionByteForByte() {
    val before = InkBlocks.encode(listOf(plain, pen))
    assertEquals(1, version(before))
    // A default style and a style left on a pen add nothing.
    val after = InkBlocks.encode(listOf(plain.copy(tape = TapeStyle()), pen.copy(tape = TapeStyle(TapePattern.DOTS))))
    assertArrayEquals(before, after)
    assertEquals(listOf(plain, pen), InkBlocks.decode(before, budget()))
  }

  @Test fun patternsSurviveARoundTripNextToOrdinaryInk() {
    val dotted = plain.copy(id = "d", tape = TapeStyle(TapePattern.DOTS))
    val waves = plain.copy(id = "w", tape = TapeStyle(TapePattern.WAVES))
    val strokes = listOf(pen, dotted, plain, waves)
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
    val newer = InkBlocks.decode(block(2, listOf("tape.pattern" to "FUTURE_PATTERN_V99", "tape.fit" to "MIDDLE",
      "tape.glitter" to "1")), budget())
    assertEquals(listOf("a", "b"), newer.map { it.id })
    assertTrue(newer.all { it.tape == null && it.storedAttributes.isNotEmpty() })
    assertThrows(IllegalArgumentException::class.java) { InkBlocks.decode(block(3, emptyList()), budget()) }
  }

  @Test fun aStyledTapeIsReadBackFromTheStore() {
    val store = NotebookStore(folder.newFolder())
    val tape = plain.copy(tape = TapeStyle(TapePattern.CONFETTI))
    val ink = pen.copy(audio = null)
    val saved = store.save(NotebookDocument(pages = listOf(NotePage(strokes = listOf(ink, tape)))))
    assertEquals(listOf(ink, tape), store.load(saved.info.id).pages.single().strokes)
  }
}
