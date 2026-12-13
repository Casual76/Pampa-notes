package dev.pampa.pampanotes.quaderno

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import androidx.core.content.FileProvider
import dev.pampa.pampanotes.core.quaderno.ink.InkClip
import dev.pampa.pampanotes.core.quaderno.model.Asset
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * N1 · Gli appunti dei tratti e delle foto, per tutto il processo: si copia in una nota e si incolla in un'altra con la
 * stessa punta, colore, spessore, nastro e posizioni relative ([InkClip]). Le foto viaggiano coi loro file, copiati a parte
 * da chi conosce l'archivio della nota ([fill]): ognuna finisce copiata o persa ([Entry.settled]), mai in sospeso per
 * sempre, e chi incolla porta i tratti anche quando una foto non è arrivata.
 *
 * Per le altre app va negli appunti di sistema un'immagine PNG della selezione, segnata come sensibile (la tastiera non la
 * tiene nella cronologia e Android non la mostra in anteprima). Se l'immagine non c'è (una nota che non la offre, un
 * errore), gli appunti di sistema si svuotano: «Incolla» incolla i tratti appena copiati, non quello che c'era prima. Se
 * poi qualcuno copia altro, vince quello: l'ultima cosa copiata.
 *
 * Tutto il lavoro coi file e l'immagine sta fuori dal thread principale, in fila ([serial]), così due copie ravvicinate
 * finiscono nell'ordine in cui sono nate.
 */
internal object InkClipboard {
  class Entry internal constructor(
    val noteId: String,
    val content: InkClip.Content,
    internal val clipboard: ClipboardManager? = null,
  ) {
    internal val id = SEQUENCE.incrementAndGet()
    /** I file delle foto copiate, per impronta. */
    val files: MutableMap<String, File> = ConcurrentHashMap()
    private val lost: MutableSet<String> = ConcurrentHashMap.newKeySet()
    val assets: List<Asset> = content.images.map { it.asset }.distinctBy { it.sha256 }
    internal val label = "Quaderno ${System.nanoTime()}"
    internal val systemDone = AtomicBoolean(false)
    @Volatile internal var previousClip: Pair<String?, Long>? = null
    private val done = AtomicBoolean(assets.isEmpty())
    private val waiting = ArrayList<() -> Unit>()

    /** Ogni foto è copiata o persa: da qui in poi incollare non aspetta più. */
    val settled: Boolean get() = done.get()
    val ready: Boolean get() = assets.all { files[it.sha256]?.isFile == true }

    /** La foto non è arrivata e non arriverà (non era su questo dispositivo, la nota non c'è più, un errore). */
    fun lost(sha256: String) = sha256 in lost

    internal fun markLost(sha256: String) {
      lost += sha256
    }

    internal fun settle() {
      synchronized(waiting) {
        waiting.forEach { it() }
        waiting.clear()
        done.set(true)
      }
    }

    /** [action] sul thread di [handler] quando ogni foto è copiata o persa (subito, se lo è già). */
    fun whenSettled(handler: Handler, action: () -> Unit) {
      synchronized(waiting) {
        if (!done.get()) {
          waiting += { handler.post(action) }
          return
        }
      }
      handler.post(action)
    }
  }

  private val SEQUENCE = AtomicLong()

  @Volatile var entry: Entry? = null
    private set

  @OptIn(ExperimentalCoroutinesApi::class)
  private val serial = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
  private val work = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private val pending = AtomicInteger()
  private val swept = AtomicBoolean(false)

  /** Nessun lavoro coi file o con gli appunti di sistema è ancora in corso. */
  val idle: Boolean get() = pending.get() == 0

  /** I file degli appunti stanno qui (anche la PNG per le altre app), nella cache: il sistema li può togliere. */
  fun directory(context: Context) = File(context.cacheDir, DIRECTORY)

  /** Le copie fatte per un incolla in attesa di salvataggio. */
  fun pasteDirectory(context: Context) = File(context.cacheDir, PASTE_DIRECTORY)

