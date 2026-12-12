package dev.pampa.pampanotes.core.quaderno.library

import org.junit.Assert.*
import org.junit.Test

/** M1 · I trenta giorni del cestino si contano su questo dispositivo, e un orologio sbagliato non li accorcia. */
class TrashClockTest {
  private val day = 86_400_000L
  private val note = TrashClock.noteKey("n1", 123L)

  @Test fun thirtyDaysOfUseExpireAnItemSeenHere() {
    var clock = TrashClock().observe(1_000L).track(setOf(note))
    assertEquals(30, clock.daysLeft(note))
    repeat(29) { clock = clock.observe(1_000L + (it + 1) * day) }
    assertFalse(clock.expired(note))
    assertEquals(1, clock.daysLeft(note))
    clock = clock.observe(1_000L + 30 * day)
    assertTrue(clock.expired(note))
    assertEquals(0, clock.daysLeft(note))
  }

  @Test fun aClockAMonthAheadMovesTheTrashOnlyAFewDays() {
    val seen = TrashClock().observe(0L).track(setOf(note)).observe(day)
    val jumped = seen.observe(day + 31 * day)
    assertEquals(day + TrashClock.MAX_STEP, jumped.elapsed)
    assertFalse(jumped.expired(note))
    // L'orologio che torna indietro non fa tornare indietro il cestino.
    val back = jumped.observe(0L)
    assertEquals(jumped.elapsed, back.elapsed)
    assertEquals(back.elapsed + day, back.observe(day).elapsed)
  }

  @Test fun anOldMomentInTheNoteDoesNotCountUntilThisDeviceSeesIt() {
    val clock = TrashClock().observe(500 * day).observe(501 * day)
    val tracked = clock.track(setOf(TrashClock.noteKey("copia", 0L)))
    assertFalse(tracked.expired(TrashClock.noteKey("copia", 0L)))
    assertEquals(30, tracked.daysLeft(TrashClock.noteKey("copia", 0L)))
    // Un elemento uscito dal cestino si dimentica; se ci rientra (un altro momento), conta da capo.
    val again = tracked.observe(502 * day).track(setOf(TrashClock.noteKey("copia", 9L)))
    assertEquals(setOf(TrashClock.noteKey("copia", 9L)), again.seen.keys)
    assertEquals(again.elapsed, again.seen.values.single())
    assertSame(again, again.track(again.seen.keys))
  }

  @Test fun aDamagedRecordStartsOverAndNeverExpiresEarly() {
    val clock = TrashClock().observe(5L).track(setOf(note)).observe(5L + day)
    assertEquals(clock, TrashClock.decode(clock.encode()))
    assertEquals(TrashClock(), TrashClock.decode("{"))
    assertEquals(TrashClock(), TrashClock.decode(null))
    assertEquals(TrashClock(), TrashClock.decode("""{"elapsed":10,"seen":{"x":99}}"""))
    assertEquals(TrashClock(elapsed = 10L), TrashClock.decode("""{"elapsed":10,"future":true}"""))
    assertEquals(TrashClock.folderKey("a", 7L), "f:a:7")
  }
}
