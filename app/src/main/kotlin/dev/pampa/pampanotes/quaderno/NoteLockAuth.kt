package dev.pampa.pampanotes.quaderno

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import dev.antigravity.fluidengine.security.FluidSystemAuthenticator
import dev.antigravity.fluidengine.vault.VaultAuthResult
import dev.pampa.pampanotes.core.quaderno.search.SearchFieldKind
import dev.pampa.pampanotes.core.quaderno.search.SearchHit
import dev.pampa.pampanotes.core.quaderno.search.SearchPosition
import dev.pampa.pampanotes.core.quaderno.search.SearchText

/** Esito della verifica biometrica o PIN per una nota bloccata (D54). */
internal enum class NoteAuthOutcome {
  SUCCESS,
  CANCELLED,
  UNAVAILABLE,
  FAILED,
}

/**
 * D54 · Cucitura di autenticazione per singola nota: in produzione usa [FluidSystemAuthenticator] di `engine-security`
 * (impronta, volto o blocco schermo su Android 8–16); nelle prove accetta un finto deterministico.
 */
internal fun interface NoteAuthenticator {
  suspend fun authenticate(title: String, subtitle: String?): NoteAuthOutcome
}

internal fun Context.findActivity(): Activity? {
  var cursor: Context? = this
  while (cursor is ContextWrapper) {
    if (cursor is Activity) return cursor
    cursor = cursor.baseContext
  }
  return cursor as? Activity
}

/** Il PIN di sistema può avviare una Activity propria, soprattutto su Android 8–10. */
internal class SystemNoteAuthenticator(private val activity: Activity?) : NoteAuthenticator {
  fun returningFromCredential(): Boolean = activity is QuadernoActivity && !activity.isFinishing &&
    !activity.isDestroyed && activity.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)

  override suspend fun authenticate(title: String, subtitle: String?): NoteAuthOutcome {
    val host = activity ?: return NoteAuthOutcome.UNAVAILABLE
    return when (FluidSystemAuthenticator(host).authenticateUser(title, subtitle)) {
      VaultAuthResult.Success -> NoteAuthOutcome.SUCCESS
      VaultAuthResult.Cancelled, VaultAuthResult.Fallback -> NoteAuthOutcome.CANCELLED
      is VaultAuthResult.Unavailable -> NoteAuthOutcome.UNAVAILABLE
      is VaultAuthResult.Failed -> NoteAuthOutcome.FAILED
    }
  }
}

@Composable
internal fun rememberNoteAuthenticator(): NoteAuthenticator {
  val context = LocalContext.current
  return remember(context) { SystemNoteAuthenticator(context.findActivity()) }
}

/** N5 · Salto diretto a una nota, pagina e punto trovati dalla ricerca, con «Trova» precompilato. */
internal data class SearchJump(
  val noteId: String,
  val query: String,
  val field: SearchFieldKind,
  val pageIndex: Int? = null,
  val pageId: String? = null,
  val matchStart: Int? = null,
  val matchEnd: Int? = null,
  val recordingId: String? = null,
  val timeMs: Long? = null,
  val position: SearchPosition? = null,
  val readingOnly: Boolean = false,
) {
  companion object {
    fun fromHit(hit: SearchHit, query: String, readingOnly: Boolean = false): SearchJump = SearchJump(
      noteId = hit.noteId,
      query = query.trim().takeIf { it.length <= SearchText.MAX_QUERY_LENGTH }.orEmpty(),
      field = hit.field,
      pageIndex = hit.pageIndex,
      pageId = hit.pageId,
      matchStart = hit.matchStart,
      matchEnd = hit.matchEnd,
      recordingId = hit.recordingId,
      timeMs = hit.timeMs,
      position = hit.position,
      readingOnly = readingOnly,
    )
  }
}
