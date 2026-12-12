package dev.pampa.pampanotes.core.quaderno.replica

import android.graphics.Bitmap
import androidx.test.platform.app.InstrumentationRegistry
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import dev.pampa.pampanotes.core.quaderno.transfer.*
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.UUID
import javax.crypto.spec.SecretKeySpec
import org.junit.Assert.*
import org.junit.Test

/**
 * No external service, account or user note. With no arguments the two libraries
 * live on the same Android runtime. The optional steps let a test harness carry
 * only the named packets between two fresh installations of this test APK.
 */
class ReplicaExchangeDeviceTest {
  @Test fun receiveEditResumeAndFetchPhotoSeparately() {
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val parameters = InstrumentationRegistry.getArguments()
    val step = parameters.getString("notebookStep")
    val id = if (step == null) UUID.randomUUID() else UUID.fromString(parameters.getString("notebookRun"))
    val root = File(context.noBackupFilesDir, "qn-test-$id")
    if (step != null) {
      if (step == "clean") {
        assertTrue(root.deleteRecursively())
        return
      }
      Trial(root, id).run(step)
    } else {
      try {
        for (command in listOf("create", "phone", "merge", "resume", "finish", "confirm")) {
          Trial(root, id).run(command)
        }
      } finally { root.deleteRecursively() }
    }
  }

  private class Trial(val root: File, val trial: UUID) {
    private fun uuid(label: String) = UUID.nameUUIDFromBytes("$trial/$label".encodeToByteArray())
    private val scope = ReplicaScope(uuid("account"), uuid("book"), uuid("note"), 1)
    // Public, per-run test material. No Android key storage or device pairing is involved.
    private val key = SecretKeySpec(MessageDigest.getInstance("SHA-256")
      .digest("quaderno-test-$trial".encodeToByteArray()), "AES")
    private val noteId = scope.note.toString()
    private val account = scope.account.toString()
    private val tablet = "tablet"
    private val phone = "phone"

    private fun notes(device: String) = NotebookStore(File(root, "$device/notes"))
    private fun lane(device: String, onStep: (ReplicaStep) -> Unit = {}) =
      ReplicaExchange(notes(device), File(root, "$device/progress"), scope, key, { ReplicaAccess.ORDINARY },
        { it.folderId == NoteInfo.ROOT || it.folderId == "ottica" }, onStep)

    private fun transmit(device: String, name: String) {
      val endpoint = lane(device)
      val address = requireNotNull(endpoint.outgoing())
      DataOutputStream(File(root, name).outputStream().buffered()).use { out ->
        out.writeUTF(address.generation.toString())
        out.writeUTF(address.parent?.toString().orEmpty())
        endpoint.write(address, out)
      }
    }

    private fun receive(device: String, name: String, onStep: (ReplicaStep) -> Unit = {}) =
      DataInputStream(File(root, name).inputStream().buffered()).use { stream ->
        val generation = UUID.fromString(stream.readUTF())
        val parent = stream.readUTF().takeIf { it.isNotEmpty() }?.let(UUID::fromString)
        val address = ReplicaAddress(scope.account, scope.collection, scope.note, generation, scope.epoch, parent)
        lane(device, onStep).receive(address, stream)
      }

    private fun acknowledge(device: String) {
      val endpoint = lane(device)
      val sent = (endpoint.recover() as ReplicaResult.AwaitingReply).address
      endpoint.accepted(sent)
    }

    private fun dot(x: Float) = PenStroke(points = InkPoints.Builder().apply {
      add(x, 200f, 0, .35f)
      add(x + 25f, 255f, 52, .9f)
    }.build())

