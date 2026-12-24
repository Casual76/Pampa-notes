package dev.pampa.pampanotes.core.quaderno

import dev.pampa.pampanotes.core.quaderno.editing.NotebookSession
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.CurrentCopy
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.storage.PdfProjection
import java.io.File
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Lotto BP · A whole textbook, and photos which reach the end of the sheet. */
class LottoBPHandoutsTest {
  @get:Rule val temp = TemporaryFolder()
  private val store by lazy { NotebookStore(temp.newFolder("notes")) }

  private fun asset(content: String, mime: String): Pair<Asset, File> {
    val file = temp.newFile().apply { writeText(content) }
    return Asset(NotebookArchive.sha256(file), file.length(), mime) to file
  }

  @Test fun aWholeBookIsCopiedInAsManyFilesAsItTakes() {
    val (book, file) = asset("%PDF-1.7\nlibro\n%%EOF\n", "application/pdf")
    // A page drawn twice is still copied once.
    val pages = List(600) { NotePage(pdf = PdfBackground(book, it)) } + NotePage(pdf = PdfBackground(book, 3))
    val note = store.save(NotebookDocument(pages = pages, paginated = true), mapOf(book.sha256 to file))
    val copy = File(temp.root, "libro.pn")
    val drawn = mutableListOf<List<Int>>()
    store.export(listOf(note.info.id), copy, pdf = PdfProjection { source, indices, writer ->
      assertTrue(source.isFile)
      drawn += indices
      // Each page is of its own color: two files are never the same.
      indices.forEach { page -> writer.page(300, 400, 1, 1) { _, pixels -> pixels[0] = 0xFF000000.toInt() or page } }
    })
    assertEquals((0 until 600).toList(), drawn.flatten())
    assertEquals(listOf(256, 256, 88), drawn.map { it.size })
    val clean = NotebookArchive.readCurrent(copy).single()
    assertEquals(601, clean.pages.size)
    assertEquals(drawn.size, clean.assets().size)
    val places = drawn.flatMapIndexed { part, indices -> indices.mapIndexed { at, page -> page to (part to at) } }.toMap()
    val files = clean.pages.take(600).map { it.pdf!!.asset }.distinct()
    for ((page, original) in clean.pages.zip(pages)) {
      val (part, at) = places.getValue(original.pdf!!.index)
      assertEquals(PdfBackground(files[part], at), page.pdf)
    }
    assertEquals("and it comes back in", 601, store.importCurrent(copy).single().pages.size)
  }

  @Test fun heavyPagesGoInMoreFiles() {
    val (book, _) = asset("%PDF-1.7\nscansioni\n%%EOF\n", "application/pdf")
    val note = NotebookDocument(pages = List(9) { NotePage(pdf = PdfBackground(book, it)) }, paginated = true)
    val noise = java.util.Random(7)
    val renderer = PdfProjection { _, indices, writer ->
      // About 3,000 bytes each: noise does not get smaller.
      indices.forEach { _ -> writer.page(300, 400, 40, 25) { _, pixels -> for (i in pixels.indices) pixels[i] = 0xFF000000.toInt() or noise.nextInt(1 shl 24) } }
    }
    fun copy(limit: Long): CurrentCopy {
      val scratch = temp.newFolder()
      return CurrentCopy(scratch, null, renderer, null, limit) { _, _, out -> out.write("%PDF-1.7".toByteArray()) }
    }
    val clean = copy(8_000).prepare(note)
    assertEquals(9, clean.pages.size)
    val files = clean.pages.groupBy { it.pdf!!.asset }
    assertEquals("two fit in each", 5, files.size)
    assertTrue(files.keys.all { it.bytes <= 8_000 })
    assertEquals(listOf(0, 1, 0, 1, 0, 1, 0, 1, 0), clean.pages.map { it.pdf!!.index })
    assertThrows("not even one fits", IllegalArgumentException::class.java) { copy(1_000).prepare(note) }
  }

