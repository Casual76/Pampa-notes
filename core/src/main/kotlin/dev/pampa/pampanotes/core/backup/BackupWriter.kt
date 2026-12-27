package dev.pampa.pampanotes.core.backup

import java.io.InputStream
import java.io.OutputStream
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

/** La cartella scelta dalla persona, quel poco che serve: nelle prove ce n'e' una finta. */
internal interface BackupFolder {
  /** I nomi che ci sono, o null se non si sa: una cartella che non risponde non e' una cartella vuota. */
  fun names(): List<String>?
  fun create(mime: String, name: String): BackupFile?
  fun remove(name: String)
}

internal interface BackupFile {
  fun output(): OutputStream?
  fun input(): InputStream?
  fun rename(name: String): Boolean
  fun delete()
}

/**
 * Mette un backup nella cartella: con un nome provvisorio, riletto, e solo allora col suo.
 *
 * Tre regole. Un backup che c'era gia' non si tocca, qualunque cosa succeda a questo. «Fatto» si dice di un file che si rilegge.
 * E un file che non si rilegge non si butta: resta col nome provvisorio, perche' una cartella lenta puo' farlo sembrare rotto.
 */
internal class BackupWriter(
  private val folder: BackupFolder,
  private val again: List<Long> = listOf(2_000L, 8_000L),
  private val now: () -> Long = System::currentTimeMillis,
) {
  class Done(val file: BackupFile, val name: String, val trailer: BackupTrailer)

  suspend fun write(wanted: String, onProgress: (Float) -> Unit, archive: (OutputStream, (Float) -> Unit) -> BackupTrailer): Done {
    val operation = currentCoroutineContext()
    var high = 0f
    // Rileggere da capo non fa tornare indietro la barra.
    fun report(progress: Float) { operation.ensureActive(); if (progress > high) { high = progress; onProgress(progress) } }

    val taken = folder.names()
    // Senza sapere che cosa c'e', un nome che nessun altro puo' avere: secondi e millesimi.
    val name = if (taken == null) wanted.removeSuffix(ZIP) + "-%05d".format(now() % 60_000) + ZIP else free(taken) { if (it == 1) wanted else wanted.removeSuffix(ZIP) + "-$it" + ZIP }
    // Si scrive con un nome provvisorio e si rinomina alla fine: un file col nome di un backup e' un backup finito. Se l'app muore a
    // meta' — un backup con le registrazioni dura minuti — nella cartella resta un `.partial` che nessuno scambia per un backup da
    // ripristinare. Il tipo e' generico apposta: con `application/zip` alcuni provider aggiungono `.zip` in fondo al nome.
    val left = taken.orEmpty().filter { it.startsWith("$name$PARTIAL") }
    val partial = folder.create(PARTIAL_MIME, free(left) { if (it == 1) "$name$PARTIAL" else "$name-$it$PARTIAL" }) ?: throw BackupFailure(BackupFailure.Reason.CREATE)
    val done = guarded(partial, keepUnreadable = true) {
      val out = partial.output() ?: throw BackupFailure(BackupFailure.Reason.NOT_WRITABLE)
      val trailer = out.use { archive(it) { progress -> report(progress * WRITING) } }
      readBack(partial, trailer) { report(WRITING + it * (1 - WRITING)) }
      operation.ensureActive()
      if (partial.rename(name)) Done(partial, name, trailer) else {
        // Un provider che non sa rinominare: si copia nel nome buono. Costa una seconda scrittura, ma e' l'unico modo di non lasciare il
        // backup con un nome che dice «a meta'».
        val target = folder.create(MIME, name) ?: throw BackupFailure(BackupFailure.Reason.CREATE)
        guarded(target, keepUnreadable = false) {
          copy(partial, target) { operation.ensureActive() }
          readBack(target, trailer) { operation.ensureActive() }
          operation.ensureActive()
        }
        // Da qui il backup e' finito: chi annulla adesso lo trova intero, col suo nome.
        runCatching { partial.delete() }
        Done(target, name, trailer)
      }
    }
    // Gli avanzi di un tentativo di prima solo adesso: uno poteva essere buono, e finche' questo non c'era era l'unico.
    left.forEach { runCatching { folder.remove(it) } }
    onProgress(1f)
    return done
  }

  /** Due backup nello stesso minuto: quello di prima resta, finche' lo toglie chi l'ha fatto. */
  private fun free(taken: List<String>, name: (Int) -> String): String =
    generateSequence(1) { it + 1 }.map(name).first { it !in taken }

  /** Un archivio a meta' e' peggio di nessun archivio: chi prova a ripristinarlo lo scopre quando ha gia' perso il resto. */
  private inline fun <T> guarded(file: BackupFile, keepUnreadable: Boolean, work: () -> T): T = try {
    work()
  } catch (e: Throwable) {
    if (!keepUnreadable || (e as? BackupFailure)?.reason != BackupFailure.Reason.UNREADABLE) runCatching { file.delete() }
    if (e is CancellationException || e is BackupFailure) throw e
    throw BackupFailure(BackupFailure.Reason.INTERRUPTED, e)
  }

  private suspend fun readBack(file: BackupFile, written: BackupTrailer, report: (Float) -> Unit) {
    // Una volta visto rotto, non basta non riuscire a riguardarlo: serve vederlo intero.
    var problem = (BackupArchive.reread(file::input, written, report) as? BackupArchive.Reread.Wrong ?: return).cause
    // Una cartella che si aggiorna in ritardo ha altre possibilita'.
    for (wait in again) {
      delay(wait)
      when (val now = BackupArchive.reread(file::input, written, report)) {
        BackupArchive.Reread.Whole -> return
        BackupArchive.Reread.Unknown -> Unit
        is BackupArchive.Reread.Wrong -> problem = now.cause
      }
    }
    throw BackupFailure(BackupFailure.Reason.UNREADABLE, problem)
  }

  private fun copy(from: BackupFile, to: BackupFile, checkCancelled: () -> Unit) {
    val input = from.input() ?: throw BackupFailure(BackupFailure.Reason.OPEN)
    input.use { source ->
      val output = to.output() ?: throw BackupFailure(BackupFailure.Reason.NOT_WRITABLE)
      output.use { sink ->
        val buffer = ByteArray(64 * 1024)
        while (true) {
          checkCancelled()
          val read = source.read(buffer)
          if (read < 0) break
          sink.write(buffer, 0, read)
        }
      }
    }
  }

  companion object {
    const val MIME = "application/zip"
    const val PARTIAL = ".partial"
    private const val ZIP = ".zip"
    private const val PARTIAL_MIME = "application/octet-stream"
    /** Quanta parte della barra e' scrivere; il resto e' rileggere. */
    private const val WRITING = 0.8f
  }
}
