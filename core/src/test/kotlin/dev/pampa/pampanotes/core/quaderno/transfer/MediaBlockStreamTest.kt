package dev.pampa.pampanotes.core.quaderno.transfer

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.*
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

class MediaBlockStreamTest {
  @get:Rule val folder = TemporaryFolder()
  private val block = 131_072
  private val content = ByteArray(2 * block + 717) { (it * 31).toByte() }
  private val media = MediaVersion("audio", "v2", content.size.toLong(), digest(content))
  private val manifest = MediaManifest("account", media, block, List(3) { i ->
    digest(content.copyOfRange(i * block, minOf((i + 1) * block, content.size)))
  })
  private val directory by lazy { folder.newFolder() }
  private val requests = mutableListOf<Long>()

  private fun digest(bytes: ByteArray) = MessageDigest.getInstance("SHA-256").digest(bytes).toHexString()

  private fun sender(open: (Long, ByteArray) -> InputStream) =
    ReplicaSource(manifest.accountId, media, PrivateRoute.LAN, false, { true }) { offset, length ->
      requests.add(offset)
      open(offset, content.copyOfRange(offset.toInt(), offset.toInt() + length))
    }

  private fun transfer(
    sender: ReplicaSource = sender { _, data -> data.inputStream() },
    permitted: () -> Boolean = { true },
    rejected: Boolean = false,
    metered: Boolean = false,
    cancelled: () -> Boolean = { false },
    target: MediaVersion = media,
  ): MediaReceipt {
    val toClient = PipedInputStream(8192)
    val toHost = PipedInputStream(8192)
    val commands = PipedOutputStream(toHost)
    val replies = PipedOutputStream(toClient)
    val worker = Executors.newSingleThreadExecutor()
    try {
      val result = worker.submit<Result<Int>> {
        runCatching {
          replies.use { toHost.use {
            MediaBlockStream(toHost, replies, permitted).provide(manifest, sender)
          } }
        }
      }
      val received = commands.use { toClient.use {
        MediaBlockStream(toClient, commands) { true }.fetch(
          manifest.accountId, target, PrivateRoute.LAN, metered, PrivateMediaReceiver(directory, 512_000),
          cancelled = cancelled)
      } }
      val sent = result.get(5, TimeUnit.SECONDS)
      if (rejected) assertTrue(sent.exceptionOrNull() is IOException)
      else assertTrue(sent.isSuccess)
      return received
    } finally {
      commands.close()
      replies.close()
      toHost.close()
      toClient.close()
      worker.shutdownNow()
      worker.awaitTermination(5, TimeUnit.SECONDS)
    }
  }

  @Test(timeout = 15_000) fun interruptionDoesNotSendTheFirstBlockTwiceEvenOnADifferentConnection() {
    val cut = sender { offset, data ->
      if (offset == 0L) data.inputStream() else data.copyOf(22).inputStream()
    }
    assertEquals(MediaReceipt.Waiting(block.toLong()), transfer(cut, rejected = true))
    assertEquals(listOf(0L, block.toLong()), requests)
    assertFalse(directory.listFiles()!!.any { it.extension == "media" })
    requests.clear()
    val result = transfer() as MediaReceipt.Available
    assertArrayEquals(content, result.file.readBytes())
    assertEquals(listOf(block.toLong(), 2L * block), requests)
    requests.clear()
    assertEquals(result, transfer())
    assertTrue(requests.isEmpty())
  }

  @Test(timeout = 10_000) fun aWrongDigestNeverReachesThePublishedCopy() {
    val wrong = sender { _, data -> data.apply { this[0]++ }.inputStream() }
    assertEquals(MediaReceipt.Corrupt, transfer(wrong))
    assertEquals(listOf(0L), requests)
    assertFalse(directory.listFiles()!!.any { it.extension == "media" })
  }

