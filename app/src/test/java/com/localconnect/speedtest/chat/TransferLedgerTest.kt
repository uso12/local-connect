package com.localconnect.speedtest.chat

import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class TransferLedgerTest {

    private lateinit var baseDir: File
    private lateinit var cacheDir: File

    @Before
    fun setUp() {
        baseDir = createTempDir("ledger-base")
        cacheDir = createTempDir("ledger-cache")
    }

    @After
    fun tearDown() {
        baseDir.deleteRecursively()
        cacheDir.deleteRecursively()
    }

    private fun ledger() = TransferLedger(baseDir)

    private fun outgoing(fileId: String, path: String, purpose: String = "chat") =
        TransferLedger.OutgoingRecord(
            fileId = fileId, kind = "image", path = path, total = 3,
            sha256 = "abc", durationMs = 0, purpose = purpose, mediaId = "", waveform = "",
        )

    private fun incoming(fileId: String, path: String) =
        TransferLedger.IncomingRecord(
            fileId = fileId, path = path, kind = "video", total = 10,
            sha256 = "def", durationMs = 0, purpose = "chat", mediaId = "", waveform = "",
        )

    @Test
    fun `records survive reload from disk`() {
        val src = File(baseDir, "photo.jpg").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val first = ledger()
        first.recordOutgoing(outgoing("out-1", src.path))
        first.recordIncoming(incoming("in-1", File(baseDir, "part.mp4").path))
        first.markCompleted("done-1")

        val second = ledger()
        assertEquals(listOf("out-1"), second.outgoingRecords().map { it.fileId })
        assertEquals(listOf("in-1"), second.incomingRecords().map { it.fileId })
        assertTrue(second.completedIds().contains("done-1"))
    }

    @Test
    fun `ack and forget remove records persistently`() {
        val first = ledger()
        first.recordOutgoing(outgoing("out-1", File(baseDir, "a.jpg").path))
        first.recordIncoming(incoming("in-1", File(baseDir, "b.mp4").path))
        first.ackOutgoing("out-1")
        first.forgetIncoming("in-1")

        val second = ledger()
        assertTrue(second.outgoingRecords().isEmpty())
        assertTrue(second.incomingRecords().isEmpty())
    }

    @Test
    fun `markCompleted moves incoming to bounded completed set`() {
        val l = ledger()
        l.recordIncoming(incoming("in-1", File(baseDir, "b.mp4").path))
        l.markCompleted("in-1")
        assertTrue(l.incomingRecords().isEmpty())
        assertTrue(l.completedIds().contains("in-1"))

        repeat(200) { l.markCompleted("bulk-$it") }
        assertEquals(128, l.completedIds().size)
        assertFalse(l.completedIds().contains("in-1"))
        assertTrue(l.completedIds().contains("bulk-199"))
    }

    @Test
    fun `sweep drops missing files and stale partials and orphan session dirs`() {
        val l = ledger()
        val live = l.partialFile("live-file", ".mp4").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1))
        }
        val stale = l.partialFile("stale-file", ".mp4").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(1))
            setLastModified(System.currentTimeMillis() - 48 * 60 * 60 * 1000L)
        }
        l.recordIncoming(incoming("live-file", live.path))
        l.recordIncoming(incoming("stale-file", stale.path))
        l.recordOutgoing(outgoing("gone", File(baseDir, "missing.jpg").path))

        val orphan = File(cacheDir, "chat-session-123").apply {
            mkdirs()
            File(this, "x.jpg").writeBytes(byteArrayOf(1))
            setLastModified(System.currentTimeMillis() - 48 * 60 * 60 * 1000L)
        }
        val fresh = File(cacheDir, "chat-session-456").apply { mkdirs() }

        l.sweep(cacheDir)

        assertEquals(listOf("live-file"), l.incomingRecords().map { it.fileId })
        assertTrue(l.outgoingRecords().isEmpty())
        assertTrue(live.exists())
        assertFalse(stale.exists())
        assertFalse(orphan.exists())
        assertTrue(fresh.exists())
    }

    @Test
    fun `partialFile sanitizes hostile ids`() {
        val l = ledger()
        val f = l.partialFile("../../evil/../id", ".mp4")
        assertEquals(File(baseDir, "transfers/incoming").canonicalFile, f.parentFile?.canonicalFile)
        assertFalse(f.name.contains(".."))
        assertTrue(f.name.endsWith(".mp4.part"))
    }

    @Test
    fun `corrupt ledger file resets cleanly`() {
        File(baseDir, "transfers").mkdirs()
        File(baseDir, "transfers/ledger.json").writeText("{not json")
        val l = ledger()
        assertTrue(l.outgoingRecords().isEmpty())
        assertTrue(l.incomingRecords().isEmpty())
        l.recordOutgoing(outgoing("out-1", File(baseDir, "a.jpg").path))
        assertEquals(1, ledger().outgoingRecords().size)
    }
}
