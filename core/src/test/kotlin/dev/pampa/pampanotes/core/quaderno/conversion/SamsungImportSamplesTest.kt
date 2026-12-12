package dev.pampa.pampanotes.core.quaderno.conversion

import dev.pampa.pampanotes.core.quaderno.ink.StudyTape
import dev.pampa.pampanotes.core.quaderno.input.SheetPoint
import dev.pampa.pampanotes.core.quaderno.model.Brush
import dev.pampa.pampanotes.core.quaderno.samsung.SdocxReader
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Paths
import java.util.zip.ZipFile
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test

class SamsungImportSamplesTest {
  @Test fun aggregateResultsOnly() {
    val directory = System.getenv("PAMPA_SDOCX_SAMPLES")
    assumeTrue(!directory.isNullOrBlank())
    val counts = sortedMapOf<String, Int>()
    fun count(key: String, n: Int = 1) { counts[key] = (counts[key] ?: 0) + n }
    val warnings = mutableMapOf<SamsungWarning, Int>()
    val pageKeys = hashSetOf<java.util.UUID>()
    try {
      val root = Paths.get(directory).toRealPath()
      val pattern = System.getenv("PAMPA_SDOCX_SAMPLE_GLOB") ?: "*.sdocx"
      val files = Files.newDirectoryStream(root, pattern).use { it.take(22) }
      check(files.size == 21)
      for (file in files) {
        check(!Files.isSymbolicLink(file) && Files.isRegularFile(file))
        val scratch = Files.createTempDirectory("import").toFile()
        try {
          val staging = Files.createTempDirectory(scratch.toPath(), "stage").toFile()
          val result = SamsungImport.prepare(file.toFile(), staging)
          val doc = result.document
          doc.validate()
          val keys = requireNotNull(result.pageKeys)
          check(keys.size == doc.pages.size)
          check(keys.all { pageKeys.add(it) })
          check(doc.pages.indices.none { i -> doc.pages[i].id == keys[i].toString() })
          val notice = requireNotNull(doc.info.conversion)
          check(notice.missingImages >= (result.warnings[SamsungWarning.CROP_SKIPPED] ?: 0))
          check(notice.uncertainTiming == (SamsungWarning.AUDIO_LINK_SKIPPED in result.warnings))
          result.warnings.forEach { (key, n) -> warnings[key] = (warnings[key] ?: 0) + n }
          check(doc.assets().all { result.assets.getValue(it.sha256).length() == it.bytes })
          check(doc.originals.single().bytes == Files.size(file))
          ZipFile(file.toFile()).use { archive ->
            val reader = SdocxReader(archive)
            check(doc.info.title == reader.note.title.value)
            check(doc.pages.first().text.value == reader.note.body.value)
            check(doc.pages.drop(1).all { it.text.value.isEmpty() })
          }
          count("notes")
          if (doc.paginated) {
            count("paginated")
            check(doc.pages.last().pdf == null)
          }
          for ((index, page) in doc.pages.withIndex()) {
            count("pages")
            check(page.text.anchors.isEmpty())
            if (page.text.value.length == 3163) {
              check(page.text.value.count { it == '\n' } == 22)
              check(page.text.spans.any { it.style.bold })
              check(page.text.spans.any { it.style.color != null })
              check(page.text.spans.any { it.style.fontSize != null })
              count("styled")
            }
            if (page.text.spans.any { it.style.italic }) count("italic")
            for (paragraph in page.text.paragraphs) if (paragraph.style.indent > 0) {
              check(paragraph.style.indent == 1 && paragraph.start == page.text.value.indexOf('\n') + 1)
              count("indent")
            }
            count("placeholders", page.text.value.count { it == '\uFFFC' })
            page.pdf?.let { pdf ->
              check(pdf.index == index)
              count("pdf")
            }
            if (page.text.value.contains('\uFFFC')) check(page.images.isEmpty())
            count("images", page.images.size)
            count("crops", page.images.count { it.crop != dev.pampa.pampanotes.core.quaderno.model.Crop() })
            for (stroke in page.strokes) {
              check(stroke.audio == null && stroke.points.timeMs(0) == 0)
              check(stroke.points.pressure(0) != null && stroke.points.tilt(0) != null &&
                stroke.points.orientation(0) != null)
              count(stroke.brush.name)
              count("strokes")
              count("points", stroke.points.size)
              if (stroke.points.size == 1) count("dots")
              if (stroke.points.size == 6456) count("long")
            }
          }
          for (recording in doc.recordings) {
            val part = recording.parts.single()
            check(part.durationMs == 2233608L && part.asset.mime == "audio/mp4")
            count("recordings")
          }
          val library = scratch.resolve("library")
          val saved = NotebookStore(library).save(doc, result.assets)
          check(staging.deleteRecursively())
          val reopened = NotebookStore(library)
          val loaded = reopened.load(saved.info.id)
          check(saved == loaded)
          // Verify usable, independent targets after the PN round trip. Report counts only.
          for (page in loaded.pages) {
            val covers = page.strokes.filter { it.brush == Brush.TAPE }
            if (covers.isEmpty()) continue
            count("tapePages")
            val peeled = hashSetOf<String>()
            for (strip in covers.asReversed()) {
              val p = strip.points
              val mid = p.size / 2
              val target = SheetPoint(p.x(mid).toDouble(), p.y(mid).toDouble())
              check(target.x in 0.0..page.width.toDouble() && target.y in 0.0..page.height.toDouble())
              check(StudyTape.hit(covers, target, skip = peeled) == strip.id)
              check(peeled.add(strip.id))
              count("tapeTargets")
            }
            val clean = StudyTape.clear(page, highlighterOnly = false, tapeOnly = true)
            check(clean.strokes == page.strokes.filterNot { it.brush == Brush.TAPE })
            check(clean.images === page.images && clean.text === page.text)
          }
          for (asset in saved.assets()) reopened.copyAsset(saved.info.id, asset, OutputStream.nullOutputStream())
          count("reopened")
        } finally {
          check(scratch.deleteRecursively())
        }
      }
    } catch (error: Exception) {
      val origin = error.stackTrace.firstOrNull { it.className.contains(".core.quaderno.") }
      println("Conversion failure ${error.javaClass.simpleName} ${origin?.fileName} ${origin?.lineNumber}")
      count("errors")
    }
    println(warnings)
    assertEquals(71, pageKeys.size)
    assertEquals(
      mapOf(
        "notes" to 21, "reopened" to 21, "paginated" to 2, "pages" to 71, "pdf" to 50, "images" to 70, "crops" to 2,
        "styled" to 1, "italic" to 1, "indent" to 1, "placeholders" to 3, "recordings" to 1,
        "strokes" to 33645, "points" to 4307218, "dots" to 10, "long" to 1,
        Brush.FOUNTAIN.name to 33279, Brush.HIGHLIGHTER.name to 208, Brush.BRUSH.name to 149,
        Brush.TAPE.name to 9, "tapePages" to 1, "tapeTargets" to 9,
      ), counts,
    )
    assertEquals(71, warnings[SamsungWarning.RENDERING_UNVERIFIED])
    assertEquals(423, warnings[SamsungWarning.AUDIO_LINK_SKIPPED])
    assertEquals(3, warnings[SamsungWarning.INLINE_SKIPPED])
    assertEquals(5, warnings[SamsungWarning.CROP_SKIPPED])
    assertEquals(1, warnings[SamsungWarning.INDENT_DIRECTION_UNVERIFIED])
    assertEquals(null, warnings[SamsungWarning.BRUSH_FALLBACK])
  }

