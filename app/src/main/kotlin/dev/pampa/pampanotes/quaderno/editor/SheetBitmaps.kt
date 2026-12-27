package dev.pampa.pampanotes.quaderno.editor

import android.content.Context
import android.graphics.Bitmap
import androidx.core.graphics.createBitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import dev.antigravity.fluidengine.ui.fluid.FluidIcon
import dev.antigravity.fluidengine.ui.fluid.icons.Description
import dev.antigravity.fluidengine.ui.fluid.icons.FluidIcons
import dev.antigravity.fluidengine.ui.fluid.icons.Lock
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.quaderno.library.libraryPreferences
import dev.pampa.pampanotes.core.quaderno.storage.StaleRevision
import kotlinx.coroutines.flow.first
import dev.pampa.pampanotes.core.quaderno.model.Asset
import dev.pampa.pampanotes.core.quaderno.model.DocumentKind
import dev.pampa.pampanotes.core.quaderno.model.NoteInfo
import dev.pampa.pampanotes.core.quaderno.storage.UnsupportedDocument
import dev.pampa.pampanotes.quaderno.documentKindIcon
import dev.pampa.pampanotes.core.quaderno.model.PageImage
import kotlin.math.hypot
import kotlin.math.sqrt
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.ink.InkLayer
import dev.pampa.pampanotes.quaderno.ink.NotebookInkRenderer
import dev.pampa.pampanotes.quaderno.media.NotebookMedia
import dev.pampa.pampanotes.quaderno.media.NotebookPdfReader
import dev.pampa.pampanotes.core.quaderno.model.PdfBackground
import dev.pampa.pampanotes.core.quaderno.model.NotePage
import dev.pampa.pampanotes.core.quaderno.model.paperTint
import dev.pampa.pampanotes.core.quaderno.text.slice
import dev.pampa.pampanotes.quaderno.output.PrintText
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

private data class BitmapKey(val asset: Asset, val index: Int?, val edge: Int = 0)

