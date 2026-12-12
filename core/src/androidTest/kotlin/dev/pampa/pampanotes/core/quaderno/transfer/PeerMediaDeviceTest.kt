package dev.pampa.pampanotes.core.quaderno.transfer

import android.os.Bundle
import android.os.Process
import androidx.test.platform.app.InstrumentationRegistry
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.replica.NotebookReplica
import dev.pampa.pampanotes.core.quaderno.replica.ReplicaAccess
import dev.pampa.pampanotes.core.quaderno.replica.ReplicaAddress
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import java.io.*
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.crypto.spec.SecretKeySpec
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import org.junit.Assert.*
import org.junit.Test

/**
 * Two ephemeral test identities, no personal notes or service accounts. With no
 * arguments use loopback on a single Android. With an explicit run identifier
 * the lab pairs two test APKs through their public certificates, then connects
 * their loopback sockets. No media file is passed through the lab file courier.
 */
class PeerMediaDeviceTest {
  @Test fun resumeAfterAnInterruptedConnection() {
    val runner = InstrumentationRegistry.getInstrumentation()
    require(runner.context.packageName == PACKAGE && runner.targetContext.packageName == PACKAGE)
    val root = runner.targetContext.noBackupFilesDir
    val args = InstrumentationRegistry.getArguments()
    val keys = args.keySet().filter { it.startsWith("notebook") }.toSet()
    if (keys.isEmpty()) {
      val run = UUID.randomUUID()
      val left = Trial(root, run, "a")
      val right = Trial(root, run, "b")
      try {
        left.create()
        right.create()
        right.local.copyTo(left.peer)
        left.local.copyTo(right.peer)
        val worker = Executors.newSingleThreadExecutor()
        try {
          for (cut in listOf(true, false)) {
            left.listener().use { socket ->
              val sending = worker.submit { left.serve(socket, cut) }
              right.fetch(socket.localPort, cut, anotherProcess = false)
              sending.get(90, TimeUnit.SECONDS)
            }
          }
        } finally {
          worker.shutdownNow()
          check(worker.awaitTermination(15, TimeUnit.SECONDS))
        }
      } finally {
        try { left.clean() } finally { right.clean() }
      }
      return
    }

    val id = requireNotNull(args.getString("notebookRun"))
    val run = UUID.fromString(id)
    require(run.toString() == id)
    val side = requireNotNull(args.getString("notebookSide"))
    val action = requireNotNull(args.getString("notebookStep"))
    val receiving = action == "fetchCut" || action == "fetchRest"
    val required = setOf("notebookRun", "notebookStep", "notebookSide")
    require(keys == if (receiving) required + "notebookPort" else required)
    val trial = Trial(root, run, side)
    when (action) {
      "create" -> trial.create()
      "serve" -> trial.listener().use { server ->
        trial.announce(server.localPort)
        trial.serve(server, cut = true)
        trial.serve(server, cut = false)
      }
      "fetchCut", "fetchRest" -> {
        val port = requireNotNull(args.getString("notebookPort")).toInt()
        require(port in 1024..65535)
        trial.fetch(port, action == "fetchCut", anotherProcess = true)
      }
      "clean" -> trial.clean()
      else -> error("Unknown lab step")
    }
    runner.sendStatus(2, Bundle().apply { putString("notebookVerified", "$action $run $side") })
  }

  private class Trial(parent: File, private val run: UUID, private val side: String) {
    private val identity = PeerTestIdentity(run, side)
    private val root = File(parent, "qn-peer-$run-$side")
    private val owner = root.resolve("owner")
    val local = root.resolve("local.der")
    val peer = root.resolve("peer.der")
    private val scope = ReplicaAddress(uuid("account"), uuid("book"), uuid("note"), uuid("generation"), 1)
    private val noteId = scope.note.toString()
    private val account = scope.account.toString()
    // Reproducible test key for the synthetic note packet only. The TLS keys
    // are unique to each test installation and never leave AndroidKeyStore.
    private val fixture = SecretKeySpec(MessageDigest.getInstance("SHA-256")
      .digest("test-only-$run".encodeToByteArray()), "AES")
    private fun uuid(label: String) = UUID.nameUUIDFromBytes("$run/$label".encodeToByteArray())
    private fun store() = NotebookStore(root.resolve("notes"))
    private fun media(asset: Asset) = MediaVersion(uuid("audio").toString(), uuid("v1").toString(),
      asset.bytes, asset.sha256)

