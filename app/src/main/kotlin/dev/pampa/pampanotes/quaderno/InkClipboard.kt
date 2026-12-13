package dev.pampa.pampanotes.quaderno

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import androidx.core.content.FileProvider
import dev.pampa.pampanotes.core.quaderno.ink.InkClip
import dev.pampa.pampanotes.core.quaderno.model.Asset
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * N1 · Gli appunti dei tratti e delle foto, per tutto il processo: si copia in una nota e si incolla in un'altra con la
 * stessa punta, colore, spessore, nastro e posizioni relative ([InkClip]). Le foto viaggiano coi loro file, copiati a parte
 * da chi conosce l'archivio della nota ([Entry.files]): finché non ci sono, un'altra nota non le può ricevere.
 *
 * Per le altre app va negli appunti di sistema un'immagine PNG della selezione. Se poi qualcuno copia altro (testo, una
 * foto da un'altra app), gli appunti di sistema non sono più i nostri e «Incolla» con la tastiera incolla quello: vince
 * l'ultima cosa copiata.
 */
internal object InkClipboard {
  class Entry(val noteId: String, val content: InkClip.Content) {
    /** I file delle foto copiate, per impronta: si riempie in sottofondo. */
    val files: MutableMap<String, File> = ConcurrentHashMap()
    val assets: List<Asset> = content.images.map { it.asset }.distinctBy { it.sha256 }
    val ready: Boolean get() = assets.all { files[it.sha256]?.isFile == true }
    internal val label = "Quaderno ${System.nanoTime()}"
  }

  @Volatile var entry: Entry? = null
    private set

  /** I file degli appunti stanno qui (anche la PNG per le altre app), nella cache: il sistema li può togliere. */
  fun directory(context: Context) = File(context.cacheDir, DIRECTORY)

  /**
   * Mette [content] negli appunti dell'app e, se c'è, [image] in quelli di sistema. Una copia nuova toglie i file della
   * precedente. Restituisce la voce, a cui chi copia aggiunge i file delle foto.
   */
  fun copy(context: Context, noteId: String, content: InkClip.Content, image: Bitmap?): Entry {
    val entry = Entry(noteId, content)
    val directory = directory(context)
    directory.listFiles()?.forEach { it.deleteRecursively() }
    this.entry = entry
    if (image != null) offer(context, directory, entry, image)
    return entry
  }

  private fun offer(context: Context, directory: File, entry: Entry, image: Bitmap) {
    try {
      directory.mkdirs()
      val file = File(directory, "selezione-${System.currentTimeMillis()}.png")
      file.outputStream().use { if (!image.compress(Bitmap.CompressFormat.PNG, 100, it)) error("PNG") }
      val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
      val description = ClipDescription(entry.label, arrayOf(PNG))
      val clip = ClipData(description, ClipData.Item(uri))
      context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
    } catch (_: Exception) {
      // L'immagine è un di più per le altre app: i tratti restano copiati nell'app.
    }
  }

  private val work = CoroutineScope(SupervisorJob() + Dispatchers.IO)

  /**
   * Copia in sottofondo i file delle foto di [entry] con [copy] (chi conosce l'archivio della nota). Vive col processo,
   * non con la pagina: si può copiare, chiudere la nota e incollare in un'altra.
   */
  fun fill(context: Context, entry: Entry, copy: suspend (Asset, File) -> Unit) {
    if (entry.assets.isEmpty()) return
    val directory = File(directory(context), "assets")
    work.launch {
      for (asset in entry.assets) {
        if (this@InkClipboard.entry !== entry) return@launch
        val partial = File(directory, "${asset.sha256}.part")
        try {
          directory.mkdirs()
          copy(asset, partial)
          val done = File(directory, asset.sha256)
          if (partial.renameTo(done)) entry.files[asset.sha256] = done else partial.delete()
        } catch (cancelled: CancellationException) {
          partial.delete()
          throw cancelled
        } catch (_: Exception) {
          partial.delete()
        }
      }
    }
  }

  /** Gli appunti di sistema hanno ancora l'immagine dei nostri tratti (o niente): «Incolla» incolla i tratti. */
  fun preferred(context: Context): Boolean {
    val entry = entry ?: return false
    val description = try {
      context.getSystemService(ClipboardManager::class.java)?.primaryClipDescription
    } catch (_: SecurityException) {
      null
    } ?: return true
    return description.label?.toString() == entry.label
  }

  /** Per le prove e per chi esce dall'account: niente resta negli appunti dell'app. */
  fun clear(context: Context) {
    entry = null
    directory(context).listFiles()?.forEach { it.deleteRecursively() }
  }

  private const val DIRECTORY = "clipboard"
  private const val PNG = "image/png"
}
