package dev.pampa.pampanotes.quaderno

import dev.pampa.pampanotes.quaderno.editor.PenContactChecks
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.junit.Test

class LottoVPenDeviceTest : LongNoteDeviceBench() {
  @Test fun v01PenButtonGeometryAndSecondPointer() = probe("V01", generate = false) {
    withContext(Dispatchers.Main.immediate) {
      val checks = PenContactChecks(context)
      repeat(30) {
        checks.hideDuringTheButtonCycle()
        checks.navigateWithTipDown()
        checks.aSecondPointerReportsRealSamples()
        checks.expandingContactCannotCommitInk()
        checks.reflowRespectsTheLocalPositionOnTheSecondPage()
        checks.ignoreMovesUntilAnotherContact()
        checks.aPalmDoesNotInvokeUndoOrCancelAnIndependentHover()
        checks.aLostContactDoesNotSeekAudioOnTheDestinationPage()
        checks.textCannotBeReplayedOnTheNextPage()
        checks.cancelStillClearsTheButtonWhileWaitingForAFreshContact()
        checks.everyPointerParticipatesInPalmRejection()
        checks.cancelledChildDoesNotLeaveAnArmedButton()
        checks.interruptingTheEraserWithTheEyedropperLeavesTheOriginal()
        checks.turningOffFingerDrawingCancelsOnlyTheFingerEraser()
        checks.movementBetweenPointerTransitionsIsNotATap()
        checks.draggingTheRulerIgnoresASeparatePalm()
        checks.navigationSeparatesTapsAndReleasesBothRulerHandles()
        checks.theSheetGoesAwayUnderThePen()
        checks.theHandHoldsTheRulerWhileThePenDraws()
        checks.theHandKeepsTheRulerThroughThePen()
        checks.aLetterWhichComesBackUpMakesRoom()
        yield()
      }
      checks.stationaryReflowAtFractionalScale()
    }
    report("phase=verified repeats=30 cases=21 widths=14")
  }
}
