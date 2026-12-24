package dev.pampa.pampanotes.core.quaderno.voice

import dev.pampa.pampanotes.core.quaderno.diagnostics.PerfSeries
import dev.pampa.pampanotes.core.quaderno.model.*
import dev.pampa.pampanotes.core.quaderno.storage.NotebookStore
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.random.Random
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * A lesson written from the first minute to the last. With PAMPA_QUADERNO_STRESS=1 it lasts two hours and has 5,000
 * strokes, and prints what a save costs at the beginning and at the end, the memory kept after each part and how long
 * a stroke takes to be on the disk by itself, also while the voice enters the note.
 */
class TwoHourLessonTest {
  @get:Rule val folder = TemporaryFolder()
  private val random = Random(7)
  private fun stroke(i: Int, at: Long) = PenStroke(id = "s$i", audio = AudioAnchor("live", at, at + 300), points = InkPoints.Builder().apply {
    var x = random.nextFloat() * 1000; var y = random.nextFloat() * 1500
    for (k in 0 until 100) { x += random.nextFloat() * 3 - 1; y += random.nextFloat() * 3 - 1.5f; add(x, y, k * 4, random.nextFloat()) }
  }.build())
  private fun memory(): Long { repeat(3) { System.gc(); Thread.sleep(50) }; return Runtime.getRuntime().run { totalMemory() - freeMemory() } shr 20 }

  private fun wave(file: File, ms: Long) = RandomAccessFile(file, "rw").use { out ->
    out.write(ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).put("RIFF".encodeToByteArray()).putInt(36)
      .put("WAVEfmt ".encodeToByteArray()).putInt(16).putShort(1).putShort(1).putInt(16000).putInt(32000).putShort(2)
      .putShort(16).put("data".encodeToByteArray()).putInt(0).array())
    val second = ByteArray(32_000)
    var left = ms * 32
    while (left > 0) { random.nextBytes(second); val n = minOf(left, second.size.toLong()).toInt(); out.write(second, 0, n); left -= n }
  }

  @Test fun noStrokeAndNoMinuteOfALongLessonIsMissing() = runBlocking {
    val full = System.getenv("PAMPA_QUADERNO_STRESS") == "1"
    val count = if (full) 5_000 else 300
    val length = if (full) 7_200_000L else 60_000L
    val library = folder.newFolder()
    val store = NotebookStore(library).apply { recoverInk(folder.newFolder()) { true } }
    val drafts = WaveDrafts(folder.newFolder())
    val ink = PerfSeries()
    val session = store.editSession(store.save(NotebookDocument(pages = List(10) { NotePage() }, paginated = true)), { page, _ -> page }, {}, ink)
    val file = File(library, session.noteId + ".pn")
    assertTrue(session.reserveRecording(CaptureDraft(partId = "live")))
    assertTrue(session.flush())
    val times = LongArray(count)
    var written = 0L; var rewrites = 0
    for (i in 0 until count) {
      if (i % (count / 10) == 0) {
        session.showPage(i / (count / 10))
        if (full) println("[two hours] strokes=$i heap=${memory()} MB file=${file.length() shr 20} MB")
      }
      val page = session.state.value.page
      val before = file.length()
      session.edit(page.copy(strokes = StrokeAppend(page.strokes, stroke(i, i * (length - 1_000) / count))))
      if (i % 20 == 7) assertTrue(session.mark("live", i * (length - 1_000) / count))
      val start = System.nanoTime()
      assertTrue(session.flush())
      times[i] = System.nanoTime() - start
      if (file.length() < before) { rewrites++; written += file.length() } else written += (file.length() - before) * 2
    }
    fun median(range: IntRange) = times.sliceArray(range).sorted()[range.count() / 2] / 1e6
    val wave = drafts.target("live").also { wave(it, length) }
    var t = System.nanoTime()
    val part = checkNotNull(drafts.inspect("live"))
    val inspected = (System.nanoTime() - t) / 1e6
    val revision = session.state.value.document.revision
    t = System.nanoTime()
    assertTrue(session.finishRecording("live", part, wave) { wave.delete() })
    val settled = (System.nanoTime() - t) / 1e6
    t = System.nanoTime()
    val during = ink.summary()
    ink.reset()
    // The pen does not wait for the voice: two strokes a second, at least three. Without the stress ten times as many, more than
    // any hand. As fast as a loop can go, the disk would only ever write strokes.
    var late = 0
    do {
      val page = session.state.value.page
      session.edit(page.copy(strokes = StrokeAppend(page.strokes, stroke(count + late++, 0).copy(audio = null))))
      Thread.sleep(if (full) 500 else 50)
    } while (late < 3 || session.state.value.let { it.document.revision < revision + 1 })
    assertTrue(session.flush())
    val saved = (System.nanoTime() - t) / 1e6
    val entering = ink.summary()
    if (full) println("[two hours] stroke to journal ms: $during; while the voice enters: $entering of $late")
    assertEquals("every stroke reached the journal", count.toLong(), during.count)
    assertTrue("$entering", entering.count in 3..late.toLong())
    if (full) println("[two hours] save ms first=%.1f last=%.1f max=%.1f rewrites=%d written=%d MB inspect=%.0f settle=%.1f commit=%.0f heap=%d MB"
      .format(median(50..149), median(count - 100 until count), times.max() / 1e6, rewrites, written shr 20, inspected, settled, saved, memory()))
    assertFalse(wave.exists())
    val kept = store.load(session.noteId)
    assertNull(kept.draft)
    assertEquals(length, kept.recordings.single().parts.single().durationMs)
    val strokes = kept.pages.flatMap { it.strokes }.sortedBy { it.id.drop(1).toInt() }
    assertEquals(List(count + late) { "s$it" }, strokes.map { it.id })
    assertEquals(List(count) { it * (length - 1_000) / count } + List(late) { null }, strokes.map { it.audio?.startMs })
    assertEquals((0 until count).count { it % 20 == 7 }, kept.recordings.single().bookmarks.size)
  }
}
