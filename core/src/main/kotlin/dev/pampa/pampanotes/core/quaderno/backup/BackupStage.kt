package dev.pampa.pampanotes.core.quaderno.backup

import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.file.FileVisitResult
import java.nio.file.Files
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.Path
import java.nio.file.SimpleFileVisitor
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardOpenOption.READ
import java.nio.file.attribute.BasicFileAttributes
import java.util.UUID

/** An installed generation or directory exists. Reconcile this ID before retrying. */
internal class BackupUnconfirmed(val id: UUID, cause: IOException) :
  IOException("Confirm backup publication", cause)

/** Dedicated private roots with one writer. No staging directory is ever referenced by a published generation. */
internal object BackupStage {
  const val CAPTURE = ".checkpoint-"
  const val RESTORE = ".restore-"
  private const val TAG = ".quaderno-work"

  fun create(parent: File, prefix: String): File {
    require(prefix == CAPTURE || prefix == RESTORE)
    val stage = Files.createDirectory(parent.toPath().resolve(prefix + UUID.randomUUID())).toFile()
    try {
      File(stage, TAG).outputStream().use { out ->
        out.write(signature(stage))
        out.fd.sync()
      }
      sync(stage)
      sync(parent)
      return stage
    } catch (failure: Throwable) {
      erase(stage)
      throw failure
    }
  }

  fun clean(parent: File, prefix: String) {
    require(prefix == CAPTURE || prefix == RESTORE)
    for (stage in requireNotNull(parent.listFiles())) {
      if (!stage.name.startsWith(prefix) || !Files.isDirectory(stage.toPath(), NOFOLLOW_LINKS)) continue
      val suffix = stage.name.removePrefix(prefix)
      if (runCatching { UUID.fromString(suffix).toString() }.getOrNull() != suffix) continue
      val tag = File(stage, TAG)
      val bytes = signature(stage)
      if (Files.isRegularFile(tag.toPath(), NOFOLLOW_LINKS) && tag.length() == bytes.size.toLong() &&
        tag.readBytes().contentEquals(bytes)) discard(stage)
    }
  }

  fun discard(stage: File) {
    if (Files.notExists(stage.toPath(), NOFOLLOW_LINKS)) return
    erase(stage)
    sync(stage.absoluteFile.parentFile!!)
  }

  fun publish(id: UUID, stage: File, target: File, afterRename: () -> Unit) {
    require(Files.notExists(target.toPath(), NOFOLLOW_LINKS))
    Files.move(stage.toPath(), target.toPath(), ATOMIC_MOVE)
    try {
      afterRename()
      sync(target.absoluteFile.parentFile!!)
    } catch (cause: IOException) {
      throw BackupUnconfirmed(id, cause)
    }
  }

  fun sync(directory: File) {
    FileChannel.open(directory.toPath(), READ).use { it.force(true) }
  }

  private fun signature(stage: File) = ("quaderno/v1/" + stage.name).encodeToByteArray()

  private fun erase(stage: File) {
    Files.walkFileTree(stage.toPath(), object : SimpleFileVisitor<Path>() {
      override fun visitFile(file: Path, attrs: BasicFileAttributes): FileVisitResult {
        if (file != stage.toPath().resolve(TAG)) Files.delete(file)
        return FileVisitResult.CONTINUE
      }
      override fun postVisitDirectory(dir: Path, error: IOException?): FileVisitResult {
        if (error != null) throw error
        if (dir == stage.toPath()) Files.deleteIfExists(dir.resolve(TAG))
        Files.delete(dir)
        return FileVisitResult.CONTINUE
      }
    })
  }
}
