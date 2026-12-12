package dev.pampa.pampanotes.core.quaderno.output

import java.io.ByteArrayOutputStream
import java.util.zip.InflaterInputStream
import org.junit.Assert.*
import org.junit.Test

class RasterPdfTest {
  @Test fun keepsOnlyTheRenderedPixelsInReadingOrder() {
    val out = ByteArrayOutputStream()
    val writer = RasterPdf(out, 2)
    writer.page(100, 150, 2, 2) { row, pixels ->
      pixels[0] = if (row == 0) 0xffff0000.toInt() else 0xff0000ff.toInt()
      pixels[1] = if (row == 0) 0x00ff00ff else 0xff00ff00.toInt()
    }
    writer.page(150, 100, 5, 2) { _, pixels -> pixels.fill(0xff000000.toInt()) }
    writer.finish()
    val raw = out.toByteArray()
    val text = raw.toString(Charsets.ISO_8859_1)
    assertTrue(text.startsWith("%PDF-"))
    assertTrue(text.endsWith("%%EOF\n"))
    val start = text.substringAfterLast("startxref\n").substringBefore('\n').toInt()
    assertTrue(text.startsWith("xref\n", start))
    val entries = text.substring(start).lines().drop(3).takeWhile { it.endsWith(" n ") }
    assertEquals(10, entries.size)
    entries.forEachIndexed { index, ref ->
      assertTrue(text.startsWith("${index + 1} 0 obj\n", ref.take(10).toInt()))
    }
    val compressed = text.indexOf("stream\n", text.indexOf("/FlateDecode")) + 7
    val inflated = InflaterInputStream(raw.inputStream(compressed, raw.size - compressed)).use { it.readBytes() }
    assertArrayEquals(byteArrayOf(-1,0,0, -1,-1,-1, 0,0,-1, 0,-1,0), inflated)
    assertFalse(text.contains("/Metadata"))
  }

  @Test fun rejectsIncompleteExtraOrOversizedPagesAndPropagatesTheReadError() {
    assertThrows(IllegalArgumentException::class.java) { RasterPdf(ByteArrayOutputStream(), 0) }
    val writer = RasterPdf(ByteArrayOutputStream(), 1)
    assertThrows(IllegalArgumentException::class.java) { writer.page(10, 10, 30000, 30000) { _, _ -> fail() } }
    assertThrows(IllegalStateException::class.java) { writer.finish() }
    val error = java.io.IOException()
    val thrown = assertThrows(java.io.IOException::class.java) { writer.page(10, 10, 1, 2) { _, _ -> throw error } }
    assertSame(error, thrown)
    assertThrows(IllegalStateException::class.java) { writer.finish() }
    val valid = RasterPdf(ByteArrayOutputStream(), 1)
    valid.page(1, 1, 1, 1) { _, _ -> }
    assertThrows(IllegalStateException::class.java) { valid.page(1, 1, 1, 1) { _, _ -> } }
    valid.finish()
    assertThrows(IllegalStateException::class.java) { valid.finish() }
  }
}
