package dev.pampa.pampanotes.quaderno.capture

import org.junit.Assert.*
import org.junit.Test

/** Lotto BA · When a lesson taken away by the phone goes on by itself. The clock is a number: an hour costs nothing. */
class InterruptionTest {
  private class Phone : PhoneAudio {
    var taken = false
    var off = false
    var awake = false
    var silent = false
    override fun taken() = if (silent) error("no answer") else taken
    override fun switchedOff() = if (silent) error("no answer") else off
    override fun stayAwake(awake: Boolean) { if (silent) error("no answer"); this.awake = awake }
  }
  private val phone = Phone()
  private var time = 0L
  private val interruption = Interruption(phone) { time }

  /** Seconds of interruption until the voice goes on, or null when it does not within [limit]. */
  private fun goesOnAfter(limit: Int): Int? = (1..limit).firstOrNull { time += 1_000; interruption.look(true) }
  private fun taken(seconds: Int) = repeat(seconds) { time += 1_000; phone.taken = true; assertFalse(interruption.look(true)) }
  private fun recorded(seconds: Int) = repeat(seconds) { time += 1_000; assertFalse(interruption.look(false)) }

  @Test fun itGoesOnSoonAfterTheCallAndSaysHowLongTheVoiceWasAway() {
    interruption.arrived(); assertFalse(interruption.look(true))
    taken(240)
    assertTrue(interruption.waiting); assertTrue(phone.awake)
    phone.taken = false
    assertEquals(3, goesOnAfter(60))
    assertEquals(243_000, interruption.awayMs)
    recorded(1)
    assertFalse(interruption.waiting); assertFalse(phone.awake)
    assertEquals(243_000, interruption.awayMs)
  }

  @Test fun aMomentOfQuietInsideTheCallIsNotTheEnd() {
    interruption.arrived()
    taken(10); phone.taken = false
    assertNull(goesOnAfter(2))
    taken(10); phone.taken = false
    assertEquals(3, goesOnAfter(60))
  }

  /** The sound was over before anybody looked. */
  @Test fun aShortSoundIsEnough() {
    interruption.arrived()
    assertEquals(3, goesOnAfter(60))
  }

  @Test fun pausedByHandItStaysPaused() {
    interruption.arrived(); taken(5)
    interruption.pausedByHand()
    phone.taken = false
    assertNull(goesOnAfter(7_200))
    assertFalse(interruption.waiting); assertFalse(phone.awake); assertTrue(interruption.held)
    // «Riprendi» undoes it: the next call is waited for again.
    interruption.resumedByHand(); recorded(30)
    interruption.arrived(); taken(5); phone.taken = false
    assertEquals(3, goesOnAfter(60))
  }

  /** «Pausa» and the call in the same instant: whoever comes first, the pause wins. */
  @Test fun aPauseJustBeforeTheCallWins() {
    recorded(5)
    interruption.pausedByHand()
    interruption.arrived(); taken(5); phone.taken = false
    assertNull(goesOnAfter(600))
  }

  @Test fun aMicrophoneSwitchedOffIsNotTriedAgain() {
    phone.off = true
    interruption.arrived()
    assertNull(goesOnAfter(7_200))
    assertFalse(interruption.waiting); assertFalse(phone.awake)
  }

  /** The silence of a call can come before the call itself. */
  @Test fun aCallWhichSilencesFirstIsRecognizedLater() {
    phone.off = true
    interruption.arrived(); assertFalse(interruption.look(true)); assertFalse(interruption.waiting)
    taken(30); assertTrue(interruption.waiting)
    phone.taken = false
    assertEquals(3, goesOnAfter(60))
  }

  @Test fun anHourLaterTheLessonIsOver() {
    interruption.arrived()
    taken(3_601)
    assertFalse(interruption.waiting); assertFalse(phone.awake)
    phone.taken = false
    assertNull(goesOnAfter(7_200))
  }

  @Test fun itDoesNotFightOverTheMicrophone() {
    interruption.arrived()
    val waits = List(8) {
      val seconds = checkNotNull(goesOnAfter(600))
      recorded(1); interruption.arrived()
      seconds
    }
    assertEquals(listOf(3, 5, 9, 17, 33, 61, 61, 61), waits)
    // Back for good, the next interruption starts afresh.
    checkNotNull(goesOnAfter(600)); recorded(11); interruption.arrived()
    assertEquals(3, goesOnAfter(600))
  }

  /** A microphone which opens and is taken back at once is still the same hour, and the same gap. */
  @Test fun aMomentWithTheMicrophoneIsNotTheEndOfTheInterruption() {
    interruption.arrived(); taken(240); phone.taken = false
    assertEquals(3, goesOnAfter(60)); recorded(1); interruption.arrived()
    assertEquals(5, goesOnAfter(60))
    assertEquals(248_000, interruption.awayMs)
    while (time < 3_600_000) { recorded(1); interruption.arrived(); if (goesOnAfter(70) == null) break }
    assertFalse(interruption.waiting); assertFalse(phone.awake)
    assertTrue("$time", time < 3_700_000)
    assertNull(goesOnAfter(7_200))
  }

  /** Two notices were already in the queue of the phone: at the second one our microphone is closed. */
  @Test fun aLateNoticeDoesNotForgetTheSwitch() {
    phone.off = true; interruption.arrived()
    phone.off = false; interruption.arrived()
    assertNull(goesOnAfter(7_200))
    // Switched on again by hand, it is not off for ever.
    interruption.resumedByHand(); recorded(30)
    assertEquals(3, goesOnAfter(60))
  }

  /** The silence of a call is over with the call: the next time the engine may lose the microphone without a notice. */
  @Test fun theSilenceOfACallIsForgottenWithIt() {
    phone.off = true; interruption.arrived(); taken(30)
    phone.off = false; phone.taken = false
    assertNotNull(goesOnAfter(60)); recorded(30)
    assertEquals(3, goesOnAfter(60))
  }

  /** A call of before is not a reason to try against the switch. */
  @Test fun afterACallTheSwitchIsStillRespected() {
    interruption.arrived(); taken(5); phone.taken = false
    assertEquals(3, goesOnAfter(60)); recorded(30)
    phone.off = true; interruption.arrived()
    assertNull(goesOnAfter(7_200))
  }

  @Test fun aPhoneWhichDoesNotAnswerIsAskedAgain() {
    phone.silent = true; interruption.arrived()
    assertNull(goesOnAfter(60)); assertTrue(interruption.waiting)
    phone.silent = false
    assertEquals(3, goesOnAfter(60))
  }

  /** The microphone does not open: the interruption is still the same one. */
  @Test fun aRefusalIsTriedAgainLater() {
    interruption.arrived()
    assertEquals(listOf(3, 5, 9), List(3) { checkNotNull(goesOnAfter(600)) })
    assertEquals(16_000, interruption.awayMs)
  }

  @Test fun theGapIsForgottenAtTheNextPause() {
    interruption.arrived(); assertEquals(3, goesOnAfter(60)); recorded(20)
    assertTrue(interruption.awayMs > 0)
    interruption.pausedByHand(); interruption.resumedByHand(); recorded(5)
    assertEquals(0, interruption.awayMs)
  }

  @Test fun withoutAPhoneNothingGoesOnByItself() {
    val alone = Interruption(null) { time }
    alone.arrived()
    repeat(100) { time += 1_000; assertFalse(alone.look(true)) }
    assertFalse(alone.waiting)
  }
}
