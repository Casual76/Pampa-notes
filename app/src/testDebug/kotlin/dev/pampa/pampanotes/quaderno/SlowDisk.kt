package dev.pampa.pampanotes.quaderno

import dev.pampa.pampanotes.core.quaderno.model.NotebookDocument
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.robolectric.shadows.ShadowLooper

/** The file of [held] is not written until [release]: whatever happens meanwhile happens on a note which is closing. */
internal class SlowDisk {
  private val gate = CountDownLatch(1)
  @Volatile var held: String? = null
  /** Runs as soon as a file is written, before anybody reads it again. */
  @Volatile var written: (String) -> Unit = {}

  fun slow(model: QuadernoViewModel) {
    val save: (NotebookDocument, Map<String, File>, (Long) -> Unit) -> NotebookDocument = { document, files, _ ->
      if (document.info.id == held) gate.await(30, TimeUnit.SECONDS)
      model.store.save(document, files).also { written(document.info.id) }
    }
    QuadernoViewModel::class.java.getDeclaredField("saveNote").apply { isAccessible = true }.set(model, save)
  }
  fun release() = gate.countDown()
  /** Real time: the operation goes past its other reads and stops at the file. */
  fun letGo(ms: Long) {
    val end = System.nanoTime() + ms * 1_000_000L
    while (System.nanoTime() < end) { ShadowLooper.idleMainLooper(1, TimeUnit.MILLISECONDS); Thread.sleep(2) }
  }
}
