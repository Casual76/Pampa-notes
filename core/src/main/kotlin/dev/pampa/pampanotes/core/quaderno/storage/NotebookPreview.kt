@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive.PageRecord
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive.VisibleBody
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.SetSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.CompositeDecoder
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.decodeStructure

/**
 * The body is a single checksummed JSON blob. It must still be read and scanned in full,
 * including inline voice text in older files. Only the first sheet needs the page codec.
 * Let the JSON decoder handle escaping, nesting and skipped fields throughout.
 */
internal class NotebookPreview(private val checkCancelled: () -> Unit) : DeserializationStrategy<VisibleBody> {
  override val descriptor = VisibleBody.serializer().descriptor

  override fun deserialize(decoder: Decoder): VisibleBody = decoder.decodeStructure(descriptor) {
    var paginated: Boolean? = null
    var sheets: Sheets? = null
    var missing: Set<String>? = null
    while (true) {
      checkCancelled()
      val index = decodeElementIndex(descriptor)
      if (index == CompositeDecoder.DECODE_DONE) break
      when (descriptor.getElementName(index)) {
        "paginated" -> {
          require(paginated == null)
          paginated = decodeBooleanElement(descriptor, index)
        }
        "pages" -> {
          require(sheets == null)
          sheets = decodeSerializableElement(descriptor, index, FirstSheet(checkCancelled))
        }
        "missingMedia" -> {
          require(missing == null)
          missing = decodeSerializableElement(descriptor, index, SetSerializer(String.serializer()))
        }
        else -> throw IllegalArgumentException("Unexpected sheet field")
      }
    }
    require(paginated != null && sheets != null && (paginated || sheets.count == 1))
    VisibleBody(paginated, listOf(sheets.first), missing.orEmpty())
  }

  private class Sheets(val first: PageRecord, val count: Int)
  @Serializable private class OtherPage(val id: String)

  // Generated serializers can overwrite an earlier field. Check the decoder's resolved
  // indices so an escaped key cannot give a page two identities or two ink lists.
  private class UniqueFields<T>(private val codec: DeserializationStrategy<T>) : DeserializationStrategy<T> by codec {
    override fun deserialize(decoder: Decoder): T = codec.deserialize(object : Decoder by decoder {
      override fun beginStructure(descriptor: SerialDescriptor): CompositeDecoder {
        val fields = decoder.beginStructure(descriptor)
        val seen = BooleanArray(descriptor.elementsCount)
        return object : CompositeDecoder by fields {
          override fun decodeElementIndex(descriptor: SerialDescriptor): Int {
            val index = fields.decodeElementIndex(descriptor)
            if (index != CompositeDecoder.DECODE_DONE) {
              require(index in seen.indices && !seen[index])
              seen[index] = true
            }
            return index
          }
        }
      }
    })
  }

  private class FirstSheet(val checkCancelled: () -> Unit) : DeserializationStrategy<Sheets> {
    override val descriptor = ListSerializer(PageRecord.serializer()).descriptor
    private val page = UniqueFields(PageRecord.serializer())
    private val other = UniqueFields(OtherPage.serializer())

    override fun deserialize(decoder: Decoder): Sheets = decoder.decodeStructure(descriptor) {
      val ids = hashSetOf<String>()
      var first: PageRecord? = null
      while (true) {
        checkCancelled()
        val index = decodeElementIndex(descriptor)
        if (index == CompositeDecoder.DECODE_DONE) break
        require(index == ids.size && index < NotebookDocument.MAX_PAGES)
        val id = if (index == 0) {
          first = decodeSerializableElement(descriptor, index, page)
          first.id
        } else {
          decodeSerializableElement(descriptor, index, other).id
        }
        require(NotebookDocument.validId(id) && ids.add(id))
      }
      Sheets(requireNotNull(first), ids.size)
    }
  }
}
