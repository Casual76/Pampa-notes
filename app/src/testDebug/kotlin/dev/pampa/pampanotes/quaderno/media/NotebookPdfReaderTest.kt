package dev.pampa.pampanotes.quaderno.media

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.IntSize
import androidx.test.core.app.ApplicationProvider
import dev.antigravity.fluidengine.ui.fluid.viewer.*
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.search.NotebookSearchIndex
import dev.pampa.pampanotes.core.quaderno.search.pdfCacheKey
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import java.io.File
import java.io.IOException
import kotlin.math.roundToInt
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.rules.TemporaryFolder
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], application = Application::class)
class NotebookPdfReaderTest {
  @get:Rule val folder = TemporaryFolder()
  private val context = ApplicationProvider.getApplicationContext<Context>()
  private val store by lazy { NotebookStore(folder.newFolder()) }
  private val files = mutableMapOf<String, File>()
  private val opened = mutableListOf<Book>()
  private val temps = mutableListOf<File>()
  private val requests = mutableListOf<Int>()
  private val media by lazy {
    NotebookMedia(context, store) { _, temp ->
      temps.add(temp)
      Book().also { opened.add(it) }
    }
  }
  private var supply: suspend (Int) -> FluidPageTextLayout = { index ->
    when (index) {
      0 -> layout("Onde e luce")
      1 -> error("The removed page must never be read")
      2 -> layout("Luce\r\n  e ombre")
      else -> FluidPageTextLayout.Empty
    }
  }

  private inner class Book : NotebookPdf, FluidPageText, FluidPageOutline, FluidPageLinks {
    override val count = 4
    override val locked = false
    var closed = false
    override suspend fun size(index: Int) = IntSize(500, 700)
    override suspend fun render(index: Int, target: IntSize) =
      Bitmap.createBitmap(target.width, target.height, Bitmap.Config.ARGB_8888).asImageBitmap()
    override suspend fun pageText(index: Int): FluidPageTextLayout {
      assertFalse(closed)
      requests.add(index)
      return supply(index)
    }
    override suspend fun outline() = listOf(
      FluidPageOutlineItem("Eliminata", 1, listOf(FluidPageOutlineItem("Secondo capitolo", 2))),
      FluidPageOutlineItem("Introduzione", 0), FluidPageOutlineItem("Oltre", 6),
    )
    override suspend fun links(index: Int) = listOf(
      FluidPageLink(Rect(.1f, .1f, .2f, .3f), 1),
      FluidPageLink(Rect(.1f, .1f, .2f, .3f), 0, .8f),
      FluidPageLink(Rect(.1f, .1f, .2f, .3f), 2),
      FluidPageLink(Rect(.1f, .1f, .2f, .3f), uri = "file:///unused"),
    )
    override fun close() { check(!closed); closed = true }
  }

  private fun layout(value: String): FluidPageTextLayout {
    val boxes = FloatArray(value.length * 4)
    for (i in value.indices) if (!value[i].isWhitespace()) {
      boxes[4 * i] = .01f * i
      boxes[4 * i + 1] = .6f
      boxes[4 * i + 2] = .01f * i + .009f
      boxes[4 * i + 3] = .62f
    }
    return FluidPageTextLayout(value, boxes)
  }

  private fun asset(label: String): Asset {
    val file = folder.newFile().apply { writeText("%PDF-1.7\n$label\n%%EOF\n") }
    val digest = NotebookArchive.sha256(file)
    files[digest] = file
    return Asset(digest, file.length(), "application/pdf")
  }

  private fun save(): NotebookDocument {
    val source = asset("A")
    fun pdf(index: Int) = NotePage(pdf = PdfBackground(source, index))
    return store.save(NotebookDocument(paginated = true, pages = listOf(
      pdf(2), NotePage(text = PageText("Luce negli appunti")), pdf(0), pdf(2), pdf(3),
    )), files)
  }

