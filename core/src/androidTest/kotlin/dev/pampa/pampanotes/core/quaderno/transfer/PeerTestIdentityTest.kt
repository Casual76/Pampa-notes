package dev.pampa.pampanotes.core.quaderno.transfer

import java.nio.ByteBuffer
import java.security.cert.CertificateException
import java.util.UUID
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLEngineResult.HandshakeStatus
import javax.net.ssl.SSLEngineResult.Status
import javax.net.ssl.SSLException
import org.junit.Assert.*
import org.junit.Test

class PeerTestIdentityTest {
  @Test fun onlyExactSides() {
    for (side in listOf("", "A", "B", "a ", "ab", "c")) {
      assertThrows(IllegalArgumentException::class.java) { PeerTestIdentity(UUID.randomUUID(), side) }
    }
  }

  @Test fun exclusiveCreationReopenAndScopedRemoval() {
    val run = UUID.randomUUID()
    withIdentity(run, "a") { a ->
      withIdentity(run, "b") { b ->
        val reopened = PeerTestIdentity(run, "a")
        assertThrows(IllegalStateException::class.java) { reopened.create() }
        val server = PeerTestIdentity(run, "b").context(a)
        val client = reopened.context(b)
        val (left, right) = handshake(client, server)
        assertArrayEquals(b, left.session.peerCertificates.single().encoded)
        assertArrayEquals(a, right.session.peerCertificates.single().encoded)

        reopened.remove()
        reopened.remove()
        assertThrows(IllegalStateException::class.java) { PeerTestIdentity(run, "a").context(b) }
        PeerTestIdentity(run, "b").context(a)
      }
    }
  }

  @Test fun rejectWrongSideRunSignatureAndFraming() {
    val run = UUID.randomUUID()
    withIdentity(run, "a") { a ->
      withIdentity(run, "b") { b ->
        withIdentity(UUID.randomUUID(), "b") { other ->
          val local = PeerTestIdentity(run, "a")
          val tampered = b.copyOf().apply { this[lastIndex] = (last().toInt() xor 1).toByte() }
          for (bad in listOf(a, other, tampered, byteArrayOf(), b.copyOf(b.size - 1), b + 0.toByte(), b + b)) {
            assertThrows(CertificateException::class.java) { local.context(bad) }
          }
          local.context(b)
        }
      }
    }
  }

  @Test fun bothTlsRolesRejectReplacementWithSameName() {
    val run = UUID.randomUUID()
    withIdentity(run, "a") { a ->
      val local = PeerTestIdentity(run, "a")
      val original = withIdentity(run, "b") { it }
      val pinned = local.context(original)
      withIdentity(run, "b") { replacement ->
        val remote = PeerTestIdentity(run, "b")
        assertFalse(original.contentEquals(replacement))
        assertThrows(CertificateException::class.java) { remote.context(original) }
        assertThrows(SSLException::class.java) { handshake(pinned, remote.context(a)) }
        assertThrows(SSLException::class.java) { handshake(remote.context(a), pinned) }
        handshake(remote.context(a), local.context(replacement))
      }
    }
  }

  // Local fixtures for the engine test only. The two-AVD harness exchanges just the DER bytes.
  private fun <T> withIdentity(run: UUID, side: String, block: (ByteArray) -> T): T {
    val identity = PeerTestIdentity(run, side)
    val der = identity.create()
    try {
      return block(der)
    } finally {
      identity.remove()
    }
  }

  // Drive JSSE itself in memory. No sockets, default SSL context or network services.
  private fun handshake(client: SSLContext, server: SSLContext): Pair<SSLEngine, SSLEngine> {
    val left = client.createSSLEngine().apply { useClientMode = true }
    val right = server.createSSLEngine().apply {
      useClientMode = false
      needClientAuth = true
    }
    for (engine in listOf(left, right)) {
      engine.enabledProtocols = arrayOf("TLSv1.2")
      engine.beginHandshake()
    }

    val capacity = 2 * maxOf(left.session.packetBufferSize, right.session.packetBufferSize)
    val toClient = ByteBuffer.allocate(capacity)
    val toServer = ByteBuffer.allocate(capacity)
    val empty = ByteBuffer.allocate(0)
    val plain = ByteBuffer.allocate(maxOf(left.session.applicationBufferSize, right.session.applicationBufferSize))

    fun step(engine: SSLEngine, input: ByteBuffer, output: ByteBuffer) {
      when (engine.handshakeStatus) {
        HandshakeStatus.NEED_TASK -> checkNotNull(engine.delegatedTask).run()
        HandshakeStatus.NEED_WRAP -> assertEquals(Status.OK, engine.wrap(empty, output).status)
        HandshakeStatus.NEED_UNWRAP -> if (input.position() > 0) {
          input.flip()
          val result = engine.unwrap(input, plain)
          input.compact()
          assertTrue(result.status == Status.OK || result.status == Status.BUFFER_UNDERFLOW)
          assertEquals(0, result.bytesProduced())
        }
        HandshakeStatus.NOT_HANDSHAKING -> Unit
        else -> error("Unexpected TLS state")
      }
    }

    repeat(128) {
      step(left, toClient, toServer)
      step(right, toServer, toClient)
      if (left.handshakeStatus == HandshakeStatus.NOT_HANDSHAKING &&
        right.handshakeStatus == HandshakeStatus.NOT_HANDSHAKING) return left to right
    }
    error("TLS handshake did not finish")
  }
}
