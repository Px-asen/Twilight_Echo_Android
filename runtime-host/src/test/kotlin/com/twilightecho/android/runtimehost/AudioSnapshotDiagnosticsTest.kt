package com.twilightecho.android.runtimehost

import com.twilightecho.android.coreclient.DefaultCoreClient
import kotlinx.serialization.encodeToString
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AudioSnapshotDiagnosticsTest {

    @Test
    fun `AudioSnapshot diagnostic counters default cleanly and round-trip via JSON`() {
        val defaults = AudioSnapshot()
        assertNull(defaults.diagnosticLastError)
        assertEquals(0L, defaults.deviceLostCount)
        assertEquals(0L, defaults.sessionUnderrunCount)
        assertEquals(0L, defaults.lifetimeUnderrunCount)

        val populated = defaults.copy(
            diagnosticLastError = "AAUDIO_ERROR_DISCONNECTED",
            deviceLostCount = 2L,
            sessionUnderrunCount = 1L,
            lifetimeUnderrunCount = 9L
        )
        val encoded = DefaultCoreClient.DefaultJson.encodeToString(populated)
        val decoded = DefaultCoreClient.DefaultJson.decodeFromString<AudioSnapshot>(encoded)
        assertEquals(populated, decoded)
    }
}
