package dev.pampa.pampanotes.core.quaderno.replica

import dev.pampa.pampanotes.core.quaderno.model.DeferredVersion
import dev.pampa.pampanotes.core.quaderno.model.Recording
import dev.pampa.pampanotes.core.quaderno.model.RecordingVersion
import dev.pampa.pampanotes.core.quaderno.transcription.fingerprint

internal fun Recording.currentWithReferences(): Recording {
  if (versions.size <= 1) return this
  val occupied = deferred.mapTo(hashSetOf()) { it.index }
  val references = deferred.toMutableList()
  val visible = mutableListOf<RecordingVersion>()
  var index = 0
  for (version in versions) {
    while (index in occupied) index++
    if (version.id == currentVersion) visible.add(version)
    else references.add(DeferredVersion(version.id, index, version.fingerprint()))
    index++
  }
  return copy(versions = visible, deferred = references.sortedBy { it.index })
}

internal fun Recording.resolveReferences(available: Map<Pair<String, String>, RecordingVersion>): Recording {
  if (deferred.isEmpty()) return this
  val placeholders = deferred.associateBy { it.index }
  val stored = versions.iterator()
  val unknown = mutableListOf<DeferredVersion>()
  val loaded = mutableListOf<RecordingVersion>()
  for (index in 0 until versions.size + deferred.size) {
    val reference = placeholders[index]
    if (reference == null) loaded.add(stored.next())
    else {
      val version = available[reference.id to reference.digest]
      if (version == null) unknown.add(reference) else loaded.add(version)
    }
  }
  return copy(versions = loaded, deferred = unknown)
}
