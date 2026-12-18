package dev.pampa.pampanotes.quaderno.voiceexport

import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class WaveformPreviewTest {
  @get:Rule val files = TemporaryFolder()

  private fun plan(bars: Int = 64, ms: Long = 3_600_000, rate: Int = 16_000): PreviewPlan {
    val count = ((ms * rate + 512_000) / 1_024_000).toInt()
    return PreviewPlan(bars, ms, rate, M4aTimeline(count * 1_024_000_000L / rate, count))
  }

  @Test fun onlyLongPartsWithAtLeastFiveSecondsPerBar() {
    for ((bars, ms) in listOf(15 to 600_000L, 129 to 700_000L, 16 to 599_999L, 128 to 639_999L,
      Int.MAX_VALUE to 600_000L, 64 to Long.MAX_VALUE, 64 to Long.MIN_VALUE)) {
      assertThrows(IllegalArgumentException::class.java) { plan(bars, ms) }
    }
    assertEquals(32, plan(16, 600_000).probes)
    assertEquals(128, plan(64, 600_000).probes)
    assertEquals(65, plan(65, 600_000).probes)
    assertEquals(128, plan(128, 640_000).probes)
  }

  @Test fun rejectsWrongDurationsInBothDirectionsAndNonAacCadence() {
    // La differenza sui soli millisecondi interi è nel limite, quella in microsecondi lo supera.
    assertThrows(IllegalArgumentException::class.java) {
      PreviewPlan(64, 603_671, 44_100, M4aTimeline(603_718_820, 26_000))
    }
    val track = M4aTimeline(3_600_000_000, 56_250)
    for (delta in listOf(-129L, 129L)) PreviewPlan(64, 3_600_000 + delta, 16_000, track)
    for (delta in listOf(-130L, 130L)) {
      assertThrows(IllegalArgumentException::class.java) {
        PreviewPlan(64, 3_600_000 + delta, 16_000, track)
      }
    }
    for (count in listOf(56_249, 56_251, Int.MAX_VALUE)) {
      assertThrows(IllegalArgumentException::class.java) {
        PreviewPlan(64, 3_600_000, 16_000, track.copy(samples = count))
      }
    }
  }

  @Test fun groupsStayInsideTheirBarsEvenAtTheLowestRate() {
    for (bars in 16..128) for (rate in listOf(7350, 8000, 11025, 16000, 44100, 48000, 96000)) {
      for (ms in listOf(maxOf(600_000L, bars * 5000L), 3_600_000L, Int.MAX_VALUE.toLong())) {
        val plan = plan(bars, ms, rate)
        val perBar = if (bars <= 64) 2 else 1
        assertEquals(perBar * bars, plan.probes)
        assertTrue(plan.probes <= 128 && plan.packets == 6 * plan.probes && plan.packets <= 768)
        var end = 0L
        repeat(plan.probes) { i ->
          val bar = i / perBar
          val first = plan.firstPacket(i)
          val center = ms * (2 * i + 1) * rate / (2 * plan.probes) / 1_024_000
          assertEquals(center - 4, first.toLong())
          assertTrue(plan.pts(first) >= maxOf(end, ms * 1000 * bar / bars))
          end = plan.pts(first + 6)
          assertTrue(end <= ms * 1000 * (bar + 1) / bars)
        }
      }
    }
  }

  @Test fun previousSyncMayBeTwoPacketsEarlyButOutputHasNoGapsOrRoundingDrift() {
    val plan = plan(rate = 44_100)
    var seeks = 0
    var visited = 0
    var written = 0
    var packet = 0
    plan.copyPackets(
      checkpoint = {},
      seek = { target ->
        packet = plan.firstPacket(seeks++)
        assertEquals(plan.pts(packet), target)
        packet -= 2
      },
      timeUs = { visited++; plan.pts(packet) - 1 },
      advance = { packet++; true },
      write = { pts ->
        assertEquals(plan.firstPacket(written / 6) + written % 6, packet)
        assertEquals(written++ * 1_024_000_000L / 44_100, pts)
      },
    )
    assertEquals(128, seeks)
    assertEquals(128 * 8, visited)
    assertEquals(768, written)
  }

  @Test fun timingChangesBetweenProbesCannotCompensateForEachOther() {
    fun ints(vararg values: Int): ByteArray = ByteBuffer.allocate(values.size * 4).apply {
      values.forEach { putInt(it) }
    }.array()
    fun box(type: String, data: ByteArray) = ints(data.size + 8) + type.toByteArray() + data
    fun checkTable(vararg runs: Int, extra: ByteArray = byteArrayOf()) {
      val table = box("stts", ints(0, runs.size / 2, *runs)) + extra
      val mdia = box("mdhd", ints(0, 0, 0, 16_000, 9_600_000)) +
        box("hdlr", ints(0, 0) + "soun".toByteArray()) +
        box("minf", box("stbl", table + box("stsz", ints(0, 1, 9375))))
      val track = box("tkhd", ints(7, 0, 0, 1, 0, 600_000)) + box("mdia", mdia)
      val movie = box("mvhd", ints(0, 0, 0, 1000, 600_000)) + box("trak", track)
      val file = files.newFile()
      RandomAccessFile(file, "rw").use { input ->
        check(file.delete())
        input.write(box("ftyp", "M4A ".toByteArray() + ints(0)))
        input.write(box("mdat", ByteArray(9375)))
        input.write(box("moov", movie))
        val timeline = inspectM4a(input, forImport = true)
        PreviewPlan(16, 600_000, 16_000, timeline).checkTiming(input) {}
      }
    }
    checkTable(9375, 1024)
    checkTable(1, 1023, 1, 1025, 9373, 1024)
    // Stessa durata totale, ma uno scarto di un pacchetto prima della prima sonda.
    assertThrows(IllegalArgumentException::class.java) { checkTable(1, 2048, 2, 512, 9372, 1024) }
    assertThrows(IllegalArgumentException::class.java) { checkTable(9374, 1024) }
    assertThrows(IllegalArgumentException::class.java) {
      checkTable(9375, 1024, extra = box("stts", ints(0, 1, 9375, 1024)))
    }
    assertThrows(IllegalArgumentException::class.java) { checkTable(9375, 1024, extra = box("ctts", ints(0))) }
  }

  @Test fun aMissingPacketBetweenValidSeeksIsNeverReportedAsContiguous() {
    val plan = plan()
    var time = 0L
    var advances = 0
    assertThrows(IllegalArgumentException::class.java) {
      plan.copyPackets(
        checkpoint = {}, seek = { time = it }, timeUs = { time },
        advance = { time += if (++advances == 1) 128_000L else 64_000L; true }, write = {},
      )
    }
    assertEquals(1, advances)
  }

  @Test fun staleSeekLateSeekStalledAdvanceGapAndTruncationAllAbort() {
    val plan = plan()
    val start = plan.pts(plan.firstPacket(0))
    val step = 64_000L
    for (times in listOf(
      listOf(0L), listOf(start - 3 * step), listOf(start + step), listOf(start + 1001),
      listOf(start, start), listOf(start, start + 2 * step), listOf(start, start + step),
    )) {
      var index = 0
      var written = 0
      assertThrows(IllegalArgumentException::class.java) {
        plan.copyPackets({}, {}, { times[index] }, { ++index < times.size }, { written++ })
      }
      assertTrue(written < 6)
    }
  }

  @Test fun hourWithCentralToneKeepsRawNoiseAndMissesIsolatedPulsesOutsideProbes() {
    RandomAccessFile(files.newFile(), "rw").use { source ->
      source.seek(11)
      for (bars in listOf(60, 64)) {
        val plan = plan(bars)
        var now = 0L
        val result = previewAttempt(source, {}, { now }) { poll ->
          source.seek(0)
          val peaks = PreviewPeaks(plan)
          var time = 0L
          plan.copyPackets(
            checkpoint = poll,
            seek = { time = it },
            timeUs = { time },
            advance = { time += 64_000; true },
            write = {
              val withinBar = time % (3_600_000_000L / bars)
              val amplitude: Short = when {
                withinBar in 940_000L..1_020_000L -> Short.MIN_VALUE
                time in 1_200_000_000L until 2_400_000_000L -> 20_000
                else -> -123
              }
              peaks.add(ShortArray(1024) { amplitude }, 16_000)
            },
          )
          now = 2_999_999_999L
          peaks.finish()
        }
        val expected = IntArray(bars) { if (it in bars / 3 until (2 * bars + 2) / 3) 20_000 else 123 }
        assertArrayEquals(expected, result)
        assertEquals(11L, source.filePointer)
      }
    }
  }

  @Test fun cancellationInsideAGroupStopsBeforeWritingAnotherPacket() {
    val plan = plan()
    var time = 0L
    var written = 0
    val cancelled = CancellationException()
    assertSame(cancelled, assertThrows(CancellationException::class.java) {
      plan.copyPackets(
        checkpoint = { if (written == 5) throw cancelled },
        seek = { time = it },
        timeUs = { time },
        advance = { time += 64_000; true },
        write = { written++ },
      )
    })
    assertEquals(5, written)
  }

  @Test fun discardsTwoWholePacketsAtEveryJoinAcrossArbitraryPcmBlocks() {
    for (bars in listOf(16, 64, 65, 128)) {
      val plan = plan(bars)
      val peaks = PreviewPeaks(plan)
      val perBar = plan.probes / bars
      val pcm = ShortArray(plan.packets * 1024)
      val expected = IntArray(bars)
      repeat(plan.probes) { i ->
        val start = i * 6144
        pcm.fill(Short.MAX_VALUE, start, start + 2048)
        val bar = i / perBar
        if (bar == 0) return@repeat
        val peak = if (bar == bars - 1) 32768 else bar + 100
        expected[bar] = peak
        if (i % perBar == bar % perBar) {
          val offset = if (bar % 2 == 0 && bar != bars - 1) 2048 else 6143
          pcm[start + offset] = (-peak).toShort()
        }
      }
      for (offset in pcm.indices step 2371) {
        peaks.add(pcm.copyOfRange(offset, minOf(pcm.size, offset + 2371)), 16_000)
      }
      assertArrayEquals(expected, peaks.finish())
    }
  }

  @Test fun neverPublishesIncompleteExcessOrRateChangedPcm() {
    val plan = plan(16)
    val peaks = PreviewPeaks(plan)
    peaks.add(ShortArray(plan.packets * 1024 - 1), 16_000)
    assertThrows(IllegalArgumentException::class.java) { peaks.finish() }
    assertThrows(IllegalArgumentException::class.java) { peaks.add(shortArrayOf(1), 48_000) }
    assertThrows(IllegalArgumentException::class.java) { peaks.add(shortArrayOf(1, 2), 16_000) }
  }

  @Test fun invalidContainerLeavesTheFileOpenAndRewoundToItsOriginalPosition() {
    val cache = files.newFolder()
    RandomAccessFile(files.newFile(), "rw").use { source ->
      source.writeLong(42)
      source.seek(3)
      assertNull(WaveformPreview.sample(source, cache, 600_000, 64) {})
      assertEquals(3L, source.filePointer)
      source.seek(0)
      assertEquals(42L, source.readLong())
      assertTrue(cache.listFiles()!!.isEmpty())
    }
  }

  @Test fun cancellationDuringContainerInspectionIsNotAFallback() {
    val cache = files.newFolder()
    RandomAccessFile(files.newFile(), "rw").use { source ->
      source.writeLong(8L shl 32)
      source.writeLong(8L shl 32)
      source.seek(1)
      val stopped = CancellationException()
      val caught = assertThrows(CancellationException::class.java) {
        WaveformPreview.sample(source, cache, 600_000, 64) {
          if (source.filePointer == 8L) throw stopped
        }
      }
      assertSame(stopped, caught)
      assertEquals(1L, source.filePointer)
      assertTrue(cache.listFiles()!!.isEmpty())
    }
  }

  @Test fun checkpointFailureSurvivesDecoderWrappingAndRestoresSource() {
    RandomAccessFile(files.newFile(), "rw").use { source ->
      val denied = SecurityException()
      source.seek(7)
      val caught = assertThrows(SecurityException::class.java) {
        previewAttempt(source, { if (source.filePointer == 2L) throw denied }) { poll ->
          source.seek(2)
          try { poll() } catch (e: Exception) { throw Exception(e) }
          IntArray(16)
        }
      }
      assertSame(denied, caught)
      assertEquals(7L, source.filePointer)
      assertThrows(CancellationException::class.java) {
        previewAttempt(source, {}) { throw CancellationException() }
      }
    }
  }

  @Test fun timeoutIsCooperativeAndCheckedAgainBeforeReturning() {
    RandomAccessFile(files.newFile(), "rw").use { source ->
      for (during in listOf(false, true)) {
        var now = 55L
        val peaks = previewAttempt(source, {}, { now }) { poll ->
          now += 2_999_999_999L
          poll()
          now++
          if (during) {
            poll()
            fail("Superato il limite di tempo")
          }
          IntArray(16)
        }
        assertNull(peaks)
      }
    }
  }
}
