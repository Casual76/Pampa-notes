package dev.pampa.pampanotes.quaderno.voiceexport

import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.util.zip.CRC32

/** Solo barre normalizzate e CRC, mai campioni audio. Per D54 il controllo precede ogni accesso al disco. */
internal class WaveformCache(
  cacheDir: File,
  private val allowed: () -> Boolean,
  private val version: Int = VERSION,
  private val maxEntries: Int = 512,
) {
  private val directory = File(cacheDir, DIRECTORY)

  private fun entry(sha256: String, bars: Int): File? {
    if (!DIGEST.matches(sha256) || bars != waveformBarCount(bars)) return null
    return File(directory, "v$version-$sha256-$bars.bin")
  }

  fun read(sha256: String, bars: Int): List<Float>? {
    val file = entry(sha256, bars) ?: return null
    synchronized(lock) {
      if (!allowed() || !file.isFile) return null
      try {
        readValid(file, bars)?.let {
          file.setLastModified(System.currentTimeMillis())
          return it
        }
      } catch (_: IOException) {
        // Voce persa o troncata: la si può ricostruire dall'asset.
      }
      file.delete()
      return null
    }
  }

  private fun readValid(file: File, bars: Int): List<Float>? {
    val size = bars * Float.SIZE_BYTES
    val expected = size + Int.SIZE_BYTES
    if (file.length() != expected.toLong()) return null
    val bytes = file.readBytes()
    if (bytes.size != expected) return null
    val buffer = ByteBuffer.wrap(bytes)
    if (buffer.getInt(size) != checksum(bytes, size)) return null
    return List(bars) { buffer.float }.takeIf { values -> values.all { it in 0.08f..1f } }
  }

  fun write(sha256: String, values: List<Float>) {
    val file = entry(sha256, values.size) ?: return
    val size = values.size * Float.SIZE_BYTES
    val buffer = ByteBuffer.allocate(size + Int.SIZE_BYTES)
    for (value in values) buffer.putFloat(value)
    buffer.putInt(checksum(buffer.array(), size))
    synchronized(lock) {
      if (!allowed()) return
      try {
        directory.mkdirs()
        val tmp = File.createTempFile("wave-", ".tmp", directory)
        try {
          tmp.writeBytes(buffer.array())
          if (!allowed() || !tmp.renameTo(file)) return
        } finally {
          tmp.delete()
        }
        val entries = directory.listFiles { f -> f.name.endsWith(".bin") }.orEmpty()
        if (entries.size > maxEntries) {
          entries.map { it to it.lastModified() }.sortedBy { it.second }
            .take(entries.size - maxEntries).forEach { it.first.delete() }
        }
      } catch (_: IOException) {
        // La cache è facoltativa anche a disco pieno.
      }
    }
  }

  companion object {
    private const val VERSION = 2
    private const val DIRECTORY = "quaderno-waveforms"
    private val DIGEST = Regex("[0-9a-f]{64}")
    private val ENTRY = Regex("v[0-9]+-([0-9a-f]{64})-[0-9]+[.]bin")
    private val lock = Any()

    private fun checksum(bytes: ByteArray, size: Int) = CRC32().apply { update(bytes, 0, size) }.value.toInt()

    /** D54 · Rimuove tutte le versioni e risoluzioni, anche se la stessa parte è in altre note. */
    fun forget(cacheDir: File, digests: Collection<String>) {
      if (digests.isEmpty()) return
      val targets = digests.toSet()
      synchronized(lock) {
        File(cacheDir, DIRECTORY).listFiles()?.forEach { file ->
          val digest = ENTRY.matchEntire(file.name)?.groupValues?.get(1) ?: return@forEach
          if (digest in targets && file.isFile) file.delete()
        }
      }
    }

    fun sweepAbandoned(cacheDir: File) {
      synchronized(lock) {
        File(cacheDir, DIRECTORY).listFiles()?.forEach { file ->
          val obsolete = file.name.endsWith(".bin") && !file.name.startsWith("v$VERSION-")
          if ((obsolete || file.name.endsWith(".tmp")) && file.isFile) file.delete()
        }
      }
    }
  }
}
