package dev.pampa.pampanotes.core.quaderno.output

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.zip.DeflaterOutputStream
import java.util.zip.InflaterInputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Lotto CG · Pieces of a long handout, written one at a time, are one PDF. */
class JoinedPdfTest {
  @get:Rule val folder = TemporaryFolder()

  private fun scan(vararg colors: Int): File = folder.newFile().apply {
    outputStream().use { out ->
      RasterPdf(out, colors.size).run {
        for (color in colors) page(595, 842, 70, 99) { row, pixels -> pixels.indices.forEach { pixels[it] = 0xff000000.toInt() or color + row * it % 7 } }
        finish()
      }
    }
  }

  /** As Android writes them: the objects in the order in which they are ready, the length beside the stream, and words which look like ours. */
  private fun words(vararg pages: String): File {
    val out = ByteArrayOutputStream()
    val offsets = sortedMapOf<Int, Int>()
    fun put(text: String) = out.write(text.toByteArray(Charsets.ISO_8859_1))
    fun begin(id: Int) { offsets[id] = out.size(); put("$id 0 obj\n") }
    put("%PDF-1.4\n%\u00d3\u00eb\u00e9\u00e1\n")
    val size = 4 + pages.size * 2
    begin(1); put("<</Title (Nota \\(3 0 R\\) (del 4 0 R) endobj stream)\n/Producer (Skia/PDF m82)>>\nendobj\n")
    begin(3); put("<</ca 1\n/BM /Normal>>\nendobj\n")
    pages.forEachIndexed { i, page ->
      val packed = ByteArrayOutputStream().also { sink -> DeflaterOutputStream(sink).use { it.write(page.encodeToByteArray()) } }.toByteArray()
      begin(5 + i * 2); put("<</Filter /FlateDecode\n/Length ${packed.size}>> stream\n"); out.write(packed); put("\nendstream\nendobj\n")
      begin(4 + i * 2)
      put("<</Type /Page\n/Resources <</ProcSet [/PDF /Text]\n/ExtGState <</G3 3 0 R>>\n/Font <</F4 3 0 R>>>>\n/MediaBox [0 0 595 842]\n/Contents ${5 + i * 2} 0 R\n/StructParents 0\n/ID <AB12>\n/Parent 2 0 R>>\nendobj\n")
    }
    begin(2); put("<</Type /Pages\n/Count ${pages.size}\n/Kids [${pages.indices.joinToString(" ") { "${4 + it * 2} 0 R" }}]>>\nendobj\n")
    begin(size); put("<</Type /Catalog\n/Pages 2 0 R>>\nendobj\n")
    val start = out.size()
    put("xref\n0 ${size + 1}\n0000000000 65535 f \n")
    for (id in 1..size) put("${offsets.getValue(id).toString().padStart(10, '0')} 00000 n \n")
    put("trailer\n<</Size ${size + 1}\n/Root $size 0 R\n/Info 1 0 R>>\nstartxref\n$start\n%%EOF")
    return folder.newFile().apply { writeBytes(out.toByteArray()) }
  }

  /** A reader which knows nothing of how the file was made: it goes from the table to the pages, and says what is on each. */
  private class Reader(private val bytes: ByteArray) {
    private val text = String(bytes, Charsets.ISO_8859_1)
    private val offsets: List<Int>
    init {
      val start = text.substringAfterLast("startxref").trim().substringBefore('\n').trim().toInt()
      val lines = text.substring(start).lineSequence().toList()
      assertEquals("xref", lines[0])
      val size = lines[1].split(' ')[1].toInt()
      offsets = List(size) { lines[2 + it].substring(0, 10).toInt().also { _ -> assertEquals(20, lines[2 + it].length + 1) } }
      for (id in 1 until size) if (lines[2 + id][17] == 'n') assertTrue("$id", text.startsWith("$id 0 obj", offsets[id]))
      assertTrue(text.contains("/Size $size"))
    }
    private fun body(id: Int) = text.substring(offsets[id]).substringAfter("obj").let { it.substring(0, minOf(it.indexOf("endobj").let { e -> if (e < 0) it.length else e }, it.length)) }
    fun head(id: Int): String = body(id).let { b -> Regex(">>\\s*stream").find(b)?.let { b.substring(0, it.range.first + 2) } ?: b }
    private fun reference(words: String, name: String) = Regex("/$name\\s+(\\d+)\\s+0\\s+R").find(words)!!.groupValues[1].toInt()
    fun stream(id: Int): ByteArray {
      val head = head(id)
      val from = text.indexOf("stream", offsets[id] + text.substring(offsets[id]).indexOf("obj") + 3 + head.length) + 7
      val length = Regex("/Length\\s+(\\d+)\\s+0\\s+R").find(head)?.let { body(it.groupValues[1].toInt()).trim().toInt() } ?: Regex("/Length\\s+(\\d+)").find(head)!!.groupValues[1].toInt()
      assertTrue(text.substring(from + length).trimStart().startsWith("endstream"))
      return bytes.copyOfRange(from, from + length)
    }
    fun pages(): List<Int> {
      val root = Regex("/Root\\s+(\\d+)").find(text, text.lastIndexOf("trailer"))!!.groupValues[1].toInt()
      fun kids(id: Int, parent: Int?): List<Int> {
        val head = head(id)
        if (parent != null) assertEquals("the way back up", parent, reference(head, "Parent"))
        if (!head.contains(Regex("/Type\\s*/Pages"))) return listOf(id)
        val all = Regex("(\\d+)\\s+0\\s+R").findAll(head.substringAfter("/Kids").substringBefore("]")).map { it.groupValues[1].toInt() }.toList()
        val below = all.flatMap { kids(it, id) }
        assertEquals(Regex("/Count\\s+(\\d+)").find(head)!!.groupValues[1].toInt(), below.size)
        return below
      }
      return kids(reference(head(root), "Pages"), null)
    }
    fun content(page: Int) = InflaterInputStream(ByteArrayInputStream(stream(reference(head(page), "Contents")))).readBytes().decodeToString()
    fun image(page: Int) = reference(head(page), "Im")
  }