    private fun checkRoot() {
      check(root.isDirectory && !Files.isSymbolicLink(root.toPath()))
      check(owner.isFile && !Files.isSymbolicLink(owner.toPath()) && owner.readText() == "$run $side")
    }

    fun create() {
      check(root.mkdir())
      owner.writeText("$run $side")
      try {
        val der = try { identity.create() } catch (failure: Throwable) {
          check(owner.delete())
          check(root.delete())
          throw failure
        }
        local.writeBytes(der)
        if (side == "a") createSource()
      } catch (failure: Throwable) {
        if (root.exists()) clean()
        throw failure
      }
    }

    private fun createSource() {
      val audio = root.resolve("signal.wav")
      val payload = 66 * 16000 * 2
      val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".encodeToByteArray()); putInt(payload + 36); put("WAVEfmt ".encodeToByteArray())
        putInt(16); putShort(1); putShort(1); putInt(16000); putInt(32000); putShort(2); putShort(16)
        put("data".encodeToByteArray()); putInt(payload)
      }
      // A new signal, rather than a seed from which the receiving side could regenerate it.
      val random = SecureRandom()
      audio.outputStream().use { out ->
        out.write(header.array())
        val bytes = ByteArray(32000)
        repeat(66) { random.nextBytes(bytes); out.write(bytes) }
      }
      val asset = Asset(NotebookArchive.sha256(audio), audio.length(), "audio/wav")
      val part = RecordingPart(asset = asset, durationMs = 66_000)
      val anchor = AudioAnchor(part.id, 3650, 4000)
      val text = PageText("Prisma", anchors = listOf(TextAnchor(0, 6, anchor)))
      val stroke = PenStroke(points = InkPoints.Builder().apply { add(45f, 90f, 0) }.build(), audio = anchor)
      val note = NotebookDocument(info = NoteInfo(id = noteId), pages = listOf(NotePage(text = text,
        strokes = listOf(stroke))), recordings = listOf(Recording(parts = listOf(part))))
      assertEquals(1L, store().save(note, mapOf(asset.sha256 to audio)).revision)
      check(audio.delete())
    }

    private fun tls(): javax.net.ssl.SSLContext {
      require(peer.isFile && !Files.isSymbolicLink(peer.toPath()) && peer.length() in 1..4096L)
      return identity.context(peer.readBytes())
    }

    fun listener(): SSLServerSocket {
      require(side == "a")
      checkRoot()
      return (tls().serverSocketFactory.createServerSocket() as SSLServerSocket).apply {
        needClientAuth = true
        enabledProtocols = arrayOf(PROTOCOL)
        soTimeout = 150_000
        bind(InetSocketAddress(LOOPBACK, 0), 1)
        check(inetAddress.isLoopbackAddress)
      }
    }

    fun announce(port: Int) {
      val signal = root.resolve("listening")
      require(!signal.exists())
      val staging = root.resolve("opening")
      staging.writeText(port.toString())
      Files.move(staging.toPath(), signal.toPath(), ATOMIC_MOVE)
    }

    private fun SSLSocket.authenticate() {
      require(inetAddress.isLoopbackAddress && localAddress.isLoopbackAddress)
      soTimeout = 120_000
      enabledProtocols = arrayOf(PROTOCOL)
      startHandshake()
      assertEquals(PROTOCOL, session.protocol)
      assertArrayEquals(peer.readBytes(), session.peerCertificates.single().encoded)
    }

    private class Cut : IOException("Interruption requested by the test")