  @Test fun photosWhichArriveTogetherGoAwayTogether() {
    val (photo, file) = asset("foto", "image/png")
    val image = PageImage(id = "i", asset = photo, left = 100f, top = 780f, width = 300f, height = 200f)
    val open = session(paginated = false, image, file)
    val before = open.state.value.page
    val three = List(3) { image.copy(id = "n$it", top = 1_000f + it * 240f) to file }
    assertTrue(open.addImages(before.id, three))
    val after = open.state.value.page
    assertEquals(listOf("i", "n0", "n1", "n2"), after.images.map { it.id })
    assertTrue(after.height >= 1_680f)
    open.undo()
    assertEquals(before, open.state.value.page)
    open.redo()
    assertEquals(after, open.state.value.page)
    // One which cannot stay on a sheet keeps out all the others, and nothing changes.
    assertFalse(open.addImages(before.id, listOf(image.copy(id = "a") to file, image.copy(id = "b", left = 200_000f) to file)))
    assertEquals(after, open.state.value.page)
  }

  private fun session(paginated: Boolean, image: PageImage, file: File): NotebookSession {
    val note = store.save(NotebookDocument(pages = listOf(NotePage(height = 1_000f, images = listOf(image))), paginated = paginated),
      mapOf(image.asset.sha256 to file))
    return NotebookSession(note, store::save)
  }

  @Test fun aDuplicatedPhotoIsWholeOnAContinuousSheet() {
    val (photo, file) = asset("foto", "image/png")
    val image = PageImage(id = "i", asset = photo, left = 100f, top = 780f, width = 300f, height = 200f, locked = true)
    val open = session(paginated = false, image, file)
    val before = open.state.value.page
    assertTrue(open.duplicatePicture(before.id, image))
    val after = open.state.value.page
    val copy = after.images.last()
    assertEquals(listOf(132f, 812f), listOf(copy.left, copy.top))
    assertFalse(copy.locked)
    assertNotEquals("i", copy.id)
    assertTrue("the sheet ends below it: ${after.height}", after.height >= copy.top + copy.height)
    open.undo()
    assertEquals("one step takes away both", before, open.state.value.page)

    // Turned on its side it is taller than it says.
    val turned = image.copy(width = 600f, height = 100f, top = 700f, rotation = 90f, locked = false)
    val side = session(paginated = false, turned, file)
    assertTrue(side.duplicatePicture(side.state.value.page.id, turned))
    val shown = side.state.value.page
    assertTrue("${shown.height}", shown.height >= shown.images.last().let { it.top + it.height / 2 + it.width / 2 })

    // At the end of the longest sheet there is, the copy goes up instead of falling off.
    val last = image.copy(top = 9_998_500f, height = 1_500f)
    val long = NotebookSession(store.save(NotebookDocument(pages = listOf(NotePage(height = 10_000_000f, images = listOf(last))),
      paginated = false), mapOf(photo.sha256 to file)), store::save)
    assertTrue(long.duplicatePicture(long.state.value.page.id, last))
    assertTrue(long.state.value.page.images.last().let { it.top + it.height } <= 10_000_000f)
    val sideways = image.copy(left = 200f, top = 500f, width = 600f, height = 100f, rotation = 90f)
    val fixedSide = session(paginated = true, sideways, file)
    assertTrue(fixedSide.duplicatePicture(fixedSide.state.value.page.id, sideways.copy(top = 640f)))
    assertEquals("its lowest corner is on the page", 650f, fixedSide.state.value.page.images.last().top)

    // On a page which has its own size the copy stays inside.
    val fixed = session(paginated = true, image, file)
    assertTrue(fixed.duplicatePicture(fixed.state.value.page.id, image))
    assertEquals(1_000f, fixed.state.value.page.height)
    assertEquals(800f, fixed.state.value.page.images.last().top)
    assertFalse("a page which is gone", fixed.duplicatePicture("altra", image))
  }
}
