package dev.pampa.pampanotes.core.quaderno.transfer

import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.InputStream
import java.security.MessageDigest

/** Identità della copia da chiedere. Il nome del file sulla sorgente è irrilevante. */
data class MediaVersion(
  val resourceId: String,
  val version: String,
  val byteCount: Long,
  val sha256: String,
) {
  init {
    requireId(resourceId)
    requireId(version)
    require(byteCount > 0)
    require(isSha256(sha256))
  }
}

/**
 * Fornito dal chiamante dopo la verifica del manifesto privato dell'account attivo.
 * SHA-256 controlla i byte, non autentica né il manifesto né il dispositivo.
 * Blocchi consecutivi da zero, solo l'ultimo può essere corto.
 */
class MediaManifest(
  val accountId: String,
  val media: MediaVersion,
  val blockSize: Int,
  blockSha256: List<String>,
) {
  private val hashes: List<String>

  init {
    requireId(accountId)
    // Tetti di questa prova per buffer e indice. Validare prima di copiare la lista.
    require(blockSize in 1..1_048_576)
    val count = (media.byteCount - 1) / blockSize + 1
    require(count <= 65_536 && count == blockSha256.size.toLong())
    hashes = blockSha256.toList()
    require(hashes.all(::isSha256))
  }

  internal val blockCount get() = hashes.size
  internal fun hashBytes(index: Int) = hashes[index].hexToByteArray()

  internal fun block(index: Int): MediaBlock {
    val offset = index.toLong() * blockSize
    val length = minOf(media.byteCount - offset, blockSize.toLong()).toInt()
    return MediaBlock(offset, length, hashes[index])
  }

  internal fun storageKey() = media.storageKey(accountId)
}

// Campi con lunghezza, nessun ID interpretato come percorso. Una versione nuova
// ha una destinazione distinta anche se la precedente è l'ultima copia rimasta.
internal fun MediaVersion.storageKey(accountId: String): String {
  requireId(accountId)
  val key = ByteArrayOutputStream()
  DataOutputStream(key).use {
    it.writeUTF(accountId)
    it.writeUTF(resourceId)
    it.writeUTF(version)
    it.writeLong(byteCount)
    it.writeUTF(sha256)
  }
  return sha256(key.toByteArray(), key.size())
}

internal class MediaBlock(val offset: Long, val length: Int, private val hash: String) {
  fun matches(buffer: ByteArray): Boolean = sha256(buffer, length) == hash
}

private fun requireId(value: String) = require(value.length in 1..1024 && value.isNotBlank())

private fun isSha256(value: String) =
  value.length == 64 && value.all { it in '0'..'9' || it in 'a'..'f' }

private fun sha256(bytes: ByteArray, length: Int): String =
  MessageDigest.getInstance("SHA-256").apply { update(bytes, 0, length) }.digest().toHexString()

/** Ordine di preferenza. TAILSCALE da solo non implica un collegamento diretto. */
enum class PrivateRoute { LAN, TAILSCALE_DIRECT, TAILSCALE, TAILSCALE_RELAY }

/**
 * Vista di un canale già associato alla replica per questa copia. Vale anche per il PC.
 * Il chiamante attesta account, via effettiva e identità sul canale, applica scadenza,
 * revoca e politica di rete tramite [permitted] e deve interrompere l'I/O bloccante.
 * [openRange] restituisce un flusso limitato all'intervallo oppure lancia IOException.
 * Nessuna scoperta, autenticazione, cifratura o apertura di URL in questo componente.
 */
class ReplicaSource(
  val accountId: String,
  val media: MediaVersion,
  val route: PrivateRoute,
  val metered: Boolean,
  val permitted: () -> Boolean,
  val openRange: (offset: Long, length: Int) -> InputStream,
)
