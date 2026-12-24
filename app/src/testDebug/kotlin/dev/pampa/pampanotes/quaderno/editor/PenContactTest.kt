package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class, qualifiers = "w1080dp-h780dp-mdpi")
class PenContactTest {
  private val checks = PenContactChecks(ApplicationProvider.getApplicationContext<Application>())

  @Test fun hidingWithoutCancelRetiresTheArmedButtonAndTheActiveEraser() = checks.hideDuringTheButtonCycle()
  @Test fun aPageChangeOrZoomCannotTransferAContact() = checks.navigateWithTipDown()
  @Test fun thePenKeepsItsBendsWhenAnotherPointerAppearsOrLeaves() = checks.aSecondPointerReportsRealSamples()
  @Test fun aSmallContactCanStillBeRecognizedAsAPalmAtLift() = checks.expandingContactCannotCommitInk()
  @Test fun precedingPageReflowCanChangeEitherOrBothOrigins() = checks.reflowRespectsTheLocalPositionOnTheSecondPage()
  @Test fun interruptedStylusAndPalmCannotTurnIntoAZoom() = checks.ignoreMovesUntilAnotherContact()
  @Test fun twoFingerTapsAndHoverDistinguishIndependentPalms() = checks.aPalmDoesNotInvokeUndoOrCancelAnIndependentHover()
  @Test fun interruptedTapsDoNotSeekAnUnrelatedAudioLink() = checks.aLostContactDoesNotSeekAudioOnTheDestinationPage()
  @Test fun changingToolAndPageCannotReplayATextDownAsAnEraser() = checks.textCannotBeReplayedOnTheNextPage()
  @Test fun cancelRetiresANewPressAfterAPageJump() = checks.cancelStillClearsTheButtonWhileWaitingForAFreshContact()
  @Test fun aPalmOnEitherPointerDoesNotUndoOrZoom() = checks.everyPointerParticipatesInPalmRejection()
  @Test fun fractionalRoundOffCannotCostAStroke() = checks.stationaryReflowAtFractionalScale()
  @Test fun cancelledChildDoesNotLeaveAnArmedButton() = checks.cancelledChildDoesNotLeaveAnArmedButton()
  @Test fun interruptingTheEraserWithTheEyedropperLeavesTheOriginal() = checks.interruptingTheEraserWithTheEyedropperLeavesTheOriginal()
  @Test fun turningOffFingerDrawingCancelsOnlyTheFingerEraser() = checks.turningOffFingerDrawingCancelsOnlyTheFingerEraser()
  @Test fun movementBetweenPointerTransitionsIsNotATap() = checks.movementBetweenPointerTransitionsIsNotATap()
  @Test fun navigationSeparatesTapsAndReleasesBothRulerHandles() = checks.navigationSeparatesTapsAndReleasesBothRulerHandles()
  @Test fun aStrokeStaysWhenTheSheetGoesAwayUnderThePen() = checks.theSheetGoesAwayUnderThePen()
  @Test fun thePenDrawsWhileTwoFingersHoldTheRuler() = checks.theHandHoldsTheRulerWhileThePenDraws()
  @Test fun thePageDoesNotMoveUnderTheFingersOnTheRuler() = checks.theHandKeepsTheRulerThroughThePen()
  @Test fun aLetterWhichComesBackUpMakesRoom() = checks.aLetterWhichComesBackUpMakesRoom()
  @Test fun anIndependentPalmDoesNotReleaseTheRulerHandle() = checks.draggingTheRulerIgnoresASeparatePalm()
}
