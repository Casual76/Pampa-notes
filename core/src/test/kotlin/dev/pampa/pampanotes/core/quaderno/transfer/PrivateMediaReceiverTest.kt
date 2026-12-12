package dev.pampa.pampanotes.core.quaderno.transfer

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.security.MessageDigest

class PrivateMediaReceiverTest {
  @get:Rule val folder = TemporaryFolder()

  private val bytes = "0123456789abcd".toByteArray()
  private val media = MediaVersion("audio", "v2", bytes.size.toLong(), sha(bytes))
  private val blocks = bytes.asList().chunked(4).map { sha(it.toByteArray()) }
  private val manifest = MediaManifest("account", media, 4, blocks)

  private fun receiver() = PrivateMediaReceiver(folder.root, maxStagingBytes = 100)
  private fun partial() = folder.root.listFiles()!!.single { it.extension == "part" }

  private inner class Peer(
    route: PrivateRoute = PrivateRoute.LAN,
    account: String = "account",
    copy: MediaVersion = media,
    metered: Boolean = false,
    permitted: () -> Boolean = { true },
    open: (Long, Int) -> InputStream = { offset, size -> range(offset, size) },
  ) {
    val requests = mutableListOf<Pair<Long, Int>>()
    val source = ReplicaSource(account, copy, route, metered, permitted) { offset, size ->
      requests.add(offset to size)
      open(offset, size)
    }
  }

  private fun range(offset: Long, size: Int) = ByteArrayInputStream(bytes, offset.toInt(), size)
  private fun sha(data: ByteArray) = MessageDigest.getInstance("SHA-256").digest(data).toHexString()
  private fun ready(result: MediaReceipt): File = (result as MediaReceipt.Available).file

  @Test
  fun `il tablet si interrompe poi un nuovo ricevitore completa dal telefono via ripetitore`() {
    val tablet = Peer { offset, size ->
      if (offset == 8L) throw IOException("offline")
      range(offset, size)
    }
    assertEquals(MediaReceipt.Waiting(8), receiver().receive(manifest, listOf(tablet.source)))
    assertArrayEquals(bytes.copyOf(8), partial().readBytes())
    assertFalse(folder.root.listFiles()!!.any { it.extension == "media" })

    // Simula un ulteriore arresto durante la scrittura di un blocco.
    partial().appendBytes(byteArrayOf(91, 92))
    val phone = Peer(PrivateRoute.TAILSCALE_RELAY)
    val file = ready(receiver().receive(manifest, listOf(phone.source)))
    assertEquals(listOf(8L to 4, 12L to 2), phone.requests)
    assertArrayEquals(bytes, file.readBytes())
    assertFalse(folder.root.listFiles()!!.any { it.extension == "part" })
  }

  @Test
  fun `prima la LAN anche del PC poi Tailscale diretto poi ripetitore senza duplicare blocchi sani`() {
    val pc = Peer { offset, size ->
      if (offset >= 4) throw IOException("PC sospeso")
      range(offset, size)
    }
    val direct = Peer(PrivateRoute.TAILSCALE_DIRECT) { offset, size ->
      if (offset >= 8) throw IOException("cambio rete")
      range(offset, size)
    }
    val relay = Peer(PrivateRoute.TAILSCALE_RELAY)
    val sources = listOf(relay.source, direct.source, pc.source)
    assertArrayEquals(bytes, ready(receiver().receive(manifest, sources)).readBytes())
    assertEquals(listOf(0L to 4, 4L to 4), pc.requests)
    assertEquals(listOf(4L to 4, 8L to 4), direct.requests)
    assertEquals(listOf(8L to 4, 12L to 2), relay.requests)
  }

  @Test
  fun `nessuna lettura da un altro account o da una copia sbagliata o senza permesso`() {
    val excluded = listOf(
      Peer(account = "altro"),
      Peer(copy = media.copy(resourceId = "foto")),
      Peer(copy = media.copy(version = "v1")),
      Peer(copy = media.copy(sha256 = sha(bytes.reversedArray()))),
      Peer(copy = media.copy(byteCount = media.byteCount + 1)),
      Peer(permitted = { false }),
    )
    val pc = Peer(PrivateRoute.TAILSCALE, metered = true)
    val sources = (excluded + pc).map { it.source }
    assertEquals(MediaReceipt.Waiting(0), receiver().receive(manifest, sources))
    assertTrue(pc.requests.isEmpty())
    assertArrayEquals(bytes, ready(receiver().receive(manifest, sources, allowMetered = true)).readBytes())
    assertTrue(excluded.all { it.requests.isEmpty() })
  }

  @Test
  fun `revoca durante il blocco scarta la risposta e ricomincia dallo stesso offset`() {
    var permitted = true
    val tablet = Peer(permitted = { permitted }) { offset, size ->
      if (offset == 4L) permitted = false
      range(offset, size)
    }
    val phone = Peer(PrivateRoute.TAILSCALE)
    ready(receiver().receive(manifest, listOf(tablet.source, phone.source)))
    assertEquals(listOf(0L to 4, 4L to 4), tablet.requests)
    assertEquals(4L to 4, phone.requests.first())
  }