  @Test(timeout = 10_000) fun senderStopsAtRevocationAndNeverPublishesAnIncompleteBlock() {
    val allowed = AtomicBoolean(true)
    var calls = 0
    val stopped = sender { _, data ->
      object : ByteArrayInputStream(data) {
        override fun read(bytes: ByteArray, off: Int, len: Int): Int {
          calls++
          return super.read(bytes, off, len).also { allowed.set(false) }
        }
      }
    }
    assertEquals(MediaReceipt.Waiting(0), transfer(stopped, allowed::get, rejected = true))
    assertEquals(1, calls)
    assertFalse(directory.listFiles()!!.any { it.extension == "media" })
  }

  @Test(timeout = 10_000) fun theClientRequiresAnAuthorizedRouteAndTheSameResourceVersion() {
    assertEquals(MediaReceipt.Waiting(0), transfer(rejected = true, metered = true))
    assertEquals(MediaReceipt.Cancelled, transfer(rejected = true, cancelled = { true }))
    assertThrows(IOException::class.java) { transfer(target = media.copy(version = "another")) }
    assertTrue(requests.isEmpty())
    assertTrue(directory.listFiles()!!.isEmpty())
  }

  @Test fun noHandshakeOrManifestBytesAreWrittenWithoutBothPermissions() {
    val output = ByteArrayOutputStream()
    val send = sender { _, data -> data.inputStream() }
    assertThrows(IOException::class.java) {
      MediaBlockStream(content.inputStream(), output) { false }.provide(manifest, send)
    }
    assertEquals(0, output.size())
    val other = ReplicaSource("other", media, PrivateRoute.LAN, false, { true }) { _, _ -> error("no read") }
    assertThrows(IOException::class.java) {
      MediaBlockStream(content.inputStream(), output) { true }.provide(manifest, other)
    }
    assertEquals(0, output.size())
  }

  @Test fun cancellingWhileTheHeaderOrDigestIsBeingReadPreservesExistingProgress() {
    val interrupted = sender { offset, data ->
      if (offset > 0) byteArrayOf().inputStream() else data.inputStream()
    }
    assertEquals(MediaReceipt.Waiting(block.toLong()), transfer(interrupted, rejected = true))
    val partial = directory.listFiles()!!.single()
    val previous = partial.readBytes()
    val response = ByteArrayOutputStream().apply {
      DataOutputStream(this).apply {
        writeInt(0x514D4201)
        write(manifest.storageKey().hexToByteArray())
        writeInt(block)
        repeat(manifest.blockCount) { write(manifest.hashBytes(it)) }
      }
    }.toByteArray()
    for (count in listOf(14, 53)) {
      var cancelled = false
      val closing = object : ByteArrayInputStream(response, 0, count) {
        override fun read(dst: ByteArray, off: Int, len: Int): Int {
          if (available() == 0) {
            cancelled = true
            throw IOException("cancelled connection")
          }
          return super.read(dst, off, len)
        }
      }
      val link = MediaBlockStream(closing, ByteArrayOutputStream()) { true }
      assertEquals(MediaReceipt.Cancelled, link.fetch("account", media, PrivateRoute.LAN, false,
        PrivateMediaReceiver(directory, content.size.toLong()), cancelled = { cancelled }))
      assertArrayEquals(previous, partial.readBytes())
    }
  }

  @Test fun decliningMeteredNetworkStillReportsVerifiedLocalProgressWithZeroTraffic() {
    val interrupted = sender { offset, data ->
      if (offset > 0) byteArrayOf().inputStream() else data.inputStream()
    }
    val commands = ByteArrayOutputStream()
    fun local() = MediaBlockStream(ByteArrayInputStream(byteArrayOf()), commands) { true }.fetch(
      "account", media, PrivateRoute.TAILSCALE_RELAY, true, PrivateMediaReceiver(directory, 512_000),
      known = manifest)
    assertEquals(MediaReceipt.Waiting(block.toLong()), transfer(interrupted, rejected = true))
    assertEquals(MediaReceipt.Waiting(block.toLong()), local())
    val published = transfer() as MediaReceipt.Available
    assertEquals(published, local())
    assertEquals(0, commands.size())
  }
}