    fun serve(server: SSLServerSocket, cut: Boolean) {
      require(side == "a" && server.needClientAuth)
      bounded(server.accept() as SSLSocket) { socket ->
        socket.authenticate()
        val store = store()
        val note = store.load(noteId)
        if (cut) {
          val packet = ByteArrayOutputStream()
          NotebookReplica.sendCompact(scope, fixture, note, packet) { ReplicaAccess.ORDINARY }
          check(packet.size() in 1..MAX_PACKET)
          DataOutputStream(socket.outputStream).apply {
            writeInt(packet.size())
            packet.writeTo(this)
            flush()
          }
        }
        val version = media(note.assets().single())
        PrivateMediaSender(store, root, LIMIT).prepare(account, noteId, note.revision, version) { true }.use { ready ->
          val original = ready.source(PrivateRoute.LAN, false) { true }
          val requested = mutableListOf<Long>()
          val source = ReplicaSource(account, version, original.route, false, original.permitted) { offset, length ->
            requested.add(offset)
            val bytes = original.openRange(offset, length)
            if (!cut || offset != BLOCK) bytes else object : FilterInputStream(bytes) {
              var remaining = 128 * 1024
              override fun read(buffer: ByteArray, off: Int, len: Int): Int {
                if (remaining == 0) throw Cut()
                val read = super.read(buffer, off, minOf(len, remaining))
                require(read > 0)
                remaining -= read
                return read
              }
            }
          }
          val link = MediaBlockStream(socket.inputStream, socket.outputStream) { socket.isConnected && !socket.isClosed }
          if (cut) {
            assertThrows(Cut::class.java) { link.provide(ready.manifest, source) }
            assertEquals(listOf(0L, BLOCK), requested)
          } else {
            assertEquals(2, link.provide(ready.manifest, source))
            assertEquals(listOf(BLOCK, BLOCK * 2), requested)
          }
        }
      }
    }

    fun fetch(port: Int, cut: Boolean, anotherProcess: Boolean) {
      require(side == "b")
      checkRoot()
      val store = store()
      val pid = root.resolve("first-pid")
      if (!cut && anotherProcess) assertNotEquals(pid.readText().toInt(), Process.myPid())
      bounded(tls().socketFactory.createSocket() as SSLSocket) { socket ->
        socket.connect(InetSocketAddress(LOOPBACK, port), 45_000)
        socket.authenticate()
        if (cut) {
          require(store.list().isEmpty())
          val data = DataInputStream(socket.inputStream)
          val packet = ByteArray(data.readInt().also { require(it in 1..MAX_PACKET) })
          data.readFully(packet)
          val note = NotebookReplica.receiveCompact(scope, fixture, packet.inputStream()) { ReplicaAccess.ORDINARY }
          store.save(note.copy(revision = 0))
        }
        val local = store.load(noteId)
        val audio = local.recordings.single().parts.single()
        assertEquals(2_112_044L, audio.asset.bytes)
        assertEquals(setOf(audio.asset.sha256), local.missingMedia)
        assertEquals(3650L, local.pages.single().text.anchors.single().audio.startMs)
        val incoming = root.resolve("media").apply { mkdir() }
        val link = MediaBlockStream(socket.inputStream, socket.outputStream) { socket.isConnected && !socket.isClosed }
        val received = link.fetch(account, media(audio.asset), PrivateRoute.LAN, false,
          PrivateMediaReceiver(incoming, LIMIT))
        if (cut) {
          assertEquals(MediaReceipt.Waiting(BLOCK), received)
          val only = incoming.listFiles()!!.single()
          assertEquals("part", only.extension)
          assertEquals(BLOCK, only.length())
          val before = checkNotNull(link.receivedManifest)
          val unavailable = MediaBlockStream(ByteArrayInputStream(byteArrayOf()), ByteArrayOutputStream()) { true }
          assertEquals(received, unavailable.fetch(account, media(audio.asset), PrivateRoute.TAILSCALE, true,
            PrivateMediaReceiver(incoming, LIMIT), known = before))
          assertTrue(store.load(noteId).missingMedia.contains(audio.asset.sha256))
          val page = local.pages.single()
          assertEquals("Prisma", page.text.value)
          val annotated = page.copy(text = page.text.copy(value = "Prisma e lenti"))
          store.save(local.copy(pages = listOf(annotated)))
          pid.writeText(Process.myPid().toString())
        } else {
          val complete = (received as MediaReceipt.Available).file
          assertEquals(audio.asset.sha256, NotebookArchive.sha256(complete))
          store.attachReplicaMedia(noteId, audio.asset, complete)
          check(complete.delete())
          val saved = store().load(noteId)
          assertTrue(saved.missingMedia.isEmpty())
          assertEquals(3L, saved.revision)
          val page = saved.pages.single()
          assertEquals("Prisma e lenti", page.text.value)
          assertEquals(audio.id, page.strokes.single().audio!!.partId)
          assertEquals(page.strokes.single().audio, page.text.anchors.single().audio)
          store.verifyAsset(noteId, audio.asset)
        }
      }
    }

