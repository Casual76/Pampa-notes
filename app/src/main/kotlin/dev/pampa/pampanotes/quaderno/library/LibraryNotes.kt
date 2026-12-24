package dev.pampa.pampanotes.quaderno.library

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.pampa.pampanotes.core.quaderno.library.LibraryOrder
import dev.pampa.pampanotes.core.quaderno.library.LibraryPreferences
import dev.pampa.pampanotes.core.quaderno.library.NoteSort
import dev.pampa.pampanotes.core.quaderno.model.DocumentKind
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.storage.IncompleteSearch
import java.text.Normalizer
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.CancellationException

internal sealed interface LibraryAction {
  data class Move(val folderId: String) : LibraryAction
  data class Pin(val enabled: Boolean) : LibraryAction
  data object Duplicate : LibraryAction
  /** D54 · Protects the notes, or takes the protection away. The fingerprint is asked for once, for all of them. */
  data class Protect(val locked: Boolean) : LibraryAction
  data object Trash : LibraryAction
  data object Restore : LibraryAction
  /** D52 · Solo dal cestino, e per sempre. */
  data object Purge : LibraryAction
}

/**
 * D55 · Dove sta la biblioteca. [Folder] è l'ultima cartella (D19), da cui l'app riparte; le altre sono le viste del
 * cassetto, fra tutte le cartelle. [Recordings] tiene le registrazioni senza appunti (D51).
 */
internal enum class LibraryView { Folder, All, Favorites, Recordings, Trash, Tag }

/** Only paths connected to the known root can be presented as ordinary folders.
 * The stored tree is left intact for a later sync of the parent. */
internal fun LibraryPreferences.forDisplay(): LibraryPreferences {
  val children = folders.entries.groupBy { it.value.parentId }
  val permitted = hashSetOf(NoteInfo.ROOT)
  val queue = ArrayDeque<String>().apply { add(NoteInfo.ROOT) }
  while (queue.isNotEmpty()) {
    for ((id, folder) in children[queue.removeFirst()].orEmpty()) {
      // Una cartella nel cestino non si mostra e non si apre: le sue note stanno nel cestino (N3).
      if (!folder.reconstructed && folder.name.isNotBlank() && folder.trashedAt == null && permitted.add(id)) queue.add(id)
    }
  }
  if (permitted.size == folders.size + 1 && currentId in permitted) return this
  val destination = lastPath.lastOrNull { it in permitted } ?: NoteInfo.ROOT
  return copy(folders = folders.filterKeys { it in permitted }).visit(destination)
}

internal class LibraryNotes(private val all: List<NoteInfo>) {
  val active = all.filter { it.trashedAt == null }

  fun counts(library: LibraryPreferences): Map<String, Int> =
    (active.map { it.folderId } + library.folders.values.map { it.parentId }).groupingBy { it }.eachCount()

  /**
   * Le note di una vista, nell'ordine del catalogo: è quello delle azioni (esporta, trascrivi). L'ordine in cui la
   * griglia le mostra lo decide [librarySections]. [library] è l'albero intero: il cestino mostra anche le note delle
   * cartelle eliminate, mai quelle di una cartella non classificata.
   */
  fun trashedClassified(library: LibraryPreferences): List<NoteInfo> =
    all.filter { it.trashedAt != null && (it.folderId == NoteInfo.ROOT || library.classified(it.folderId)) }

