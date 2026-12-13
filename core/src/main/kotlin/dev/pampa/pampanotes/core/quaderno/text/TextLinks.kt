package dev.pampa.pampanotes.core.quaderno.text

import java.net.URI
import java.util.Locale

/** N6 · Intervallo UTF-16 di un collegamento sicuro rilevato nel testo digitato. */
data class TextLink(
  val start: Int,
  val end: Int,
  val url: String,
)

/**
 * N6 · Rilevatore puro e deterministico di URL esterni sicuri (`https://`, `http://`, `mailto:`).
 * Rifiuta sempre schemi locali o pericolosi (`file:`, `content:`, `javascript:`, `intent:`, `data:`) e rifila la
 * punteggiatura finale bilanciando le parentesi.
 */
object TextLinks {
  const val MAX_URL_LENGTH = 2_048
  const val MAX_LINKS_PER_PAGE = 500

  private val CANDIDATE = Regex(
    """(?i)(?:\bhttps?://[^\s<>"{}|\\^`\[\]]+|\bmailto:[A-Z0-9._%+\-]+@[A-Z0-9.\-]+\.[A-Z]{2,63})""",
  )

  private val ALLOWED_SCHEMES = setOf("http", "https", "mailto")

  fun find(text: String, limit: Int = MAX_LINKS_PER_PAGE): List<TextLink> {
    if (text.length < 7 || limit <= 0) return emptyList()
    if (!text.contains("://") && !text.contains("mailto:", ignoreCase = true)) return emptyList()
    val out = ArrayList<TextLink>()
    for (match in CANDIDATE.findAll(text)) {
      if (out.size >= limit) break
      val start = match.range.first
      var end = match.range.last + 1
      end = trimTrailingPunctuation(text, start, end)
      if (end <= start) continue
      val raw = text.substring(start, end)
      val safe = normalizeSafeUrl(raw) ?: continue
      out += TextLink(start, end, safe)
    }
    return out
  }

  /** Restituisce l'URL normalizzato se ha uno schema esterno consentito e sintassi valida, altrimenti `null`. */
  fun normalizeSafeUrl(raw: String): String? {
    val trimmed = raw.trim()
    if (trimmed.isEmpty() || trimmed.length > MAX_URL_LENGTH) return null
    var i = 0
    while (i < trimmed.length) {
      val c = trimmed[i]
      if (c.isISOControl() || c.isWhitespace() || c == '\uFFFE' || c == '\uFFFF' ||
        Character.getType(c) == Character.FORMAT.toInt()
      ) return null
      if (c.isHighSurrogate()) {
        if (i + 1 >= trimmed.length || !trimmed[i + 1].isLowSurrogate()) return null
        i += 2
        continue
      }
      if (c.isLowSurrogate()) return null
      i++
    }
    val colon = trimmed.indexOf(':')
    if (colon <= 0) return null
    val scheme = trimmed.substring(0, colon).lowercase(Locale.ROOT)
    if (scheme !in ALLOWED_SCHEMES) return null
    val normalized = scheme + trimmed.substring(colon)
    val uri = try {
      URI(normalized)
    } catch (_: Exception) {
      return null
    }
    if (uri.scheme?.lowercase(Locale.ROOT) != scheme) return null
    return when (scheme) {
      "http", "https" -> {
        if (uri.userInfo != null) return null
        val host = uri.host
        if (host.isNullOrBlank()) return null
        if (!host.equals("localhost", ignoreCase = true) && !isValidDomainHost(host)) return null
        normalized
      }
      "mailto" -> {
        val addr = uri.schemeSpecificPart ?: return null
        if ('?' in addr || '#' in addr || '/' in addr) return null
        val at = addr.indexOf('@')
        if (at <= 0 || at >= addr.lastIndex || addr.indexOf('@', at + 1) >= 0) return null
        val domain = addr.substring(at + 1)
        if (!isValidDomainHost(domain)) return null
        normalized
      }
      else -> null
    }
  }

  private fun isValidDomainHost(host: String): Boolean {
    if (host.startsWith('.') || host.endsWith('.') || ".." in host || '.' !in host) return false
    val labels = host.split('.')
    if (labels.size < 2) return false
    return labels.all { label ->
      label.isNotEmpty() && !label.startsWith('-') && !label.endsWith('-')
    }
  }

  private fun trimTrailingPunctuation(text: String, start: Int, initialEnd: Int): Int {
    var end = initialEnd
    while (end > start) {
      val ch = text[end - 1]
      when (ch) {
        '.', ',', ';', ':', '!', '?', '\'', '"', '»', '”', '’' -> end--
        ')' -> {
          val open = count(text, start, end - 1, '(')
          val close = count(text, start, end - 1, ')')
          if (close >= open) end-- else break
        }
        ']' -> {
          val open = count(text, start, end - 1, '[')
          val close = count(text, start, end - 1, ']')
          if (close >= open) end-- else break
        }
        else -> break
      }
    }
    return end
  }

  private fun count(text: String, start: Int, end: Int, target: Char): Int {
    var n = 0
    for (i in start until end) if (text[i] == target) n++
    return n
  }
}
