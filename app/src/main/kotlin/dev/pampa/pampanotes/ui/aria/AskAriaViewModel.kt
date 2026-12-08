package dev.pampa.pampanotes.ui.aria

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dev.pampa.pampanotes.core.db.FolderDao
import dev.pampa.pampanotes.core.db.NoteDao
import dev.pampa.pampanotes.core.db.SourceEntity
import dev.pampa.pampanotes.core.db.SourceKind
import dev.pampa.pampanotes.core.repo.PersonalScope
import dev.pampa.pampanotes.core.settings.PampaSettingsStore
import java.io.File
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.flow.first

/**
 * Wave C · «Chiedi ad Aria» per una pagina che non ha un ViewModel suo da allargare (il visore delle fonti): la sessione
 * di Aria e i due fatti sulla nota madre che servono alla pagina (titolo, e se sta in Registrazioni). Il ViewModel del
 * visore resta com'era (`SourceViewerViewModel`, provato in `Fase3ViewersInkScanTest`).
 */
@HiltViewModel
class AskAriaViewModel @Inject constructor(
  client: AskAriaClientBridge,
  private val notes: NoteDao,
  private val folders: FolderDao,
  private val settings: PampaSettingsStore,
) : ViewModel() {
  val session: AskAriaSession = AskAriaSession(client, viewModelScope)

  /** La nota madre di una fonte: titolo, sezione, e se la sezione Registrazioni ha il blocco acceso. */
  data class NoteInfo(val title: String, val personal: Boolean, val lockRecordingsSection: Boolean = false)

  suspend fun noteInfo(noteId: String): NoteInfo? {
    if (noteId.isBlank()) return null
    val note = notes.get(noteId) ?: return null
    val personal = PersonalScope.isPersonal(note.folderId, folders.all())
    val lock = personal && runCatching { settings.settings.first().lockRecordingsSection }.getOrDefault(true)
    return NoteInfo(title = note.title, personal = personal, lockRecordingsSection = lock)
  }
}

/**
 * Wave C · L'estratto di una fonte di testo per la pagina di Aria, letto **qui** dal file dell'app (nessun file passa a
 * PampAI: `ScopeFile` non c'e' su R35, D-07). Solo testo e Markdown, al piu' [MaxBytes] byte: un PDF o un DOCX hanno gia'
 * il loro testo nella nota.
 */
object AriaSourceText {
  const val MaxBytes = 8 * 1024

  private val TextExtensions = setOf("txt", "md", "markdown", "text", "csv")

  fun isTextual(source: SourceEntity): Boolean = isTextual(source.kind, source.mime, source.originalName)

  fun isTextual(kind: SourceKind, mime: String?, name: String): Boolean {
    if (kind == SourceKind.TEXT || kind == SourceKind.MARKDOWN) return true
    val type = mime?.lowercase(Locale.ROOT).orEmpty()
    if (type.startsWith("text/")) return true
    val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
    return extension in TextExtensions
  }

  /** I primi [maxBytes] byte di [file] come UTF-8, senza un carattere spezzato in fondo; null se non si legge. */
  fun read(file: File, maxBytes: Int = MaxBytes): String? = runCatching {
    file.inputStream().use { input ->
      val buffer = ByteArray(maxBytes.coerceAtLeast(0))
      var total = 0
      while (total < buffer.size) {
        val read = input.read(buffer, total, buffer.size - total)
        if (read <= 0) break
        total += read
      }
      // Scarta file binari mascherati da `.txt`/`.md`/`.csv` (presenza di byte NUL `0x00`).
      for (i in 0 until total) {
        if (buffer[i] == 0.toByte()) return@runCatching null
      }
      decode(buffer, total)
    }
  }.getOrNull()?.takeIf { it.isNotBlank() }

  /** [length] byte di [bytes] come UTF-8: una sequenza tagliata in fondo si toglie invece di diventare «�». */
  fun decode(bytes: ByteArray, length: Int): String {
    var end = length.coerceIn(0, bytes.size)
    // Torna indietro fino all'inizio dell'ultimo carattere: se e' incompleto, lo lascia fuori.
    var lead = end - 1
    var continuation = 0
    while (lead >= 0 && (bytes[lead].toInt() and 0xC0) == 0x80 && continuation < 3) {
      lead--
      continuation++
    }
    if (lead >= 0) {
      val first = bytes[lead].toInt() and 0xFF
      val needed = when {
        (first and 0x80) == 0 -> 1
        (first and 0xE0) == 0xC0 -> 2
        (first and 0xF0) == 0xE0 -> 3
        (first and 0xF8) == 0xF0 -> 4
        else -> 1
      }
      if (continuation + 1 < needed) end = lead
    }
    return String(bytes, 0, end, Charsets.UTF_8)
  }
}
