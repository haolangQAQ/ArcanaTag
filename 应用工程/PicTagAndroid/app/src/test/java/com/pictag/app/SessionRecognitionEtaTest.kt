package com.pictag.app

import com.pictag.app.data.SessionRecognitionEta
import com.pictag.app.data.TagRecognitionWork
import com.pictag.app.data.TaggingItemOutcome
import com.pictag.app.data.TaggingPhase
import com.pictag.app.data.TaggingSession
import com.pictag.app.data.displayFraction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SessionRecognitionEtaTest {
    @Test fun waitsForSamplesOfEveryRemainingKind() {
        val estimator = SessionRecognitionEta()
        estimator.record("image", null, 800)
        estimator.record("image", null, 1200)
        estimator.setRemaining(TagRecognitionWork(2, 1, 8_000, 1, 0))
        assertNull(estimator.estimate(3))
    }

    @Test fun usesAllRemainingWorkAcrossBatchesAndHidesDuringBackoff() {
        val estimator = SessionRecognitionEta()
        repeat(2) {
            estimator.record("image", null, 1_000)
            estimator.record("video", 10_000, 4_000)
        }
        val work = TagRecognitionWork(8, 3, 30_000, 3, 0)
        estimator.setRemaining(work)
        assertEquals(20_000L, estimator.estimate(11))
        estimator.record("video", 10_000, 4_000)
        assertEquals(16_000L, estimator.estimate(10))
        assertNull(estimator.estimate(9))
        estimator.setRemaining(work.copy(waiting = 1))
        assertNull(estimator.estimate(11))
    }

    @Test fun activeBarNeverReportsCompleteAndZeroIsNotUnknown() {
        assertEquals(0.99f, TransferUiState(running = true, fraction = 1f).displayFraction!!, 0.0001f)
        assertEquals(0f, TransferUiState(running = true, total = 4).displayFraction!!, 0.0001f)
        assertNull(TransferUiState(running = true).displayFraction)
        val session = TaggingSession.create()
        session.freezeTotal(1)
        session.onItemFinished(TaggingItemOutcome.TAGGED)
        assertEquals(0.99f, session.snapshot().fraction!!, 0.0001f)
        session.setPhase(TaggingPhase.COMPLETED)
        assertEquals(1f, session.snapshot().fraction!!, 0.0001f)
    }
}