    fun clean() {
      if (root.exists()) checkRoot()
      identity.remove()
      if (!root.exists()) return
      // Verify before deleting. Never enter a symbolic link under the test folder.
      fun checked(item: File, entries: MutableList<File>) {
        check(!Files.isSymbolicLink(item.toPath()))
        if (item.isDirectory) for (child in checkNotNull(item.listFiles())) checked(child, entries)
        else check(item.isFile)
        entries.add(item)
      }
      val entries = mutableListOf<File>()
      checked(root, entries)
      entries.filterNot { it == owner || it == root }.forEach { check(it.delete()) }
      check(owner.delete())
      check(root.delete())
    }
  }

  @Test fun cleanupAlsoRemovesAnIdentityWhoseTestDirectoryHasGone() {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    require(context.packageName == PACKAGE)
    val run = UUID.randomUUID()
    val key = PeerTestIdentity(run, "b")
    key.create()
    try {
      Trial(context.noBackupFilesDir, run, "b").clean()
      key.create()
    } finally {
      key.remove()
    }
  }

  @Test(timeout = 30_000) fun aPeerThatNeverReadsCannotBlockTheTestWriterIndefinitely() {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    require(context.packageName == PACKAGE)
    // Only zero-filled test buffers. The same close deadline protects both TLS endpoints.
    java.net.ServerSocket(0, 1, LOOPBACK).use { server ->
      java.net.Socket().use { idle ->
        idle.receiveBufferSize = 4096
        idle.connect(InetSocketAddress(LOOPBACK, server.localPort), 5000)
        val sender = server.accept()
        sender.sendBufferSize = 4096
        assertThrows(IOException::class.java) {
          bounded(sender, 300) { socket ->
            val block = ByteArray(64 * 1024)
            repeat(1024) { socket.outputStream.write(block) }
          }
        }
        assertTrue(sender.isClosed)
      }
    }
  }

  private companion object {
    // SO_TIMEOUT only bounds reads. Close the active socket on a separate thread
    // so a blocked write cannot outlive the trial, even after a broken lab link.
    private fun <S : java.net.Socket> bounded(
      socket: S, timeout: Long = 150_000L, run: (S) -> Unit,
    ) {
      val timer = Executors.newSingleThreadScheduledExecutor()
      val cutoff = timer.schedule({ socket.close() }, timeout, TimeUnit.MILLISECONDS)
      try {
        socket.use(run)
      } finally {
        cutoff.cancel(false)
        timer.shutdownNow()
        check(timer.awaitTermination(15, TimeUnit.SECONDS))
      }
    }

    const val PACKAGE = "dev.pampa.pampanotes.core.test"
    const val PROTOCOL = "TLSv1.2"
    const val MAX_PACKET = 128 * 1024
    const val LIMIT = 4L * 1024 * 1024
    const val BLOCK = 1024L * 1024
    val LOOPBACK: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
  }
}
