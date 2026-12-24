package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import androidx.core.content.FileProvider
import dev.pampa.pampanotes.core.quaderno.ink.InkClip
import dev.pampa.pampanotes.core.quaderno.model.Asset
import dev.pampa.pampanotes.quaderno.media.NotebookImages
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.resume
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * La voce interna nasce al comando, prima del lavoro sui file. Solo il PNG finito può passare al FileProvider.
 * Taglio, sostituzione, revoca e pubblicazione controllano la stessa voce sotto lo stesso monitor.
 */
internal object InkClipboard {
  class Entry internal constructor(
    internal val app: Application,
    val noteId: String,
    val content: InkClip.Content,
    val protectedNote: Boolean,
    internal val unavailable: Set<String>,
    internal val clipboard: ClipboardManager?,
    /** Its name in [KeptCut]. The files of this one are its own also when the same cut comes back twice. */
    internal val keptAs: String = UUID.randomUUID().toString(),
  ) {
    internal val id = UUID.randomUUID().toString()
    internal val originals = File(originalsDirectory(app), id)
    internal val png = File(directory(app), "selezione-$id.png")
    internal var uri: Uri? = null
    internal var stamp: Stamp? = null
    internal var unconfirmed: Stamp? = null
    internal val jobs = SupervisorJob()
    internal val started = AtomicBoolean()
    /** Taken away from its page, and not only copied. */
    @Volatile internal var cut = false
    /** It has come back from [KeptCut]: only the note from which it was taken can have it. */
    internal var own = false
    internal val done = CompletableDeferred<Unit>()
    private val lost = ConcurrentHashMap.newKeySet<String>()
    private val copied = ConcurrentHashMap<String, File>()
    val files: Map<String, File> get() = copied
    val assets = content.images.map { it.asset }.distinctBy { it.sha256 }

    init {
      if (assets.isEmpty()) done.complete(Unit)
    }

    val isCurrent: Boolean get() = entry === this
    val settled: Boolean get() = done.isCompleted
    val ready: Boolean get() = isCurrent && settled && assets.all(::hasFile)

    fun hasFile(asset: Asset): Boolean = isCurrent && !lost(asset.sha256) &&
      files[asset.sha256]?.let { it.isFile && it.length() == asset.bytes } == true

    fun lost(sha256: String) = sha256 in lost

    internal fun markLost(sha256: String) {
      lost += sha256
    }

    internal fun remember(asset: Asset, file: File) = synchronized(InkClipboard) {
      if (isCurrent) copied[asset.sha256] = file else file.delete()
    }

    internal fun revoke() {
      copied.clear()
      jobs.cancel()
      done.complete(Unit)
    }

    fun whenSettled(handler: Handler, action: () -> Unit) {
      done.invokeOnCompletion { handler.post(action) }
    }
  }

  internal data class Stamp(val token: String, val mime: String, val timestamp: Long? = null) {
    fun matches(description: ClipDescription): Boolean =
      description.hasMimeType(mime) && description.extras?.getString(TOKEN) == token &&
        (timestamp == null || timestamp == description.timestamp)
  }

  @Volatile var entry: Entry? = null
    private set

  /** Anche un renderer di Condividi catturato prima della revoca deve fermarsi. */
  @Volatile var revocation = 0L
    private set

  @OptIn(ExperimentalCoroutinesApi::class)
  private val serial = Dispatchers.IO.limitedParallelism(1)
  @OptIn(ExperimentalCoroutinesApi::class)
  private val transfers = Dispatchers.IO.limitedParallelism(2)
  /** In the order in which they are asked, and never behind the picture for the other apps. */
  @OptIn(ExperimentalCoroutinesApi::class)
  private val cuts = Dispatchers.IO.limitedParallelism(1)
  private val pending = AtomicInteger()
  private val swept = AtomicBoolean(false)
  val idle: Boolean get() = pending.get() == 0

  fun directory(context: Context) = File(context.cacheDir, "clipboard")
  private fun originalsDirectory(context: Context) = File(context.cacheDir, "clipboard-originals")
  fun pasteDirectory(context: Context) = File(context.cacheDir, "clipboard-paste")

