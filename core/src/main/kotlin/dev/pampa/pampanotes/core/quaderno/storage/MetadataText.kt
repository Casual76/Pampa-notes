@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.NotebookString
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.SequenceInputStream
import java.util.Collections
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.decodeFromStream
import kotlinx.serialization.modules.SerializersModule

/**
 * A very large JSON string can exhaust a small heap even with decodeFromStream. In 1.6.3 the lexer
 * can accumulate escapes across every buffer before returning a chunk. It does so even when skipping
 * a field, for instance while inspecting only the IDs of previous transcripts.
 *
 * The PN on disk never changes. Keep long text in slices of the verified UTF-8 input. The regular
 * JSON decoder reads the structure and chooses which fields to materialise. It receives short-lived
 * references for long page and transcript strings. Each reference is longer than every inline string
 * in those fields, so no literal value can accidentally select another string. No global pool.
 */
internal object MetadataText {
  private const val INLINE = 32 * 1024
  private const val PART = 8192
  private const val QUOTE = 34
  private const val BACKSLASH = 92
  private val prefix = " ".repeat(INLINE + 1)
  private val padding = prefix.encodeToByteArray()

  fun <T> read(json: Json, serializer: DeserializationStrategy<T>, bytes: ByteArray): T {
    val stream = ArrayList<InputStream>()
    val ranges = ArrayList<IntRange>()
    var offset = 0
    var i = 0
    var text = false
    var inAttributes = false
    while (i < bytes.size) {
      val c = bytes[i++].toInt()
      if (c == '}'.code) inAttributes = false
      if (c != QUOTE) continue
      val start = i
      while (i < bytes.size && bytes[i].toInt() != QUOTE) {
        i = if (bytes[i].toInt() == BACKSLASH) escapeEnd(bytes, i) else i + 1
      }
      if (i >= bytes.size) throw SerializationException("Unterminated PN string")
      val end = i++
      if (text && !inAttributes && end - start > INLINE) {
        stream.add(ByteArrayInputStream(bytes, offset, start - offset))
        stream.add(ByteArrayInputStream(padding))
        stream.add(ranges.size.toString().byteInputStream())
        ranges.add(start until end)
        offset = end
      }
      text = false
      // Only a key can be followed by a colon. Include escaped spellings of the keys.
      if (end - start > 60) continue
      var next = skipSpace(bytes, i)
      if (bytes.getOrNull(next)?.toInt() != ':'.code) continue
      next = skipSpace(bytes, next + 1)
      if (next >= bytes.size) continue
      val value = bytes[next].toInt()
      if (value != QUOTE && value != '{'.code) continue
      // Skip the overwhelmingly common non-text keys without allocating a name for each one.
      val length = end - start
      val requiredLength = if (value == '{'.code) 10 else 4
      if (length < requiredLength || length != requiredLength && (value != QUOTE || length != 5) &&
        (start until end).none { bytes[it].toInt() == BACKSLASH }) continue
      val name = json.decodeFromString(String.serializer(), bytes.decodeToString(start - 1, i))
      text = value == QUOTE && (name == "value" || name == "text")
      if (value == '{'.code && name == "attributes") inAttributes = true
    }
    if (ranges.isEmpty()) return json.decodeFromStream(serializer, bytes.inputStream())
    stream.add(ByteArrayInputStream(bytes, offset, bytes.size - offset))
    val codec = Json(json) {
      serializersModule = SerializersModule { contextual(String::class, Values(bytes, ranges, json)) }
    }
    return SequenceInputStream(Collections.enumeration(stream)).use { codec.decodeFromStream(serializer, it) }
  }

  private fun skipSpace(bytes: ByteArray, offset: Int): Int {
    var p = offset
    while (p < bytes.size && when (bytes[p].toInt()) { 9, 10, 13, 32 -> true; else -> false }) p++
    return p
  }

  private fun escapeEnd(bytes: ByteArray, p: Int): Int {
    if (p + 1 < bytes.size) {
      when (bytes[p + 1].toInt().toChar()) {
        '"', '\\', '/', 'b', 'f', 'n', 'r', 't' -> return p + 2
        'u' -> if (p + 6 <= bytes.size && (p + 2 until p + 6).all {
            bytes[it].toInt().toChar() in "0123456789abcdefABCDEF"
          }) return p + 6
      }
    }
    throw SerializationException("Incomplete PN escape")
  }

  private class Values(
    private val bytes: ByteArray, private val ranges: List<IntRange>, private val json: Json,
  ) : KSerializer<String> by String.serializer(), NotebookString.Values {
    override fun resolve(value: String): String {
      val ref = value
      if (ref.length <= INLINE) return ref
      if (!ref.startsWith(prefix)) throw SerializationException("Invalid PN text reference")
      val index = ref.substring(prefix.length).toIntOrNull() ?: throw SerializationException("Invalid PN text index")
      val span = ranges.getOrNull(index) ?: throw SerializationException("Missing PN text")
      val pieces = ArrayList<String>()
      var start = span.first
      var i = start
      while (i <= span.last) {
        // The entire input has already passed strict UTF-8 validation. Never split an escape or code point.
        i = if (bytes[i].toInt() == BACKSLASH) escapeEnd(bytes, i) else i + 1
        if (i > span.last || i - start >= PART && bytes[i].toInt() and 0xc0 != 0x80) {
          val raw = bytes.decodeToString(start, i)
          pieces.add(if ('\\' in raw) json.decodeFromString(String.serializer(), "\"" + raw + "\"") else raw)
          start = i
        }
      }
      return java.lang.String.join("", pieces)
    }
  }
}
