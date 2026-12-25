package dev.pampa.pampanotes.quaderno

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import androidx.annotation.MainThread
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.Clipboard
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.platform.LocalContext
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * D54 · Una sola copia di testo per processo, anche se la nota diventa protetta dopo la copia.
 * In memoria rimane solo la provenienza. Negli extra Android viaggia un identificatore casuale
 * diverso a ogni scrittura, mai l'id della nota, il titolo o un'impronta del testo.
 */
internal object NoteTextClipboard {
  private const val TOKEN = "dev.pampa.pampanotes.quaderno.clip.token"
  private const val SENSITIVE = "android.content.extra.IS_SENSITIVE"

  private class Copy(val noteId: String?) {
    val token = UUID.randomUUID().toString()
    val inkAtCommand = InkClipboard.entry?.id
    var timestamp: Long? = null
    var revoked = false
  }

  // Una scrittura senza riscontro può essere riuscita oppure ignorata. Fino alla prima
  // descrizione leggibile conserviamo anche i contrassegni precedenti, mai i testi.
  private val candidates = mutableMapOf<String, Copy>()
  var onCopied: () -> Unit = {}

  /** Only the existing random marker and Android's timestamp, never copied content. */
  internal class Receipt(private val token: String, private val timestamp: Long?) {
    fun matches(clip: ClipData): Boolean = try {
      clip.description.timestamp == timestamp && clip.description.extras?.getString(TOKEN) == token
    } catch (_: RuntimeException) { false }
  }

  /** Copied by this app: its words have their own marks. */
  fun wroteThis(clip: ClipData): Boolean = try { clip.description.extras?.getString(TOKEN) != null } catch (_: RuntimeException) { false }

  @MainThread
  fun copy(context: Context, noteId: String?, text: CharSequence, sensitive: Boolean): Boolean =
    copyConfirmed(context, noteId, text, sensitive) != null

  @MainThread
  fun copyConfirmed(context: Context, noteId: String?, text: CharSequence, sensitive: Boolean): Receipt? {
    val manager = try {
      context.getSystemService(ClipboardManager::class.java)
    } catch (_: RuntimeException) {
      null
    } ?: return null
    return publish(manager, noteId, text, sensitive) { manager.setPrimaryClip(it) }
  }

  @MainThread
  private inline fun publish(
    manager: ClipboardManager,
    noteId: String?,
    text: CharSequence,
    sensitive: Boolean,
    write: (ClipData) -> Unit,
  ): Receipt? {
    val copy = Copy(noteId)
    try {
      val clip = ClipData.newPlainText("", text)
      clip.description.extras = PersistableBundle().apply {
        putString(TOKEN, copy.token)
        if (sensitive) putBoolean(SENSITIVE, true)
      }
      write(clip)
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: RuntimeException) {
      return null
    }
    candidates[copy.token] = copy
    // Solo la conferma positiva di questa scrittura autorizza il taglio nel corpo.
    return if (identify(manager) === copy) Receipt(copy.token, copy.timestamp) else null
  }

  /** Senza focus Android può nascondere la descrizione anche se gli appunti ci sono ancora. */
  private fun identify(manager: ClipboardManager): Copy? {
    val current: Copy?
    val timestamp: Long
    try {
      val description = manager.primaryClipDescription ?: return null
      timestamp = description.timestamp
      // La data di sistema distingue anche una nuova copia che riusa gli stessi extra.
      current = candidates[description.extras?.getString(TOKEN)]
        ?.takeIf { it.timestamp == null || it.timestamp == timestamp }
    } catch (_: RuntimeException) {
      return null
    }
    candidates.clear()
    if (current == null) return null
    val confirmedNow = current.timestamp == null
    current.timestamp = timestamp
    if (current.noteId != null) candidates[current.token] = current
    if (confirmedNow && current.inkAtCommand == InkClipboard.entry?.id) onCopied()
    return current
  }

  @MainThread
  fun revoke(context: Context, noteId: String) {
    val owned = candidates.values.filter { it.noteId == noteId }
    if (owned.isEmpty()) return
    owned.forEach { it.revoked = true }
    retry(context)
  }

  @MainThread
  fun retry(context: Context) {
    if (candidates.values.none { it.revoked || it.timestamp == null }) return
    try {
      val manager = context.getSystemService(ClipboardManager::class.java) ?: return
      val copy = identify(manager) ?: return
      if (!copy.revoked || candidates[copy.token] !== copy) return
      if (Build.VERSION.SDK_INT >= 28) manager.clearPrimaryClip()
      else manager.setPrimaryClip(ClipData.newPlainText("", ""))
      // Anche clear può non avere effetto senza lanciare eccezioni. La prossima descrizione
      // leggibile farà decadere il contrassegno se il sistema ha svuotato o sostituito la copia.
    } catch (_: RuntimeException) {
      // Si riprova al ritorno del focus.
    }
  }

  internal class Scoped(
    val delegate: Clipboard,
    val noteId: String,
    val protected: () -> Boolean,
    private val allowed: () -> Boolean,
  ) : Clipboard by delegate {
    var active = true

    fun canUse() = active && allowed()

    override suspend fun getClipEntry(): ClipEntry? = withContext(Dispatchers.Main.immediate) {
      if (canUse()) delegate.getClipEntry() else null
    }

    override suspend fun setClipEntry(clipEntry: ClipEntry?) {
      withContext(Dispatchers.Main.immediate) {
        if (!canUse()) return@withContext
        val data = clipEntry?.clipData
        val item = data?.takeIf { it.itemCount == 1 }?.getItemAt(0)
        val text = item?.text
        if (text == null || item.uri != null || item.intent != null) {
          delegate.setClipEntry(clipEntry)
          return@withContext
        }
        val sensitive = protected() || data.description.extras?.getBoolean(SENSITIVE) == true
        publish(delegate.nativeClipboard, noteId, text, sensitive) { delegate.setClipEntry(ClipEntry(it)) }
      }
    }
  }
}

/** Il controllo avviene al momento della copia, anche prima della prossima ricomposizione. */
@Composable
internal fun NoteClipboardScope(
  noteId: String,
  protected: () -> Boolean,
  allowed: () -> Boolean = { true },
  content: @Composable () -> Unit,
) {
  val outer = LocalClipboard.current
  val delegate = (outer as? NoteTextClipboard.Scoped)?.delegate ?: outer
  val current = rememberUpdatedState(protected)
  val permitted = rememberUpdatedState(allowed)
  val clipboard = remember(delegate, noteId) {
    NoteTextClipboard.Scoped(delegate, noteId, { current.value() }, { permitted.value() })
  }
  DisposableEffect(clipboard) {
    clipboard.active = true
    onDispose { clipboard.active = false }
  }
  CompositionLocalProvider(LocalClipboard provides clipboard, content = content)
}

/** Anche i pulsanti «Copia» dei fogli usano la stessa provenienza e lo stesso controllo delle selezioni. */
@Composable
internal fun noteTextCopy(noteId: String, sensitive: Boolean): (String) -> Boolean {
  val context = LocalContext.current
  val owner = LocalClipboard.current as? NoteTextClipboard.Scoped
  return { text ->
    (owner == null || owner.canUse() && owner.noteId == noteId) &&
      NoteTextClipboard.copy(context, noteId, text, sensitive || owner?.protected?.invoke() == true)
  }
}