  @Test fun keptPagesOnlyInNotebookOrderEvenWhenDuplicatedOrSeparatedByNotes() = runBlocking {
    val note = save()
    val reader = NotebookPdfReader(note.info.id, media)
    try {
      val result = reader.find(note, "luCE")
      assertEquals(listOf(0, 2, 3), result.matches.map { it.page.index })
      assertEquals(listOf(2, 0, 3), requests)
      assertEquals(1, opened.size)
      assertEquals(0, result.unavailable)
      assertFalse(result.truncated)
      assertTrue(result.matches.first().bounds.single().top == .6f)
      assertTrue(result.matches.first().snippet.contains("ombre"))
      assertTrue(result.matches.first().page.matches(note))
      assertFalse(result.matches.first().page.matches(note.copy(pages = note.pages.reversed())))
      assertFalse(result.matches.first().page.matches(note.copy(info = note.info.copy(id = newId()))))
      assertEquals(listOf(0, 3), reader.find(note, "Luce e").matches.map { it.page.index })
      val limited = reader.find(note, "luce", limit = 2)
      assertEquals(2, limited.matches.size)
      assertTrue(limited.truncated)
      assertEquals(1, opened.size)
    } finally { reader.dispose() }
    assertTrue(opened.single().closed)
    assertFalse(temps.single().exists())
  }

  @Test fun sourcePageNumbersAreRemappedInTheIndexAndLinksAndSurviveAChangeOfPage() = runBlocking {
    val note = save()
    val reader = NotebookPdfReader(note.info.id, media)
    try {
      val first = reader.inspect(note, note.pages.first().id)
      assertTrue(first.text.contains("ombre"))
      assertEquals(listOf("Secondo capitolo", "Introduzione"), first.outline.map { it.title })
      assertEquals(listOf(0, 2), first.outline.map { it.page.index })
      assertEquals(listOf(2, 0), first.links.map { it.page.index })
      assertEquals(.8f, first.links[0].top!!, .0001f)
      assertTrue(reader.inspect(note, note.pages.last().id).text.isEmpty())
      assertEquals(1, opened.size)
      assertTrue(runCatching { reader.inspect(note, note.pages[1].id) }.isFailure)
      assertEquals(listOf(2, 3), requests)
    } finally { reader.dispose() }
    Unit
  }

  @Test fun previewAndSearchShareOneVerifiedCopyAndReleaseReopensItOnlyOnDemand() = runBlocking {
    val note = save()
    val reader = NotebookPdfReader(note.info.id, media)
    val page = requireNotNull(note.pages[2].pdf)
    val image = reader.bitmap(page, 140)
    try {
      assertEquals(140, image.height)
      reader.find(note, "luce")
      reader.inspect(note, note.pages[2].id)
      reader.bitmap(requireNotNull(note.pages.first().pdf), 35).recycle()
      assertEquals(1, opened.size)
      reader.release()
      assertTrue(opened.single().closed)
      assertFalse(temps.single().exists())
      assertFalse(image.isRecycled)
      reader.inspect(note, note.pages[0].id)
      assertEquals(2, opened.size)
    } finally { image.recycle(); reader.dispose() }
    assertTrue(runCatching { reader.find(note, "luce") }.isFailure)
    assertTrue(opened.all { it.closed })
    assertTrue(temps.none { it.exists() })
  }

  @Test fun missingPagesAndErrorsDoNotHideAValidResultOrClaimACompleteAnswer() = runBlocking {
    val first = save()
    val absent = asset("missing")
    val missing = NotePage(pdf = PdfBackground(absent, 0))
    val note = first.copy(pages = listOf(missing) + first.pages, missingMedia = setOf(absent.sha256))
    val reader = NotebookPdfReader(note.info.id, media)
    val original = supply
    supply = { if (it == 2) throw IOException() else original(it) }
    try {
      val results = reader.find(note, "luce")
      assertEquals(listOf(3), results.matches.map { it.page.index })
      assertEquals(3, results.unavailable)
      assertFalse(results.truncated)
      assertFalse(1 in requests)
      assertTrue(runCatching { reader.inspect(note, missing.id) }.isFailure)
    } finally { reader.dispose() }
    Unit
  }

  @Test fun detachedSourcesNeverReadAPrivateOriginalOrADeletedRevision() = runBlocking {
    val note = save()
    val reader = NotebookPdfReader(note.info.id, media)
    try {
      val onlyText = note.copy(pages = listOf(note.pages[1]), originals = note.assets())
      assertTrue(reader.find(onlyText, "luce").matches.isEmpty())
      assertTrue(reader.find(note, "  ").matches.isEmpty())
      assertTrue(runCatching { reader.find(note.copy(info = NoteInfo()), "luce") }.isFailure)
      assertTrue(runCatching { reader.find(note.copy(info = note.info.copy(trashedAt = 18)), "luce") }.isFailure)
      assertTrue(runCatching { reader.find(note, "a".repeat(513)) }.isFailure)
      assertTrue(opened.isEmpty())
    } finally { reader.dispose() }
    Unit
  }

