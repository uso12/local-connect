package com.localconnect.speedtest.ai

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AiUsageLedgerTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun enforcesDailyProfileDraftQuotaAndPersists() {
        val dir = temporaryFolder.newFolder("ledger")
        val ledger = AiUsageLedger(dir) { "2026-07-18" }
        repeat(AiUsageLedger.PROFILE_DRAFTS_PER_DAY) { assertTrue(ledger.tryConsumeProfileDraft()) }
        assertFalse(ledger.tryConsumeProfileDraft())

        val reloaded = AiUsageLedger(dir) { "2026-07-18" }
        assertEquals(0, reloaded.remainingProfileDrafts())
    }

    @Test
    fun resetsOnNextDay() {
        val dir = temporaryFolder.newFolder("rollover")
        var day = "2026-07-18"
        val ledger = AiUsageLedger(dir) { day }
        assertTrue(ledger.tryConsumeProfileDraft())
        day = "2026-07-19"
        assertEquals(AiUsageLedger.PROFILE_DRAFTS_PER_DAY, ledger.remainingProfileDrafts())
    }
}
