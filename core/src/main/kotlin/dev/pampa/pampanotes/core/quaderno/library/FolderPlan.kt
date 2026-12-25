package dev.pampa.pampanotes.core.quaderno.library

import dev.pampa.pampanotes.core.db.FolderEntity
import dev.pampa.pampanotes.core.quaderno.legacy.oldId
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
  val known = hashMapOf<Pair<String, String>, String>()
  for ((folderId, folder) in folders) {
    if (!folder.reconstructed && folder.name.isNotBlank() && !inTrash(folderId)) known.putIfAbsent(folder.parentId to key(folder.name), folderId)
  }
  val created = linkedMapOf<String, LibraryFolder>()
  val destinations = paths.map { path ->
    // As it will be called here: a second time it is found by that name.
    path.map(::called).filter { it.isNotEmpty() }.fold(into) { parent, name ->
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

/** The folders of the app which came before: where each of them is here, and the ones which have to be made. */
class OldFolders internal constructor(val places: Map<String, String>, val plan: FolderPlan) {
  /** Its folder was not in the backup. */
  fun place(oldFolderId: String): String = places[oldFolderId] ?: LibraryPreferences().currentId
}

/**
 * The same tree, with its icons and its colours. A folder has always the same place, also when it was given another name here since; one which is
 * already here with that name takes the notes. [apart]: how the one is called which holds the recordings which were not lessons.
 */
fun LibraryPreferences.planOldFolders(old: List<FolderEntity>, apart: String): OldFolders {
  val root = LibraryPreferences().currentId
  val known = hashMapOf<Pair<String, String>, String>()
  for ((folderId, folder) in folders) {
    if (!folder.reconstructed && folder.name.isNotBlank() && !inTrash(folderId)) known.putIfAbsent(folder.parentId to key(folder.name), folderId)
  }
  val created = linkedMapOf<String, LibraryFolder>()
  val places = hashMapOf<String, String>()
  val byId = old.associateBy { it.id }
  fun place(id: String, folder: LibraryFolder): String {
    if (id in created || id in folders && classified(id) && !inTrash(id)) return id
    known[folder.parentId to key(folder.name)]?.let { return it }
    // No more than a library holds: what is left stays in the one above.
    if (folders.size + created.size >= MAX_FOLDERS) return folder.parentId
    return (if (id in folders) newId() else id).also { created[it] = folder; known[folder.parentId to key(folder.name)] = it }
  }
  val depth = hashMapOf<String, Int>()
  for (folder in old) {
    // The ones above it which have no place yet, from the highest one: a tree which turns on itself, or never ends, is cut where it does.
    val chain = ArrayDeque<FolderEntity>()
    val around = hashSetOf<String>()
    var cursor: FolderEntity? = folder
    while (cursor != null && cursor.id !in places && chain.size < MAX_DEPTH && around.add(cursor.id)) {
      chain.addFirst(cursor)
      cursor = cursor.parentId?.let(byId::get)
    }
    for (one in chain) {
      val above = one.parentId?.takeIf { it in places }
      val parent = if (above != null) places.getValue(above) else if (!one.isPersonal) root else place(oldId("folder", "personal"), LibraryFolder(called(apart), root, "music"))
      val deep = above?.let(depth::get) ?: 0
      depth[one.id] = deep + 1
      places[one.id] = if (deep >= MAX_DEPTH) parent.also { depth[one.id] = deep } else place(oldId("folder", one.id), LibraryFolder(called(one.name).ifEmpty { "…" }, parent,
        one.icon?.takeIf { it.length <= 64 }, color = one.tone?.lowercase()?.takeIf { it in FolderColor.ALL }))
    }
  }
  return OldFolders(places, FolderPlan(old.map { places.getValue(it.id) }, created))
}

private fun key(name: String) = Normalizer.normalize(name.trim().lowercase(Locale.ROOT), Normalizer.Form.NFC)
/** As it will be called here. */
private fun called(name: String) = name.filterNot(Char::isISOControl).trim().take(MAX_NAME).trimEnd { it.isHighSurrogate() }.trim()
private const val MAX_NAME = 200
/** As many as a copy of the library can hold. */
private const val MAX_FOLDERS = 2_000
private const val MAX_DEPTH = 64
