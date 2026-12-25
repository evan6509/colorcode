package dev.colorcode.app

import org.junit.Assert.*
import org.junit.Test

class FocusGateTest {
    private val gate = FocusGate()
    private fun finished(frame: Long) = gate.result(frame, focusFinished = true, exposureSearching = false)
    private fun scanning(frame: Long) = gate.result(frame, focusFinished = false, exposureSearching = false)

    @Test fun photoWaitsForScanToFinishAndIsTakenOnce() {
        gate.begin(1); gate.triggered(1, 10)
        assertNull(scanning(10))
        assertNull(scanning(11))
        assertEquals(1L, finished(12))
        assertNull(finished(13))
        assertFalse(gate.timedOut(1))
    }

    @Test fun alreadyFocusedCameraIsAcceptedOnTheTriggerFrame() {
        gate.begin(1); gate.triggered(1, 10)
        assertEquals(1L, finished(10))
    }

    @Test fun resultsFromBeforeTheTriggerAreIgnored() {
        gate.begin(1)
        assertNull(finished(8)) // The trigger has not reached the camera yet.
        gate.triggered(1, 10)
        assertNull(finished(9)) // Metadata for an earlier frame can arrive after the trigger starts.
        assertEquals(1L, finished(10))
    }

    @Test fun photoWaitsForExposureOnceFocusHasFinished() {
        gate.begin(1); gate.triggered(1, 10)
        assertNull(gate.result(10, focusFinished = true, exposureSearching = true))
        assertEquals(1L, finished(11))
    }

    @Test fun timeLimitTakesPhotoOnceWhenFocusNeverFinishes() {
        gate.begin(1); gate.triggered(1, 10)
        assertNull(scanning(11))
        assertTrue(gate.timedOut(1))
        assertFalse(gate.timedOut(1))
        assertNull(finished(12))
    }

    @Test fun timeLimitTakesPhotoWhenTheTriggerNeverStarts() {
        gate.begin(1)
        assertNull(finished(10))
        assertTrue(gate.timedOut(1))
    }

    @Test fun captureCancelledMidwayTakesNoPhoto() {
        gate.begin(1); gate.triggered(1, 10); gate.cancel(1)
        assertNull(finished(11))
        assertFalse(gate.timedOut(1))
    }

    @Test fun cancelledCaptureCannotAffectTheRetry() {
        gate.begin(1); gate.triggered(1, 10); gate.cancel(1)
        gate.begin(2)
        gate.triggered(1, 10); gate.cancel(1)
        assertFalse(gate.timedOut(1))
        assertNull(finished(11)) // Still locked by the first capture.
        gate.triggered(2, 20)
        assertNull(finished(19))
        assertEquals(2L, finished(20))
    }

    @Test fun frameNumbersMayRestartWhenTheCameraReopens() {
        gate.begin(1); gate.triggered(1, 500); gate.cancel(1)
        gate.begin(2); gate.triggered(2, 3)
        assertEquals(2L, finished(4))
    }
}
