@file:OptIn(kotlinx.serialization.ExperimentalSerializationApi::class)

package dev.pampa.pampanotes.core.quaderno.library

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.Serializer
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo.Companion.ROOT
import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import dev.pampa.pampanotes.core.quaderno.model.Paper
import dev.pampa.pampanotes.core.quaderno.model.PaperSpacing
import dev.pampa.pampanotes.core.quaderno.model.PaperTemplate
import dev.pampa.pampanotes.core.quaderno.model.PaperTint
import java.io.InputStream
import java.io.OutputStream
import java.text.Normalizer
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/** Lotto 4 (NUCLEO §1.5) · Chiavi canoniche per la scelta manuale del colore cartella (`null` = automatico dall'icona). */
object FolderColor {
  const val PRIMARY = "primary"
  const val INFO = "info"
  const val SUCCESS = "success"
  const val WARNING = "warning"
  const val DANGER = "danger"
  const val NEUTRAL = "neutral"

  val ALL = listOf(PRIMARY, INFO, SUCCESS, WARNING, DANGER, NEUTRAL)
}

@Serializable
data class LibraryFolder(
  val name: String,
  val parentId: String = ROOT,
  val icon: String? = null,
  val reconstructed: Boolean = false,
  /** N3 · Nel cestino da questo momento, con tutto quello che contiene. Resta classificata: le note eliminate
   * con lei si vedono nel cestino e si ripristinano dove stavano. Assente (non scritto) per una cartella viva. */
  val trashedAt: Long? = null,
  /** Lotto 4 (NUCLEO §1.5) · Tinta manuale della cartella (`FolderColor`); assente (non scritta) = automatica. */
  @EncodeDefault(EncodeDefault.Mode.NEVER) val color: String? = null,
)

