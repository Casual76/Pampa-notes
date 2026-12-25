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
  require(classified(into) && !inTrash(into))
  fun key(name: String) = Normalizer.normalize(name.trim().lowercase(Locale.ROOT), Normalizer.Form.NFC)
  val known = hashMapOf<Pair<String, String>, String>()
  for ((folderId, folder) in folders) {
    if (!folder.reconstructed && folder.name.isNotBlank() && !inTrash(folderId)) known.putIfAbsent(folder.parentId to key(folder.name), folderId)
  }
  val created = linkedMapOf<String, LibraryFolder>()
  val destinations = paths.map { path ->
    // As it will be called here: a second time it is found by that name.
    path.map { it.filterNot(Char::isISOControl).trim().take(MAX_NAME).trimEnd { c -> c.isHighSurrogate() }.trim() }.filter { it.isNotEmpty() }.fold(into) { parent, name ->
      known.getOrPut(parent to key(name)) { id().also { created[it] = LibraryFolder(name, parent) } }
    }
  }
  return FolderPlan(destinations, created)
}

/**
 * The folders of [plan] which have at least one of the notes in [used], and the ones around them: an empty one is not left behind. If in
 * the meantime one of them was thrown away nothing is made at all: a note in there would not be seen anywhere.
 */
fun LibraryPreferences.withFolders(plan: FolderPlan, used: Set<String>): LibraryPreferences {
  require(used.all { it in plan.created && it !in folders || classified(it) && !inTrash(it) })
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

/**
 * The notes did not come in: the folders in [made] go away, from the inmost one. Not if something is in them by now, which is [used], or if
 * they are not as they were made: somebody has given them another name, a colour or their own paper, or has thrown them away.
 */
fun LibraryPreferences.withoutFolders(made: Map<String, LibraryFolder>, used: Set<String>): LibraryPreferences {
  val theirs = used + papers.keys + spacings.keys + sorts.keys + tints.keys + templates.keys + sortReversed
  var left = folders
  do {
    val empty = made.keys.filterTo(hashSetOf()) { id -> left[id] != null && left[id] == made[id] && id !in theirs && left.values.none { it.parentId == id } }
    left = left - empty
  } while (empty.isNotEmpty())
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
