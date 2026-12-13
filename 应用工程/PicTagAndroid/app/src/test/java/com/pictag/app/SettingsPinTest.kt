package com.pictag.app

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.pictag.app.data.PinVerifyResult
import com.pictag.app.data.SettingsRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SettingsPinTest {
    @Test
    fun realAndDecoyPinsVerifySeparately() = runBlocking {
        val context: Context = ApplicationProvider.getApplicationContext()
        val repo = SettingsRepository(context)
        repo.setPin("1357")
        repo.setDecoyPin("2468")
        val loaded = repo.settings.first()

        assertTrue(loaded.lockEnabled)
        assertTrue(loaded.flagSecure)
        assertEquals(0, loaded.pinFailedAttempts)
        assertEquals(0L, loaded.pinLockedUntilMs)
        assertEquals(PinVerifyResult.REAL, repo.verifyPinMode("1357", loaded))
        assertEquals(PinVerifyResult.DECOY, repo.verifyPinMode("2468", loaded))
        assertEquals(PinVerifyResult.INVALID, repo.verifyPinMode("0000", loaded))

        repo.clearPin()
        val cleared = repo.settings.first()
        assertFalse(cleared.lockEnabled)
        assertNull(cleared.pinHash)
        assertNull(cleared.decoyPinHash)
    }

    @Test
    fun pinFailureLockoutEscalatesAndResets() = runBlocking {
        assertEquals(0L, SettingsRepository.calculatePinLockoutDurationMs(4))
        assertEquals(30_000L, SettingsRepository.calculatePinLockoutDurationMs(5))
        assertEquals(30_000L, SettingsRepository.calculatePinLockoutDurationMs(6))
        assertEquals(120_000L, SettingsRepository.calculatePinLockoutDurationMs(7))
        assertEquals(300_000L, SettingsRepository.calculatePinLockoutDurationMs(9))

        val context: Context = ApplicationProvider.getApplicationContext()
        val repo = SettingsRepository(context)
        repo.setPin("1122")

        val baseTime = 1_700_000_000_000L
        repeat(4) { i ->
            val (count, until) = repo.recordPinFailure(baseTime + i * 1_000L)
            assertEquals(i + 1, count)
            assertEquals(0L, until)
        }

        val (fifthCount, fifthUntil) = repo.recordPinFailure(baseTime + 5_000L)
        assertEquals(5, fifthCount)
        assertEquals(baseTime + 35_000L, fifthUntil)

        val stored = repo.settings.first()
        assertEquals(5, stored.pinFailedAttempts)
        assertEquals(baseTime + 35_000L, stored.pinLockedUntilMs)

        repo.resetPinFailures()
        val reset = repo.settings.first()
        assertEquals(0, reset.pinFailedAttempts)
        assertEquals(0L, reset.pinLockedUntilMs)
    }
}
