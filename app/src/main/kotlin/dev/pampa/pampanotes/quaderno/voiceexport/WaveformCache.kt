package dev.pampa.pampanotes.quaderno.voiceexport

import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument

/** D54 · La cronologia della sessione conserva in originals anche registrazioni già rimosse. */
internal fun NotebookDocument.audioDigests(): Set<String> = buildSet {
  for (recording in recordings) recording.parts.mapTo(this) { it.asset.sha256 }
  for (asset in originals) if (asset.mime.startsWith("audio/")) add(asset.sha256)
}

/** LRU di processo. Solo barre normalizzate in memoria, mai campioni o file persistenti. */
internal object WaveformCache {
  data class Key(val sha256: String, val bars: Int, val durationMs: Long)

  private const val MAX_ENTRIES = 256
  private val entries = LinkedHashMap<Key, List<Float>>(16, 0.75f, true)

  @Synchronized fun read(key: Key, allowed: () -> Boolean): List<Float>? =
    if (allowed()) entries[key]?.toList() else null

  @Synchronized fun write(key: Key, values: List<Float>, allowed: () -> Boolean) {
    if (!allowed()) return
    require(values.size == key.bars)
    entries[key] = values.toList()
    if (entries.size > MAX_ENTRIES) entries.remove(entries.keys.first())
  }

  @Synchronized fun forget(digests: Set<String>) {
    if (digests.isNotEmpty()) entries.keys.removeAll { it.sha256 in digests }
  }

  @Synchronized fun clear() = entries.clear()
}