    fun run(step: String) {
      when (step) {
        "create" -> {
          assertTrue(root.mkdirs())
          val photo = File(root, "image.png")
          val bitmap = Bitmap.createBitmap(100, 50, Bitmap.Config.ARGB_8888)
          try {
            bitmap.eraseColor(android.graphics.Color.CYAN)
            photo.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
          } finally { bitmap.recycle() }
          val asset = Asset(NotebookArchive.sha256(photo), photo.length(), "image/png")
          val image = PageImage(asset = asset, left = 340f, top = 120f, width = 400f, height = 200f)
          val body = PageText("Prisma\nIncidenza", figures = listOf(TextFigure(6, 224, image.id)))
          val page = NotePage(text = body, images = listOf(image))
          val store = notes(tablet)
          val note = store.save(NotebookDocument(info = NoteInfo(id = noteId), pages = listOf(page)),
            mapOf(asset.sha256 to photo))
          assertTrue(photo.delete())
          transmit(tablet, "first")
          store.save(note.copy(info = note.info.copy(folderId = "ottica"),
            pages = listOf(page.copy(strokes = listOf(dot(246f))))))
        }
        "phone" -> {
          assertTrue(receive(phone, "first") is ReplicaResult.Applied)
          val store = notes(phone)
          val note = store.load(noteId)
          val page = note.pages.single()
          assertEquals(page.images.single().asset.sha256, note.missingMedia.single())
          assertEquals(page.images.single().id, page.text.figures.single().imageId)
          val changed = page.copy(text = page.text.copy(value = page.text.value + " e rifrazione"),
            strokes = listOf(dot(361f)))
          store.save(note.copy(pages = listOf(changed)))
          transmit(phone, "reply")
        }
        "merge" -> {
          acknowledge(tablet)
          val stopped = runCatching {
            receive(tablet, "reply") { if (it == ReplicaStep.WRITTEN) throw IOException("test interruption") }
          }
          assertEquals("test interruption", stopped.exceptionOrNull()?.message)
          val store = notes(tablet)
          val merged = store.load(noteId)
          assertEquals(2, merged.pages.single().strokes.size)
          assertTrue(merged.missingMedia.isEmpty())
          store.save(merged.copy(info = merged.info.copy(title = "Dopo la conferma")))
        }
        "resume" -> {
          assertTrue(lane(tablet).recover() is ReplicaResult.Seen)
          assertNull(lane(tablet).recover())
          val note = notes(tablet).load(noteId)
          assertEquals(4L, note.revision)
          transmit(tablet, "merged")
          val asset = note.pages.single().images.single().asset
          val version = MediaVersion("image", "first", asset.bytes, asset.sha256)
          PrivateMediaSender(notes(tablet), root, 1L shl 20).prepare(account, noteId, note.revision, version) { true }
            .use { media ->
              media.source(PrivateRoute.LAN, false) { true }.openRange(0, asset.bytes.toInt()).use { input ->
                File(root, "separate").outputStream().use { assertEquals(asset.bytes, input.copyTo(it)) }
              }
            }
        }
        "finish" -> {
          acknowledge(phone)
          assertTrue(receive(phone, "merged") is ReplicaResult.Applied)
          assertTrue(receive(phone, "merged") is ReplicaResult.Seen)
          val store = notes(phone)
          val note = store.load(noteId)
          val page = note.pages.single()
          val image = page.images.single()
          assertEquals("Dopo la conferma", note.info.title)
          assertEquals("ottica", note.info.folderId)
          assertEquals("Prisma\nIncidenza e rifrazione", page.text.value)
          assertEquals(setOf(246f, 361f), page.strokes.map { it.points.x(0) }.toSet())
          assertEquals(image.id, page.text.figures.single().imageId)
          val asset = image.asset
          assertEquals(asset.sha256, note.missingMedia.single())
          val version = MediaVersion("image", "first", asset.bytes, asset.sha256)
          val manifest = MediaManifest(account, version, 1 shl 20, listOf(asset.sha256))
          val route = ReplicaSource(account, version, PrivateRoute.LAN, false, { true }) { offset, length ->
            assertEquals(0L, offset)
            assertEquals(asset.bytes, length.toLong())
            File(root, "separate").inputStream()
          }
          val received = PrivateMediaReceiver(root, 1L shl 20).receive(manifest, listOf(route)) as MediaReceipt.Available
          val final = store.attachReplicaMedia(noteId, asset, received.file)
          assertEquals(page, final.pages.single())
          assertTrue(final.missingMedia.isEmpty())
          store.verifyAsset(noteId, asset)
          assertNull(lane(phone).outgoing())
        }
        "confirm" -> {
          acknowledge(tablet)
          assertNull(lane(tablet).outgoing())
        }
        else -> error("Unknown test step")
      }
    }
  }
}
