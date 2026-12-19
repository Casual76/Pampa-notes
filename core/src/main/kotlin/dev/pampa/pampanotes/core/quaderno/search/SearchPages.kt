package dev.pampa.pampanotes.core.quaderno.search

import java.io.IOException
import java.util.AbstractMap.SimpleImmutableEntry

/** A [Map] for the extractor, with the same per-page bound in memory and on disk.
 * The index serializes all access. Iteration and persistence decode at most one page per step. */
internal class SearchPages(
  private val spool: SearchSpool,
  private val limit: Long,
) : AbstractMap<String, String>() {
  private class Source(val text: String?, val record: SearchSpool.Record?, val filter: PdfPageFilter?) {
    val cost get() = if (text == null) 0L else text.length * 2L + 48L
  }

  private val pages = HashMap<String, Source>()
  var residentBytes = 0L
    private set

  override val size get() = pages.size
  override val keys get() = pages.keys
  override fun containsKey(key: String) = key in pages
  override val entries: Set<Map.Entry<String, String>> = object : AbstractSet<Map.Entry<String, String>>() {
    override val size get() = pages.size
    override fun iterator(): Iterator<Map.Entry<String, String>> =
      keys.asSequence().map { key -> SimpleImmutableEntry(key, getValue(key)) }.iterator()
  }

  override fun get(key: String): String? {
    val page = pages[key] ?: return null
    return page.text ?: try {
      spool.read(requireNotNull(page.record)) { input ->
        val length = input.readInt()
        if (length !in 0..MAX_PAGE_BYTES) throw IOException("Invalid PDF search page")
        val payload = ByteArray(length)
        input.readFully(payload)
        payload.toString(Charsets.UTF_8)
      }
    } catch (_: IOException) {
      pages.remove(key)?.let(::retire)
      null
    }
  }

  fun candidate(key: String, query: PdfPageFilter.Query, found: Set<String> = emptySet()): Boolean =
    pages[key]?.filter?.let { query.accepts(it, found) } == true

  fun put(key: String, text: String): Boolean {
    val old = pages[key]
    val filter = if (text.isBlank()) null else SearchText.pdfFilter(text)
    val direct = Source(text, null, filter)
    val next = if (residentBytes + direct.cost - (old?.cost ?: 0L) <= limit) direct
    else try {
      Source(null, spool.write { out ->
        val bytes = text.toByteArray(Charsets.UTF_8)
        require(bytes.size <= MAX_PAGE_BYTES)
        out.writeInt(bytes.size)
        out.write(bytes)
      }, filter)
    } catch (_: IOException) {
      pages.remove(key)?.let(::retire)
      return false
    }
    pages[key] = next
    residentBytes += next.cost
    old?.let(::retire)
    return true
  }

  private fun retire(page: Source) {
    residentBytes -= page.cost
    page.record?.let(spool::release)
  }

  fun prune(active: Set<String>) {
    val iter = pages.entries.iterator()
    while (iter.hasNext()) {
      val current = iter.next()
      if (current.key !in active) {
        retire(current.value)
        iter.remove()
      }
    }
  }

  fun clear() {
    pages.values.forEach(::retire)
    pages.clear()
  }

  private companion object {
    const val MAX_PAGE_BYTES = 3 * 65_536
  }
}