  @Test
  fun `senza copie compatibili non crea parziali vuoti per ogni media in attesa`() {
    val old = Peer(copy = media.copy(version = "v1"))
    assertEquals(MediaReceipt.Waiting(0), receiver().receive(manifest, listOf(old.source)))
    assertTrue(folder.root.listFiles()!!.isEmpty())
  }

  @Test
  fun `arresto improvviso e corruzione a pari dimensione del parziale salvano gli altri blocchi`() {
    val first = Peer { offset, size ->
      if (offset == 12L) throw SimulatedCrash()
      range(offset, size)
    }
    assertThrows(SimulatedCrash::class.java) {
      receiver().receive(manifest, listOf(first.source))
    }
    RandomAccessFile(partial(), "rw").use { it.seek(5L); it.write(0) }
    val next = Peer()
    assertArrayEquals(bytes, ready(receiver().receive(manifest, listOf(next.source))).readBytes())
    assertEquals(listOf(4L to 4, 12L to 2), next.requests)
  }

  private class SimulatedCrash : RuntimeException()

  @Test
  fun `annullamento sull'ultimo blocco e ripresa senza pubblicazione anticipata`() {
    var cancelled = false
    val peer = Peer { offset, size ->
      if (offset == 12L) cancelled = true
      range(offset, size)
    }
    val result = receiver().receive(manifest, listOf(peer.source), cancelled = { cancelled })
    assertEquals(MediaReceipt.Cancelled, result)
    assertEquals(12L, partial().length())
    assertFalse(folder.root.listFiles()!!.any { it.extension == "media" })
    val other = Peer()
    assertArrayEquals(bytes, ready(receiver().receive(manifest, listOf(other.source))).readBytes())
    assertEquals(listOf(12L to 2), other.requests)
  }

  @Test
  fun `il file locale della lunghezza giusta viene ricontrollato e riparato solo a verifica completa`() {
    val file = ready(receiver().receive(manifest, listOf(Peer().source)))
    val wrong = bytes.reversedArray()
    file.writeBytes(wrong)
    val bad = Peer { _, size -> ByteArrayInputStream(ByteArray(size)) }
    assertEquals(MediaReceipt.Corrupt, receiver().receive(manifest, listOf(bad.source)))
    assertArrayEquals(wrong, file.readBytes())
    val good = Peer { offset, size ->
      assertArrayEquals(wrong, file.readBytes())
      range(offset, size)
    }
    assertEquals(file, ready(receiver().receive(manifest, listOf(good.source))))
    assertArrayEquals(bytes, file.readBytes())
  }

  @Test
  fun `ultima copia valida mai riscritta o espulsa per un altro account versione o limite disco`() {
    val file = ready(receiver().receive(manifest, listOf(Peer().source)))
    assertTrue(file.setLastModified(1_000_000L))
    val noSpace = PrivateMediaReceiver(folder.root, maxStagingBytes = 0)
    val peer = Peer()
    assertEquals(file, ready(noSpace.receive(manifest, listOf(peer.source))))
    assertEquals(1_000_000L, file.lastModified())
    assertTrue(peer.requests.isEmpty())
    val next = MediaManifest("account", media.copy(version = "v3"), 4, blocks)
    assertEquals(MediaReceipt.OverLimit, noSpace.receive(next, listOf(Peer(copy = next.media).source)))
    val foreign = MediaManifest("altro", media, 4, blocks)
    assertEquals(MediaReceipt.Waiting(0), receiver().receive(foreign, listOf(peer.source)))
    assertArrayEquals(bytes, file.readBytes())
  }

  @Test
  fun `impronta intera errata anche con singoli blocchi integri non promuove nulla`() {
    val wrong = media.copy(sha256 = sha(bytes.reversedArray()))
    val result = receiver().receive(MediaManifest("account", wrong, 4, blocks), listOf(Peer(copy = wrong).source))
    assertEquals(MediaReceipt.Corrupt, result)
    assertFalse(folder.root.listFiles()!!.any { it.extension == "media" })
  }

  @Test
  fun `arresto prima della pubblicazione poi conferma dal disco senza sorgenti`() {
    val result = receiver().receive(manifest, listOf(Peer().source), cancelled = {
      folder.root.listFiles()!!.any { it.extension == "part" && it.length() == media.byteCount }
    })
    assertEquals(MediaReceipt.Cancelled, result)
    assertArrayEquals(bytes, partial().readBytes())
    val file = ready(receiver().receive(manifest, emptyList()))
    assertArrayEquals(bytes, file.readBytes())
  }

  @Test
  fun `la conferma rilegge il disco anche se tutte le risposte erano integre`() {
    val peer = Peer { offset, size ->
      if (offset == 12L) RandomAccessFile(partial(), "rw").use { it.write(0) }
      range(offset, size)
    }
    assertEquals(MediaReceipt.Corrupt, receiver().receive(manifest, listOf(peer.source)))
    val other = Peer()
    assertArrayEquals(bytes, ready(receiver().receive(manifest, listOf(other.source))).readBytes())
    assertEquals(listOf(0L to 4), other.requests)
  }

