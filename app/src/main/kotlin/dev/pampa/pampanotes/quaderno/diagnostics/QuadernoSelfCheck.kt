package dev.pampa.pampanotes.quaderno.diagnostics

import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import dev.pampa.pampanotes.R
import dev.pampa.pampanotes.core.quaderno.diagnostics.N7Thresholds
import dev.pampa.pampanotes.core.quaderno.legacy.MigrationCoordinator
import dev.pampa.pampanotes.core.quaderno.legacy.MigrationPhase
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.quaderno.ink.InkIndex
import java.io.File
import java.util.Locale
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal enum class SelfCheckKind {
  SPATIAL_INDEX,
  INCREMENTAL_SAVE,
  Q11_MIGRATION,
}

internal data class SelfCheckItem(
  val kind: SelfCheckKind,
  val passed: Boolean,
  val elapsedMs: Long,
  val detail: String,
  /** Esito dei soli controlli di correttezza, senza le soglie di tempo N7 (che dipendono dal dispositivo). */
  val functional: Boolean = passed,
)

internal data class SelfCheckReport(
  val passed: Boolean,
  val totalMs: Long,
  val items: List<SelfCheckItem>,
)

internal data class SearchIndexRebuildResult(
  val indexed: Int,
  val unreadable: Int,
  val elapsedMs: Long,
)

/**
 * Lotto F · Auto-verifica rapida N7 + Q11 strettamente confinata in sandbox (`cacheDir/quaderno-selfcheck-<uuid>`).
 * NON tocca MAI `filesDir/quaderno`, `noBackupFilesDir/quaderno-search`, il DB release né le serie di `QuadernoMetrics`.
 * Ogni cartella sandbox viene rimossa garantitamente nel blocco `finally`.
 */
internal object QuadernoSelfCheck {
  private const val PREFIX = "quaderno-selfcheck-"

  fun sweepAbandoned(context: Context) {
    val cache = (context.applicationContext ?: context).cacheDir
    cache.listFiles()?.forEach { child ->
      if (child.isDirectory && child.name.startsWith(PREFIX)) {
        runCatching { child.deleteRecursively() }
      }
    }
  }

  suspend fun run(context: Context): SelfCheckReport = withContext(Dispatchers.IO) {
    val app = context.applicationContext ?: context
    val root = File(app.cacheDir, "$PREFIX${UUID.randomUUID()}").apply { mkdirs() }
    val startTotal = System.nanoTime()
    try {
      val items = listOf(
        runSpatialIndexCheck(app),
        runIncrementalSaveCheck(app, File(root, "n7-store")),
        runMigrationSandboxCheck(app, root),
      )
      val totalMs = ((System.nanoTime() - startTotal) / 1_000_000L).coerceAtLeast(1L)
      SelfCheckReport(
        passed = items.all { it.passed },
        totalMs = totalMs,
        items = items,
      )
    } finally {
      runCatching { root.deleteRecursively() }
    }
  }

