package dev.pampa.pampanotes.core.quaderno

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.InkBlocks
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.nio.file.Files
import org.junit.Assert.*
import org.junit.Test

/** D46 / D61 · Prove pure nel core per i 20 motivi del nastro e le 8 copertine della biblioteca nel formato PN v2. */
class D46VisualCoreTest {

  private val samplePoints = InkPoints.Builder().apply {
    add(20f, 100f, 0)
    add(260f, 102f, 40)
  }.build()

  @Test fun allTwentyTapePatternsRoundTripThroughInkBlocksAndArchive() {
    assertEquals(20, TapePattern.entries.size)
    val dir = Files.createTempDirectory("pn-d61-patterns-").toFile()
    try {
      val strokes = TapePattern.entries.mapIndexed { idx, pattern ->
        PenStroke(
          id = "tape-$idx",
          brush = Brush.TAPE,
          color = 0xfff8e7a6.toInt(),
          width = 48f,
          points = samplePoints,
          tape = TapeStyle(pattern).takeUnless { it.isDefault },
        )
      }
      val encoded = InkBlocks.encode(strokes)
      val decoded = InkBlocks.decode(encoded, InkBlocks.Budget(100, 10_000))
      assertEquals(strokes.size, decoded.size)
      for (i in strokes.indices) {
        val expected = TapePattern.entries[i]
        val actual = decoded[i].tape?.pattern ?: TapePattern.PLAIN
        assertEquals("InkBlocks round-trip for $expected", expected, actual)
        if (expected == TapePattern.PLAIN) assertNull(decoded[i].tape)
        else assertEquals(TapeStyle(expected), decoded[i].tape)
      }

      val store = NotebookStore(dir)
      val saved = store.save(NotebookDocument(
        info = NoteInfo(title = "Motivi D61"),
        pages = listOf(NotePage(strokes = strokes)),
      ))
      val reopened = NotebookStore(dir).load(saved.info.id)
      val loaded = reopened.pages.single().strokes
      assertEquals(TapePattern.entries, loaded.map { it.tape?.pattern ?: TapePattern.PLAIN })
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test fun unknownFutureTapePatternFallsBackToPlainWhilePreservingRawAttributes() {
    val buffer = ByteArrayOutputStream()
    DataOutputStream(buffer).use { out ->
      out.writeInt(2)
      out.writeInt(1)
      out.writeUTF("future-tape")
      out.writeUTF("TAPE")
      out.writeInt(0xffdccff3.toInt())
      out.writeFloat(48f)
      out.writeBoolean(false)
      out.writeInt(1)
      for (value in floatArrayOf(10f, 20f, 0f, Float.NaN, Float.NaN, Float.NaN)) out.writeFloat(value)
      out.writeShort(1)
      out.writeUTF("tape.pattern")
      out.writeUTF("ORIGAMI_V9")
    }
    val raw = buffer.toByteArray()
    val decoded = InkBlocks.decode(raw, InkBlocks.Budget(10, 100))
    assertEquals(TapePattern.PLAIN, decoded.single().tape?.pattern ?: TapePattern.PLAIN)
    assertEquals(listOf("tape.pattern" to "ORIGAMI_V9"), decoded.single().storedAttributes)
    assertArrayEquals(raw, InkBlocks.encode(decoded))
  }

  @Test fun allEightLibraryCoversRoundTripThroughNotebookStore() {
    assertEquals(8, Cover.entries.size)
    val dir = Files.createTempDirectory("pn-d46-covers-").toFile()
    try {
      val store = NotebookStore(dir)
      val savedIds = Cover.entries.map { cover ->
        val doc = store.save(NotebookDocument(info = NoteInfo(title = "Cover ${cover.name}", cover = cover)))
        doc.info.id to cover
      }
      val reopened = NotebookStore(dir)
      for ((id, expectedCover) in savedIds) {
        assertEquals("Cover $expectedCover", expectedCover, reopened.load(id).info.cover)
      }
    } finally {
      dir.deleteRecursively()
    }
  }
}