  fun sweepOnce(context: Context) {
    if (!swept.compareAndSet(false, true)) return
    val app = context.applicationContext ?: context
    launch {
      directory(app).listFiles()?.forEach { if (it != entry?.png) deleteQuietly(it) }
      originalsDirectory(app).listFiles()?.forEach { if (it != entry?.originals) deleteQuietly(it) }
      deleteQuietly(pasteDirectory(app))
    }
  }

  fun sweepCuts(context: Context, exists: (String) -> Boolean) {
    val app = context.applicationContext as Application
    launch(cuts) { KeptCut.sweep(app, exists = exists) }
  }

  private fun launch(owner: Entry? = null, transfer: Boolean = false, block: suspend () -> Unit) =
    launch(if (transfer) transfers else serial, owner, block)

  private fun launch(dispatcher: kotlinx.coroutines.CoroutineDispatcher, owner: Entry? = null, block: suspend () -> Unit) {
    pending.incrementAndGet()
    CoroutineScope(dispatcher + (owner?.jobs ?: SupervisorJob())).launch { block() }
      .invokeOnCompletion { pending.decrementAndGet() }
  }

  fun copy(context: Context, noteId: String, content: InkClip.Content, picture: (() -> Bitmap?)?): Entry =
    copy(context, noteId, content, picture, protectedNote = false)

  /**
   * Prenota subito gli appunti con una voce vuota, sensibile e univoca. Un'assenza di dati leggibili (anche
   * per perdita del focus) non è mai una prova di proprietà. Nessuna cancellazione tardiva su errore di resa.
   */
  @Synchronized fun copy(
    context: Context, noteId: String, content: InkClip.Content, picture: (() -> Bitmap?)?,
    protectedNote: Boolean, unavailable: Set<String> = emptySet(),
  ): Entry {
    val app = context.applicationContext as Application
    val clipboard = if (Looper.myLooper() != null) {
      try { app.getSystemService(ClipboardManager::class.java) } catch (_: RuntimeException) { null }
    } else null
    val next = Entry(app, noteId, content, protectedNote, unavailable.toSet(), clipboard)
    retire(async = true)
    entry = next
    if (clipboard != null) try {
      write(next, clipboard, null)
    } catch (_: RuntimeException) {
      // La copia interna è possibile anche se Android rifiuta l'accesso.
    }
    if (!protectedNote && picture != null) publish(next, { true }, {}) { picture() }
    return next
  }

  // Android può ignorare setPrimaryClip senza eccezione. Mantieni la prenotazione fino alla conferma
  // positiva del nuovo contrassegno e del tipo. La scrittura incerta vale solo per una futura revoca.
  private fun write(entry: Entry, clipboard: ClipboardManager, uri: Uri?): Boolean {
    val mime = if (uri == null) ClipDescription.MIMETYPE_TEXT_PLAIN else "image/png"
    val token = UUID.randomUUID().toString()
    val description = ClipDescription("Quaderno", arrayOf(mime))
    description.extras = PersistableBundle().apply {
      putBoolean("android.content.extra.IS_SENSITIVE", true)
      putString(TOKEN, token)
    }
    val candidate = Stamp(token, mime)
    entry.unconfirmed = candidate
    clipboard.setPrimaryClip(ClipData(description, if (uri == null) ClipData.Item("") else ClipData.Item(uri)))
    val actual = clipboard.primaryClipDescription ?: return false
    if (!entry.isCurrent || !candidate.matches(actual)) return false
    entry.stamp = candidate.copy(timestamp = actual.timestamp)
    entry.unconfirmed = null
    pendingClear = emptyList()
    return true
  }

  private fun owns(entry: Entry): Boolean = try {
    // After a restart the mark is the one of a copy which nobody remembers: it is enough that nothing else has been copied since.
    if (entry.own) entry.clipboard?.primaryClipDescription?.extras?.getString(TOKEN) != null
    else entry.clipboard?.primaryClipDescription?.let { entry.stamp?.matches(it) } == true
  } catch (_: RuntimeException) {
    false
  }

  // Una revoca può arrivare mentre la finestra si sta chiudendo. Non trattenere la vista o il PNG in coda.
  private suspend fun onMain(action: () -> Unit) = suspendCancellableCoroutine { continuation ->
    val main = Handler(Looper.getMainLooper())
    val publish = Runnable {
      if (continuation.isActive) {
        try { action() } finally { continuation.resume(Unit) }
      }
    }
    if (main.post(publish)) continuation.invokeOnCancellation { main.removeCallbacks(publish) }
    else continuation.cancel()
  }