  /**
   * Una volta per processo, prima di qualunque copia: i file di un processo di prima non hanno più una voce né un
   * incolla che li aspetti.
   */
  fun sweepOnce(context: Context) {
    if (!swept.compareAndSet(false, true)) return
    val app = context.applicationContext ?: context
    launch(serial) {
      if (entry == null) deleteQuietly(directory(app))
      deleteQuietly(pasteDirectory(app))
    }
  }

  private fun launch(scope: CoroutineScope, block: suspend () -> Unit) {
    pending.incrementAndGet()
    scope.launch {
      try { block() } finally { pending.decrementAndGet() }
    }
  }

  /**
   * Mette [content] negli appunti dell'app, subito. In fila: toglie i file delle copie di prima e mette negli appunti
   * di sistema l'immagine che [picture] disegna; senza immagine (`null`, o un errore) li svuota.
   */
  fun copy(context: Context, noteId: String, content: InkClip.Content, picture: (() -> Bitmap?)?): Entry {
    val app = context.applicationContext ?: context
    // ClipboardManager si ottiene sul thread principale (o su un thread con Looper), mai per la prima volta su IO.
    val clipboard = if (Looper.myLooper() != null) {
      try { app.getSystemService(ClipboardManager::class.java) } catch (_: Exception) { null }
    } else null
    val entry = Entry(noteId, content, clipboard)
    this.entry = entry
    launch(serial) {
      val directory = directory(app)
      directory.listFiles()?.forEach { if (it.name != entryFolder(entry)) deleteQuietly(it) }
      val image = try { picture?.invoke() } catch (_: RuntimeException) { null } catch (_: OutOfMemoryError) { null }
      try {
        if (this.entry === entry) {
          if (image == null || !offer(app, directory, entry, image)) clearSystem(entry)
        }
      } finally {
        image?.recycle()
        entry.systemDone.set(true)
      }
    }
    return entry
  }

  private fun entryFolder(entry: Entry) = "copia-${entry.id}"

  private fun offer(context: Context, directory: File, entry: Entry, image: Bitmap): Boolean = try {
    directory.mkdirs()
    val file = File(directory, "selezione-${entry.id}.png")
    file.outputStream().use { if (!image.compress(Bitmap.CompressFormat.PNG, 100, it)) error("PNG") }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val description = ClipDescription(entry.label, arrayOf(PNG))
    // Android 13 e la tastiera: niente cronologia, niente anteprima (lo stesso segno degli inviti agli ospiti).
    description.extras = PersistableBundle().apply { putBoolean(SENSITIVE, true) }
    val clipboard = entry.clipboard ?: return false
    clipboard.setPrimaryClip(ClipData(description, ClipData.Item(uri)))
    true
  } catch (_: Exception) {
    false
  }

  /** Gli appunti di sistema non hanno più quello che c'era prima della nostra copia, né una nostra immagine. */
  private fun clearSystem(entry: Entry) {
    val clipboard = entry.clipboard ?: return
    val prior = try {
      if (clipboard.hasPrimaryClip()) clipboard.primaryClipDescription else null
    } catch (_: Exception) {
      null
    }
    try {
      if (Build.VERSION.SDK_INT >= 28) clipboard.clearPrimaryClip()
      else {
        val description = ClipDescription(entry.label, arrayOf(ClipDescription.MIMETYPE_TEXT_PLAIN))
        description.extras = PersistableBundle().apply { putBoolean(SENSITIVE, true) }
        clipboard.setPrimaryClip(ClipData(description, ClipData.Item("")))
      }
    } catch (_: Exception) {
      // L3 · Se il sistema non lascia svuotare gli appunti, ricorda cosa c'era così i nostri tratti restano preferiti.
      if (prior != null) entry.previousClip = prior.label?.toString() to prior.timestamp
    }
  }

