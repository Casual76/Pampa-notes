package dev.pampa.pampanotes.quaderno.media

import android.graphics.Bitmap
import androidx.compose.ui.geometry.Rect
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidPageLink
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidPageLinks
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidPageOutline
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidPageOutlineItem
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidPageText
import dev.antigravity.fluidengine.ui.fluid.viewer.FluidPageTextLayout
import dev.pampa.pampanotes.core.quaderno.editing.notTouching
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.PdfBackground
import dev.pampa.pampanotes.core.quaderno.model.pdfTurns
import dev.pampa.pampanotes.core.quaderno.text.TextLinks
import dev.pampa.pampanotes.quaderno.editor.turned
import dev.pampa.pampanotes.core.quaderno.search.SearchText
import dev.pampa.pampanotes.core.quaderno.search.SearchPosition
import dev.pampa.pampanotes.core.quaderno.text.PrintedText
import dev.pampa.pampanotes.quaderno.editor.PrintedWords
import android.icu.text.BreakIterator
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** An address in the notebook, not the ordinal of a page in the original PDF. */
internal data class PdfNotePage(val noteId: String, val id: String, val index: Int, val source: PdfBackground) {
  fun matches(note: NotebookDocument): Boolean {
    val current = note.pages.getOrNull(index) ?: return false
    return note.info.id == noteId && note.info.trashedAt == null && current.id == id &&
      current.pdf == source && source.asset.sha256 !in note.missingMedia
  }
}

internal data class PdfMatch(val page: PdfNotePage, val snippet: String, val bounds: List<Rect>)

internal data class PdfMatches(
  val matches: List<PdfMatch>,
  val truncated: Boolean = false,
  val unavailable: Int = 0,
  val hasText: Boolean = false,
)

internal data class PdfFindProgress(
  val scanned: Int,
  val total: Int,
  val result: PdfMatches,
  val finished: Boolean,
)

internal data class PdfTarget(val page: PdfNotePage, val top: Float? = null, val title: String = "")

/** Somewhere on a page which leads elsewhere: [area] is in fractions of the page, as it is seen. */
internal class PrintedLink(val area: Rect, val target: PdfTarget?, val address: String?)

internal data class PdfTextPage(
  val page: PdfNotePage,
  val text: String,
  val outline: List<PdfTarget>,
  val links: List<PdfTarget>,
  val partial: Boolean,
  /** Where the page leads to outside of the note. */
  val addresses: List<String> = emptyList(),
  val textFailed: Boolean = false,
)

/** One open PDF per editor. Background, text and navigation share the same verified bytes.
 * Serialize at page granularity so that cancelling a search never leaves loads waiting for the whole book. */
internal class NotebookPdfReader(private val id: String, private val media: NotebookMedia) {
  private val gate = Mutex()
  private var session: PdfPages? = null
  @Volatile private var closed = false
  @Volatile private var generation: Any? = Any()

  fun pause() { generation = null }
  fun resume() { if (!closed && generation == null) generation = Any() }

  private fun current(): Any {
    check(!closed)
    return generation ?: throw CancellationException("Inactive editor")
  }

  private fun checkCurrent(ticket: Any) {
    if (ticket !== generation || closed) throw CancellationException("Editor changed")
  }

  private suspend fun <T> reading(block: suspend (Any) -> T): T {
    val ticket = current()
    return withContext(Dispatchers.IO) {
      checkCurrent(ticket)
      block(ticket).also { checkCurrent(ticket) }
    }
  }

  private suspend fun <T> read(ticket: Any, block: suspend (PdfPages) -> T): T = gate.withLock {
    checkCurrent(ticket)
    val pages = session ?: media.pdfPages().also { session = it }
    block(pages)
  }

  suspend fun release() = withContext(NonCancellable + Dispatchers.IO) {
    gate.withLock {
      val old = session
      session = null
      old?.close()
    }
  }

  suspend fun dispose() {
    closed = true
    pause()
    release()
  }

  suspend fun bitmap(page: PdfBackground, edge: Int): Bitmap {
    var rendered: Bitmap? = null
    return try {
      reading { ticket ->
        read(ticket) { pages ->
          pages.render(id, page.asset, page.index, edge) {}.also { rendered = it }
        }
      }.also { rendered = null }
    } catch (failure: Throwable) {
      rendered?.recycle()
      throw failure
    }
  }

