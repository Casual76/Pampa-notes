package dev.pampa.pampanotes.quaderno.diagnostics

import android.content.Context
import android.os.Build
import android.os.Debug
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.Window
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.activity.compose.LocalActivity
import androidx.lifecycle.compose.LifecycleResumeEffect
import dev.pampa.pampanotes.core.quaderno.diagnostics.FrameStats
import dev.pampa.pampanotes.core.quaderno.diagnostics.MemorySnapshot
import dev.pampa.pampanotes.core.quaderno.diagnostics.N7Thresholds
import dev.pampa.pampanotes.core.quaderno.diagnostics.PerfSeries
import dev.pampa.pampanotes.core.quaderno.diagnostics.PerfSnapshot
import dev.pampa.pampanotes.core.quaderno.diagnostics.StorageSnapshot
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * N7 · Raccoglitore offline e in memoria delle metriche di prestazione (`PROVE.md` §«Come misurare»):
 * - apertura nota (da fine eventuale autenticazione D54 al primo fotogramma disegnato del foglio);
 * - salvataggio durevole (`NotebookStore.save`);
 * - consegna tratto bagnato (`SheetWetInk.finish`);
 * - fluidità dei fotogrammi del foglio (`Window.OnFrameMetricsAvailableListener` su thread dedicato);
 * - memoria Java/nativa e spazio privato su disco (calcolato solo su richiesta su `Dispatchers.IO`).
 *
 * Non salva nulla su disco, non usa rete e non espone mai titoli, ID o contenuti delle note.
 */
internal object QuadernoMetrics {
  private val openSeries = PerfSeries()
  private val saveSeries = PerfSeries()
  private val wetInkSeries = PerfSeries()
  private val frameStats = FrameStats()

  private val pendingLock = Any()
  private var pendingNoteId: String? = null
  private var pendingStartedNs: Long = 0L

  @Volatile
  private var observedDisplayHz: Float = N7Thresholds.DEFAULT_REFRESH_HZ

  private val frameHandler: Handler by lazy {
    val thread = HandlerThread("QuadernoFrameMetrics", android.os.Process.THREAD_PRIORITY_BACKGROUND).apply {
      isDaemon = true
      start()
    }
    Handler(thread.looper)
  }

  /** Segna l'inizio del caricamento di una nota (dopo eventuale autenticazione D54). */
  fun beginOpen(noteId: String, nowNs: Long = SystemClock.elapsedRealtimeNanos()) {
    synchronized(pendingLock) {
      pendingNoteId = noteId
      pendingStartedNs = nowNs
    }
  }

  /** Registra il completamento dell'apertura quando il primo fotogramma del foglio di [noteId] è pronto. */
  fun completeOpen(noteId: String, nowNs: Long = SystemClock.elapsedRealtimeNanos()) {
    val elapsed = synchronized(pendingLock) {
      if (pendingNoteId != noteId) return
      pendingNoteId = null
      val delta = nowNs - pendingStartedNs
      pendingStartedNs = 0L
      delta
    }
    if (elapsed >= 0L) openSeries.record(elapsed)
  }

  /** Scarta una misura di apertura interrotta o fallita. */
  fun cancelOpen(noteId: String? = null) {
    synchronized(pendingLock) {
      if (noteId == null || pendingNoteId == noteId) {
        pendingNoteId = null
        pendingStartedNs = 0L
      }
    }
  }

  fun recordSave(durationNs: Long) {
    if (durationNs >= 0L) saveSeries.record(durationNs)
  }

  fun recordWetInk(durationNs: Long) {
    if (durationNs >= 0L) wetInkSeries.record(durationNs)
  }

  fun recordFrame(durationNs: Long, refreshHz: Float) {
    if (refreshHz.isFinite() && refreshHz > 0f) {
      observedDisplayHz = refreshHz.coerceIn(N7Thresholds.MIN_REFRESH_HZ, N7Thresholds.MAX_REFRESH_HZ)
    }
    frameStats.recordFrame(durationNs, refreshHz)
  }

  fun updateDisplayHz(refreshHz: Float) {
    if (refreshHz.isFinite() && refreshHz > 0f) {
      observedDisplayHz = refreshHz.coerceIn(N7Thresholds.MIN_REFRESH_HZ, N7Thresholds.MAX_REFRESH_HZ)
    }
  }

  fun snapshot(): PerfSnapshot = PerfSnapshot(
    open = openSeries.summary(),
    save = saveSeries.summary(),
    wetInk = wetInkSeries.summary(),
    frames = frameStats.summary(),
    displayHz = observedDisplayHz,
  )

  fun reset() {
    synchronized(pendingLock) {
      pendingNoteId = null
      pendingStartedNs = 0L
    }
    openSeries.reset()
    saveSeries.reset()
    wetInkSeries.reset()
    frameStats.reset()
  }

