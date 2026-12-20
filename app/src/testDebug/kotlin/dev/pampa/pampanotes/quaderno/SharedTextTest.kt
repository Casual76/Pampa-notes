package dev.pampa.pampanotes.quaderno

import android.app.Application
import android.content.ClipData
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Parcel
import android.os.Parcelable
import android.text.SpannableString
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import androidx.test.core.app.ApplicationProvider
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.text.TextLinks
import dev.pampa.pampanotes.quaderno.text.paperLayout
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/** Lotto AZ · What is kept of a text which comes from another app, and where it begins on the page. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class)
class SharedTextTest {
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private fun file(bytes: ByteArray) = File.createTempFile("testo", ".txt", app.cacheDir).apply { writeBytes(bytes) }
  private fun dot(y: Float) = PenStroke(points = InkPoints.Builder().apply { add(200f, y, 0) }.build())

  /** Until Android 13 one class which nobody knows makes every extra unreadable: the share is refused, not a crash. */
  @Config(sdk = [26, 30, 34])
  @Test fun anExtraOfAnUnknownClassIsNotACrash() {
    val parcel = Parcel.obtain()
    val bytes = try {
      parcel.writeBundle(Bundle().apply { putString(Intent.EXTRA_TEXT, "Da fuori"); putParcelable("nuovo", Known()) })
      parcel.marshall()
    } finally { parcel.recycle() }
    // Names are written in one alphabet or the other, depending on the version of Android.
    val raw = String(bytes, Charsets.ISO_8859_1)
    val wide = String("Known".toByteArray(Charsets.UTF_16LE), Charsets.ISO_8859_1)
    assertTrue("Known" in raw || wide in raw)
    val foreign = raw.replace("Known", "Knows").replace(wide, wide.dropLast(2) + "s\u0000").toByteArray(Charsets.ISO_8859_1)
    val extras = Parcel.obtain().run {
      unmarshall(foreign, 0, foreign.size); setDataPosition(0)
      checkNotNull(readBundle(javaClass.classLoader))
    }
    val shared = readShared(Intent(Intent.ACTION_SEND).setType("text/plain").putExtras(Bundle()).apply { replaceExtras(extras) }, app.packageName)
    assertTrue(shared.uris.isEmpty())
    assertEquals(if (Build.VERSION.SDK_INT < 33) null else "Da fuori", shared.text?.toString())
  }

  class Known : Parcelable {
    override fun describeContents() = 0
    override fun writeToParcel(to: Parcel, flags: Int) = to.writeInt(1)
    companion object { @JvmField val CREATOR = object : Parcelable.Creator<Known> {
      override fun createFromParcel(from: Parcel) = Known().also { from.readInt() }
      override fun newArray(size: Int) = arrayOfNulls<Known>(size)
    } }
  }

  @Test fun onlyWordsLinesAndTabsAreKept() {
    assertEquals("Uno\nDue\n\tTre", SharedText.read("\uFEFF\n \nUno\u0000\r\nDue\r\tTre\uFFFC \n\n")?.value)
    assertEquals("  rientro", SharedText.read("\n  rientro")?.value)
    for (empty in listOf(null, "", " \t\n", "\u0007")) assertNull(SharedText.read(empty))
    // The marks of direction which messaging apps put around a link would end up inside its address.
    val link = "https://example.org/a"
    val marked = SharedText.read("Vieni qui: \u2068$link\u2069")
    assertEquals("Vieni qui: $link", marked?.value)
    assertEquals(link, TextLinks.find(marked!!.value).single().url)
    assertEquals("Compito fdp.exe", SharedText.title("Compito \u202Efdp.exe\u202C"))
    assertEquals("\uD83D\uDC69\u200D\uD83D\uDC67", SharedText.read("\uD83D\uDC69\u200D\uD83D\uDC67")?.value)
  }

  @Test fun coloursOfAnotherPageStayThere() {
    val text = checkNotNull(SharedText.read(SpannableString("Bianco e forte").apply {
      setSpan(ForegroundColorSpan(Color.WHITE), 0, 6, 0); setSpan(StyleSpan(Typeface.BOLD), 9, 14, 0)
    }))
    assertEquals("Bianco e forte", text.value)
    assertTrue(text.spans.none { it.style.color != null || it.style.highlight != null })
    val bold = text.spans.single { it.style.bold == true }
    assertEquals("forte", text.value.substring(bold.start, bold.end))
  }

  @Test fun aTitleIsOneShortLine() {
    assertEquals("", SharedText.title(null))
    assertEquals("", SharedText.title("\n\u0000 "))
    assertEquals("La luce e il colore", SharedText.title(" La luce\n\te   il colore\r\n"))
    assertEquals(200, SharedText.title("è".repeat(5_000)).length)
    assertTrue(Charsets.UTF_8.newEncoder().canEncode(SharedText.title("a".repeat(199) + "\uD83D\uDE00")))
  }

  @Test fun aTextFileIsReadInItsOwnAlphabetAndOnlyIfItIsText() {
    assertEquals("Perché", SharedText.of(file("Perché\n".toByteArray()))?.value)
    assertEquals("Perché", SharedText.of(file("Perché".toByteArray(Charsets.ISO_8859_1)))?.value)
    assertEquals("Perché", SharedText.of(file("\uFEFFPerché".toByteArray(Charsets.UTF_16LE)))?.value)
    assertNull(SharedText.of(file(byteArrayOf(1, 0, 2, 0, 0, 0))))
    assertThrows(SharedTextTooLong::class.java) { SharedText.of(file(ByteArray(400_001) { 'a'.code.toByte() })) }
    assertThrows(SharedTextTooLong::class.java) { SharedText.of(file(ByteArray(100_001) { 'a'.code.toByte() })) }
  }

  @Test fun severalTextsFollowEachOtherWithTheirStyles() {
    val bold = TextStyle(bold = true)
    val joined = SharedText.join(listOf(PageText("Uno"), PageText("Due", spans = listOf(TextSpan(0, 3, bold)))))
    assertEquals(PageText("Uno\nDue", spans = listOf(TextSpan(4, 7, bold))), joined)
    assertNull(SharedText.join(emptyList()))
    assertThrows(SharedTextTooLong::class.java) { SharedText.join(List(2) { PageText("a".repeat(60_000)) }) }
  }

  @Test fun aDroppedAddressIsTextOnlyIfItIsForTheBrowser() {
    assertEquals("https://example.org/a", SharedText.of(ClipData.newRawUri("", Uri.parse("https://example.org/a")))?.value)
    assertNull(SharedText.of(ClipData.newRawUri("", Uri.parse("file:///data/segreto"))))
    assertNull(SharedText.of(ClipData.newRawUri("", Uri.parse("content://altra.app/1"))))
  }

  @Test fun theNewTextDoesNotGoOnWithTheListWhichClosesThePage() {
    val list = PageText("Latte", paragraphs = listOf(ParagraphSpan(0, ParagraphStyle(list = ParagraphList.BULLET))))
    val next = checkNotNull(SharedText.append(app, NotePage(text = list), PageText("Da fuori\nFine")))
    assertEquals("Latte\nDa fuori\nFine", next.value)
    assertEquals(listOf(0), next.paragraphs.filter { it.style.list != ParagraphList.NONE }.map { it.start })
    NotebookDocument(pages = listOf(NotePage(text = next))).validate()
  }

  @Test fun aVeryLowMarkIsPassedWithAsMuchPaperAsItTakes() {
    for (y in listOf(10f, 900f, 149_000f, 420_000f)) {
      val page = NotePage(text = PageText("Titolo"), strokes = listOf(dot(y)))
      val next = checkNotNull(SharedText.append(app, page, PageText("Da fuori")))
      NotebookDocument(pages = listOf(page.copy(text = next))).validate()
      assertTrue("$y", next.value.endsWith("\nDa fuori"))
      val lines = next.paperLayout(app, page.width)
      val start = 64 + lines.getLineTop(lines.getLineForOffset(next.value.length))
      assertTrue("$y $start", start >= y)
      assertTrue("no more than needed: $y $start", y < 200f || start < y + 120f)
    }
  }

  @Test fun aPdfOrAFullPageHasNoRoom() {
    assertTrue(SharedText.hasRoom(app, NotePage()))
    assertTrue(SharedText.hasRoom(app, NotePage(strokes = listOf(dot(900f)))))
    assertFalse(SharedText.hasRoom(app, NotePage(strokes = listOf(dot(1_450f)))))
    assertFalse(SharedText.hasRoom(app, NotePage(text = PageText("Riga\n".repeat(60)))))
  }
}