  @Test fun oneReviewPublishesTheEntirePrivateSelectionWithoutKeepingAllPointsInMemory() {
    val directory = System.getenv("PAMPA_SDOCX_SAMPLES")
    assumeTrue(!directory.isNullOrBlank())
    val library = Files.createTempDirectory("notebook-group").toFile()
    try {
      val store = NotebookStore(library)
      val root = Paths.get(directory).toRealPath()
      val pattern = System.getenv("PAMPA_SDOCX_SAMPLE_GLOB") ?: "*.sdocx"
      val files = Files.newDirectoryStream(root, pattern).use { it.take(22) }
      check(files.size == 21)
      store.beginBatch().use { review ->
        val versions = linkedMapOf<String, Long>()
        for (file in files) {
          check(!Files.isSymbolicLink(file) && Files.isRegularFile(file))
          val scratch = Files.createTempDirectory("notebook-candidate").toFile()
          try {
            val imported = SamsungImport.prepare(file.toFile(), scratch)
            val note = review.store.importCopies(listOf(imported.document), "root") {
              imported.assets.getValue(it.sha256).inputStream()
            }.single()
            versions[note.info.id] = note.revision
          } finally {
            check(scratch.deleteRecursively())
          }
        }
        check(versions.size == 21 && store.list().isEmpty())
        review.commit(versions)
      }
      val reopened = NotebookStore(library)
      val notes = reopened.list()
      assertEquals(21, notes.size)
      var pages = 0
      var points = 0
      for (info in notes) {
        val note = reopened.load(info.id)
        pages += note.pages.size
        points += note.pages.sumOf { page -> page.strokes.sumOf { it.points.size } }
      }
      assertEquals(71, pages)
      assertEquals(4_307_218, points)
    } catch (error: Exception) {
      val origin = error.stackTrace.firstOrNull { it.className.contains(".core.quaderno.") }
      throw AssertionError("Group check failed ${error.javaClass.simpleName} ${origin?.fileName} ${origin?.lineNumber}")
    } finally {
      check(library.deleteRecursively())
    }
  }
}
