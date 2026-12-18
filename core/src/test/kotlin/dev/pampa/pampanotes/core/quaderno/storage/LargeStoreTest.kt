package dev.pampa.pampanotes.core.quaderno.storage

import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.diagnostics.PerfSeries
import kotlinx.coroutines.runBlocking
import java.io.File
import java.io.OutputStream
import java.util.Random
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder

class LargeStoreTest {
  @get:Rule val folder = TemporaryFolder()

  @Test fun largeUnchangedMediaAndIncrementalInk() = measure(journaled = false)

  @Test fun journaledInkBesideLargeUnchangedMedia() = measure(journaled = true)

  private fun measure(journaled: Boolean) = runBlocking {
    val directory = folder.newFolder()
    val store = NotebookStore(directory)
    val raw = folder.newFile()
    val rng = Random(303)
    val full = System.getenv("PAMPA_QUADERNO_STRESS") == "1"
    val initialStrokes = if (full) 5500 else 384
    val additions = if (full) 100 else 10
    raw.outputStream().use { output ->
      val buffer = ByteArray(65536)
      repeat(if (full) 16384 else 32) {
        rng.nextBytes(buffer)
        output.write(buffer)
      }
    }
    val audio = Asset(NotebookArchive.sha256(raw), raw.length(), "audio/wav")
    fun stroke(number: Int) = PenStroke(id = "s-$number", points = InkPoints.Builder(100).apply {
      repeat(100) { index ->
        add(20f + (number % 24) * 35 + index / 3f, number / 24 * 45f + (index % 20) + .25f,
          index * 4, .62f, .4f, -.2f)
      }
    }.build())
    val page = NotePage(height = 15000f, strokes = List(initialStrokes, ::stroke))
    val source = NotebookDocument(pages = listOf(page),
      recordings = listOf(Recording(parts = listOf(RecordingPart(asset = audio, durationMs = audio.bytes / 32)))))
    var current = store.save(source, mapOf(audio.sha256 to raw))
    check(raw.delete())
    val path = File(directory, current.info.id + ".pn")
    val initial = path.length()
    val durations = mutableListOf<Long>()
    val journal = folder.newFolder()
    val committed = PerfSeries(additions)
    val prepared = PerfSeries(additions)
    val editor = if (journaled) {
      val opened = NotebookStore(directory)
      check(opened.recoverInk(journal) { true } == InkRecoveryReport())
      opened.editSession(opened.load(current.info.id), { p, _ -> p }, { timing ->
        prepared.record(checkNotNull(timing.preparedNs) - timing.firstCommandNs)
      }, committed)
    } else null
    val counters = if (full) counters() else emptyMap()
    val start = System.nanoTime()
    repeat(additions) {
      val before = System.nanoTime()
      val old = editor?.state?.value?.page ?: current.pages.single()
      val addition = stroke(initialStrokes + it)
      if (editor == null) {
        current = store.save(current.copy(pages = listOf(old.copy(strokes = old.strokes + addition))))
      } else {
        checkNotNull(editor.editFrom(old, old.copy(strokes = StrokeAppend(old.strokes, addition))))
        check(editor.flush())
        current = editor.state.value.document
      }
      durations.add(System.nanoTime() - before)
    }
    val duration = System.nanoTime() - start
    val readsAndWrites = if (counters.isEmpty()) emptyMap() else counters().mapValues { (label, value) ->
      value - counters.getValue(label)
    }
    val growth = path.length() - initial
    val independent = NotebookStore(directory)
    if (editor != null) {
      check(editor.finishIfSaved(current.revision))
      check(committed.summary().count == additions.toLong() && prepared.summary().count == additions.toLong()) {
        "Expected $additions commands, journal=${committed.summary().count} prepared=${prepared.summary().count}"
      }
      check(journal.walk().none { it.isFile })
      check(independent.recoverInk(journal) { true } == InkRecoveryReport())
    }
    val readStart = System.nanoTime()
    val restored = independent.load(current.info.id)
    val readTime = System.nanoTime() - readStart
    check(current == restored)
    check(growth in 1 until minOf(16L * 1024 * 1024, audio.bytes))
    independent.copyAsset(current.info.id, audio, OutputStream.nullOutputStream())
    if (full) {
      durations.sort()
      val stats = "MAX_HEAP=${Runtime.getRuntime().maxMemory()} FIRST=$initial WRITTEN=$growth"
      val times = "TIME_MS=${duration / 1e6} P50_MS=${durations[49] / 1e6} P95_MS=${durations[94] / 1e6}"
      if (journaled) println("JOURNAL=${committed.summary()} PREPARED=${prepared.summary()}")
      println("$stats $times REOPEN_MS=${readTime / 1e6} IO=$readsAndWrites")
    }
  }

  private fun counters(): Map<String, Long> = runCatching {
    File("/proc/self/io").readLines().filter { it.startsWith("rchar:") || it.startsWith("wchar:") }
      .associate { it.substringBefore(':') to it.substringAfter(':').trim().toLong() }
  }.getOrDefault(emptyMap())
}
