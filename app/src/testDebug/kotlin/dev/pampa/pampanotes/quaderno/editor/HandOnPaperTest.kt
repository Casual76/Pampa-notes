package dev.pampa.pampanotes.quaderno.editor

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class HandOnPaperTest {
  @get:Rule val folder: TemporaryFolder = TemporaryFolder.builder().assureDeletion().build()
  private fun page() = HandOnPaper(ApplicationProvider.getApplicationContext<Application>(), folder.newFolder())

  @Config(sdk = [26, 30, 35])
  @Test fun onlyDeliberateTapsStepThroughHistory() = runBlocking { page().keepWriting() }

  @Config(sdk = [26, 30, 35])
  @Test fun historyIsImmediateEvenIfFingerDrawingIsEnabled() = runBlocking {
    for (finger in listOf(false, true)) page().immediateHistory(finger)
  }

  @Test fun twoRegularContactsStillZoom() = page().ordinaryPinch()

  @Test fun aRestNeverWritesOrErases() = runBlocking { page().aHandCannotDrawOrErase() }

  @Test fun theFingerKeepsItsStrokeWhenTheRestLiftsFirst() = runBlocking {
    for (width in listOf(60f, 200f)) page().keepTheDrawingFinger(width, canceled = false, liftFingerFirst = false)
  }

  @Test fun theFingerKeepsItsStrokeWhenTheRestLiftsLast() = runBlocking {
    page().keepTheDrawingFinger(200f, canceled = false, liftFingerFirst = true)
  }

  @Test fun earlyWideRestCannotBreakTheLineThatContinues() = runBlocking {
    page().contactDuringTheFirstFewPoints(wide = true, canceled = false, continues = true)
  }

  @Test fun withdrawalDuringTheFirstFewPointsStillAllowsTheLineToContinue() = runBlocking {
    page().contactDuringTheFirstFewPoints(wide = false, canceled = true, continues = true)
  }

  @Test fun aSlightDriftStillAllowsOnlyTheDeliberateHistoryGesture() = runBlocking {
    for (wide in listOf(false, true)) for (canceled in listOf(false, true)) {
      page().contactDuringTheFirstFewPoints(wide, canceled, continues = false)
    }
  }

  @Test fun withdrawalAlsoPreservesAFingerAlreadyLifted() = runBlocking {
    page().resumeWhenTheSecondFingerIsWithdrawn(writerFirst = true, neighbour = false)
  }

  @Test fun theMarkBelongsToThePageWhereWritingBegan() = runBlocking {
    for (first in listOf(false, true)) {
      HandOnPaper(ApplicationProvider.getApplicationContext<Application>(), folder.newFolder(), pages = 3)
        .resumeWhenTheSecondFingerIsWithdrawn(writerFirst = first, neighbour = true)
    }
  }

  @Config(qualifiers = "420dpi")
  @Test fun aRestAfterAShortStrokeOnADenseDisplay() = runBlocking {
    page().keepTheDrawingFinger(60f, canceled = true, liftFingerFirst = false)
  }

  @Test fun thePalmDoesNotReleaseTheRulerEdge() = runBlocking { page().rulerWithPalm() }

  @Test fun aLittleHorizontalMotionDoesNotBlockAPull() = runBlocking { page().dragWithHorizontalDrift() }

  @Test fun aPinchAtTheBottomCompletesNormally() = page().pinchAtBottom()

  @Test fun zoomCannotLeaveAnUnwritableStripAtTheBottom() = runBlocking { page().paperAfterZoom() }
  @Test fun withdrawingASecondFingerCannotBringBackTemporaryPaper() = runBlocking {
    page().withdrawTheSecondFingerAtTheEnd()
  }

  @Test fun aThirdContactCannotRetractAnEarlierPinch() = page().keepAValidPinchAfterTheThirdContactIsWithdrawn()

  @Test fun aPinchDoesNotDrawEvenIfTheSecondFingerHoldsStill() {
    for (fixed in listOf(true, false)) page().keepRedoDuringAPinch(fixed)
  }

  @Test fun twoHandsRestingTogetherDoNotCostTheFingerStroke() = runBlocking {
    page().keepInkWithBothHandsResting(2, 48f)
  }

  @Test fun aHandAfterAShortStrokeDoesNotEraseIt() = runBlocking {
    page().keepInkWithBothHandsResting(1, 19f)
  }

  @Test fun withdrawingTheOtherContactDoesNotTurnAFingerStrokeIntoAScroll() = runBlocking {
    page().keepTheDrawingFinger(60f, canceled = true, liftFingerFirst = false)
  }

  @Test fun evenASmallContactWithdrawnAtTheEndCannotLengthenThePaper() =
    page().withdrawPan(growing = false, atEnd = true)

  @Test fun anIntentionalPanAtTheEndStillGivesRoomForWriting() = runBlocking {
    page().keepAnIntentionalPanAtTheEnd()
  }

  @Test fun aSecondContactWithdrawnBeforeAPinchPreservesTheLine() = runBlocking {
    page().keepTheDrawingFinger(18f, canceled = true, liftFingerFirst = false)
  }

  @Test fun theSheetReturnsToItsPositionWhenAContactGrows() = page().withdrawPan(growing = true)
  @Test fun growingAtTheEdgeDoesNotExtendTheSheet() = page().withdrawPan(growing = true, atEnd = true)
  @Test fun theSheetReturnsToItsPositionWhenAndroidWithdrawsTheContact() = page().withdrawPan(growing = false)
  @Test fun restoreThePaperBeforeResolvingTheEraserPosition() = runBlocking {
    page().aPalmGrowsBeforeTheEraserTouchesDown()
  }

  @Test fun acceptAFingerStrokeWhoseFirstMoveIsInHistory() = runBlocking {
    page().anEarlierSampleCanEstablishThatTheFingerIsWriting(batched = true)
  }

  @Test fun acceptAFingerStrokeWhoseFirstMoveCoincidesWithTheRest() = runBlocking {
    page().anEarlierSampleCanEstablishThatTheFingerIsWriting(batched = false)
  }

  @Test fun evenWithTheFingerEraserAPinchCannotRemoveInk() = runBlocking {
    for (width in listOf(20f, 59f, 60f, 100f, 220f)) page().pinchWithFingerEraser(width, 22f)
  }

  @Test fun aRestNeverReversesAnEarlierPan() = page().panThenRest(200f, withdrawFirst = false)
  @Test fun aWithdrawnFirstFingerAlsoWithdrawsItsPan() = page().panThenRest(20f, withdrawFirst = true)
  @Test fun aThirdFingerDoesNotEraseTheFrameBeforeThePinch() =
    page().panThenRest(20f, withdrawFirst = false, third = true)
  @Test fun withdrawingTheLastContactRestoresThePanBeforePinching() = page().withdrawPinch()
  @Test fun aBriefRestTwiceDoesNotDoubleTap() = page().doubleTap()
}
