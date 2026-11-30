package com.berkbb.otaghome

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class PinLockTest {

    @Test
    fun pinValidationAllowsOnlyFourAsciiDigits() {
        assertTrue(PinLock.isValidPin("0429"))
        assertTrue(PinLock.isValidPin("1234"))
        assertFalse(PinLock.isValidPin(""))
        assertFalse(PinLock.isValidPin("123"))
        assertFalse(PinLock.isValidPin("12345"))
        assertFalse(PinLock.isValidPin("12ab"))
    }

    @Test
    fun saltedHashesVerifyCorrectPinAndRejectWrongInputs() {
        val saltA = "0123456789abcdef0123456789abcdef"
        val saltB = "fedcba9876543210fedcba9876543210"
        val hashA = PinLock.hash("2580", saltA)
        val hashB = PinLock.hash("2580", saltB)

        assertNotEquals(hashA, hashB)
        assertTrue(PinLock.verify("2580", saltA, hashA))
        assertFalse(PinLock.verify("2581", saltA, hashA))
        assertFalse(PinLock.verify("2580", saltB, hashA))
        assertFalse(PinLock.verify("25", saltA, hashA))
        assertFalse(PinLock.verify("2580", "", hashA))
        assertFalse(PinLock.verify("2580", saltA, ""))
    }

    @Test
    fun generateSaltProducesUnique32CharHexStrings() {
        val a = PinLock.generateSalt()
        val b = PinLock.generateSalt()
        assertEquals(32, a.length)
        assertEquals(32, b.length)
        assertNotEquals(a, b)
    }

    @Test
    fun lockSettingsRequirePinBeforeLockingSettingsOrApps() {
        val noPin = LockSettings(lockSettings = true, lockedApps = setOf("com.video"))
        assertFalse(noPin.hasPin)
        assertFalse(noPin.isSettingsLocked())
        assertFalse(noPin.isAppLocked("com.video"))

        val withPin = LockSettings(pinHash = "h", pinSalt = "s", lockSettings = true, lockedApps = setOf("com.video"))
        assertTrue(withPin.hasPin)
        assertTrue(withPin.isSettingsLocked())
        assertTrue(withPin.isAppLocked("com.video"))
        assertFalse(withPin.isAppLocked("com.music"))
    }

    @Test
    fun storageFormatFormatsMegabytesGigabytesAndPercent() {
        assertEquals("0 MB", StorageFormat.formatBytes(-50L, Locale.US))
        assertEquals("450 MB", StorageFormat.formatBytes(450_000_000L, Locale.US))
        assertEquals("4.2 GB", StorageFormat.formatBytes(4_200_000_000L, Locale.US))
        assertEquals(75, StorageFormat.usedPercent(4_000_000_000L, 16_000_000_000L))
        assertEquals(0, StorageFormat.usedPercent(0L, 0L))
    }

    @Test
    fun wrongTriesAreSlowedDownInGrowingSteps() {
        (0 until PinThrottle.FREE_TRIES).forEach { assertEquals(0L, PinThrottle.lockoutMillis(it)) }
        assertEquals(30_000L, PinThrottle.lockoutMillis(5))
        // The tries between two waits are free again
        assertEquals(0L, PinThrottle.lockoutMillis(6))
        assertEquals(60_000L, PinThrottle.lockoutMillis(10))
        assertEquals(120_000L, PinThrottle.lockoutMillis(15))
        assertEquals(300_000L, PinThrottle.lockoutMillis(25))
        assertEquals(300_000L, PinThrottle.lockoutMillis(5_000))
    }

    @Test
    fun countdownRoundsUpToWholeSeconds() {
        assertEquals(0, PinThrottle.secondsLeft(0L))
        assertEquals(0, PinThrottle.secondsLeft(-5L))
        assertEquals(1, PinThrottle.secondsLeft(1L))
        assertEquals(30, PinThrottle.secondsLeft(29_001L))
        assertEquals(30, PinThrottle.secondsLeft(30_000L))
    }

    @Test
    fun aRestartNeitherSkipsTheWaitNorStartsItAgain() {
        val now = 1_800_000_000_000L
        // No wait is due at these counts
        assertEquals(0L, PinThrottle.remainingAtStart(0, 0L, now))
        assertEquals(0L, PinThrottle.remainingAtStart(7, now + 20_000L, now))
        // Restarted in the middle of the wait: the rest of it
        assertEquals(12_000L, PinThrottle.remainingAtStart(5, now + 12_000L, now))
        // Already served before the restart: not imposed a second time
        assertEquals(0L, PinThrottle.remainingAtStart(5, now - 1L, now))
        assertEquals(0L, PinThrottle.remainingAtStart(25, now - 3_600_000L, now))
        // A clock set back cannot make the wait longer than it was
        assertEquals(30_000L, PinThrottle.remainingAtStart(5, now + 86_400_000L, now))
        // A count without an end on record: the whole wait
        assertEquals(30_000L, PinThrottle.remainingAtStart(5, 0L, now))
    }
}
