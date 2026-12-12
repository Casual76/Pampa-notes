package dev.pampa.pampanotes.core.quaderno.library

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.Serializer
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo.Companion.ROOT
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.Paper
import java.io.InputStream
import java.io.OutputStream
import java.text.Normalizer
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class LibraryFolder(
  val name: String,
  val parentId: String = ROOT,
  val icon: String? = null,
  val reconstructed: Boolean = false,
)

@Serializable
data class LibraryPreferences(
  val folders: Map<String, LibraryFolder> = emptyMap(),
  val lastPath: List<String> = listOf(ROOT),
  val papers: Map<String, Paper> = emptyMap(),
) {
  val currentId: String get() = lastPath.lastOrNull() ?: ROOT

  fun paper(id: String): Paper = papers[id] ?: Paper.PLAIN

  fun withPaper(id: String, paper: Paper): LibraryPreferences {
    require(NotebookDocument.validId(id))
    return copy(papers = if (paper == Paper.PLAIN) papers - id else papers + (id to paper))
  }

  fun pathTo(id: String): List<String> {
    val path = linkedSetOf<String>()
    var cursor = id
    while (cursor != ROOT) {
      require(path.add(cursor))
      cursor = folders.getValue(cursor).parentId
    }
    return listOf(ROOT) + path.toList().asReversed()
  }

  fun visit(id: String): LibraryPreferences = copy(lastPath = pathTo(id))

  fun classified(id: String): Boolean {
    val visited = hashSetOf<String>()
    var cursor = id
    while (cursor != ROOT) {
      if (!visited.add(cursor)) return false
      val folder = folders[cursor] ?: return false
      if (folder.reconstructed || folder.name.isBlank()) return false
      cursor = folder.parentId
    }
    return true
  }

  fun put(id: String, folder: LibraryFolder): LibraryPreferences {
    require(id != ROOT && NotebookDocument.validId(id))
    require(folder.name.isNotBlank())
    require(id !in pathTo(folder.parentId))
    val updated = folder.copy(name = folder.name.trim(),
      reconstructed = folder.reconstructed || id in folders && !classified(id))
    return copy(folders = folders + (id to updated)).visit(currentId)
  }

  fun recover(notes: List<NoteInfo>): LibraryPreferences {
    val tree = folders.filterKeys { it != ROOT && NotebookDocument.validId(it) }.toMutableMap()
    for (note in notes) {
      val id = note.folderId
      if (id != ROOT && id !in tree && NotebookDocument.validId(id)) tree[id] = LibraryFolder("", reconstructed = true)
    }
    val checked = hashSetOf(ROOT)
    for (start in tree.keys) {
      if (start in checked) continue
      val seen = hashSetOf<String>()
      var cursor = start
      while (cursor !in checked) {
        val folder = tree.getValue(cursor)
        val parent = folder.parentId
        if (!seen.add(cursor) || (parent != ROOT && parent !in tree)) {
          tree[cursor] = folder.copy(parentId = ROOT, reconstructed = true)
          break
        }
        cursor = parent
      }
      checked.addAll(seen)
    }
    val destination = lastPath.lastOrNull { it in tree } ?: ROOT
    return copy(folders = tree).visit(destination)
  }

  fun visibleNotes(notes: List<NoteInfo>, query: String): List<NoteInfo> {
    val term = query.trim().foldTitle()
    return if (term.isEmpty()) notes.filter { it.folderId == currentId || (currentId == ROOT && it.folderId !in folders) }
    else notes.filter { term in it.title.foldTitle() }
  }
}

private val accents = Regex("\\p{M}+")

private fun String.foldTitle(): String = Normalizer.normalize(lowercase(), Normalizer.Form.NFD).replace(accents, "")

object LibrarySerializer : Serializer<LibraryPreferences> {
  override val defaultValue = LibraryPreferences()

  override suspend fun readFrom(input: InputStream): LibraryPreferences = try {
    Json.decodeFromString<LibraryPreferences>(input.readBytes().decodeToString())
  } catch (error: IllegalArgumentException) {
    throw CorruptionException("Invalid notebook library", error)
  }

  override suspend fun writeTo(t: LibraryPreferences, output: OutputStream) {
    output.write(Json.encodeToString(t).encodeToByteArray())
  }
}
