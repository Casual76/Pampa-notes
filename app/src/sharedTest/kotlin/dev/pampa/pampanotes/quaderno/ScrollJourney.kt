package dev.pampa.pampanotes.quaderno

import dev.pampa.pampanotes.core.quaderno.diagnostics.FrameStats
import dev.pampa.pampanotes.core.quaderno.diagnostics.N7Status
import dev.pampa.pampanotes.core.quaderno.diagnostics.PerfSeries
import dev.pampa.pampanotes.core.quaderno.diagnostics.PerfSnapshot
import dev.pampa.pampanotes.core.quaderno.diagnostics.PerfSummary

/** One bounded sample slot for each requested viewport. Only the main looper writes here.
 * The next report after the last interval can still announce losses during this journey. */
internal class ScrollJourney(
  private val expected: Int,
  private val total: PerfSeries,
  private val draw: PerfSeries,
) {
  private val starts = LongArray(expected)
  private val measured = BooleanArray(expected)
  private val frames = FrameStats()
  private var lastDrawn = -1
  private var reports = 0
  private var dropped = 0L
  private var additionalLosses = 0L
  private var lastIndex = -1
  private var ordered = true
  private var boundary = Long.MAX_VALUE
  var closed = false
    private set
  var changes = 0
    private set
  var covered = 0
    private set
  var draws = 0
    private set

  fun change(time: Long) {
    check(boundary == Long.MAX_VALUE && changes < expected && (changes == 0 || time > starts[changes - 1]))
    starts[changes++] = time
  }

  fun drew() {
    if (changes == 0 || boundary != Long.MAX_VALUE) return
    draws++
    if (changes != lastDrawn) {
      lastDrawn = changes
      covered++
    }
  }

  fun finish(time: Long) {
    check(changes == expected && time > starts.last() && boundary == Long.MAX_VALUE)
    boundary = time
  }

  fun report(time: Long, duration: Long, drawDuration: Long, hz: Float, deadline: Long, lost: Int) {
    if (closed || changes == 0) return
    val absent = lost.coerceAtLeast(0).toLong()
    if (time <= 0L) {
      // The missing notifications still count, but cannot be assigned to a gap.
      dropped += absent
      additionalLosses += absent
      return
    }
    if (time < starts[0]) return
    dropped += absent
    val at = starts.binarySearch(time, 0, changes)
    val index = if (time >= boundary) changes else if (at >= 0) at else -at - 2
    if (index < lastIndex) ordered = false
    // Android describes prior losses on the next callback. Only an unobserved
    // slot between those two notifications can account for the same loss.
    val gap = (index - lastIndex - 1).coerceAtLeast(0)
    additionalLosses += (absent - gap).coerceAtLeast(0)
    lastIndex = maxOf(lastIndex, index)
    if (index == changes) {
      closed = true
      return
    }
    if (duration <= 0L || drawDuration !in 0L..duration || !hz.isFinite() || hz <= 0f || measured[index]) return
    measured[index] = true
    reports++
    frames.recordFrame(duration, hz, deadline)
    total.record(duration)
    draw.record(drawDuration)
  }

  val lostReports get() = dropped
  val unmeasured get() = expected - reports

  fun summary() = frames.summary().copy(lostReports = additionalLosses + unmeasured)

  fun verdict(): N7Status {
    if (!closed || !ordered || covered != expected) return N7Status.NO_DATA
    val empty = PerfSummary.EMPTY
    val data = summary()
    return PerfSnapshot(empty, empty, empty, data, data.refreshHz).frameStatus
  }
}