  fun visible(
    library: LibraryPreferences,
    view: LibraryView,
    query: String = "",
    matches: Set<String> = emptySet(),
    recordings: Set<String> = emptySet(),
    type: DocumentType = DocumentTypes.Documents,
    activeTag: String? = null,
    unsupported: Set<String> = emptySet(),
  ): List<NoteInfo> {
    val available = library.forDisplay()
    fun permitted(note: NoteInfo) = note.folderId == NoteInfo.ROOT || note.folderId in available.folders
    val readable = active.filter { permitted(it) && type.accepts(it) }
    if (query.isNotBlank()) {
      // D54 / NUCLEO §5.1 · Note bloccate e documenti di tipi/versioni futuri non entrano mai nei risultati di ricerca.
      val searchable = readable.filterNot { it.locked || it.id in unsupported || !DocumentKind.isSupported(it.kind) }
      val titles = available.visibleNotes(searchable, query)
      if (matches.isEmpty()) return titles
      val ids = titles.mapTo(hashSetOf()) { it.id }
      return searchable.filter { it.id in ids || it.id in matches }
    }
    return when (view) {
      LibraryView.Folder -> readable.filter { it.folderId == available.currentId }
      // D56 · Una registrazione senza appunti sta in Registrazioni e nella sua cartella, non in «Tutte le note».
      LibraryView.All -> readable.filter { it.id !in recordings }
      LibraryView.Favorites -> readable.filter { it.pinned }
      LibraryView.Recordings -> readable.filter { it.id in recordings }
      LibraryView.Tag -> {
        val wanted = activeTag?.let(::canonicalTagKey).orEmpty()
        // M1 · D54: una nota bloccata non compare mai nelle viste per tag condivisi.
        if (wanted.isEmpty()) emptyList()
        else readable.filter { note -> !note.locked && note.tags.any { canonicalTagKey(it) == wanted } }
      }
      LibraryView.Trash -> all.filter {
        it.trashedAt != null && type.accepts(it) && (it.folderId == NoteInfo.ROOT || library.classified(it.folderId))
      }
    }
  }

  /** N4b · Tutti i tag delle note visibili (mai cestino né cartelle non classificate), per frequenza poi nome. */
  fun tags(library: LibraryPreferences, type: DocumentType = DocumentTypes.Documents): List<Pair<String, Int>> {
    val available = library.forDisplay()
    val labels = linkedMapOf<String, String>()
    val totals = linkedMapOf<String, Int>()
    for (note in active) {
      if (note.locked) continue
      if (note.folderId != NoteInfo.ROOT && note.folderId !in available.folders) continue
      if (!type.accepts(note)) continue
      val seenInNote = hashSetOf<String>()
      for (raw in note.tags) {
        val clean = Normalizer.normalize(raw.trim(), Normalizer.Form.NFC)
        if (clean.isEmpty()) continue
        val key = clean.lowercase(Locale.ROOT)
        if (!seenInNote.add(key)) continue
        labels.putIfAbsent(key, clean)
        totals[key] = (totals[key] ?: 0) + 1
      }
    }
    return totals.entries
      .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
      .map { labels.getValue(it.key) to it.value }
  }

  /** Le cartelle eliminate da mostrare nel cestino, con quante note sono andate via con loro. */
  fun trashedFolders(library: LibraryPreferences): List<Pair<String, Int>> =
    library.trashedRoots().filter { library.classified(it) }.map { id ->
      val scope = library.subtree(id)
      val moment = library.folders.getValue(id).trashedAt
      id to all.count { it.folderId in scope && it.trashedAt == moment }
    }
}

/**
 * D55 · Come la griglia mostra una vista: la cartella per mesi di creazione, dalla nota più nuova; «Tutte le note», i
 * preferiti e le registrazioni per ultima apertura su questo dispositivo, in una fila sola; il cestino dall'ultima
 * eliminata. I risultati di una ricerca restano nell'ordine del catalogo.
 */
