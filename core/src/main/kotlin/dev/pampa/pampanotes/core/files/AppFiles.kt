package dev.pampa.pampanotes.core.files

import android.content.Context
import java.io.File
import java.io.InputStream
import java.security.MessageDigest
import java.util.UUID

/**
 * Dove stanno i file dell'app, e con che nome.
 *
 * Tutto sotto `filesDir` tranne gli export, che sono cache: un bundle condiviso una volta non ha
 * motivo di occupare spazio il giorno dopo. I nomi sono l'id della riga piu' l'estensione, cosi'
 * un file orfano si riconosce da solo.
 */
class AppFiles(context: Context) {
  val root: File = context.filesDir
  val audio: File = File(root, "audio")
  val sources: File = File(root, "sources")
  val ink: File = File(root, "ink")
  val jobs: File = File(root, "jobs")
  val backups: File = File(root, "backups")
  val exports: File = File(context.cacheDir, "exports")
  val temp: File = File(context.cacheDir, "tmp")

  init {
    listOf(audio, sources).forEach(::finishRestore)
    listOf(audio, sources, ink, jobs, backups, exports, temp).forEach { it.mkdirs() }
  }

  /**
   * Un ripristino chiuso a meta' fra una cartella e l'altra (`BackupService.replaceDir`): il database e' gia' quello del backup. Si finisce, e quello che
   * c'era prima e il backup non ha resta: ci pensa la pulizia, se nessuno lo cita.
   */
  private fun finishRestore(dir: File) {
    val before = File(dir.path + BEFORE_RESTORE)
    if (!before.isDirectory) return
    dir.mkdirs()
    val coming = File(root, "restore/files/${dir.name}")
    coming.listFiles()?.forEach { file -> File(dir, file.name).let { if (it.length() < file.length()) file.renameTo(it) } }
    before.listFiles()?.forEach { file -> File(dir, file.name).let { if (!it.exists()) file.renameTo(it) } }
    // Quello che non si e' spostato si riprova la prossima volta: puo' essere l'unica copia.
    if (coming.listFiles().orEmpty().all { File(dir, it.name).length() >= it.length() } && before.listFiles().orEmpty().all { File(dir, it.name).exists() }) before.deleteRecursively()
  }

  fun audioFile(fileName: String): File = File(audio, fileName)
  fun sourceFile(fileName: String): File = File(sources, fileName)
  fun inkFile(sourceId: String): File = File(ink, "$sourceId.ink")
  fun inkMetaFile(sourceId: String): File = File(ink, "$sourceId.base")
  fun jobDir(jobId: String): File = File(jobs, jobId).also { it.mkdirs() }

  fun newAudioName(partId: String, originalName: String, mime: String): String = "$partId.${extensionFor(originalName, mime, "m4a")}"
  fun newSourceName(sourceId: String, originalName: String, mime: String): String = "$sourceId.${extensionFor(originalName, mime, "bin")}"

  fun tempFile(prefix: String = "tmp", suffix: String = ".bin"): File = File(temp, "$prefix-${UUID.randomUUID()}$suffix")