  /** La preparazione è su IO. L'ultima lettura e la scrittura seguono lo stesso ordine dei comandi del testo. */
  fun publish(entry: Entry, allowed: () -> Boolean, unavailable: () -> Unit, picture: suspend () -> Bitmap?) {
    if (entry.protectedNote || !entry.isCurrent) return
    launch(entry) {
      var published = false
      try {
        val uri = try {
          if (!entry.isCurrent || entry.stamp == null) null else picture()?.let { image ->
            try {
              if (!entry.isCurrent) return@let null
              entry.png.parentFile?.mkdirs()
              entry.png.outputStream().buffered().use {
                check(image.compress(Bitmap.CompressFormat.PNG, 100, it))
              }
              FileProvider.getUriForFile(entry.app, "${entry.app.packageName}.fileprovider", entry.png)
            } finally { image.recycle() }
          }
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (_: Exception) {
          null
        } catch (_: OutOfMemoryError) {
          null
        }
        onMain {
          synchronized(this@InkClipboard) {
            if (!entry.isCurrent) return@synchronized
            if (uri != null && allowed() && owns(entry)) try {
              entry.uri = uri
              published = write(entry, requireNotNull(entry.clipboard), uri)
            } catch (_: RuntimeException) {
              // L'originale resta negli appunti dell'app.
            }
            if (!published && entry.isCurrent) {
              if (entry.uri != null) {
                revokeUri(entry)
                entry.unconfirmed?.let { pendingClear = listOf(it) }
              }
              unavailable()
            }
          }
        }
      } finally {
        if (!published) entry.png.delete()
      }
    }
  }

  /** Copia verificata dall'archivio privato. Ogni voce ha la sua cartella, anche per due copie della stessa foto. */
  fun fill(context: Context, entry: Entry, copy: suspend (Asset, File) -> Unit) {
    if (entry.settled || !entry.isCurrent || !entry.started.compareAndSet(false, true)) return
    val directory = File(originalsDirectory(context.applicationContext ?: context), entry.id)
    launch(entry, transfer = true) {
      try {
        var budget = MAX_TOTAL_BYTES
        for (asset in entry.assets) {
          if (!entry.isCurrent) break
          if (asset.sha256 in entry.unavailable || !DIGEST.matches(asset.sha256) ||
            asset.bytes !in 1..minOf(NotebookImages.MAX_BYTES, budget)) {
            entry.markLost(asset.sha256)
            continue
          }
          budget -= asset.bytes
          val partial = File(directory, "${asset.sha256}.part")
          try {
            directory.mkdirs()
            copy(asset, partial)
            val file = File(directory, asset.sha256)
            if (entry.isCurrent && partial.length() == asset.bytes && partial.renameTo(file)) {
              entry.remember(asset, file)
            } else entry.markLost(asset.sha256)
          } catch (cancelled: CancellationException) {
            entry.markLost(asset.sha256)
            throw cancelled
          } catch (_: Exception) {
            entry.markLost(asset.sha256)
          } finally {
            partial.delete()
          }
        }
      } finally {
        if (!entry.isCurrent) deleteQuietly(directory)
        entry.done.complete(Unit)
      }
    }
  }

  @Synchronized fun preferred(context: Context): Boolean {
    val current = entry ?: return false
    return current.app.packageName == context.packageName && owns(current)
  }

  @Synchronized fun cutIfCurrent(entry: Entry, photos: Set<Asset> = emptySet(), cut: () -> Boolean): Boolean {
    if (!entry.isCurrent || !entry.settled || !photos.all(entry::hasFile) || !owns(entry)) return false
    entry.cut = true
    // On its way to the disk before the note is without it.
    val files = photos.associate { it.sha256 to entry.files.getValue(it.sha256) }
    launch(cuts) { KeptCut.write(entry.app, entry.noteId, entry.keptAs, entry.content, files) }
    val done = cut()
    // Only now is it the last cut of this note. One which the page has refused has taken nothing away.
    launch(cuts) { if (done) KeptCut.keepOnly(entry.app, entry.noteId, entry.keptAs) else KeptCut.clear(entry.app, entry.noteId, entry.keptAs) }
    if (!done) entry.cut = false
    return true
  }

  /** It is in a note again, and that note has been saved with it. */
  fun placed(entry: Entry) = launch(cuts) { KeptCut.clear(entry.app, entry.noteId, entry.keptAs) }

  /** The note has been deleted for good, and what was taken from it with it. */
  @Synchronized fun noteGone(context: Context, noteId: String) {
    val app = context.applicationContext as Application
    if (entry?.cut == true && entry?.noteId == noteId) retire(async = true)
    launch(cuts) { KeptCut.clear(app, noteId) }
  }

  /**
   * What was taken away from [noteId] and never put anywhere, because the app was closed or the note was covered, is there to be pasted in
   * that note. [stillThere] says if it has gone back to its page by itself, with an undo. [allowed] is asked on the screen's thread at the
   * very moment in which it comes back: the note is open, and can be seen.
   */
  fun restore(context: Context, noteId: String, stillThere: (Set<String>) -> Boolean, allowed: () -> Boolean) {
    val app = context.applicationContext as Application
    launch(cuts) {
      if (entry != null) return@launch
      val cut = KeptCut.read(app, noteId) ?: return@launch
      // An undo which has not been saved yet, or which can be redone: it stays on the disk, and is not offered twice.
      if (stillThere(cut.ids)) return@launch
      var next: Entry? = null
      onMain {
        synchronized(this@InkClipboard) {
          if (entry != null || !allowed()) return@synchronized
          val clipboard = try { app.getSystemService(ClipboardManager::class.java) } catch (_: RuntimeException) { null }
          next = Entry(app, noteId, cut.content, true, emptySet(), clipboard, cut.name).also {
            it.cut = true
            it.own = true
            entry = it
          }
        }
      }
      next?.let { fill(app, it) { asset, file -> cut.copy(asset, file) } }
    }
  }

  /** Who leaves the note leaves there what only that note can have. It is still on the disk. */
  @Synchronized fun leave(noteId: String) {
    if (entry?.own == true && entry?.noteId == noteId) retire(async = true)
  }

  /** Chiamato dal testo dopo una scrittura riuscita. Non tocca la nuova voce di sistema. */
  @Synchronized fun copiedText() = retire(async = true)

  fun clear(context: Context) = clear(context, async = false)
  fun clearAsync(context: Context) = clear(context, async = true)

  private var pendingClear = emptyList<Stamp>()

  @Synchronized private fun clear(context: Context, async: Boolean) {
    revocation++
    val last = entry
    retire(async)
    if (last != null) pendingClear = pendingClear + listOfNotNull(last.stamp, last.unconfirmed)
    retry(context)
  }

  /** Senza focus Android può nascondere la descrizione. Si conserva soltanto il contrassegno casuale. */
  @Synchronized fun retry(context: Context) {
    if (pendingClear.isEmpty()) return
    try {
      val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
      val description = clipboard.primaryClipDescription ?: return
      val ours = pendingClear.firstOrNull { it.matches(description) }
      // Fissa la data alla prima conferma leggibile. Una ripubblicazione successiva è una nuova copia.
      pendingClear = listOfNotNull(ours?.copy(timestamp = description.timestamp))
      if (ours == null) return
      if (Build.VERSION.SDK_INT >= 28) clipboard.clearPrimaryClip()
      else clipboard.setPrimaryClip(ClipData.newPlainText("", ""))
    } catch (_: RuntimeException) {
      // Il permesso URI è già revocato. Si riprova al ritorno del focus.
    }
  }

  private fun retire(async: Boolean) {
    val last = entry ?: return
    entry = null
    last.revoke()
    revokeUri(last)
    fun remove() {
      last.png.delete()
      deleteQuietly(last.originals)
    }
    // The photos of a cut are read while it is written to the disk: they go after that, and not before.
    if (async) launch(if (last.cut) cuts else serial) { remove() } else remove()
  }

  private fun revokeUri(entry: Entry) {
    val uri = entry.uri ?: return
    entry.uri = null
    try { entry.app.revokeUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (_: RuntimeException) {}
  }

  private fun deleteQuietly(file: File) {
    file.listFiles()?.forEach { deleteQuietly(it) }
    file.delete()
  }

  private const val TOKEN = "dev.pampa.pampanotes.quaderno.INK_COPY"
  private val DIGEST = Regex("[0-9a-f]{64}")
  internal const val MAX_TOTAL_BYTES = 512L shl 20
}