  @Test fun switchingQueriesCancelsWithoutPartialDataAndClosesThePrivateCopy() = runBlocking {
    val note = save()
    val reader = NotebookPdfReader(note.info.id, media)
    val started = CompletableDeferred<Unit>()
    supply = { started.complete(Unit); awaitCancellation() }
    val search = launch { reader.find(note, "Luce"); fail("must cancel") }
    try {
      withTimeout(5_000) { started.await() }
      search.cancelAndJoin()
      assertTrue(search.isCancelled)
      assertTrue(opened.single().closed)
      assertFalse(temps.single().exists())
      supply = { layout("Luce") }
      assertEquals(4, reader.find(note, "luce").matches.size)
    } finally { reader.dispose() }
    Unit
  }

  @Test fun brokenCoordinatesNeverBecomeDrawingCommandsAndUnicodeSnippetsStayWhole() = runBlocking {
    val note = save()
    val reader = NotebookPdfReader(note.info.id, media)
    val text = "👩🏽‍🎓".repeat(10) + " luce " + "😀".repeat(50)
    supply = { FluidPageTextLayout(text, FloatArray(text.length * 4) { Float.NaN }) }
    try {
      val hit = reader.find(note, "luce").matches.first()
      assertTrue(hit.bounds.isEmpty())
      assertEquals(hit.snippet, hit.snippet.toByteArray().decodeToString())
      assertTrue(hit.snippet.contains("luce"))
    } finally { reader.dispose() }
    Unit
  }

  @Test fun losingOnlyTheTextStillAllowsNavigation() = runBlocking {
    val note = save()
    supply = { throw IOException() }
    val reader = NotebookPdfReader(note.info.id, media)
    try {
      val details = reader.inspect(note, note.pages.first().id)
      assertTrue(details.partial)
      assertTrue(details.textFailed)
      assertEquals(2, details.outline.size)
      assertEquals(listOf(2, 0), details.links.map { it.page.index })
    } finally { reader.dispose() }
    Unit
  }

  @Test fun aPausedEditorCannotReopenAPrivatePdfOnTheNextSearchIteration() = runBlocking {
    val note = save()
    val entered = CompletableDeferred<Unit>()
    val resume = CompletableDeferred<Unit>()
    val reader = NotebookPdfReader(note.info.id, media)
    supply = { entered.complete(Unit); resume.await(); layout("line") }
    val request = async { runCatching { reader.find(note, "line") }.exceptionOrNull() }
    try {
      withTimeout(5_000) { entered.await() }
      reader.pause()
      resume.complete(Unit)
      reader.release()
      assertTrue(request.await() is CancellationException)
      assertTrue(runCatching { reader.inspect(note, note.pages.first().id) }.exceptionOrNull() is CancellationException)
      assertEquals(listOf(2), requests)
      assertEquals(1, opened.size)
      assertTrue(opened.single().closed)
      assertTrue(temps.none { it.exists() })
      reader.resume()
      assertEquals(4, reader.find(note, "line").matches.size)
    } finally { reader.dispose() }
    Unit
  }

  @Test fun startupCleanupRemovesOnlyAbandonedQuadernoPdfCopies() = runBlocking {
    val old = File.createTempFile("qn-pages-", ".pdf", context.cacheDir)
    val other = File(context.cacheDir, "qn-pages-personal.pdf").apply { writeText("keep") }
    try {
      media.cleanAbandonedCopies()
      assertFalse(old.exists())
      assertEquals("keep", other.readText())
    } finally { old.delete(); other.delete() }
    Unit
  }

  @Test fun theIndexedAccentMatchWinsOverALaterLiteralWord() = runBlocking {
    val note = save()
    val reader = NotebookPdfReader(note.info.id, media)
    val pdf = requireNotNull(note.pages.first().pdf)
    val value = "Caffe\u0300 nella lezione. Altro caffe a fine pagina"
    supply = { layout(value) }
    try {
      val position = NotebookSearchIndex(folder.newFolder()).use { index ->
        index.upsert(note, mapOf(pdfCacheKey(pdf.asset.sha256, pdf.index) to value))
        val hit = index.search("caffe").noteHits.single()
        assertEquals(0, hit.matchStart)
        assertEquals(6, hit.matchEnd)
        hit.position
      }
      val match = reader.findOnPage(note, 0, "caffe", expected = requireNotNull(position)).matches.first()
      assertEquals(0f, match.bounds.first().left, .001f)
      assertEquals(listOf(2), requests)
    } finally { reader.dispose() }
  }