  /**
   * Copia in sottofondo i file delle foto di [entry] con [copy] (chi conosce l'archivio della nota), ognuna nella
   * cartella della sua voce. Una foto che non si copia è persa, e lo si ricorda; alla fine la voce si chiude. Vive col
   * processo, non con la pagina: si può copiare, chiudere la nota e incollare in un'altra.
   */
  fun fill(context: Context, entry: Entry, copy: suspend (Asset, File) -> Unit) {
    if (entry.assets.isEmpty()) {
      entry.settle()
      return
    }
    val directory = File(directory(context.applicationContext ?: context), entryFolder(entry))
    launch(work) {
      try {
        for (asset in entry.assets) {
          if (this.entry !== entry) {
            entry.markLost(asset.sha256)
            continue
          }
          val partial = File(directory, "${asset.sha256}.part")
          try {
            directory.mkdirs()
            copy(asset, partial)
            if (this.entry !== entry) {
              partial.delete()
              entry.markLost(asset.sha256)
              continue
            }
            val done = File(directory, asset.sha256)
            if (partial.renameTo(done)) {
              if (this.entry === entry) entry.files[asset.sha256] = done
              else {
                done.delete()
                entry.markLost(asset.sha256)
              }
            } else {
              partial.delete()
              entry.markLost(asset.sha256)
            }
          } catch (cancelled: CancellationException) {
            partial.delete()
            entry.markLost(asset.sha256)
            throw cancelled
          } catch (_: Exception) {
            partial.delete()
            entry.markLost(asset.sha256)
          }
        }
      } finally {
        entry.settle()
      }
    }
  }

  /**
   * Gli appunti di sistema hanno ancora i nostri tratti (la loro immagine, o li abbiamo svuotati noi, o la nostra copia
   * non è ancora arrivata lì): «Incolla» incolla i tratti.
   */
  fun preferred(context: Context): Boolean {
    val entry = entry ?: return false
    if (!entry.systemDone.get()) return true
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return true
    val description = try {
      if (!clipboard.hasPrimaryClip()) return true
      clipboard.primaryClipDescription
    } catch (_: SecurityException) {
      null
    } ?: return true
    if (description.label?.toString() == entry.label) return true
    val prior = entry.previousClip
    return prior != null && description.label?.toString() == prior.first && description.timestamp == prior.second
  }

  /** Chi esce dall'account, o cambia account: niente resta negli appunti dell'app, né la nostra immagine in quelli di sistema. */
  fun clear(context: Context) {
    val app = context.applicationContext ?: context
    clearMemoryAndSystem(app)
    deleteQuietly(directory(app))
  }

  /** L3 · Variante non bloccante per il thread principale: svuota subito memoria e appunti di sistema, e ripulisce i file su `serial`. */
  fun clearAsync(context: Context) {
    val app = context.applicationContext ?: context
    clearMemoryAndSystem(app)
    launch(serial) {
      if (this.entry == null) deleteQuietly(directory(app))
    }
  }

  private fun clearMemoryAndSystem(app: Context) {
    val last = entry
    entry = null
    last?.settle()
    if (last != null) try {
      val clipboard = last.clipboard
        ?: if (Looper.myLooper() != null) app.getSystemService(ClipboardManager::class.java) else null
      if (clipboard?.primaryClipDescription?.label?.toString() == last.label) {
        if (Build.VERSION.SDK_INT >= 28) clipboard.clearPrimaryClip()
        else {
          val description = ClipDescription("", arrayOf(ClipDescription.MIMETYPE_TEXT_PLAIN))
          description.extras = PersistableBundle().apply { putBoolean(SENSITIVE, true) }
          clipboard.setPrimaryClip(ClipData(description, ClipData.Item("")))
        }
      }
    } catch (_: Exception) {
      // Gli appunti di sistema non si leggono da qui: restano quelli che sono.
    }
  }

  /** Elimina file o cartella senza `FileTreeWalk` (che lancia `AssertionError` se un altro thread cancella intanto). */
  private fun deleteQuietly(file: File) {
    file.listFiles()?.forEach { deleteQuietly(it) }
    file.delete()
  }

  private const val DIRECTORY = "clipboard"
  private const val PASTE_DIRECTORY = "clipboard-paste"
  private const val PNG = "image/png"
  /** `ClipDescription.EXTRA_IS_SENSITIVE`, scritto per esteso: la costante è di Android 13, il segno vale anche prima. */
  private const val SENSITIVE = "android.content.extra.IS_SENSITIVE"
}
