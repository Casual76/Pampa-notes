package dev.pampa.pampanotes.core.quaderno.samsung

import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** Formato sintetico costruito senza chiamare il lettore. */
internal class SamsungFixture {
  class Bytes : ByteArrayOutputStream() {
    fun short(n: Int) { write(n); write(n ushr 8) }
    fun int(n: Int) { short(n); short(n ushr 16) }
    fun long(n: Long) { int(n.toInt()); int((n ushr 32).toInt()) }
    fun float(n: Float) = int(n.toRawBits())
    fun double(n: Double) = long(n.toRawBits())
    fun zeros(n: Int) = write(ByteArray(n))
    fun string(value: String) { short(value.length); write(value.toByteArray(Charsets.UTF_16LE)) }
    fun block(data: ByteArray) { int(data.size); write(data) }
  }

  fun bytes(content: Bytes.() -> Unit) = Bytes().apply(content).toByteArray()
  private fun sha(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes)

  // Maschere di due e quattro byte come nella cornice del tratto.
  fun frame(kind: Int, fixed: ByteArray, mask: Int = 0, flexible: ByteArray = byteArrayOf(), props: Int = 0) = bytes {
    int(18 + fixed.size + flexible.size); short(kind); int(if (flexible.isEmpty()) 0 else 18 + fixed.size)
    write(2); short(props); write(4); int(mask); write(fixed); write(flexible)
  }

  private fun base() = frame(0, bytes {
    int(4000); zeros(46); double(2.0); double(3.0); double(6.0); double(8.0); zeros(5)
  })

  fun stroke(points: Int = 2, x: Double = 3.25, corrupt: Boolean = false) = base() + frame(
    1,
    bytes {
      short(if (corrupt) 60000 else points)
      double(x); double(5.5)
      repeat(points - 1) { short(0x8010); short(64) }
      float(0.5f); repeat(points - 1) { short(1024) }
      int(-3); repeat(points - 1) { short(7) }
      float(1f); repeat(points - 1) { short(0x8800) }
      float(-1f); repeat(points - 1) { short(0x1000) }
      short(2)
    },
    0x248e,
    bytes { int(11); int(0x7f102030); float(3.5f); int(7); int(1); int(57) },
    props = 0x425,
  )

  fun absoluteStroke() = base() + frame(
    1,
    bytes {
      short(2)
      double(2.0); double(3.0); double(5.5); double(8.0)
      float(0.35f); float(0.2f)
      int(800); int(802)
      float(0.8f); float(1f)
      float(-3f); float(3f)
    },
  )

  fun image(fill: Int = 25, original: Int? = 9) = base() + frame(6, ByteArray(8)) +
    frame(7, ByteArray(14), 32, bytes { int(62); short(2); int(fill); zeros(56) }) +
    if (original == null) frame(3, byteArrayOf()) else frame(3, byteArrayOf(), 0x60002, bytes {
      int(3); int(7); int(40); int(51); zeros(32); int(original)
    })

  fun item(kind: Int, data: ByteArray, children: Int = 0) = bytes {
    write(kind); short(children); int(data.size + 32); write(data); zeros(32)
  }

  fun page(vararg objects: ByteArray, pdf: Pair<Int, Int>? = null, token: Int = 1, layers: Int = 1) = bytes {
    int(if (pdf == null) 136 else 162); int(128); write(4); int(0); write(4)
    int(if (pdf == null) 96 else 352); int(0); int(1080); int(80000)
    zeros(90); int(4000); int(4000); zeros(8)
    if (pdf != null) { short(1); int(pdf.first); int(pdf.second); zeros(16) }
    int(layers)
    repeat(layers) {
      int(8); zeros(4); int(objects.size)
      objects.forEach { write(it) }
      zeros(32)
    }
    write(ByteArray(32) { token.toByte() }); zeros(26)
  }

  fun text(value: String, inline: ByteArray? = null, anchor: Int = 0, styled: Boolean = false): ByteArray {
    val record = bytes {
      int(value.length); write(value.toByteArray(Charsets.UTF_16LE))
      int(if (styled) 3 else 0)
      if (styled) {
        short(24); int(19); int(2); int(4); int(2); long(9000000000L)
        short(24); int(3); int(0); int(value.length); int(1); float(14f); int(0)
        short(24); int(5); int(2); int(4); int(3); long(1)
      }
      int(1); short(20); int(6); int(0); int(value.length + 1); int(0); int(0)
      float(16f); zeros(13)
      short(1); int(0); int(value.length)
      if (inline == null) zeros(8) else {
        int(1); int(0); int(1)
        block(bytes { int(inline.size); int(3); write(inline); int(anchor); zeros(8) })
      }
    }
    return base() + frame(6, ByteArray(10)) + frame(7, ByteArray(44), 1, bytes { block(record) }) +
      frame(2, byteArrayOf())
  }

  fun note(
    body: ByteArray = text(""),
    version: Int = 4000,
    withRegistry: Boolean = true,
    voiceId: Int? = null,
    title: String = "T",
  ): ByteArray {
    val head = bytes {
      write(4); int(8); write(4)
      val fields = if (withRegistry) 0x000c8e80 else 0x000c8a80
      int(if (voiceId == null) fields else fields or 0x2000)
      int(version); zeros(34); int(24); int(version)
      block(text(title)); block(body); int(1080); int(1527)
    }
    val raw = bytes {
      int(head.size + 4); write(head); zeros(16)
      if (withRegistry) block(bytes {
        short(2); int(11); string("1;"); int(7); string("synthetic.Brush")
      })
      int(0)
      if (voiceId != null) {
        int(1)
        block(bytes {
          int(voiceId); string("A"); string("00:00:15")
          zeros(16); long(8000000000L); zeros(4); long(8000015000L); zeros(8)
        })
      }
      int(0); int(0)
    }
    return raw + sha(raw)
  }

  fun entries(
    pages: List<ByteArray> = listOf(page()),
    note: ByteArray = note(),
    media: Map<Int, Pair<String, ByteArray>> = emptyMap(),
  ): MutableMap<String, ByteArray> {
    val members = linkedMapOf("note.note" to note)
    members["pageIdInfo.dat"] = bytes {
      write(note.takeLast(32).toByteArray()); short(pages.size)
      pages.forEachIndexed { index, p ->
        string("p$index"); write(p, p.size - 58, 32)
      }
    }
    pages.indices.reversed().forEach { members["p$it.page"] = pages[it] }
    members["media/mediaInfo.dat"] = bytes {
      int(5500); short(media.size)
      media.forEach { (id, pair) ->
        val (name, data) = pair
        block(bytes {
          int(id); string(name)
          write(sha(data).joinToString("") { "%02x".format(it) }.toByteArray())
          zeros(11)
        })
        members["media/$name"] = data
      }
      zeros(4)
    }
    return members
  }

  fun zip(entries: Map<String, ByteArray>, test: (ZipFile) -> Unit) {
    val file = File.createTempFile("synthetic", ".zip")
    try {
      ZipOutputStream(file.outputStream()).use { out ->
        entries.forEach { (name, bytes) ->
          out.putNextEntry(ZipEntry(name)); out.write(bytes); out.closeEntry()
        }
      }
      ZipFile(file).use(test)
    } finally {
      file.delete()
    }
  }
}