  /** Lotto BP · A handout has the title in capitals and the text with joined letters: both are the same word. */
  @Test fun theSameWordIsFoundInEveryWayItIsWrittenOnThePage() = runBlocking {
    val note = save()
    val reader = NotebookPdfReader(note.info.id, media)
    val value = "FISICA 1. La \uFB01sica studia. Universita di Pisa, universit\u00E0 di Roma, fisica"
    supply = { layout(if (it == 2) value else "") }
    try {
      val places = reader.find(note, "fisica").matches.filter { it.page.index == 0 }.map { (it.bounds.first().left * 100).roundToInt() }
      assertEquals(listOf(value.indexOf("FISICA"), value.indexOf('\uFB01'), value.lastIndexOf("fisica")), places)
      val cities = reader.find(note, "universita").matches.filter { it.page.index == 0 }
      assertEquals(2, cities.size)
      assertTrue(cities[1].snippet.contains("Roma"))
      // Written with its accent it finds both too, once each.
      assertEquals(2, reader.find(note, "universit\u00E0").matches.count { it.page.index == 0 })
    } finally { reader.dispose() }
  }

  @Test fun aChangedPdfCannotReuseAnOlderBooksAddressEvenWithIdenticalText() = runBlocking {
    val note = save()
    val reader = NotebookPdfReader(note.info.id, media)
    val source = requireNotNull(note.pages.first().pdf)
    val value = "Spettro e fotone"
    supply = { layout(value) }
    try {
      val position = NotebookSearchIndex(folder.newFolder()).use { index ->
        index.upsert(note, mapOf(pdfCacheKey(source.asset.sha256, source.index) to value))
        index.search("fotone").noteHits.single().position
      }
      val changed = note.copy(pages = note.pages.mapIndexed { i, page ->
        if (i == 0) page.copy(pdf = source.copy(index = 0)) else page
      })
      assertTrue(reader.findOnPage(changed, 0, "fotone", expected = requireNotNull(position)).matches.isEmpty())
      assertTrue(requests.isEmpty())
      supply = { layout("fotone alla posizione sbagliata") }
      assertTrue(reader.findOnPage(note, 0, "fotone", expected = requireNotNull(position)).matches.isEmpty())
    } finally { reader.dispose() }
  }

  @Test fun aReorderedBookKeepsAllSupportingTerms() = runBlocking {
    val note = save()
    val reader = NotebookPdfReader(note.info.id, media)
    val hash = requireNotNull(note.pages.first().pdf).asset.sha256
    var first = "caffe e luce"
    var second = "quarzo"
    supply = { layout(if (it == 2) first else second) }
    try {
      val position = NotebookSearchIndex(folder.newFolder()).use { index ->
        index.upsert(note, mapOf(pdfCacheKey(hash, 2) to first, pdfCacheKey(hash, 0) to second))
        requireNotNull(index.search("quarzo caffe").noteHits.single().position)
      }
      val moved = note.copy(pages = note.pages.reversed(), revision = note.revision + 1)
      val result = reader.findOnPage(moved, 4, "quarzo caffe", expected = position)
      assertEquals(note.pages.first().id, result.matches.single().page.id)
      assertTrue(result.matches.single().bounds.isNotEmpty())
      assertEquals(listOf(2, 0), requests)
      second = "ambra"
      assertTrue(reader.findOnPage(note, 0, "quarzo caffe", expected = position).matches.isEmpty())
    } finally { reader.dispose() }
  }

  @Test fun anIndexedWordWithNoVisibleBoxesDoesNotCountAsAVisit() = runBlocking {
    val note = save()
    val reader = NotebookPdfReader(note.info.id, media)
    val hash = requireNotNull(note.pages.first().pdf).asset.sha256
    val text = "caffe e luce"
    supply = { FluidPageTextLayout(text, FloatArray(4 * text.length)) }
    try {
      val position = NotebookSearchIndex(folder.newFolder()).use { index ->
        index.upsert(note, mapOf(pdfCacheKey(hash, 2) to text))
        requireNotNull(index.search("caffe").noteHits.single().position)
      }
      assertTrue(reader.findOnPage(note, 0, "caffe", expected = position).matches.isEmpty())
    } finally { reader.dispose() }
  }
}