@Serializable
data class LibraryPreferences(
  val folders: Map<String, LibraryFolder> = emptyMap(),
  val lastPath: List<String> = listOf(ROOT),
  val papers: Map<String, Paper> = emptyMap(),
  /** N2a · Il passo delle righe ricordato per cartella, come la carta. Quello di serie non si scrive. */
  val spacings: Map<String, Int> = emptyMap(),
  /** N3/N4b · Ordinamento ricordato per cartella. Quello di serie (CREATED, D55) non si scrive. */
  val sorts: Map<String, NoteSort> = emptyMap(),
  /** Lotto E · Tinta carta ricordata per cartella (`WHITE` di serie non si scrive). */
  @EncodeDefault(EncodeDefault.Mode.NEVER) val tints: Map<String, PaperTint> = emptyMap(),
  /** Lotto E · Modello carta ricordato per cartella (`STANDARD` di serie non si scrive). */
  @EncodeDefault(EncodeDefault.Mode.NEVER) val templates: Map<String, PaperTemplate> = emptyMap(),
  /** Lotto E · Cartelle con direzione ordinamento invertita (es. lezioni dalla 1ª all'ultima). */
  @EncodeDefault(EncodeDefault.Mode.NEVER) val sortReversed: Set<String> = emptySet(),
  /** Lotto E · Fissa le note Preferite in cima alle cartelle. */
  @EncodeDefault(EncodeDefault.Mode.NEVER) val pinnedFirst: Boolean = false,
) {
  val currentId: String get() = lastPath.lastOrNull() ?: ROOT

  fun paper(id: String, fallback: Paper = Paper.PLAIN): Paper = papers[id] ?: fallback

  fun withPaper(id: String, paper: Paper, fallback: Paper = Paper.PLAIN): LibraryPreferences {
    require(NotebookDocument.validId(id))
    return copy(papers = if (paper == fallback) papers - id else papers + (id to paper))
  }

  fun spacing(id: String, fallback: Int = PaperSpacing.DEFAULT): Int =
    spacings[id]?.takeIf { it in PaperSpacing.STEPS } ?: fallback

  fun withSpacing(id: String, spacing: Int, fallback: Int = PaperSpacing.DEFAULT): LibraryPreferences {
    require(NotebookDocument.validId(id) && spacing in PaperSpacing.STEPS)
    return copy(spacings = if (spacing == fallback) spacings - id else spacings + (id to spacing))
  }

  fun sort(id: String): NoteSort = sorts[id] ?: NoteSort.CREATED

  fun withSort(id: String, sort: NoteSort): LibraryPreferences {
    require(NotebookDocument.validId(id))
    return copy(sorts = if (sort == NoteSort.CREATED) sorts - id else sorts + (id to sort))
  }

  fun tint(id: String, fallback: PaperTint = PaperTint.WHITE): PaperTint = tints[id] ?: fallback

  fun withTint(id: String, tint: PaperTint, fallback: PaperTint = PaperTint.WHITE): LibraryPreferences {
    require(NotebookDocument.validId(id))
    return copy(tints = if (tint == fallback) tints - id else tints + (id to tint))
  }

  fun template(id: String, fallback: PaperTemplate = PaperTemplate.STANDARD): PaperTemplate = templates[id] ?: fallback

  fun withTemplate(id: String, template: PaperTemplate, fallback: PaperTemplate = PaperTemplate.STANDARD): LibraryPreferences {
    require(NotebookDocument.validId(id))
    return copy(templates = if (template == fallback) templates - id else templates + (id to template))
  }

  fun isSortReversed(id: String): Boolean = id in sortReversed

  fun withSortReversed(id: String, reversed: Boolean): LibraryPreferences {
    require(NotebookDocument.validId(id))
    return copy(sortReversed = if (reversed) sortReversed + id else sortReversed - id)
  }

  fun withPinnedFirst(enabled: Boolean): LibraryPreferences = copy(pinnedFirst = enabled)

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
    val validKey: (String) -> Boolean = { it == ROOT || it in tree }
    return copy(
      folders = tree,
      papers = papers.filterKeys(validKey),
      spacings = spacings.filterKeys(validKey),
      sorts = sorts.filterKeys(validKey),
      tints = tints.filterKeys(validKey),
      templates = templates.filterKeys(validKey),
      sortReversed = sortReversed.filterTo(linkedSetOf(), validKey),
    ).visit(destination)
  }

  /** La cartella e tutte quelle che contiene, a qualunque profondità. */
  fun subtree(id: String): Set<String> {
    require(id == ROOT || id in folders)
    val children = folders.entries.groupBy({ it.value.parentId }, { it.key })
    val result = linkedSetOf<String>()
    val queue = ArrayDeque<String>().apply { add(id) }
    while (queue.isNotEmpty()) {
      val next = queue.removeFirst()
      if (next != ROOT && !result.add(next)) continue
      queue.addAll(children[next].orEmpty())
    }
    return result
  }

  /** Vero se la cartella o una di quelle che la contengono sta nel cestino. */
  fun inTrash(id: String): Boolean {
    val visited = hashSetOf<String>()
    var cursor = id
    while (cursor != ROOT && visited.add(cursor)) {
      val folder = folders[cursor] ?: return false
      if (folder.trashedAt != null) return true
      cursor = folder.parentId
    }
    return false
  }

  /** N3 · La cartella va nel cestino con le sottocartelle, nello stesso momento delle sue note. Una sottocartella
   * eliminata prima tiene il suo momento. Se il percorso aperto passava di lì, si torna alla cartella sopra. */
  fun trashFolder(id: String, at: Long): LibraryPreferences {
    require(id != ROOT && id in folders)
    val scope = subtree(id)
    val updated = folders.mapValues { (key, folder) ->
      if (key in scope && folder.trashedAt == null) folder.copy(trashedAt = at) else folder
    }
    val path = if (id in lastPath) lastPath.takeWhile { it != id } else lastPath
    return copy(folders = updated, lastPath = path.ifEmpty { listOf(ROOT) })
  }

  /** Riporta fuori la cartella, le cartelle sopra di lei e le sottocartelle eliminate insieme a lei. */
  fun restoreFolder(id: String): LibraryPreferences {
    val moment = folders[id]?.trashedAt ?: return reviveAncestors(id)
    val scope = subtree(id)
    val updated = folders.mapValues { (key, folder) ->
      if (key in scope && folder.trashedAt == moment) folder.copy(trashedAt = null) else folder
    }
    return copy(folders = updated).reviveAncestors(id)
  }

  /** Una nota ripristinata torna nella sua cartella: escono dal cestino lei e le cartelle sopra, non le sorelle. */
  fun reviveAncestors(id: String): LibraryPreferences {
    if (!inTrash(id)) return this
    val updated = folders.toMutableMap()
    val visited = hashSetOf<String>()
    var cursor = id
    while (cursor != ROOT && visited.add(cursor)) {
      val folder = updated[cursor] ?: break
      if (folder.trashedAt != null) updated[cursor] = folder.copy(trashedAt = null)
      cursor = folder.parentId
    }
    return copy(folders = updated)
  }

  /** Le cartelle da mostrare nel cestino: quelle eliminate la cui cartella sopra non lo è. */
  fun trashedRoots(): List<String> = folders.filter { (_, folder) ->
    folder.trashedAt != null && !inTrash(folder.parentId)
  }.keys.toList()

  /** L'albero senza il cestino: quello che si mostra e in cui si sposta. */
  fun withoutTrash(): LibraryPreferences {
    if (folders.values.none { it.trashedAt != null }) return this
    val kept = folders.filterKeys { !inTrash(it) }
    return copy(folders = kept, papers = papers.filterKeys { it == ROOT || it in kept },
      spacings = spacings.filterKeys { it == ROOT || it in kept },
      sorts = sorts.filterKeys { it == ROOT || it in kept },
      tints = tints.filterKeys { it == ROOT || it in kept },
      templates = templates.filterKeys { it == ROOT || it in kept },
      sortReversed = sortReversed.filterTo(linkedSetOf()) { it == ROOT || it in kept })
  }

  /** D52 · Toglie per sempre le cartelle del cestino scelte da [expired] (cartella e momento della sua eliminazione),
   * con le sottocartelle e la carta ricordata. Una cartella in cui sta ancora una nota, viva o nel cestino, resta. Chi
   * chiama deve sapere che [notes] sono tutte: una nota illeggibile adesso non c'è nell'elenco (M2). */
  fun purgeFolders(notes: List<NoteInfo>, expired: (id: String, trashedAt: Long) -> Boolean): LibraryPreferences {
    val referenced = notes.mapTo(hashSetOf()) { it.folderId }
    val removed = hashSetOf<String>()
    for (id in trashedRoots()) {
      val scope = subtree(id)
      if (expired(id, folders.getValue(id).trashedAt!!) && scope.none { it in referenced }) removed += scope
    }
    if (removed.isEmpty()) return this
    return copy(folders = folders - removed, papers = papers - removed, spacings = spacings - removed,
      sorts = sorts - removed, tints = tints - removed, templates = templates - removed,
      sortReversed = sortReversed - removed, lastPath = lastPath.filterNot { it in removed })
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

  /** L3 · Da questa versione un campo che non conosce (come `trashedAt` per le versioni di prima) non rende illeggibile
   * l'albero. Le versioni precedenti a questa leggono ancora in modo rigido: vedi SYNC.md. */
  private val reader = Json { ignoreUnknownKeys = true }

  override suspend fun readFrom(input: InputStream): LibraryPreferences = try {
    reader.decodeFromString<LibraryPreferences>(input.readBytes().decodeToString())
  } catch (error: IllegalArgumentException) {
    throw CorruptionException("Invalid notebook library", error)
  }

  override suspend fun writeTo(t: LibraryPreferences, output: OutputStream) {
    output.write(Json.encodeToString(t).encodeToByteArray())
  }
}
