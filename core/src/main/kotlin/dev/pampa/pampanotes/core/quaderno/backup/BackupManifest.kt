@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package dev.pampa.pampanotes.core.quaderno.backup

import dev.pampa.pampanotes.core.importing.PampaNoteContainer
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import java.util.UUID
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.Serializable

/** The owner calls replace under the same change that publishes a new folder or access policy. */
class BackupFolders(initial: BackupLayout) {
  private var state = initial.snapshot()

  @Synchronized fun replace(next: BackupLayout) {
    state = next.snapshot()
  }

  @Synchronized fun begin(): BackupLayout = state

  @Synchronized fun confirm(expected: BackupLayout, publish: () -> Unit) {
    check(state === expected) { "Folder policy changed" }
    publish()
  }
}

/** Source policy is supplied by the library owner. Neither names nor the presence of audio imply protection. */
@Serializable
data class BackupLayout(val preferences: LibraryPreferences, val protectedRoots: Set<String>) {
  private val root get() = NoteInfo.ROOT

  fun snapshot() = BackupLayout(preferences.copy(folders = preferences.folders.toMap(),
    lastPath = preferences.lastPath.toList(), papers = preferences.papers.toMap(),
    spacings = preferences.spacings.toMap(), sorts = preferences.sorts.toMap(),
    tints = preferences.tints.toMap(), templates = preferences.templates.toMap(),
    sortReversed = preferences.sortReversed.toSet()), protectedRoots.toSet())

  fun validate() {
    val folders = preferences.folders
    require(folders.size <= 2_000 && root !in folders)
    for ((id, item) in folders) {
      require(NotebookDocument.validId(id) && item.name.length <= 256 && (item.icon?.length ?: 0) <= 128)
      require(preferences.classified(id)) { "Unresolved folder" }
    }
    require(protectedRoots.all { folders[it]?.parentId == root })
    require(preferences.lastPath == preferences.pathTo(preferences.currentId))
    require(preferences.papers.keys.all { it == root || it in folders })
    require(preferences.spacings.keys.all { it == root || it in folders })
    require(preferences.sorts.keys.all { it == root || it in folders })
    require(preferences.tints.keys.all { it == root || it in folders })
    require(preferences.templates.keys.all { it == root || it in folders })
    require(preferences.sortReversed.all { it == root || it in folders })
  }

  fun isProtected(id: String): Boolean {
    require(preferences.classified(id)) { "Unresolved section" }
    return preferences.pathTo(id).getOrNull(1) in protectedRoots
  }

  fun section(restricted: Boolean): LibraryPreferences {
    val folders = preferences.folders.filterKeys { isProtected(it) == restricted }
    val papers = preferences.papers.filterKeys { it in folders || it == root && !restricted }
    val spacings = preferences.spacings.filterKeys { it in folders || it == root && !restricted }
    val sorts = preferences.sorts.filterKeys { it in folders || it == root && !restricted }
    val tints = preferences.tints.filterKeys { it in folders || it == root && !restricted }
    val templates = preferences.templates.filterKeys { it in folders || it == root && !restricted }
    val sortReversed = preferences.sortReversed.filterTo(linkedSetOf()) { it in folders || it == root && !restricted }
    val path = preferences.lastPath.takeIf { it.last() in folders } ?: listOf(root)
    return LibraryPreferences(folders, path, papers, spacings, sorts, tints, templates, sortReversed,
      pinnedFirst = if (restricted) false else preferences.pinnedFirst)
  }
}

data class BackupVersion(
  val id: UUID,
  val previous: UUID?,
  val createdAt: Long,
  val notes: Int,
  val written: Int,
  val reused: Int,
  val lockedNotes: Int = 0,
  val needsProtection: Boolean = lockedNotes > 0,
  /** The files which some of the notes are waiting for: they were not on this device, and are not in this copy. */
  val waiting: Int = 0,
)

data class BackupCatalog(val versions: List<BackupVersion>, val unreadable: Int)

/**
 * [objects]: for each generation, the ones of its objects which are needed, and [bytes] how much they are. [notes]: how much their notes are,
 * where each has its own photos and voices again, and [largest] the biggest one.
 */
class BackupNeeds(val objects: Map<UUID, Set<UUID>>, val bytes: Long, val notes: Long, val largest: Long)

@Serializable
internal data class BackupItem(val id: String, val size: Long, val hash: String, val generation: String)

@Serializable
internal data class BackupNote(
  val id: String,
  val revision: Long,
  val folder: String,
  val entries: Map<String, BackupItem>,
  @EncodeDefault(EncodeDefault.Mode.NEVER)
  val locked: Boolean = false,
  @EncodeDefault(EncodeDefault.Mode.NEVER)
  val waiting: Int = 0,
)

@Serializable
internal data class BackupManifest(
  val version: Int,
  val id: String,
  val previous: String?,
  val createdAt: Long,
  val layout: BackupLayout,
  val notes: List<BackupNote>,
  val written: Int,
) {
  fun version(): BackupVersion {
    val lockedCount = notes.count { it.locked }
    return BackupVersion(
      UUID.fromString(id),
      previous?.let(UUID::fromString),
      createdAt,
      notes.size,
      written,
      notes.sumOf { it.entries.size } - written,
      lockedCount,
      needsProtection = layout.protectedRoots.isNotEmpty() || lockedCount > 0,
      waiting = notes.sumOf { it.waiting },
    )
  }

  fun validate(expectedId: UUID) {
    require(version == 1 && id == expectedId.toString() && createdAt >= 0L)
    if (previous != null) require(previous != id && UUID.fromString(previous).toString() == previous)
    layout.validate()
    require(notes.size <= MAX_NOTES && notes.map { it.id.lowercase() }.toSet().size == notes.size)
    val ids = mutableMapOf<String, BackupItem>()
    val hashes = mutableMapOf<String, BackupItem>()
    var count = 0
    for (note in notes) {
      require(NotebookDocument.validId(note.id) && note.revision > 0 && note.waiting >= 0 && layout.preferences.classified(note.folder))
      require(note.entries.size in 3..MAX_ENTRIES)
      count += note.entries.size
      require(count <= MAX_ENTRIES && PampaNoteContainer.HEADER in note.entries &&
        PampaNoteContainer.chunk(0) in note.entries)
      for ((name, item) in note.entries) {
        require(UUID.fromString(item.generation).toString() == item.generation)
        require(item.id != id && UUID.fromString(item.id).toString() == item.id)
        require(item.hash.matches(PampaNoteContainer.hashPattern) && item.size in 1..NotebookDocument.MAX_ASSET)
        if (name == PampaNoteContainer.HEADER || name == PampaNoteContainer.chunk(0)) {
          require(item.size <= PampaNoteContainer.CHUNK_BYTES)
        } else require(name == NotebookArchive.blob(item.hash))
        require((ids.putIfAbsent(item.id, item) ?: item) == item)
        require((hashes.putIfAbsent(item.hash, item) ?: item) == item)
      }
    }
    require(written == ids.values.count { it.generation == id })
  }

  companion object {
    /** The trash counts too, and a page with ink is at least one entry: years of lessons have to fit. */
    const val MAX_NOTES = 5_000
    const val MAX_ENTRIES = 100_000
    const val MAX_BYTES = 48 * 1024 * 1024
  }
}