  fun measureMemory(): MemorySnapshot {
    val runtime = Runtime.getRuntime()
    val used = (runtime.totalMemory() - runtime.freeMemory()).coerceAtLeast(0L)
    val max = runtime.maxMemory().coerceAtLeast(used)
    val nativeBytes = runCatching { Debug.getNativeHeapAllocatedSize() }.getOrDefault(0L).coerceAtLeast(0L)
    return MemorySnapshot(javaUsedBytes = used, javaMaxBytes = max, nativeHeapBytes = nativeBytes)
  }

  suspend fun measureStorage(context: Context): StorageSnapshot = withContext(Dispatchers.IO) {
    val app = context.applicationContext ?: context
    StorageSnapshot(
      storeBytes = directoryBytesSafe(File(app.filesDir, "quaderno")),
      searchIndexBytes = directoryBytesSafe(File(app.noBackupFilesDir, "quaderno-search")),
      cacheBytes = directoryBytesSafe(app.cacheDir),
    )
  }

  internal fun directoryBytesSafe(root: File, maxDepth: Int = 16): Long {
    if (!root.exists() || Files.isSymbolicLink(root.toPath())) return 0L
    if (root.isFile) return root.length().coerceAtLeast(0L)
    if (!root.isDirectory || maxDepth <= 0) return 0L
    var total = 0L
    val children = root.listFiles() ?: return 0L
    for (child in children) {
      if (Files.isSymbolicLink(child.toPath())) continue
      total += if (child.isFile) {
        child.length().coerceAtLeast(0L)
      } else if (child.isDirectory) {
        directoryBytesSafe(child, maxDepth - 1)
      } else {
        0L
      }
    }
    return total
  }

  internal fun readRefreshHz(window: Window): Float {
    val hz = runCatching {
      if (Build.VERSION.SDK_INT >= 30) {
        window.context.display?.refreshRate
      } else {
        @Suppress("DEPRECATION")
        window.windowManager?.defaultDisplay?.refreshRate
      }
    }.getOrNull()
    return if (hz != null && hz.isFinite() && hz > 0f) {
      hz.coerceIn(N7Thresholds.MIN_REFRESH_HZ, N7Thresholds.MAX_REFRESH_HZ)
    } else {
      N7Thresholds.DEFAULT_REFRESH_HZ
    }
  }

  internal fun handler(): Handler = frameHandler
}

/**
 * Aggancia `Window.OnFrameMetricsAvailableListener` solo mentre l'editor attivo è in primo piano (`RESUMED`),
 * elaborando i tempi dei fotogrammi su un `HandlerThread` dedicato così da non aggiungere lavoro sul thread UI.
 * Su API 31+ usa la scadenza effettiva (`FrameMetrics.DEADLINE`) per display LTPO adattivi (24–120 Hz);
 * sotto API 31 cachea la frequenza del display aggiornandola al massimo una volta al secondo.
 */
@Composable
internal fun ObserveEditorFrameMetrics(enabled: Boolean) {
  if (!enabled) return
  val window = LocalActivity.current?.window ?: return
  val listener = remember(window) {
    var cachedHz = QuadernoMetrics.readRefreshHz(window)
    var lastHzCheckNs = SystemClock.elapsedRealtimeNanos()
    Window.OnFrameMetricsAvailableListener { w, metrics, _ ->
      if (metrics.getMetric(FrameMetrics.FIRST_DRAW_FRAME) == 1L) return@OnFrameMetricsAvailableListener
      val totalNs = metrics.getMetric(FrameMetrics.TOTAL_DURATION)
      if (totalNs <= 0L) return@OnFrameMetricsAvailableListener
      val hz = if (Build.VERSION.SDK_INT >= 31) {
        val deadline = metrics.getMetric(FrameMetrics.DEADLINE)
        if (deadline > 0L) {
          (1_000_000_000.0 / deadline.toDouble()).toFloat()
            .coerceIn(N7Thresholds.MIN_REFRESH_HZ, N7Thresholds.MAX_REFRESH_HZ)
        } else {
          cachedHz
        }
      } else {
        val now = SystemClock.elapsedRealtimeNanos()
        if (now - lastHzCheckNs >= 1_000_000_000L) {
          lastHzCheckNs = now
          cachedHz = QuadernoMetrics.readRefreshHz(w)
        }
        cachedHz
      }
      QuadernoMetrics.recordFrame(totalNs, hz)
    }
  }
  LifecycleResumeEffect(window, listener) {
    QuadernoMetrics.updateDisplayHz(QuadernoMetrics.readRefreshHz(window))
    val added = runCatching {
      window.addOnFrameMetricsAvailableListener(listener, QuadernoMetrics.handler())
      true
    }.getOrDefault(false)
    onPauseOrDispose {
      if (added) {
        runCatching { window.removeOnFrameMetricsAvailableListener(listener) }
      }
    }
  }
}
