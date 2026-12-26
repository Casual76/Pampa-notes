package dev.pampa.pampanotes.quaderno

import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.junit.Assert.*
import org.junit.Test
import org.w3c.dom.Element

/** Lotto AZ · What the other apps see of Quaderno: read from the manifest itself, which the JVM tests do not install. */
class QuadernoManifestTest {
  private val android = "http://schemas.android.com/apk/res/android"
  private val manifest = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder()
    .parse(File("src/quaderno/AndroidManifest.xml")).documentElement
  private fun Element.all(tag: String) = getElementsByTagName(tag).let { found -> List(found.length) { found.item(it) as Element } }
  private fun Element.named() = getAttributeNS(android, "name")
  private val activity = manifest.all("activity").single { it.named().endsWith(".QuadernoActivity") }

  private fun types(action: String): Set<String> = activity.all("intent-filter")
    .filter { filter -> filter.all("action").any { it.named() == "android.intent.action.$action" } }
    .onEach { filter -> assertEquals(listOf("android.intent.category.DEFAULT"), filter.all("category").map { it.named() }) }
    .flatMapTo(hashSetOf()) { filter -> filter.all("data").map { it.getAttributeNS(android, "mimeType") }.filter(String::isNotEmpty) }

  private val audio = setOf("audio/*", "application/ogg", "video/mp4", "application/vnd.openxmlformats-officedocument.wordprocessingml.document")
  private val files = audio + setOf("image/*", "application/pdf", "application/sdoc", "application/sdocx",
    "application/vnd.pampa.notes", "application/zip", "application/x-zip-compressed", "application/octet-stream")
  private val text = setOf("text/plain", "text/markdown", "text/x-markdown")

  @Test fun itIsOfferedForWhatItCanReceive() {
    assertEquals(files + "text/*", types("SEND"))
    assertEquals(files + text, types("SEND_MULTIPLE"))
    // Of a film the voice is taken when it is asked for: whoever opens one wants to see it.
    assertEquals(files + text - "video/mp4", types("VIEW"))
  }

  /** Not the browser, not the file system: a file comes from an app which lends it. */
  @Test fun openWithOnlyTakesFilesLentByAnotherApp() {
    val filters = activity.all("intent-filter").filter { filter -> filter.all("action").any { it.named() == "android.intent.action.VIEW" } }
    assertEquals(setOf("content"), filters.flatMapTo(hashSetOf()) { filter ->
      filter.all("data").map { it.getAttributeNS(android, "scheme") }.filter(String::isNotEmpty)
    })
  }

  /** Lotto CW · Over the words chosen in another app there is a name which says what happens, and only for words. */
  @Test fun theWordsChosenElsewhereCanBeSaved() {
    val alias = manifest.all("activity-alias").single { it.named().endsWith(".SaveSelection") }
    assertEquals(activity.named(), alias.getAttributeNS(android, "targetActivity"))
    assertEquals("@string/qlottocw_save_selection", alias.getAttributeNS(android, "label"))
    val filter = alias.all("intent-filter").single()
    assertEquals(listOf("android.intent.action.PROCESS_TEXT"), filter.all("action").map { it.named() })
    assertEquals(listOf("text/plain"), filter.all("data").map { it.getAttributeNS(android, "mimeType") })
  }

  @Test fun itStillHasNoNetwork() {
    val permissions = manifest.all("uses-permission")
    assertEquals("removeAll", permissions.first().getAttributeNS("http://schemas.android.com/tools", "node"))
    assertFalse(permissions.any { it.named() == "android.permission.INTERNET" })
    // Without it the phone could fall asleep before the end of a call.
    assertTrue(permissions.any { it.named() == "android.permission.WAKE_LOCK" })
  }

  /** Lotto BN. Without the type and its permission Android 14 ends the voice, with an error, as soon as the screen goes off. */
  @Test fun theVoiceMayGoOnBehindAnotherApp() {
    val permissions = manifest.all("uses-permission").map { it.named() }
    for (type in listOf("", "_MICROPHONE", "_MEDIA_PLAYBACK")) assertTrue(type, "android.permission.FOREGROUND_SERVICE$type" in permissions)
    val service = manifest.all("service").single { it.named() == ".quaderno.playback.NotebookListeningService" }
    assertEquals("mediaPlayback", service.getAttributeNS(android, "foregroundServiceType"))
    assertEquals("false", service.getAttributeNS(android, "exported"))
  }
}