  private fun references(note: NotebookDocument): List<PdfNotePage> {
    check(!closed)
    require(note.info.id == id && note.info.trashedAt == null)
    return note.pages.mapIndexedNotNull { index, p -> p.pdf?.let { PdfNotePage(id, p.id, index, it) } }
  }

  /** A multi-word match can depend on other pages. Read each distinct contributor once. */
  suspend fun verifySupportingPages(note: NotebookDocument, expected: SearchPosition): Boolean {
    if (!expected.hasOtherPdfTerms) return true
    return try {
      reading { ticket -> verifySupportingPages(note, expected, ticket, 0) }
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      false
    }
  }

  private suspend fun verifySupportingPages(
    note: NotebookDocument, expected: SearchPosition, ticket: Any, alreadyCopied: Long,
  ): Boolean {
    if (note.info.id != id) return false
    var copied = alreadyCopied
    var characters = 0L
    return expected.verifyOtherPdfTerms(note) { source ->
      currentCoroutineContext().ensureActive()
      read(ticket) { pages ->
        pages.read(id, source.asset, source.index, onRead = { bytes ->
          copied += bytes
          if (copied > COPY_LIMIT) throw PdfScanLimit()
        }) { pdf ->
          checkCurrent(ticket)
          val text = (pdf as FluidPageText).pageText(source.index).text
          checkCurrent(ticket)
          characters += text.length
          if (characters > MAX_SEARCH_CHARS) throw PdfScanLimit()
          text
        }
      }
    }
  }

