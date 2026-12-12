package dev.pampa.pampanotes.quaderno

import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** A page with synthetic text only. Both exported revisions share their page UUID. */
internal fun syntheticSamsung(file: File, id: String, words: String, title: String = "Quaderno di ottica") {
  fun text(value: String) = binary {
    val record = binary {
      int(value.length)
      write(value.toByteArray(Charsets.UTF_16LE))
      int(0)
      int(0)
      int(16f.toRawBits())
      zeros(13)
      short(1)
      int(0)
      int(value.length)
      zeros(8)
    }
    frame(0, 87)
    frame(6, 10)
    frame(7, 44, binary { block(record) })
    frame(2, 0)
  }
  val header = binary {
    write(4)
    int(8)
    write(4)
    int(0x000c8a80)
    int(4000)
    zeros(42)
    block(text(title))
    block(text(words))
    int(1080)
    int(1528)
  }
  val note = binary { int(header.size + 4); write(header); zeros(28) }
  val digest = MessageDigest.getInstance("SHA-256").digest(note)
  val page = binary {
    int(136); int(128); write(4); int(0); write(4); int(96)
    int(0); int(1080); int(1528); zeros(90)
    int(4000); int(4000); zeros(8)
    int(1); int(8); zeros(4); int(0); zeros(32)
  }
  val pageDigest = MessageDigest.getInstance("SHA-256").digest(page)
  val index = binary {
    write(digest)
    short(1)
    short(id.length)
    write(id.toByteArray(Charsets.UTF_16LE))
    write(pageDigest)
  }
  ZipOutputStream(file.outputStream()).use { zip ->
    fun entry(name: String, body: ByteArray) {
      zip.putNextEntry(ZipEntry(name))
      zip.write(body)
      zip.closeEntry()
    }
    entry("note.note", note + digest)
    entry("pageIdInfo.dat", index)
    entry("$id.page", page + pageDigest + ByteArray(26))
    entry("media/mediaInfo.dat", binary { int(5500); zeros(6) })
  }
}

private fun binary(body: Fields.() -> Unit) = Fields().apply(body).toByteArray()

private class Fields : ByteArrayOutputStream() {
  fun short(value: Int) { write(value); write(value ushr 8) }
  fun int(value: Int) { short(value); short(value ushr 16) }
  fun zeros(size: Int) = write(ByteArray(size))
  fun block(data: ByteArray) { int(data.size); write(data) }
  fun frame(kind: Int, fixed: Int, extra: ByteArray = byteArrayOf()) {
    int(18 + fixed + extra.size)
    short(kind)
    int(if (extra.isEmpty()) 0 else 18 + fixed)
    write(2); short(0); write(4)
    int(if (extra.isEmpty()) 0 else 1)
    zeros(fixed)
    write(extra)
  }
}
