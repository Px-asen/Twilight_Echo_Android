package com.twilightecho.android.playbackhost

import org.junit.Assert.*
import org.junit.Test

class StartupRecoveryTest {
    @Test fun onlyConsecutiveEarlyCrashesOpenRecovery() {
        val first = LaunchAttempt(1000, 1, 0)
        val count = first.nextFailures(2000, 3000, false)
        assertEquals(1, count)
        val second = LaunchAttempt(3000, 2, count)
        assertEquals(2, second.nextFailures(5000, 9000, false))
        assertEquals(0, second.nextFailures(null, 9000, false))
        assertEquals(0, second.nextFailures(60000, 70000, false))
        assertEquals(0, second.nextFailures(1000, 9000, false))
        assertEquals(2, second.nextFailures(null, 9000, true))
        assertEquals(0, second.nextFailures(null, 90000, true))
        assertEquals(2, second.copy(failures = 2).nextFailures(null, 90000, false))
    }

    @Test fun reportOmitsSensitiveExceptionMessagesButKeepsCausesAndFrames() {
        val trace = crashFrames(IllegalStateException("token=secret", IllegalArgumentException("https://private")))
        assertTrue(trace.contains("java.lang.IllegalArgumentException"))
        assertTrue(trace.contains("StartupRecoveryTest.kt:"))
        assertFalse(trace.contains("secret"))
        assertFalse(trace.contains("private"))
    }
}
