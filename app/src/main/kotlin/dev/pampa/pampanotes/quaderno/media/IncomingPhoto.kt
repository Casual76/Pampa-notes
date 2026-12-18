package dev.pampa.pampanotes.quaderno.media

import android.app.Activity
import android.content.ClipData
import android.content.ClipDescription
import android.content.ContentResolver
import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import android.view.DragEvent
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputContentInfo
import dev.pampa.pampanotes.core.quaderno.editing.PhotoCursor
import java.io.Closeable

/** Ownership of the temporary read permission follows the asynchronous copy. */
internal class IncomingPhoto(
  val uri: Uri,
  private val release: () -> Unit = {},
) : Closeable {
  // Only pasting while typing carries a cursor. Drops and the photo picker retain sheet coordinates.
  var cursor: PhotoCursor? = null
  // Gli appunti e la tastiera mirano alla pagina attiva. Il selettore e il trascinamento
  // hanno invece una destinazione esplicita, anche quando si naviga durante la copia.
  var paste: Boolean = false
    private set
  var destinationAvailable: () -> Boolean = { true }
  private var offered = false
  private var closed = false

  fun offer(accept: (IncomingPhoto) -> Boolean): Boolean {
    if (closed || offered) return false
    offered = true
    var taken = false
    try {
      taken = accept(this)
      return taken
    } finally {
      if (!taken) close()
    }
  }

  override fun close() {
    if (closed) return
    closed = true
    try {
      release()
    } catch (_: SecurityException) {
      // The provider may already have revoked the read permission.
    }
  }

  companion object {
    const val MIME = "image/*"

    private fun supported(description: ClipDescription, uri: Uri): Boolean =
      description.hasMimeType(MIME) && uri.scheme == ContentResolver.SCHEME_CONTENT && !uri.authority.isNullOrBlank()

    fun fromClip(clip: ClipData): IncomingPhoto? {
      if (clip.itemCount != 1) return null
      val item = clip.getItemAt(0)
      val uri = item.uri ?: return null
      if (item.intent != null || !supported(clip.description, uri)) return null
      return IncomingPhoto(uri).apply { paste = true }
    }

    fun fromKeyboard(content: InputContentInfo, flags: Int): IncomingPhoto? {
      if (!supported(content.description, content.contentUri)) return null
      val request = flags and InputConnection.INPUT_CONTENT_GRANT_READ_URI_PERMISSION != 0
      if (request) {
        try {
          content.requestPermission()
        } catch (_: SecurityException) {
          return null
        }
      }
      return IncomingPhoto(content.contentUri) { if (request) content.releasePermission() }.apply { paste = true }
    }

    fun fromDrop(context: Context, event: DragEvent): IncomingPhoto? {
      if (event.action != DragEvent.ACTION_DROP) return null
      val photo = fromClip(event.clipData ?: return null) ?: return null
      var owner = context
      while (owner is ContextWrapper && owner !is Activity) owner = owner.baseContext
      val activity = owner as? Activity ?: return null
      val permission = try {
        activity.requestDragAndDropPermissions(event)
      } catch (_: SecurityException) {
        return null
      }
      return IncomingPhoto(photo.uri) { permission?.release() }
    }
  }
}