  /** M9 · Percorso rapido su una sola pagina PDF (usato dal salto dalla ricerca globale N5 senza scansionare tutto il libro). */
  suspend fun findOnPage(
    note: NotebookDocument,
    pageIndex: Int,
    query: String,
    limit: Int = MAX_RESULTS,
    expected: SearchPosition? = null,
  ): PdfMatches = reading { ticket ->
    require(limit in 1..MAX_RESULTS && query.length <= MAX_TERM)
    val page = references(note).firstOrNull { it.index == pageIndex } ?: return@reading PdfMatches(emptyList())
    val term = query.trim().replace(WHITESPACE, " ")
    if (term.isEmpty() || !page.matches(note)) return@reading PdfMatches(emptyList())
    if (expected != null && !expected.addressesPdf(note, page.id)) return@reading PdfMatches(emptyList())
    val source = page.source
    var copied = 0L
    val layout = try {
      read(ticket) { pagesReader ->
        pagesReader.read(id, source.asset, source.index, onRead = { bytes ->
          copied += bytes
          if (copied > COPY_LIMIT) throw PdfScanLimit()
        }) { pdf ->
          checkCurrent(ticket)
          (pdf as FluidPageText).pageText(source.index).also { checkCurrent(ticket) }
        }
      }
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: PdfScanLimit) {
      return@reading PdfMatches(emptyList(), truncated = true)
    } catch (_: Exception) {
      return@reading PdfMatches(emptyList(), unavailable = 1)
    }
    val hasText = !layout.isBlank
    if (expected != null) {
      if (!expected.appliesTo(note, layout.text)) return@reading PdfMatches(emptyList(), hasText = hasText)
      val bounds = layout.boxes(expected.start until expected.end)
      if (bounds.isEmpty()) return@reading PdfMatches(emptyList(), hasText = hasText)
      if (expected.hasOtherPdfTerms) {
        val valid = try {
          verifySupportingPages(note, expected, ticket, copied)
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (_: PdfScanLimit) {
          return@reading PdfMatches(emptyList(), truncated = true, hasText = hasText)
        } catch (_: Exception) {
          return@reading PdfMatches(emptyList(), unavailable = 1, hasText = hasText)
        }
        if (!valid) return@reading PdfMatches(emptyList(), hasText = hasText)
      }
      val snippet = SearchText.buildSnippet(layout.text, expected.start, expected.end).text
      val match = PdfMatch(page, snippet, bounds)
      return@reading PdfMatches(listOf(match), hasText = hasText)
    }
    val matches = layout.findOnPage(page, term, limit)
    PdfMatches(matches, truncated = matches.size >= limit, unavailable = 0, hasText = hasText)
  }

  suspend fun find(
    note: NotebookDocument,
    query: String,
    limit: Int = MAX_RESULTS,
    onProgress: (PdfFindProgress) -> Unit = {},
  ): PdfMatches =
    reading { ticket ->
      require(limit in 1..MAX_RESULTS && query.length <= MAX_TERM)
      val pages = references(note)
      val term = query.trim().replace(WHITESPACE, " ")
      if (term.isEmpty()) return@reading PdfMatches(emptyList())
      val hits = mutableListOf<PdfMatch>()
      val seen = mutableMapOf<PdfBackground, List<PdfMatch>>()
      val failed = mutableSetOf<PdfBackground>()
      var unavailable = 0
      var hasText = false
      var characters = 0L
      var copied = 0L
      var published: List<PdfMatch> = emptyList()
      var publishedSize = 0
      fun result(truncated: Boolean): PdfMatches {
        if (hits.size != publishedSize) {
          published = hits.toList()
          publishedSize = hits.size
        }
        return PdfMatches(published, truncated, unavailable, hasText)
      }
      fun finish(scanned: Int, truncated: Boolean): PdfMatches =
        result(truncated).also { onProgress(PdfFindProgress(scanned, pages.size, it, finished = true)) }
      if (pages.isNotEmpty()) {
        onProgress(PdfFindProgress(0, pages.size, result(false), finished = false))
      }
      for ((index, page) in pages.withIndex()) {
        currentCoroutineContext().ensureActive()
        checkCurrent(ticket)
        val source = page.source
        if (!page.matches(note) || source in failed) {
          unavailable++
          if (index + 1 < pages.size) {
            onProgress(PdfFindProgress(index + 1, pages.size, result(false), finished = false))
          }
          continue
        }
        val occurrences = seen[source] ?: try {
          val layout = read(ticket) { pagesReader ->
            pagesReader.read(id, source.asset, source.index, onRead = { bytes ->
              copied += bytes
              if (copied > COPY_LIMIT) throw PdfScanLimit()
            }) { pdf ->
              checkCurrent(ticket)
              (pdf as FluidPageText).pageText(source.index).also { checkCurrent(ticket) }
            }
          }
          characters += layout.text.length
          if (characters > MAX_SEARCH_CHARS) return@reading finish(index + 1, true)
          if (!layout.isBlank) hasText = true
          layout.findOnPage(page, term, limit - hits.size + 1).also { seen[source] = it }
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (_: PdfScanLimit) {
          return@reading finish(index + 1, true)
        } catch (_: Exception) {
          failed.add(source)
          unavailable++
          if (index + 1 < pages.size) {
            onProgress(PdfFindProgress(index + 1, pages.size, result(false), finished = false))
          }
          continue
        }
        for (match in occurrences) {
          if (hits.size == limit) return@reading finish(index + 1, true)
          hits.add(if (match.page === page) match else match.copy(page = page))
        }
        if (index + 1 < pages.size) {
          onProgress(PdfFindProgress(index + 1, pages.size, result(false), finished = false))
        }
      }
      finish(pages.size, false)
    }

  /** The last pages whose words were asked for: a second choice on the same page is immediate. */
  private val lately = ArrayDeque<PrintedWords>()

  /** The words printed on a page and where they are. Null when the page has none to choose, as in a scan. */
  suspend fun words(note: NotebookDocument, pageId: String): PrintedWords? = reading { ticket ->
    val page = references(note).firstOrNull { it.id == pageId } ?: return@reading null
    if (!page.matches(note)) return@reading null
    val source = page.source
    val paper = note.pages[page.index]
    fun kept() = synchronized(lately) { lately.firstOrNull { it.source == source && it.turns == paper.pdfTurns && it.aspect == paper.width / paper.height } }
    // Who asks twice in a row waits for the first answer.
    val words = kept() ?: read(ticket) { reader ->
      kept() ?: reader.read(id, source.asset, source.index) { pdf ->
        checkCurrent(ticket)
        PrintedWords(source, (pdf as? FluidPageText)?.pageText(source.index) ?: FluidPageTextLayout.Empty, paper.width / paper.height, paper.pdfTurns)
      }.also {
        synchronized(lately) {
          lately.addFirst(it)
          while (lately.size > 3) lately.removeLast()
        }
      }
    }
    words.takeIf { it.everything != null }
  }

  /** The page of the note which shows the page of the same PDF at an index, for who comes from [page]. */
  private fun targets(pages: List<PdfNotePage>, page: PdfNotePage): (Int?) -> PdfNotePage? {
    val visible = pages.filter { it.source.asset == page.source.asset }.groupBy { it.source.index }
    // A duplicated source page links to itself. For all other duplicates prefer the first retained copy.
    return { index -> if (index == page.source.index) page else visible[index]?.firstOrNull() }
  }

  private val lateLinks = ArrayDeque<Pair<PdfBackground, List<FluidPageLink>>>()

  /** Where the page leads to. What leads to a page which has been taken out of the note is not there, nor an address which is not one of the web. */
  suspend fun links(note: NotebookDocument, pageId: String): List<PrintedLink> = reading { ticket ->
    val pages = references(note)
    val page = pages.firstOrNull { it.id == pageId }?.takeIf { it.matches(note) } ?: return@reading emptyList()
    val source = page.source
    val found = synchronized(lateLinks) { lateLinks.firstOrNull { it.first == source }?.second } ?: read(ticket) { reader ->
      reader.read(id, source.asset, source.index) { pdf ->
        checkCurrent(ticket)
        (pdf as? FluidPageLinks)?.links(source.index).orEmpty().take(MAX_RESULTS)
      }.also {
        synchronized(lateLinks) {
          lateLinks.addFirst(source to it)
          while (lateLinks.size > 3) lateLinks.removeLast()
        }
      }
    }
    val target = targets(pages, page)
    val turns = note.pages[page.index].pdfTurns
    found.mapNotNull { link ->
      val address = link.uri?.let(TextLinks::normalizeSafeUrl)
      val to = if (link.uri == null) link.page?.let(target)?.let { PdfTarget(it, link.top?.takeIf(Float::isFinite)?.coerceIn(0f, 1f)) } else null
      if (address == null && to == null) null else PrintedLink(link.bounds.turned(turns), to, address)
    }
  }

  suspend fun inspect(note: NotebookDocument, pageId: String): PdfTextPage = reading { ticket ->
    val pages = references(note)
    val page = pages.single { it.id == pageId }
    require(page.matches(note))
    val source = page.source
    val target = targets(pages, page)
    read(ticket) { reader ->
      reader.read(id, source.asset, source.index) { pdf ->
        checkCurrent(ticket)
        val layout = try {
          (pdf as? FluidPageText)?.pageText(source.index)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { null }
        checkCurrent(ticket)
        var partial = false
        val outline = mutableListOf<PdfTarget>()
        fun addOutline(items: List<FluidPageOutlineItem>, depth: Int) {
          if (depth >= 32 && items.isNotEmpty()) { partial = true; return }
          for (item in items) {
            if (outline.size == MAX_RESULTS) { partial = true; return }
            val destination = target(item.page)
            if (destination != null && item.title.isNotBlank()) {
              outline.add(PdfTarget(destination, title = item.title.pdfPrefix(512)))
            }
            addOutline(item.children, depth + 1)
          }
        }
        try {
          if (pdf is FluidPageOutline) addOutline(pdf.outline(), 0)
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { partial = true }
        checkCurrent(ticket)
        val links = linkedSetOf<PdfTarget>()
        val addresses = linkedSetOf<String>()
        try {
          if (pdf is FluidPageLinks) for (link in pdf.links(source.index)) {
            if (links.size + addresses.size >= MAX_RESULTS) { partial = true; break }
            link.uri?.let(TextLinks::normalizeSafeUrl)?.let(addresses::add)
            val destination = target(link.page) ?: continue
            if (link.uri != null) continue
            links.add(PdfTarget(destination, link.top?.takeIf(Float::isFinite)?.coerceIn(0f, 1f)))
          }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { partial = true }
        checkCurrent(ticket)
        PdfTextPage(page, layout?.textOf(layout.text.indices).orEmpty(), outline, links.toList(),
          partial = partial || layout == null, addresses = addresses.toList(), textFailed = layout == null)
      }
    }
  }

  private class PdfScanLimit : Exception()

  private companion object {
    const val MAX_RESULTS = 500
    const val MAX_TERM = 512
    const val MAX_SEARCH_CHARS = 12_000_000L
    const val COPY_LIMIT = 1024L * 1024 * 1024
    val WHITESPACE = Regex("[\\s\\p{Z}]+")
  }
}

private fun FluidPageTextLayout.boxes(range: IntRange): List<Rect> = rects(range).asSequence()
  .filter { it.left.isFinite() && it.top.isFinite() && it.right.isFinite() && it.bottom.isFinite() }
  .map { it.intersect(Rect(0f, 0f, 1f, 1f)) }
  .filter { it.width > 0f && it.height > 0f }
  .take(64).toList()

/** Ignore visual line wraps when matching a phrase, retaining original character boxes. */
private suspend fun FluidPageTextLayout.findOnPage(
  page: PdfNotePage, term: String, limit: Int,
): List<PdfMatch> {
  if (isBlank) return emptyList()
  val positions = IntArray(text.length + 1)
  val task = currentCoroutineContext()
  var after = 0
  val flat = buildString(text.length) {
    text.forEachIndexed { index, c ->
      if (index % 2048 == 0) task.ensureActive()
      // A word divided at the end of a line is looked for whole.
      if (index >= after) after = PrintedText.secondHalf(text, index)
      if (index < after || PrintedText.isSign(c) || c.isWhitespace() && lastOrNull() == ' ') return@forEachIndexed
      positions[length] = index
      append(if (c.isWhitespace()) ' ' else c)
    }
    positions[length] = text.length
  }
  // As it is written, and without accents or joined letters: one page can have the same word in both ways.
  val ranges = mutableListOf<IntRange>()
  var start = 0
  val boundaries by lazy { BreakIterator.getCharacterInstance(Locale.ROOT).also { it.setText(flat) } }
  while (start < flat.length && ranges.size < limit) {
    task.ensureActive()
    val from = flat.indexOf(term, start, ignoreCase = true)
    if (from < 0) break
    val to = from + term.length
    if (!boundaries.isBoundary(from) || !boundaries.isBoundary(to)) {
      start = from + 1
      continue
    }
    ranges += from until to
    start = to
  }
  // M9 · Senza accenti e con le legature dei PDF scomposte (es. «gravita» -> «gravità», «fisica» -> «ﬁsica»).
  val normTerm = SearchText.normalizeQuery(term)
  if (normTerm.length >= 2) {
    val apart = ranges.toList().notTouching()
    val normalized = SearchText.normalizeWithMap(flat)
    val normVal = normalized.value
    var normCursor = 0
    var count = 0
    var reached = 0
    while (normCursor < normVal.length && count < limit) {
      task.ensureActive()
      val hit = normVal.indexOf(normTerm, normCursor)
      if (hit < 0) break
      val from = normalized.starts[hit]
      val to = normalized.ends[hit + normTerm.length - 1]
      // Two matches side by side in the plain letters can share a joined one of the page.
      if (from in reached until to && to <= flat.length && boundaries.isBoundary(from) && boundaries.isBoundary(to) &&
        apart(from until to)) {
        ranges += from until to
        reached = to
        count++
        normCursor = hit + normTerm.length
      } else normCursor = hit + 1
    }
  }
  val found = mutableListOf<PdfMatch>()
  for (range in ranges.sortedBy { it.first }) {
    if (found.size == limit) break
    task.ensureActive()
    val end = range.last + 1
    val left = (range.first - 32).coerceAtLeast(0)
    val right = minOf(end + 48, flat.length)
    val snippet = flat.substring(
      if (boundaries.isBoundary(left)) left else boundaries.following(left),
      if (boundaries.isBoundary(right)) right else boundaries.preceding(right),
    ).trim()
    found.add(PdfMatch(page, snippet, boxes(positions[range.first]..positions[end - 1])))
  }
  return found
}

private fun String.pdfPrefix(limit: Int): String {
  if (length <= limit) return this
  val chars = BreakIterator.getCharacterInstance(Locale.ROOT).also { it.setText(this) }
  return substring(0, if (chars.isBoundary(limit)) limit else chars.preceding(limit))
}
