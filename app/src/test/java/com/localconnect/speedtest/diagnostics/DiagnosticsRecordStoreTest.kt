package com.localconnect.speedtest.diagnostics

import com.localconnect.speedtest.model.TestRecord
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiagnosticsRecordStoreTest {
    @Test
    fun safeExportOmitsFreeFormContentAndIdentifiers() {
        val csv = DiagnosticsRecordStore.sanitizedCsv(listOf(
            TestRecord(
                time = "12:00:00",
                direction = "Wi-Fi Direct download",
                durationS = 10,
                avgMbps = 42.0,
                p10Mbps = 30.0,
                maxMbps = 55.0,
                rttAvgMs = 8.0,
                rssiStartDbm = -48,
                rssiEndDbm = -50,
                linkSpeedMbps = 433,
                freqMhz = 5_180,
                note = "SSID=private passphrase=secret peerId=full-profile-data",
            ),
        ))

        assertTrue(csv.contains("42.00"))
        assertFalse(csv.contains("private"))
        assertFalse(csv.contains("secret"))
        assertFalse(csv.contains("peerId"))
        assertFalse(csv.contains("note"))
    }
}