  private fun join(vararg parts: Pair<File, Int>, picture: (Int, Int, ByteArray) -> ByteArray? = { _, _, _ -> null }): ByteArray =
    ByteArrayOutputStream().also { out -> JoinedPdf(out, picture = picture).run { for ((file, pages) in parts) add(file, pages); finish() } }.toByteArray()

  @Test fun scansAndWrittenPagesComeOutInTheirOrder() {
    val bytes = join(words("prima 7 0 R", "seconda") to 2, scan(0x102030, 0x405060) to 2, words("quinta") to 1)
    val reader = Reader(bytes)
    val pages = reader.pages()
    assertEquals(5, pages.size)
    assertEquals("words inside of a stream are not references", listOf("prima 7 0 R", "seconda"), pages.take(2).map(reader::content))
    assertEquals("quinta", reader.content(pages[4]))
    // What is between brackets is as it was written.
    assertTrue(String(bytes, Charsets.ISO_8859_1).contains("(Nota \\(3 0 R\\) (del 4 0 R) endobj stream)"))
    for ((page, first) in listOf(pages[2] to 0x10, pages[3] to 0x40)) {
      val pixels = InflaterInputStream(ByteArrayInputStream(reader.stream(reader.image(page)))).readBytes()
      assertEquals(70 * 99 * 3, pixels.size)
      assertEquals(first, pixels[0].toInt())
    }
  }

  @Test fun aPictureIsReplacedOnlyByASmallerOne() {
    val seen = mutableListOf<Triple<Int, Int, Int>>()
    val small = byteArrayOf(-1, -40, 1, 2, 3)
    val reader = Reader(join(scan(1, 2) to 2, words("testo") to 1) { width, height, rgb -> seen += Triple(width, height, rgb.size); if (seen.size == 1) small else ByteArray(1 shl 20) })
    assertEquals(listOf(Triple(70, 99, 70 * 99 * 3), Triple(70, 99, 70 * 99 * 3)), seen)
    val (first, second) = reader.pages().map { it }
    assertArrayEquals(small, reader.stream(reader.image(first)))
    assertTrue(reader.head(reader.image(first)).contains("/DCTDecode"))
    assertTrue(reader.head(reader.image(second)).contains("/FlateDecode"))
  }

  @Test fun whatThisAppHasNotMadeIsRefused() {
    val whole = words("a").readBytes()
    val out = JoinedPdf(ByteArrayOutputStream())
    for (bytes in listOf(ByteArray(0), "testo".encodeToByteArray(), whole.copyOf(whole.size - 40), whole.copyOf(whole.size / 2))) {
      assertThrows(IOException::class.java) { out.add(folder.newFile().apply { writeBytes(bytes) }, 1) }
    }
    val nothing = ByteArrayOutputStream()
    assertThrows(IOException::class.java) { JoinedPdf(nothing).add(folder.newFile(), 1) }
    assertEquals("nothing goes out before there is a page", 0, nothing.size())
    val full = assertThrows(RasterPdfFull::class.java) { JoinedPdf(ByteArrayOutputStream(), maxBytes = 3_000).run { repeat(30) { add(words("p$it"), 1) } } }
    assertTrue(full.pages in 1..29)
  }

  @Test fun aHundredScansDoNotStayInMemory() {
    val noise = java.util.Random(4)
    val part = folder.newFile().apply {
      outputStream().use { out -> RasterPdf(out, 1).run { page(595, 842, 1000, 1400) { _, pixels -> pixels.indices.forEach { pixels[it] = noise.nextInt() or (255 shl 24) } }; finish() } }
    }
    var written = 0L
    val sink = object : java.io.OutputStream() {
      override fun write(b: Int) { written++ }
      override fun write(b: ByteArray, off: Int, len: Int) { written += len }
    }
    JoinedPdf(sink).run { repeat(100) { add(part, 1) }; finish(); assertEquals(100, pages) }
    assertTrue(written > 100 * 4_000_000L)
  }
}