  private fun runSpatialIndexCheck(app: Context): SelfCheckItem {
    val t0 = System.nanoTime()
    return runCatching {
      val strokes = List(500) { idx ->
        val y = idx * 40f
        PenStroke(
          id = "sc-s-$idx",
          brush = Brush.FOUNTAIN,
          color = Color.BLACK,
          width = 3.5f,
          points = InkPoints.Builder().apply {
            add(80f, y, 0)
            add(540f, y + 12f, 10)
            add(920f, y + 4f, 20)
          }.build(),
        )
      }
      val index = InkIndex()
      val viewport = Rect(0, 4_000, 1_080, 5_600)
      var drawn = 0
      index.visitSnapshot(strokes, viewport) { _, _ -> drawn++ }
      // Seconda query calda sul medesimo indice spaziale
      var warmDrawn = 0
      val checks = index.visitSnapshot(strokes, viewport) { _, _ -> warmDrawn++ }
      val elapsedMs = ((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(1L)
      val functional = drawn in 35..50 && warmDrawn == drawn && checks < 150
      SelfCheckItem(
        kind = SelfCheckKind.SPATIAL_INDEX,
        passed = functional && elapsedMs <= 250L,
        elapsedMs = elapsedMs,
        detail = app.getString(R.string.qlottof_diag_selfcheck_spatial_detail, drawn, checks, elapsedMs),
        functional = functional,
      )
    }.getOrElse { err ->
      val elapsedMs = ((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(1L)
      SelfCheckItem(
        SelfCheckKind.SPATIAL_INDEX,
        false,
        elapsedMs,
        err.message?.takeIf { it.isNotBlank() } ?: app.getString(R.string.qlottof_diag_selfcheck_err),
      )
    }
  }

  private fun runIncrementalSaveCheck(app: Context, storeDir: File): SelfCheckItem {
    val t0 = System.nanoTime()
    return runCatching {
      val store = NotebookStore(storeDir)
      val seedStrokes = List(100) { idx ->
        PenStroke(
          id = "seed-$idx",
          brush = Brush.FOUNTAIN,
          color = Color.BLACK,
          width = 3.5f,
          points = InkPoints.Builder().apply {
            add(60f, idx * 12f, 0)
            add(360f, idx * 12f + 6f, 10)
          }.build(),
        )
      }
      var doc = store.save(
        NotebookDocument(
          info = NoteInfo(title = "SelfCheck N7"),
          pages = listOf(NotePage(strokes = seedStrokes)),
        ),
      )
      val stepMs = mutableListOf<Double>()
      repeat(5) { step ->
        val extra = PenStroke(
          id = "inc-$step",
          brush = Brush.FOUNTAIN,
          color = Color.BLACK,
          width = 3.5f,
          points = InkPoints.Builder().apply {
            add(100f, 1_400f + step * 20f, 0)
            add(400f, 1_406f + step * 20f, 10)
          }.build(),
        )
        val s0 = System.nanoTime()
        doc = store.save(
          doc.copy(pages = listOf(doc.pages.single().copy(strokes = doc.pages.single().strokes + extra))),
        )
        stepMs += (System.nanoTime() - s0) / 1_000_000.0
      }
      val reloaded = store.load(doc.info.id)
      val reloadedStrokes = reloaded.pages.sumOf { it.strokes.size }
      val sorted = stepMs.sorted()
      val p95 = sorted.last()
      val elapsedMs = ((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(1L)
      val functional = reloaded.pages.size == 1 && reloadedStrokes == 105
      val formattedP95 = String.format(Locale.ROOT, "%.1f", p95)
      SelfCheckItem(
        kind = SelfCheckKind.INCREMENTAL_SAVE,
        passed = functional && p95 <= N7Thresholds.SAVE_P95_TARGET_MS,
        elapsedMs = elapsedMs,
        detail = app.getString(
          R.string.qlottof_diag_selfcheck_save_detail,
          reloadedStrokes,
          formattedP95,
          N7Thresholds.SAVE_P95_TARGET_MS.toInt(),
        ),
        functional = functional,
      )
    }.getOrElse { err ->
      val elapsedMs = ((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(1L)
      SelfCheckItem(
        SelfCheckKind.INCREMENTAL_SAVE,
        false,
        elapsedMs,
        err.message?.takeIf { it.isNotBlank() } ?: app.getString(R.string.qlottof_diag_selfcheck_err),
      )
    }
  }

  private fun runMigrationSandboxCheck(app: Context, root: File): SelfCheckItem {
    val t0 = System.nanoTime()
    return runCatching {
      val srcDir = File(root, "q11-src").apply { mkdirs() }
      val dstDir = File(root, "q11-dst")
      val wsDir = File(root, "q11-ws")
      val plainFile = File(srcDir, "aperta.md").apply { writeText("# Nota Aperta\nTesto di verifica sandbox.\n") }
      val secretFile = File(srcDir, "protetta.md").apply { writeText("# Nota Protetta\nContenuto D54.\n") }
      val coordinator = MigrationCoordinator(
        sourceDir = srcDir,
        targetStoreDir = dstDir,
        workspaceDir = wsDir,
        isLockedSource = { rel -> rel.endsWith("protetta.md") },
      )
      val outcome = coordinator.run()
      val migratedStore = NotebookStore(dstDir)
      val migratedNotes = migratedStore.catalog().notes
      val lockedNotes = migratedNotes.count { it.locked }
      val lockedPreserved = lockedNotes == 1 && migratedNotes.size == 2
      val rolled = coordinator.rollback()
      val remainingPn = dstDir.listFiles()?.count { it.extension == "pn" } ?: 0
      val sourcesIntact = plainFile.isFile && secretFile.isFile
      val elapsedMs = ((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(1L)
      val ok = outcome.journal.phase == MigrationPhase.COMPLETED &&
        outcome.verifiedNotes == 2 &&
        outcome.failedItems == 0 &&
        lockedPreserved &&
        rolled.phase == MigrationPhase.ROLLED_BACK &&
        remainingPn == 0 &&
        sourcesIntact
      SelfCheckItem(
        kind = SelfCheckKind.Q11_MIGRATION,
        passed = ok,
        elapsedMs = elapsedMs,
        detail = app.getString(
          R.string.qlottof_diag_selfcheck_q11_detail,
          outcome.verifiedNotes,
          lockedNotes,
          remainingPn,
          elapsedMs,
        ),
      )
    }.getOrElse { err ->
      val elapsedMs = ((System.nanoTime() - t0) / 1_000_000L).coerceAtLeast(1L)
      SelfCheckItem(
        SelfCheckKind.Q11_MIGRATION,
        false,
        elapsedMs,
        err.message?.takeIf { it.isNotBlank() } ?: app.getString(R.string.qlottof_diag_selfcheck_err),
      )
    }
  }
}