  fun sizeOf(dir: File): Long = dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }

  /**
   * Elimina i file che nessuna riga cita piu': la rete di sicurezza fra una DELETE e la sua
   * cancellazione su disco.
   *
   * I file giovani restano una rete di sicurezza per gli altri produttori. Lo staging PN ha una
   * protezione esplicita condivisa con lo sweep, senza scadenza durante copia e transazione.
   * Per riferimenti letti dal DB usare il token acquisito PRIMA delle query: la firma storica
   * resta disponibile per snapshot gia' stabili e per i chiamanti host.
   */
  fun sweepOrphans(
    referencedAudio: Set<String>,
    referencedSources: Set<String>,
    activeJobIds: Set<String>,
    now: Long = System.currentTimeMillis(),
  ): Int = beginOrphanSweep().use { snapshot ->
    sweepOrphans(referencedAudio, referencedSources, activeJobIds, snapshot, now)
  }

  /** Must precede ALL DB reads used by the sweep; the caller closes it in finally. */
  fun beginOrphanSweep(): OrphanSweepSnapshot = AppFileWriteProtection.beginSweep()

  fun sweepOrphans(
    referencedAudio: Set<String>,
    referencedSources: Set<String>,
    activeJobIds: Set<String>,
    snapshot: OrphanSweepSnapshot,
    now: Long = System.currentTimeMillis(),
    /** Avevano una riga fino a un momento fa: non sono di chi sta ancora scrivendo, e non si aspetta che invecchino. */
    justCited: Set<String> = emptySet(),
  ): Int {
    var removed = 0
    fun old(file: File) = isOldEnough(file.lastModified(), now)
    fun sweep(dir: File, referenced: Set<String>) {
      // Equivalent stored names still reference the same bytes. An unreadable identity defers
      // cleanup, matching session deletion rather than orphaning a retained legacy alias later.
      val canonicalRoot = runCatching { dir.canonicalFile }.getOrNull() ?: return
      if (canonicalRoot != File(root.canonicalFile, dir.name)) return
      val identities = runCatching { referenced.map { File(dir, it).canonicalPath }.toSet() }.getOrNull() ?: return
      dir.listFiles()?.forEach { file ->
        // The owner/release-generation guard and physical deletion share the registry monitor.
        // Never replace it with canonical identity or the age heuristic alone.
        if (AppFileWriteProtection.deleteIfUnprotected(file, snapshot) {
            val identity = it.canonicalFile
            dir.canonicalFile == canonicalRoot && identity.parentFile == canonicalRoot &&
              identity.path !in identities && it.isFile && (old(it) || it.name in justCited)
          }) removed++
      }
    }
    // La forma d'onda salvata accanto a una registrazione (`<parte>.<ext>.fluidwave`, la stessa regola di
    // `FluidAudioEnvelopes.sidecar` di engine-audio) vale quanto il suo audio: «Libera spazio» e lo sweep la
    // tengono finche' la parte e' citata, e la tolgono insieme a lei quando non lo e' piu'.
    sweep(audio, withWaveSidecars(referencedAudio))
    sweep(sources, referencedSources)
    val referencedInk = buildSet {
      referencedSources.forEach { name ->
        val id = name.substringBefore('.')
        if (id.isNotBlank()) {
          add("$id.ink")
          add("$id.base")
        }
      }
    }
    sweep(ink, referencedInk)
    jobs.listFiles()?.forEach { if (it.isDirectory && it.name !in activeJobIds && old(it) && it.deleteRecursively()) removed++ }
    return removed
  }

  fun clearExports(): Int = exports.listFiles()?.count { it.deleteRecursively() } ?: 0

  /**
   * Toglie da `cacheDir/tmp` quello che ha piu' di [olderThanMs]: i prelievi dal computer interrotti
   * a meta' (`fetch-*.part`) e le copie di un import mai finito. Nessuno li riprende — un prelievo
   * riparte da zero — e restavano li' finche' il sistema non svuotava la cache. Giovani no: possono
   * essere di un lavoro che sta scrivendo adesso.
   */
  fun sweepTemp(olderThanMs: Long = 24 * 60 * 60_000L, now: Long = System.currentTimeMillis()): Int =
    temp.listFiles()?.count { now - it.lastModified() > olderThanMs && it.deleteRecursively() } ?: 0

  /**
   * Pulisce le cartelle di scansioni abbandonate (`cacheDir/fluid-scan`) e le bozze inchiostro
   * interrotte (`cacheDir/ink-drafts`) piu' vecchie di [olderThanMs].
   */
  fun sweepCaptureCaches(olderThanMs: Long = 24 * 60 * 60_000L, now: Long = System.currentTimeMillis()): Int {
    val cacheRoot = temp.parentFile ?: return 0
    var removed = 0
    for (dirName in listOf("fluid-scan", "ink-drafts")) {
      val dir = File(cacheRoot, dirName)
      if (!dir.isDirectory) continue
      dir.listFiles()?.forEach { entry ->
        if (now - entry.lastModified() > olderThanMs && entry.deleteRecursively()) removed++
      }
    }
    return removed
  }

  companion object {
    /** Quello che un ripristino sta sostituendo, finche' il nuovo non e' al suo posto. */
    const val BEFORE_RESTORE = ".before-restore"
    /** Quanto deve avere un file senza riga prima che la pulizia lo consideri orfano. */
    const val ORPHAN_MIN_AGE_MS = 15 * 60 * 1000L

    /**
     * Il suffisso della forma d'onda salvata accanto a un audio. E' quello di `FluidAudioEnvelopes.sidecar` di
     * engine-audio (`File(audio.path + ".fluidwave")`): `:core` non dipende da engine-audio, e la regola e' una riga.
     */
    const val WAVE_SIDECAR_SUFFIX = ".fluidwave"

    /** Il nome della forma d'onda di [audioName] (`<parte>.m4a` -> `<parte>.m4a.fluidwave`). */
    fun waveSidecarName(audioName: String): String = audioName + WAVE_SIDECAR_SUFFIX

    /** [referencedAudio] con, per ogni audio citato, la sua forma d'onda: e' citata anche lei. */
    fun withWaveSidecars(referencedAudio: Set<String>): Set<String> =
      if (referencedAudio.isEmpty()) referencedAudio
      else buildSet(referencedAudio.size * 2) {
        addAll(referencedAudio)
        referencedAudio.forEach { name -> if (!name.endsWith(WAVE_SIDECAR_SUFFIX)) add(waveSidecarName(name)) }
      }

    /**
     * Vecchio abbastanza da essere un orfano vero. Un'ora di modifica nel futuro (l'orologio
     * spostato indietro) conta come giovane: meglio un file in piu' per un giorno che uno in meno.
     */
    fun isOldEnough(lastModified: Long, now: Long, minAgeMs: Long = ORPHAN_MIN_AGE_MS): Boolean =
      lastModified > 0 && now - lastModified >= minAgeMs

    /**
     * L'estensione dal nome, altrimenti dal MIME, altrimenti quella di ripiego. Sempre minuscola,
     * mai vuota.
     *
     * La coda dopo l'ultimo punto vale come estensione solo se **comincia per lettera**: "Lezione
     * del 12.09.2026" finisce con quattro cifre, e un file chiamato `<id>.2026` e' un file che
     * nessuna app sa riaprire.
     */
    fun extensionFor(originalName: String, mime: String, fallback: String): String {
      val tail = originalName.substringAfterLast('.', "").lowercase()
      val fromName = tail.takeIf { it.length in 1..5 && it.first().isLetter() && it.all { c -> c.isLetterOrDigit() } }
      if (fromName != null) return fromName
      return when (mime.lowercase()) {
        "audio/mp4", "audio/m4a", "audio/x-m4a", "audio/aac" -> "m4a"
        "audio/mpeg", "audio/mp3" -> "mp3"
        "audio/wav", "audio/x-wav", "audio/wave" -> "wav"
        "audio/ogg", "application/ogg" -> "ogg"
        "audio/opus" -> "opus"
        "audio/flac", "audio/x-flac" -> "flac"
        "audio/webm", "video/webm" -> "webm"
        "video/mp4" -> "mp4"
        "application/pdf" -> "pdf"
        "application/vnd.openxmlformats-officedocument.wordprocessingml.document" -> "docx"
        "text/markdown", "text/x-markdown" -> "md"
        "text/plain" -> "txt"
        "image/jpeg" -> "jpg"
        "image/png" -> "png"
        "image/webp" -> "webp"
        "application/zip" -> "zip"
        else -> fallback
      }
    }
  }
}

object Hashing {
  /** SHA-256 esadecimale di uno stream, letto una volta sola. */
  fun sha256(input: InputStream): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    while (true) {
      val read = input.read(buffer)
      if (read < 0) break
      digest.update(buffer, 0, read)
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
  }

  fun sha256(text: String): String = sha256(text.byteInputStream())

  /** Copia lo stream sul file calcolando l'hash nello stesso passaggio; torna (sha256, byte). */
  fun copyHashing(input: InputStream, target: File): Pair<String, Long> {
    val digest = MessageDigest.getInstance("SHA-256")
    var total = 0L
    target.outputStream().use { out ->
      val buffer = ByteArray(64 * 1024)
      while (true) {
        val read = input.read(buffer)
        if (read < 0) break
        digest.update(buffer, 0, read)
        out.write(buffer, 0, read)
        total += read
      }
    }
    return digest.digest().joinToString("") { "%02x".format(it) } to total
  }
}