internal fun librarySections(
  view: LibraryView,
  notes: List<NoteInfo>,
  opened: Map<String, Long>,
  zone: ZoneId,
  filtered: Boolean,
  sort: NoteSort = NoteSort.CREATED,
  locale: Locale = Locale.getDefault(),
  reversed: Boolean = false,
  pinnedFirst: Boolean = false,
  viewSort: NoteSort? = null,
  viewReversed: Boolean = false,
): List<Pair<YearMonth?, List<NoteInfo>>> = when {
  filtered -> listOf(null to notes)
  view == LibraryView.Folder -> {
    fun groupFolder(items: List<NoteInfo>): List<Pair<YearMonth?, List<NoteInfo>>> {
      if (items.isEmpty()) return emptyList()
      return when (sort) {
        NoteSort.CREATED -> LibraryOrder.sort(items, NoteSort.CREATED, reversed, pinnedFirst = false, locale)
          .groupBy { YearMonth.from(Instant.ofEpochMilli(it.createdAt).atZone(zone)) }
          .toList()
        NoteSort.MODIFIED -> LibraryOrder.sort(items, NoteSort.MODIFIED, reversed, pinnedFirst = false, locale)
          .groupBy { YearMonth.from(Instant.ofEpochMilli(it.updatedAt).atZone(zone)) }
          .toList()
        NoteSort.TITLE -> listOf(null to LibraryOrder.sort(items, NoteSort.TITLE, reversed, pinnedFirst = false, locale))
      }
    }
    if (!pinnedFirst) groupFolder(notes)
    else {
      val (pinned, rest) = notes.partition { it.pinned }
      buildList {
        if (pinned.isNotEmpty()) {
          add(null to LibraryOrder.sort(pinned, sort, reversed, pinnedFirst = false, locale))
        }
        addAll(groupFolder(rest))
      }
    }
  }
  view == LibraryView.Trash -> listOf(null to notes.sortedByDescending { it.trashedAt })
  view == LibraryView.Recordings -> listOf(null to LibraryOrder.byLastOpened(notes, opened))
  viewSort != null -> listOf(null to LibraryOrder.sort(notes, viewSort, viewReversed, pinnedFirst = false, locale))
  else -> listOf(null to LibraryOrder.byLastOpened(notes, opened).let { if (viewReversed) it.asReversed() else it })
}

// D55 · Nella cartella i mesi sono quelli di creazione. A parità di data rimane l'ordine del catalogo, usato anche
// per l'export.
internal fun libraryMonths(notes: List<NoteInfo>, zone: ZoneId): Map<YearMonth, List<NoteInfo>> =
  LibraryOrder.byCreation(notes).groupBy {
    YearMonth.from(Instant.ofEpochMilli(it.createdAt).atZone(zone))
  }

internal fun libraryModifiedMonths(notes: List<NoteInfo>, zone: ZoneId): Map<YearMonth, List<NoteInfo>> =
  LibraryOrder.byModified(notes).groupBy {
    YearMonth.from(Instant.ofEpochMilli(it.updatedAt).atZone(zone))
  }

internal fun libraryMonthTitle(month: YearMonth, current: YearMonth, locale: Locale, thisMonth: String): String =
  if (month == current) thisMonth
  else month.format(DateTimeFormatter.ofPattern("LLLL uuuu", locale)).replaceFirstChar { it.titlecase(locale) }

/** H4 · Chiave canonica NFC + `Locale.ROOT` condivisa da raggruppamento, filtro e chiavi `LazyColumn`. */
internal fun canonicalTagKey(raw: String): String =
  Normalizer.normalize(raw.trim(), Normalizer.Form.NFC).lowercase(Locale.ROOT)

internal data class LibrarySearch(
  val matches: Set<String> = emptySet(),
  val pending: Boolean = false,
  val failed: Boolean = false,
)

@Composable
internal fun rememberLibrarySearch(
  query: String,
  active: List<NoteInfo>,
  search: suspend (String) -> Set<String>,
): LibrarySearch {
  val term = query.trim()
  if (term.isEmpty()) return LibrarySearch()
  var result by remember(term, active, search) { mutableStateOf(LibrarySearch(pending = true)) }
  LaunchedEffect(term, active, search) {
    result = try {
      LibrarySearch(matches = search(term))
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (failure: IncompleteSearch) {
      LibrarySearch(matches = failure.matches, failed = true)
    } catch (_: Exception) {
      LibrarySearch(failed = true)
    }
  }
  return result
}
