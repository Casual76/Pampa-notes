package dev.pampa.pampanotes.core.quaderno.conversion

import dev.pampa.pampanotes.core.quaderno.model.PageText
import dev.pampa.pampanotes.core.quaderno.model.TextSpan
import dev.pampa.pampanotes.core.quaderno.model.TextStyle
import dev.pampa.pampanotes.core.quaderno.samsung.SamsungFixture
import dev.pampa.pampanotes.core.quaderno.samsung.styledBody
import dev.pampa.pampanotes.core.quaderno.samsung.textRange
import dev.pampa.pampanotes.core.quaderno.storage.NotebookArchive
import java.io.File
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SamsungTextStylesImportTest {
  @get:Rule val folder = TemporaryFolder()
  private val fixture = SamsungFixture()

  private fun convert(value: String, vararg styles: ByteArray): PreparedSamsung = with(fixture) {
    lateinit var prepared: PreparedSamsung
    zip(entries(note = note(styledBody(value, *styles)))) {
      prepared = SamsungImport.prepare(File(it.name), folder.newFolder())
    }
    prepared
  }

  @Test fun combinesStylesAndRestoresEachUnderlyingValueAfterALocalOverride() = with(fixture) {
    val ink = 0xff102030.toInt()
    val fill = 0x9acdef03.toInt()
    val result = convert("abcdefg",
      textRange(1, 0, 7) { int(ink); int(0) },
      textRange(17, 0, 7) { int(fill); int(17) },
      textRange(7, 0, 7) { int(1); int(-1) },
      textRange(20, 0, 7) { int(1) },
      textRange(17, 1, 4) { int(0x00123456); int(-1) },
      textRange(7, 2, 5) { int(0x10200); int(-1) },
      textRange(20, 3, 6) { int(0x432100) })
    val all = TextStyle(underline = true, strike = true, color = ink, highlight = fill)
    val expected = PageText("abcdefg", listOf(
      TextSpan(0, 1, all),
      TextSpan(1, 2, all.copy(highlight = null)),
      TextSpan(2, 3, all.copy(highlight = null, underline = false)),
      TextSpan(3, 4, TextStyle(color = ink)),
      TextSpan(4, 5, all.copy(underline = false, strike = false)),
      TextSpan(5, 6, all.copy(strike = false)),
      TextSpan(6, 7, all),
    ))
    assertEquals(expected, result.document.pages.single().text)
    assertFalse(SamsungWarning.TEXT_STYLE_SKIPPED in result.warnings)

    val pn = folder.newFile("stili.pn")
    val profile = NotebookArchive.Profile.PRIVATE
    ZipOutputStream(pn.outputStream()).use { zip ->
      NotebookArchive.Plan(listOf(result.document), profile).write(zip, emptySet()) {
        result.assets.getValue(it.sha256).inputStream()
      }
    }
    val reopened = ZipFile(pn).use { NotebookArchive.read(it, profile, verifyAssets = true).single() }
    assertEquals(expected, reopened.pages.single().text)
  }

  @Test fun keepsTextAndOtherStylesWithoutShowingTheUninterpretedFont() = with(fixture) {
    val result = convert("A😀B",
      textRange(7, 0, 4) { int(1); int(0xff00ff00.toInt()) },
      textRange(4, 1, 3) { long(1); string("Sintetico") },
      textRange(20, 1, 3) { long(1) })
    val underlined = TextStyle(underline = true)
    assertEquals(PageText("A😀B", listOf(TextSpan(0, 1, underlined),
      TextSpan(1, 3, underlined.copy(strike = true)), TextSpan(3, 4, underlined))),
      result.document.pages.single().text)
    assertEquals(1, result.warnings[SamsungWarning.TEXT_STYLE_SKIPPED])
    assertEquals(1, result.pageWarnings.getValue(0)[SamsungWarning.TEXT_STYLE_SKIPPED])
  }

  @Test fun transparentBackgroundLeavesWhitespaceAndPlaceholdersUnstyled() = with(fixture) {
    val value = " \n\uFFFC\n"
    val result = convert(value,
      textRange(17, 0, 2) { long(0) },
      textRange(17, 2, 4) { int(0x00ffffff); int(-1) })
    assertEquals(PageText(value), result.document.pages.single().text)
    assertFalse(SamsungWarning.TEXT_STYLE_SKIPPED in result.warnings)
  }

  @Test fun invalidFlagsAndSplitSurrogatesCannotOverrideValidStyles() = with(fixture) {
    val result = convert("a😀b",
      textRange(7, 0, 4) { long(1) },
      textRange(7, 1, 3) { long(2) },
      textRange(20, 1, 3) { int(255) },
      textRange(17, 1, 2) { long(-1) },
      textRange(7, 2, 4) { long(0) },
      textRange(20, 3, 3) { int(1) })
    assertEquals(listOf(TextSpan(0, 4, TextStyle(underline = true))), result.document.pages.single().text.spans)
    assertEquals(5, result.warnings[SamsungWarning.TEXT_STYLE_SKIPPED])
  }
}
