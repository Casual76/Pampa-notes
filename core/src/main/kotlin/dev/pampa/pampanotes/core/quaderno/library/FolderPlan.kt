package dev.pampa.pampanotes.core.quaderno.library

import dev.pampa.pampanotes.core.quaderno.model.newId
import java.text.Normalizer
import java.util.Locale

/**
 * Files which are in folders on the device go into folders with the same names. [destinations]: the folder of each file, in their
 * order. [created]: the ones which are not in the library yet, each after the one which contains it. Nothing of this is written until
 * the notes come in.
 */
class FolderPlan internal constructor(val destinations: List<String>, val created: Map<String, LibraryFolder>)

/**
 * [paths]: the folders which lead to each file, under [into]. A folder which is already there with that name takes the notes, however
 * its capitals and its accents were written. One in the bin does not count.
 */
fun LibraryPreferences.planFolders(into: String, paths: List<List<String>>, id: () -> String = ::newId): FolderPlan {
  require(classified(into))
  fun key(name: String) = Normalizer.normalize(name.trim(), Normalizer.Form.NFC).lowercase(Locale.ROOT)
  val known = hashMapOf<Pair<String, String>, String>()
  for ((folderId, folder) in folders) {
    if (folder.trashedAt == null && !folder.reconstructed && folder.name.isNotBlank()) known.putIfAbsent(folder.parentId to key(folder.name), folderId)
  }
  val created = linkedMapOf<String, LibraryFolder>()
  val destinations = paths.map { path ->
    path.map { it.trim() }.filter { it.isNotEmpty() }.fold(into) { parent, name ->
      known.getOrPut(parent to key(name)) {
        id().also { created[it] = LibraryFolder(name.take(MAX_NAME).trimEnd { c -> c.isHighSurrogate() }.trim().ifEmpty { "…" }, parent) }
      }
    }
  }
  return FolderPlan(destinations, created)
}

/** The folders of [plan] which have at least one of the notes in [used], and the ones around them: an empty one is not left behind. */
fun LibraryPreferences.withFolders(plan: FolderPlan, used: Set<String>): LibraryPreferences {
  val needed = hashSetOf<String>()
  for (start in used) {
    var cursor: String? = start
    while (cursor != null && cursor in plan.created && needed.add(cursor)) cursor = plan.created[cursor]?.parentId
  }
  return plan.created.entries.filter { it.key in needed && it.key !in folders }.fold(this) { all, (folderId, folder) ->
    // In the meantime the one around it can have been thrown away: then there is no place to put this one.
    require(all.classified(folder.parentId) && !all.inTrash(folder.parentId))
    all.put(folderId, folder)
  }
}

/** The notes did not come in: what was made for them goes away, unless something else is there by now. */
fun LibraryPreferences.withoutFolders(plan: FolderPlan, used: Set<String>): LibraryPreferences {
  var left = folders
  for (folderId in plan.created.keys.reversed()) {
    if (folderId in left && folderId !in used && left[folderId] == plan.created[folderId] && left.values.none { it.parentId == folderId }) left = left - folderId
  }
  return if (left.size == folders.size) this else copy(folders = left).visit(currentId.takeIf { it == LibraryPreferences().currentId || it in left } ?: LibraryPreferences().currentId)
}

/** «Università › Fisica», from the folder [from] on. */
fun FolderPlan.label(folderId: String, preferences: LibraryPreferences, from: String): List<String> {
  val names = ArrayDeque<String>()
  var cursor = folderId
  while (cursor != from) {
    val folder = created[cursor] ?: preferences.folders[cursor] ?: break
    names.addFirst(folder.name)
    cursor = folder.parentId
  }
  return names
}

private const val MAX_NAME = 200
