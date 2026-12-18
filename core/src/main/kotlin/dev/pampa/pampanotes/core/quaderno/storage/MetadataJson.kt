@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package dev.pampa.pampanotes.core.quaderno.storage

import kotlinx.serialization.SerializationStrategy
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.descriptors.StructureKind
import kotlinx.serialization.encoding.AbstractEncoder
import kotlinx.serialization.json.Json

/**
 * Compact PN JSON. The generated serializers still choose the fields, defaults and order.
 * Json.encodeToStream also copies a whole string to a CharArray in 1.6.3. Quote bounded
 * slices with the same Json codec and count their strict UTF-8 bytes before allocating
 * the one contiguous payload required by Plan (including replica deltas).
 */
internal class MetadataJson(
  private val json: Json,
  private val limit: Int,
  private val overflow: () -> Nothing,
) {
  fun <T> size(serializer: SerializationStrategy<T>, value: T): Int {
    val counter = Encoder(null)
    serializer.serialize(counter, value)
    return counter.size
  }

  fun <T> bytes(serializer: SerializationStrategy<T>, value: T): ByteArray {
    val result = ByteArray(size(serializer, value))
    val writer = Encoder(result)
    serializer.serialize(writer, value)
    check(writer.size == result.size)
    return result
  }

  private inner class Encoder(private val output: ByteArray?) : AbstractEncoder() {
    override val serializersModule get() = json.serializersModule
    private val capacity = output?.size ?: limit
    var size = 0
      private set
    private var first = true

    private fun ascii(value: String) {
      if (value.length > capacity - size) overflow()
      if (output != null) for (i in value.indices) output[size + i] = value[i].code.toByte()
      size += value.length
    }

    override fun shouldEncodeElementDefault(descriptor: SerialDescriptor, index: Int) =
      json.configuration.encodeDefaults

    override fun beginStructure(descriptor: SerialDescriptor): Encoder {
      when (descriptor.kind) {
        StructureKind.CLASS -> ascii("{")
        StructureKind.LIST -> ascii("[")
        StructureKind.MAP -> {
          check(descriptor.getElementDescriptor(0).kind == PrimitiveKind.STRING)
          ascii("{")
        }
        else -> error("Unsupported PN metadata structure: $descriptor")
      }
      first = true
      return this
    }

    override fun endStructure(descriptor: SerialDescriptor) {
      ascii(if (descriptor.kind == StructureKind.LIST) "]" else "}")
      // A completed child always occupies an element of its parent, even when empty.
      first = false
    }

    override fun encodeElement(descriptor: SerialDescriptor, index: Int): Boolean {
      if (descriptor.kind == StructureKind.MAP && index % 2 == 1) ascii(":")
      else if (!first) ascii(",")
      first = false
      if (descriptor.kind == StructureKind.CLASS) {
        encodeString(descriptor.getElementName(index))
        ascii(":")
      }
      return true
    }

    override fun encodeNull() = ascii("null")
    override fun encodeBoolean(value: Boolean) = ascii(value.toString())
    override fun encodeInt(value: Int) = ascii(value.toString())
    override fun encodeLong(value: Long) = ascii(value.toString())
    override fun encodeFloat(value: Float) = ascii(json.encodeToString(Float.serializer(), value))
    override fun encodeEnum(enumDescriptor: SerialDescriptor, index: Int) = encodeString(enumDescriptor.getElementName(index))

    override fun encodeString(value: String) {
      ascii("\"")
      var start = 0
      while (start < value.length) {
        var end = start + minOf(8192, value.length - start)
        if (end < value.length && value[end - 1].isHighSurrogate() && value[end].isLowSurrogate()) end--
        var plain = true
        var narrow = true
        for (i in start until end) {
          val c = value[i]
          if (c < ' ' || c == '"' || c == '\\') {
            plain = false
            break
          }
          if (c.code > 127) narrow = false
        }
        if (plain && narrow) {
          val count = end - start
          if (count > capacity - size) overflow()
          if (output != null) for (i in 0 until count) output[size + i] = value[start + i].code.toByte()
          size += count
        } else {
          val bytes = if (plain) {
            value.encodeToByteArray(start, end, throwOnInvalidSequence = true)
          } else {
            // Delegate all escaping to the same JSON codec and omit only the surrounding quotes.
            val quoted = json.encodeToString(String.serializer(), value.substring(start, end))
            quoted.encodeToByteArray(1, quoted.lastIndex, throwOnInvalidSequence = true)
          }
          if (bytes.size > capacity - size) overflow()
          if (output != null) bytes.copyInto(output, size)
          size += bytes.size
        }
        start = end
      }
      ascii("\"")
    }
  }
}