  @Test
  fun `un errore del disco non viene confuso con la perdita del peer`() {
    val offline = Peer { offset, size ->
      if (offset > 0) throw IOException("offline")
      range(offset, size)
    }
    assertEquals(MediaReceipt.Waiting(4), receiver().receive(manifest, listOf(offline.source)))
    val path = partial()
    assertTrue(path.delete())
    assertTrue(path.mkdir())
    val peer = Peer()
    assertThrows(IOException::class.java) { receiver().receive(manifest, listOf(peer.source)) }
    assertTrue(peer.requests.isEmpty())
    assertTrue(path.isDirectory)
  }

  @Test
  fun `un file da oltre 20 MiB passa un blocco alla volta e si riapre senza rete`() {
    val block = ByteArray(1024 * 1024) { it.toByte() }
    val tail = byteArrayOf(25, 17)
    val hash = MessageDigest.getInstance("SHA-256")
    repeat(20) { hash.update(block) }
    val copy = media.copy(byteCount = 20L * block.size + tail.size, sha256 = hash.digest(tail).toHexString())
    val blockHash = sha(block)
    val request = MediaManifest("account", copy, block.size, List(20) { blockHash } + sha(tail))
    val peer = Peer(copy = copy) { offset, size ->
      val expected = if (offset == 20L * block.size) tail else block
      assertEquals(expected.size, size)
      ByteArrayInputStream(expected)
    }
    val store = PrivateMediaReceiver(folder.root, maxStagingBytes = copy.byteCount)
    val file = ready(store.receive(request, listOf(peer.source)))
    assertEquals(21, peer.requests.size)
    assertEquals(copy.byteCount, file.length())
    assertEquals(file, ready(store.receive(request, emptyList())))
  }

  @Test
  fun `risposte corte lunghe o corrotte vengono chiuse e scartate prima della scrittura`() {
    for (response in listOf(bytes.copyOf(3), bytes.copyOf(5), ByteArray(4))) {
      var closed = false
      val bad = Peer { _, _ ->
        object : ByteArrayInputStream(response) {
          override fun close() { closed = true }
        }
      }
      val result = receiver().receive(manifest, listOf(bad.source))
      assertTrue(result !is MediaReceipt.Available)
      assertTrue(closed)
      assertEquals(0L, partial().length())
    }
    val bad = Peer { _, size -> ByteArrayInputStream(ByteArray(size)) }
    val good = Peer()
    ready(receiver().receive(manifest, listOf(bad.source, good.source)))
    assertEquals(0L to 4, good.requests.first())
    assertEquals(1, bad.requests.size)
  }

  @Test
  fun `due ricevitori dello stesso oggetto non scaricano due volte`() {
    val second = Peer()
    val first = Peer { offset, size ->
      assertEquals(MediaReceipt.InProgress, receiver().receive(manifest, listOf(second.source)))
      range(offset, size)
    }
    ready(receiver().receive(manifest, listOf(first.source)))
    assertTrue(second.requests.isEmpty())
  }

  @Test
  fun `limiti del manifesto prima di allocazioni e I O anche oltre Int MAX`() {
    assertThrows(IllegalArgumentException::class.java) { MediaManifest("account", media, 0, blocks) }
    assertThrows(IllegalArgumentException::class.java) { MediaManifest("account", media, Int.MAX_VALUE, listOf(media.sha256)) }
    assertThrows(IllegalArgumentException::class.java) { MediaManifest("account", media, 4, blocks.dropLast(1)) }
    assertThrows(IllegalArgumentException::class.java) { MediaManifest("account", media, 4, blocks.drop(1) + "xyz") }
    assertThrows(IllegalArgumentException::class.java) { MediaManifest("account", media.copy(byteCount = Long.MAX_VALUE), 4, blocks) }
    assertThrows(IllegalArgumentException::class.java) { media.copy(byteCount = -1) }
    val big = media.copy(byteCount = Int.MAX_VALUE.toLong() + 2)
    val request = MediaManifest("account", big, 1024 * 1024, List(2049) { media.sha256 })
    val peer = Peer(copy = big)
    assertEquals(MediaReceipt.OverLimit, receiver().receive(request, listOf(peer.source)))
    assertTrue(peer.requests.isEmpty())
    assertTrue(folder.root.listFiles()!!.isEmpty())
  }

  @Test fun aPublishedFileOnlyDownloadsTheDamagedBlock() {
    val old = ready(receiver().receive(manifest, listOf(Peer().source)))
    RandomAccessFile(old, "rw").use { it.seek(5L); it.write(115) }
    val peer = Peer()
    val repaired = ready(receiver().receive(manifest, listOf(peer.source)))
    assertArrayEquals(bytes, repaired.readBytes())
    assertEquals(listOf(4L to 4), peer.requests)
  }
}