internal class SheetBitmaps(
  private val id: String,
  private val media: NotebookMedia,
  private val scope: CoroutineScope,
  maxBytes: Int = minOf(40L shl 20, Runtime.getRuntime().maxMemory() / 6).toInt(),
  private val loadPhoto: suspend (Asset, Int, () -> Unit) -> Bitmap = { asset, edge, onLocked ->
    media.photoBitmap(id, asset, edge, onLocked)
  },
) {
  val pdf = NotebookPdfReader(id, media)
  private val cachedEdges = HashMap<Pair<Asset, Int?>, MutableSet<Int>>()
  private val cache = object : LruCache<BitmapKey, Bitmap>(maxBytes) {
    override fun sizeOf(key: BitmapKey, value: Bitmap) = value.allocationByteCount
    override fun entryRemoved(evicted: Boolean, key: BitmapKey, oldValue: Bitmap, newValue: Bitmap?) {
      if (newValue == null) {
        val bucket = cachedEdges[key.asset to key.index]
        bucket?.remove(key.edge)
        if (bucket != null && bucket.isEmpty()) cachedEdges.remove(key.asset to key.index)
      }
    }
  }
  private val active = mutableMapOf<BitmapKey, Job>()
  // Una sola richiesta per foto. Lo scorrimento e l'ingresso in mediaLock si contendono lo stesso flag.
  // Anche il Canvas Compose di «Trasforma selezione» ridisegna al completamento della richiesta osservata.
  private val queuedPhotos = mutableStateMapOf<Asset, AtomicBoolean>()
  private val activePrefetch = mutableSetOf<BitmapKey>()
  private val failed = mutableSetOf<BitmapKey>()
  private val autoRetried = mutableSetOf<Pair<Asset, Int?>>()
  /** Of what is on the sheet now: a broken page further up does not keep the notice over a good one. */
  val hasFailures: Boolean get() = failed.any { it.inSight() }
  private fun BitmapKey.inSight() = if (index != null) isVisiblePdf() else asset in loadableImages
  private var photoPageId: String? = null
  private var visiblePdfs: Set<PdfBackground> = emptySet()
  private var wantedPdfs: Set<PdfBackground> = emptySet()
  private var loadableImages: Set<Asset> = emptySet()
  private var wantedImages: Set<Asset> = emptySet()
  private var activePdfAssets: Set<Asset> = emptySet()
  private var pendingPrefetch: List<NotePage> = emptyList()
  private var missingMedia: Set<String> = emptySet()
  private var paused = false
  private var maxEdge = visibleEdge(1, maxBytes)
  var onFailure: () -> Unit = {}

  // Contatori locali al foglio. Nessun identificativo o riferimento alle bitmap espulse.
  internal var photoRequests = 0L
    private set
  internal var photoCancellations = 0L
    private set
  // Ogni lettura durante il disegno o l'anteprima, incluse le risoluzioni di ripiego.
  internal var photoCacheReadsIncludingFallback = 0L
    private set
  internal val cachedBytes get() = cache.size()
  internal val budgetBytes get() = cache.maxSize()

  @JvmOverloads
  fun bind(page: NotePage, missingMedia: Set<String> = emptySet()) {
    bindVisible(listOf(page), emptyList(), missingMedia)
  }

  /**
   * N2b · Aggiorna l'insieme di pagine visibili e adiacenti da caricare in memoria. I lavori per pagine PDF e foto
   * in coda fuori fascia si annullano subito, le pagine visibili hanno precedenza assoluta sul prefetch, e il prefetch
   * usa un budget ridotto per non sfrattare mai le pagine in vista dalla cache LRU (H1, M3, M4).
   */
  fun bindVisible(
    visible: List<NotePage>,
    prefetch: List<NotePage> = emptyList(),
    missingMedia: Set<String> = emptySet(),
    sheet: NotebookSheet? = null,
    allowPrefetch: Boolean = true,
  ) {
    // Una sola riprova al cambio pagina, anche se due pagine mostrano lo stesso originale.
    // Sullo stesso foglio un ridisegno non deve innescare un ciclo di decodifiche fallite.
    val pageId = sheet?.page?.id ?: visible.firstOrNull()?.id
    if (photoPageId != pageId) {
      photoPageId = pageId
      failed.removeAll { it.index == null }
      autoRetried.removeAll { it.second == null }
    }
    val nextVisible = visible.mapNotNullTo(linkedSetOf()) { it.pdf?.takeUnless { p -> p.asset.sha256 in missingMedia } }
    val nextWanted = LinkedHashSet(nextVisible)
    for (page in prefetch) page.pdf?.takeUnless { it.asset.sha256 in missingMedia }?.let { nextWanted += it }
    val nextLoadable = sheet?.loadableImageAssets ?: buildSet {
      for (page in visible) for (img in page.images) add(img.asset)
    }
    val nextImages = sheet?.wantedImageAssets ?: nextLoadable
    // Il budget copre esattamente le foto che possono partire, comprese le selezionate fuori vista.
    val photoCount = if (missingMedia.isEmpty()) nextLoadable.size else nextLoadable.count { it.sha256 !in missingMedia }
    val nextEdge = visibleEdge(photoCount + nextVisible.size, cache.maxSize())
    val nextAssets = nextWanted.mapTo(hashSetOf()) { it.asset }
    val changed = this.missingMedia != missingMedia
    val oldAssets = activePdfAssets
    pendingPrefetch = if (allowPrefetch) prefetch else emptyList()
    if (visiblePdfs == nextVisible && wantedPdfs == nextWanted && wantedImages == nextImages &&
      loadableImages == nextLoadable && maxEdge == nextEdge && !changed) {
      if (allowPrefetch && sheet != null) enqueuePrefetch(sheet, pendingPrefetch)
      return
    }
    this.missingMedia = missingMedia
    visiblePdfs = nextVisible
    wantedPdfs = nextWanted
    loadableImages = nextLoadable
    wantedImages = nextImages
    activePdfAssets = nextAssets
    // Più ritagli della stessa foto condividono la bitmap. Il prefetch PDF conserva il suo budget separato.
    maxEdge = nextEdge
    // A job cancelled before its first dispatch never runs its finally block.
    active.keys.filterNot { it.canKeep() }.forEach { key ->
      if (key.index == null) {
        // Una decodifica iniziata entra nella LRU anche fuori fascia. La revoca del media ha sempre precedenza.
        // Il bind di AndroidView non deve osservare la coda destinata al Canvas dell’anteprima.
        val queued = Snapshot.withoutReadObservation { queuedPhotos[key.asset] }
        if (queued?.compareAndSet(true, false) == false && key.asset.sha256 !in missingMedia) return@forEach
        Snapshot.withoutReadObservation { queuedPhotos.remove(key.asset) }
        photoCancellations++
      }
      activePrefetch.remove(key)
      active.remove(key)?.cancel()
    }
    val removedAssets = oldAssets - nextAssets
    if (removedAssets.isNotEmpty() || changed && missingMedia.isNotEmpty()) {
      fun obsolete(key: BitmapKey) = key.asset.sha256 in missingMedia ||
        (key.index != null && key.asset in removedAssets)
      cache.snapshot().keys.filter(::obsolete).forEach { cache.remove(it) }
      failed.removeAll(::obsolete)
      autoRetried.removeAll { (asset, index) -> asset.sha256 in missingMedia || (index != null && asset in removedAssets) }
    }
    if (oldAssets.isNotEmpty() && nextAssets.isEmpty()) scope.launch { pdf.release() }
    if (nextVisible.any { bg -> failed.any { it.asset == bg.asset && it.index == bg.index } }) onFailure()
    if (allowPrefetch && sheet != null) enqueuePrefetch(sheet, pendingPrefetch)
  }

  fun pause() {
    paused = true
    pdf.pause()
    val pending = active.values.toList()
    active.clear()
    queuedPhotos.clear()
    activePrefetch.clear()
    pending.forEach { it.cancel() }
    scope.launch { pdf.release() }
  }

  fun resume() {
    paused = false
    pdf.resume()
  }

  private fun BitmapKey.isVisiblePdf() = visiblePdfs.any { it.asset == asset && it.index == index }

  private fun BitmapKey.isWantedPdf() = wantedPdfs.any { it.asset == asset && it.index == index }

  private fun BitmapKey.canStart() = asset.sha256 !in missingMedia &&
    (if (index != null) isWantedPdf() else asset in loadableImages)

  private fun BitmapKey.canKeep() = asset.sha256 !in missingMedia &&
    (if (index != null) isWantedPdf() else asset in wantedImages)

  /** M4 · Trova la bitmap migliore già in cache senza `snapshot()` e aggiorna l'ordine LRU con `cache.get`. */
  private fun bestCached(asset: Asset, index: Int?): Pair<Int, Bitmap>? {
    val edges = cachedEdges[asset to index] ?: return null
    var bestEdge = 0
    for (edge in edges) if (edge > bestEdge) bestEdge = edge
    if (bestEdge == 0) return null
    val bmp = cache.get(BitmapKey(asset, index, bestEdge))
    return if (bmp != null && !bmp.isRecycled) bestEdge to bmp else null
  }

  private fun estimatedPdfBytes(edge: Int): Int = (edge.toLong() * edge.toLong() * 3L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()

  private fun allVisiblePdfsReady(visibleEdge: Int): Boolean {
    for (bg in visiblePdfs) {
      if (failed.any { it.asset == bg.asset && it.index == bg.index }) continue
      val best = bestCached(bg.asset, bg.index)
      if (best == null || best.first < visibleEdge) return false
    }
    return true
  }

  private fun enqueuePrefetch(sheet: NotebookSheet, prefetch: List<NotePage>) {
    if (paused || prefetch.isEmpty() || sheet.scroll.moving || sheet.scroll.dragging) return
    if (sheet.transform == null) return
    val visibleEdge = minOf(maxEdge, 2048)
    // H1 · Le pagine in vista hanno precedenza assoluta: il prefetch parte solo quando tutte le visibili sono già in cache.
    if (!allVisiblePdfsReady(visibleEdge)) return
    if (active.keys.any { k -> k.index != null && k.isVisiblePdf() }) return
    val prefetchCount = prefetch.count { p -> p.pdf?.let { it.asset.sha256 !in missingMedia } == true }
    if (prefetchCount == 0) return
    val totalCount = visiblePdfs.size + prefetchCount
    val edge = minOf(visibleEdge(totalCount, cache.maxSize()), PREFETCH_MAX_EDGE, visibleEdge)
    val budget = (cache.maxSize() * 3L / 4L).toInt()
    var projected = cache.size() + activePrefetch.sumOf { estimatedPdfBytes(it.edge) }
    for (page in prefetch) {
      val bg = page.pdf ?: continue
      if (bg.asset.sha256 in missingMedia) continue
      if (bestCached(bg.asset, bg.index) != null) continue
      val key = BitmapKey(bg.asset, bg.index, edge)
      if (key in active || key in failed) continue
      val cost = estimatedPdfBytes(edge)
      if (projected + cost > budget) break
      projected += cost
      startLoad(sheet, key, isPrefetch = true)
    }
  }

  /** Something in view was asked for while it could not be read yet. */
  private var putOff = false

  /** Whether the sheet has to ask again, now that it can. */
  fun takePutOff(): Boolean = putOff.also { putOff = false }

  fun get(sheet: NotebookSheet, asset: Asset, index: Int?, allowLoad: Boolean): Bitmap? {
    if (paused || sheet.transform == null || asset.sha256 in missingMedia) return null
    val edge = minOf(maxEdge, if (index == null) 1280 else 2048)
    val key = BitmapKey(asset, index, edge)
    if (index != null && !key.isWantedPdf()) return null
    cache.get(key)?.takeUnless { it.isRecycled }?.let {
      if (index == null) photoCacheReadsIncludingFallback++
      return it
    }
    val fallback = bestCached(asset, index)
    if (fallback != null && index == null) photoCacheReadsIncludingFallback++
    if (fallback != null) {
      val (requested, image) = fallback
      // Il decoder non ingrandisce gli originali: una bitmap più piccola del lato chiesto è già nativa.
      if (requested >= edge || index == null && maxOf(image.width, image.height) < requested) return image
    }
    // Se il lato aumenta aspettiamo il risultato: solo il nuovo disegno saprà se serve davvero ingrandire.
    if (index == null && asset in queuedPhotos) return fallback?.second
    if (key.canStart() && key !in active && key !in failed) {
      if (allowLoad) startLoad(sheet, key, isPrefetch = false) else putOff = true
    }
    return fallback?.second
  }

  private fun startLoad(sheet: NotebookSheet, key: BitmapKey, isPrefetch: Boolean) {
    val queued = if (key.index == null) AtomicBoolean(true) else null
    if (queued != null) {
      photoRequests++
      queuedPhotos[key.asset] = queued
    }
    val job = scope.launch(start = CoroutineStart.LAZY) {
      try {
        val image = if (key.index == null) {
          loadPhoto(key.asset, key.edge) {
            if (!checkNotNull(queued).compareAndSet(true, false)) throw CancellationException()
          }
        } else pdf.bitmap(PdfBackground(key.asset, key.index), key.edge)
        if (!isActive || paused || key.asset.sha256 in missingMedia || key.index != null && !key.isWantedPdf()) {
          image.recycle()
          return@launch
        }
        cachedEdges.getOrPut(key.asset to key.index) { HashSet() }.add(key.edge)
        cache.put(key, image)
        autoRetried.remove(key.asset to key.index)
        // Also when it had not come in another size.
        failed.removeAll { it.asset == key.asset && it.index == key.index }
        if (!isPrefetch || key.isVisiblePdf()) sheet.invalidate()
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        if (!isActive || paused || !key.canKeep()) return@launch
        // M3 · Un errore transitorio su una pagina solo in prefetch non la blocca per sempre in `failed`.
        if (!isPrefetch || key.isVisiblePdf()) {
          failed.add(key)
          onFailure()
        }
      } finally {
        if (active[key] === coroutineContext[Job]) {
          active.remove(key)
          if (key.index == null) queuedPhotos.remove(key.asset)
          activePrefetch.remove(key)
        }
        if (!paused && key.index != null && key.isWantedPdf()) {
          if (!isActive) sheet.invalidate()
          else if ((!isPrefetch || key.isVisiblePdf()) && pendingPrefetch.isNotEmpty()) enqueuePrefetch(sheet, pendingPrefetch)
        }
      }
    }
    active[key] = job
    if (isPrefetch) activePrefetch += key
    job.start()
  }

  fun retry() {
    failed.clear()
    autoRetried.clear()
  }

  /** Retries each failed attachment at most once automatically on returning to the foreground: only what is in sight and can be read
   * now, or the attempt would be spent, and the notice taken away, for nothing. */
  fun retryOnce(canRead: (Asset) -> Boolean = { true }): Boolean {
    val candidates = failed.filter { it.inSight() && canRead(it.asset) && (it.asset to it.index) !in autoRetried }
    if (candidates.isEmpty()) return false
    for (key in candidates) {
      autoRetried.add(key.asset to key.index)
      failed.remove(key)
    }
    return true
  }

  fun dispose() {
    paused = true
    pdf.pause()
    active.values.toList().forEach { it.cancel() }
    active.clear()
    queuedPhotos.clear()
    activePrefetch.clear()
    failed.clear()
    autoRetried.clear()
    pendingPrefetch = emptyList()
    loadableImages = emptySet()
    wantedImages = emptySet()
    cache.evictAll()
    cachedEdges.clear()
  }

  private companion object {
    const val PREFETCH_MAX_EDGE = 1024
  }
}

internal fun visibleEdge(count: Int, bytes: Int): Int =
  Integer.highestOneBit(sqrt(bytes.toDouble() / (5.0 * count.coerceAtLeast(1))).toInt().coerceAtLeast(1))

internal fun NotePage.previewText(): NotePage {
  val value = text.value
  val start = if (pdf == null && images.isEmpty() && strokes.isEmpty() && text.paragraphs.isEmpty() && text.tables.isEmpty()) {
    value.indexOfFirst { !it.isWhitespace() }.coerceAtLeast(0)
  } else 0
  var end = minOf(value.length, start + 4096)
  if (value.getOrNull(end)?.isLowSurrogate() == true) end--
  return copy(text = text.slice(start, end))
}

private val previewSlots = Semaphore(1)

/** Going back to the library, or scrolling up again, shows the same notes. A protected one (D54) is never here, and what is here is
 * shown only after the file has said that it is still that note. */
internal object ThumbnailCache {
  private const val BYTES = 24 shl 20

  /** [content] says of which pages it is: a copy of the note put in its place can have the same revision. [stamp] is the file it was drawn from. */
  class Drawn(val content: String, val image: Bitmap, val stamp: Any?)
  private val images = object : LruCache<Pair<String, Long>, Drawn>(BYTES) {
    override fun sizeOf(key: Pair<String, Long>, value: Drawn) = value.image.allocationByteCount
  }

  operator fun get(info: NoteInfo, revision: Long): Drawn? =
    if (info.locked || info.trashedAt != null) null else images[info.id to revision]

  /** Under the check of the revision, as the picture on the screen. */
  fun put(info: NoteInfo, revision: Long, content: String, image: Bitmap, stamp: Any? = null) {
    if (!info.locked && info.trashedAt == null) images.put(info.id to revision, Drawn(content, image, stamp))
  }

  fun forget(id: String) {
    for (key in images.snapshot().keys) if (key.first == id) images.remove(key)
  }

  fun clear() = images.evictAll()
}

@Composable
internal fun NoteThumbnail(
  info: NoteInfo,
  revision: Long,
  store: NotebookStore,
  media: NotebookMedia,
  unsupported: Boolean = !DocumentKind.isSupported(info.kind),
) {
  val context = LocalContext.current
  val title = info.title.ifBlank { stringResource(R.string.note_untitled) }
  // D54 · Una nota bloccata non legge né mostra mai miniature o anteprime del contenuto.
  if (info.locked) {
    FluidIcon(
      FluidIcons.Lock,
      contentDescription = stringResource(R.string.qlock_badge),
      tint = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    return
  }
  // NUCLEO §5.1 / §5.3 · I documenti di tipo o versione futuri mostrano l'icona del tipo senza mai aprire il corpo.
  if (unsupported || !DocumentKind.isSupported(info.kind)) {
    FluidIcon(
      documentKindIcon(info.kind),
      contentDescription = title,
      tint = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    return
  }
  val allowed: suspend () -> Boolean = {
    info.folderId == NoteInfo.ROOT || context.libraryPreferences.data.first().classified(info.folderId)
  }
  val thumbnail by key(info, revision) {
    // Nobody has written in that file: the picture is there from the first frame, instead of an icon at every return to the library.
    produceState(remember { ThumbnailCache[info, revision]?.takeIf { it.stamp != null && it.stamp == store.stamp(info.id) }?.image }) {
      try {
        // Drawn before, it only has to be asked whether the note is still that one: not protected, not in the trash (D54),
        // and with the same pages.
        // Asked last, and with nobody who can change it before the picture is there.
        ThumbnailCache[info, revision]?.let { drawn ->
          val same = allowed() && withContext(Dispatchers.IO) {
            var shown = false
            runCatching {
              store.deliver(mapOf(info.id to revision), { it == info }) {
                if (store.inspect(info.id).content == drawn.content) { value = drawn.image; shown = true }
              }
            }
            shown
          }
          if (same) return@produceState
          ThumbnailCache.forget(info.id)
          value = null
        }
        renderThumbnail(context, info, revision, store, media, allowed) { image, content ->
          ThumbnailCache.put(info, revision, content, image, store.stamp(info.id))
          value = image
        }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        value = null
      }
    }
  }
  val ready = thumbnail
  if (ready != null) {
    Image(ready.asImageBitmap(), title, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
  } else {
    FluidIcon(FluidIcons.Description, title, tint = MaterialTheme.colorScheme.onSurfaceVariant)
  }
}

/** Publication runs under the final check of the note, of its revision and of its lock (D54). The callback must only assign or keep
 * the new bitmap, with the pages it was drawn from. */
internal suspend fun renderThumbnail(
  context: Context, info: NoteInfo, revision: Long, store: NotebookStore, media: NotebookMedia,
  allowed: suspend () -> Boolean,
  maxReadBytes: Long = 64L shl 20,
  publish: (image: Bitmap, content: String) -> Unit,
) = withContext(Dispatchers.IO) {
  // Taken and given back off the screen's thread: a card which leaves halfway must not keep the only slot until
  // its screen runs again, or the other cards would wait for it.
  previewSlots.withPermit {
    val task = currentCoroutineContext()
    if (info.trashedAt != null || info.locked || !allowed()) throw SecurityException()
    if (!DocumentKind.isSupported(info.kind)) throw UnsupportedDocument(info)
    // The card is checked by the read, and the revision before anything is shown.
    val expected = mapOf(info.id to revision)
    val preview = store.previewWithMedia(info) { task.ensureActive() }
    val page = preview.page.previewText()
    val size = 384
    val scale = size / page.width
    val typed = if ((page.text.value.isNotBlank() || page.text.tables.isNotEmpty()) && page.width > 128f) PrintText(context, page) else null
    val contentTop = if (page.pdf != null) 0f else {
      val firstMark = page.strokes.minOfOrNull { it.points.y(0) } ?: Float.MAX_VALUE
      val firstImage = page.images.minOfOrNull { it.top } ?: Float.MAX_VALUE
      val firstWord = page.text.value.lineSequence().indexOfFirst { it.isNotBlank() }
      val firstTextLine = typed?.lines?.getOrNull(firstWord)?.top ?: Float.MAX_VALUE
      val firstTableLine = if (firstTextLine == Float.MAX_VALUE && page.text.tables.isNotEmpty() && typed != null) {
        val tblLine = typed.staticLayout.getLineForOffset(page.text.tables.first().offset)
        typed.lines.getOrNull(tblLine)?.top ?: Float.MAX_VALUE
      } else Float.MAX_VALUE
      val top = minOf(firstMark, firstImage, firstTextLine, firstTableLine)
      if (top == Float.MAX_VALUE) 0f else (top - page.width / 16).coerceAtLeast(0f)
    }
    val bitmaps = mutableMapOf<BitmapKey, Bitmap>()
    var remaining = maxReadBytes
    suspend fun load(key: BitmapKey, edge: Int) {
      task.ensureActive()
      if (key in bitmaps || key.asset.sha256 in preview.missingMedia) return
      require(key.asset.bytes in 1..remaining)
      remaining -= key.asset.bytes
      bitmaps[key] = media.bitmap(info.id, key.asset, edge, key.index)
    }
    var result: Bitmap? = null
    try {
      page.pdf?.let { pdf -> load(BitmapKey(pdf.asset, pdf.index), size * 2) }
      for (image in page.images) {
        if (image.asset.sha256 in preview.missingMedia) continue
        val radius = hypot(image.width, image.height) / 2
        val x = image.left + image.width / 2
        val y = image.top + image.height / 2
        if (x + radius < 0 || x - radius > page.width || y + radius < contentTop || y - radius > contentTop + page.width) continue
        val key = BitmapKey(image.asset, null)
        if (key !in bitmaps) require(bitmaps.size < 9)
        load(key, size)
      }
      task.ensureActive()
      val matrix = Matrix().apply { setScale(scale, scale); postTranslate(0f, -contentTop * scale) }
      val rendered = createBitmap(size, size, Bitmap.Config.ARGB_8888)
      result = rendered
      val canvas = Canvas(rendered)
      canvas.drawColor(if (page.pdf == null && page.paperFollowsTheme) page.paperTint.lightArgb else Color.WHITE)
      canvas.clipRect(0f, -contentTop * scale, size.toFloat(), (page.height - contentTop) * scale)
      PaperRenderer().draw(canvas, page, matrix, false,
        { asset, index -> bitmaps[BitmapKey(asset, index)] }, preview.missingMedia)
      val ink = NotebookInkRenderer()
      ink.drawLayer(canvas, page.strokes, matrix, false, InkLayer.BEHIND_TEXT)
      if (typed != null) {
        val saved = canvas.save()
        canvas.concat(matrix)
        typed.draw(canvas)
        canvas.restoreToCount(saved)
      }
      ink.foreground(canvas, matrix, false)
      if (!allowed()) throw SecurityException()
      store.deliver(expected, { it == info }) {
        task.ensureActive()
        if (store.inspect(info.id).content != preview.content) throw StaleRevision()
        publish(rendered, preview.content)
        result = null
      }
    } finally {
      bitmaps.values.forEach { it.recycle() }
      result?.recycle()
    }
  }
}
