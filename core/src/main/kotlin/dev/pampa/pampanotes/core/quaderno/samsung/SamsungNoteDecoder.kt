package dev.pampa.pampanotes.core.quaderno.samsung

/** Le due strutture di testo sono distinte anche se il titolo o il corpo sono vuoti. */
internal class SamsungNoteDecoder(
  private val limits: SdocxLimits,
  private val media: Map<Int, SamsungMedia>,
  private val checkCancelled: () -> Unit,
) {
  private var recordsLeft = limits.maxTextRecords

  fun decode(source: Binary): SamsungNote {
    val split = source.count()
    expect(split >= 60)
    val header = source.block(split - 4)
    supported(header.byte() == 4)
    header.skip(4)
    supported(header.byte() == 4)
    val fields = header.int()
    val noteVersion = version(header.int())
    // Nei profili 4000/5500 il primo blocco di testo inizia a +60 nel membro.
    header.skip(42)
    val title = header.block()
    val body = header.block()
    header.skip(8)
    header.end()

    // Campi opzionali del blocco successivo. Il registro è locale a questa nota.
    source.skip(16)
    val strings = mutableMapOf<Int, String>()
    if (fields and 0x400 != 0) {
      val registry = source.block()
      repeat(allowed(registry.short())) {
        tick(it)
        val id = registry.int()
        expect(strings.put(id, registry.string()) == null)
      }
      registry.end()
    }
    source.skip(4)
    val voices = if (fields and 0x2000 != 0) {
      List(allowed(source.count())) {
        tick(it)
        val voice = source.block()
        val mediaId = voice.int()
        val name = voice.string()
        val duration = voice.string()
        // Solo la disposizione osservata. L'orologio è ancora da confrontare con Samsung.
        val known = voice.remaining == 44
        val start = if (known) { voice.skip(16); voice.long() } else null
        val end = if (known) { voice.skip(4); voice.long() } else null
        SamsungVoice(mediaId, name, duration, start, end)
      }
    } else emptyList()

    val objects = SamsungObjectDecoder(strings, media, limits.maxSamplesInText, checkCancelled)
    return SamsungNote(noteVersion, text(title, objects), text(body, objects), strings, voices)
  }

  private fun allowed(count: Int): Int {
    budget(count in 0..recordsLeft)
    recordsLeft -= count
    return count
  }

  private fun tick(index: Int) { if (index % 256 == 0) checkCancelled() }

  private fun text(record: Binary, objects: SamsungObjectDecoder): SamsungText {
    record.frame(0)
    record.frame(6)
    val shape = record.frame(7)
    record.frame(2)
    record.end()
    supported(shape.has(0))
    val data = shape.flex.block()
    val value = data.string(data.count())
    val styles = ranges(data, value.length, paragraph = false)
    val paragraphs = ranges(data, value.length, paragraph = true)
    // Parametri di paragrafo predefiniti: conservati senza inferire il layout.
    val defaults = data.bytes(17)
    val sections = List(allowed(data.short())) {
      tick(it)
      val start = data.count()
      val length = data.count()
      expect(start <= value.length && length <= value.length - start)
      SamsungSection(start, length)
    }
    // Un gruppo osservato. Non associare per ordine: ogni record porta il proprio offset.
    val hasObjects = data.count()
    val group = data.int()
    supported(hasObjects in 0..1)
    val embedded = if (hasObjects == 0) emptyList() else {
      List(allowed(data.count())) {
        checkCancelled()
        val item = data.block()
        val size = item.count()
        budget(size <= limits.maxObjectBytes)
        val kind = item.int()
        val element = objects.decode(kind, item.bytes(size))
        val offset = item.count()
        SamsungInline(group, offset, value.getOrNull(offset) == '\uFFFC', element, item.bytes())
      }
    }
    data.end()
    return SamsungText(value, styles, paragraphs, sections, embedded, defaults, shape.fields, shape.flex.bytes())
  }

  private fun ranges(data: Binary, length: Int, paragraph: Boolean): List<SamsungRange> =
    List(allowed(data.count())) {
      tick(it)
      val range = data.block(data.short())
      supported(if (paragraph) range.size == 20 else range.size >= 20)
      val kind = range.int()
      if (!paragraph && range.size != 24) {
        supported((kind == 20 && range.size == 20) || (kind == 4 && range.size > 24))
      }
      val start = range.count()
      val end = range.count()
      expect(start <= end && end <= length + (if (paragraph) 1 else 0))
      val flags = range.int()
      val value = if (range.size == 20) range.uint() else range.long()
      // Solo il font può avere una coda, limitata dal prefisso u16 e dai metadati della nota.
      val extra = if (range.remaining > 0) range.bytes() else null
      SamsungRange(kind, start, end, flags, value, paragraph, extra)
    }
}
