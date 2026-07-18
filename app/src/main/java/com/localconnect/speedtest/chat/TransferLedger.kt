package com.localconnect.speedtest.chat

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Persistent transfer metadata so file resume survives process death.
 *
 * Only metadata lives here — progress derives from the partial file's length, so nothing is
 * written per chunk. Incoming partials stage in [incomingDir] (internal files storage) and move
 * into the per-session cache once verified, so completed chat media still dies with the session
 * cache on graceful exit while an interrupted transfer's bytes survive a process kill.
 *
 * Records are not bound to a peer identity yet (the session has none until Phase 1's session
 * auth lands), so callers must not replay chat-purpose outgoing files after a restart — only
 * profile media, which is the owner's own content, is safe to offer to any consenting peer.
 */
class TransferLedger internal constructor(baseDir: File) {

    data class OutgoingRecord(
        val fileId: String,
        val kind: String,
        val path: String,
        val total: Long,
        val sha256: String,
        val durationMs: Int,
        val purpose: String,
        val mediaId: String,
        val waveform: String,
    )

    data class IncomingRecord(
        val fileId: String,
        val path: String,
        val kind: String,
        val total: Long,
        val sha256: String,
        val durationMs: Int,
        val purpose: String,
        val mediaId: String,
        val waveform: String,
    )

    private val root = File(baseDir, "transfers")
    val incomingDir = File(root, "incoming")
    private val ledgerFile = File(root, "ledger.json")

    private val outgoing = LinkedHashMap<String, OutgoingRecord>()
    private val incoming = LinkedHashMap<String, IncomingRecord>()
    private val completed = ArrayDeque<String>()

    init {
        incomingDir.mkdirs()
        if (ledgerFile.exists()) {
            runCatching { load(ledgerFile.readText()) }.onFailure {
                outgoing.clear()
                incoming.clear()
                completed.clear()
                ledgerFile.delete()
            }
        }
    }

    @Synchronized
    fun outgoingRecords(): List<OutgoingRecord> = outgoing.values.toList()

    @Synchronized
    fun incomingRecords(): List<IncomingRecord> = incoming.values.toList()

    @Synchronized
    fun completedIds(): Set<String> = completed.toSet()

    @Synchronized
    fun recordOutgoing(record: OutgoingRecord) {
        outgoing[record.fileId] = record
        save()
    }

    @Synchronized
    fun ackOutgoing(fileId: String) {
        if (outgoing.remove(fileId) != null) save()
    }

    @Synchronized
    fun recordIncoming(record: IncomingRecord) {
        incoming[record.fileId] = record
        save()
    }

    @Synchronized
    fun forgetIncoming(fileId: String) {
        if (incoming.remove(fileId) != null) save()
    }

    /** Completed ids stay (bounded) so a sender replaying from offset 0 is ACKed, not re-rendered. */
    @Synchronized
    fun markCompleted(fileId: String) {
        incoming.remove(fileId)
        completed.remove(fileId)
        completed.addLast(fileId)
        while (completed.size > MAX_COMPLETED_IDS) completed.removeFirst()
        save()
    }

    /**
     * Drop records whose backing files vanished, partials past [maxAgeMs], unreferenced files in
     * [incomingDir], and orphan `chat-session-*` cache dirs left behind by process death.
     */
    @Synchronized
    fun sweep(cacheDir: File, maxAgeMs: Long = DEFAULT_TTL_MS) {
        val cutoff = System.currentTimeMillis() - maxAgeMs
        var dirty = false
        outgoing.values.toList().forEach { rec ->
            val f = File(rec.path)
            if (!f.exists() || f.lastModified() < cutoff) {
                outgoing.remove(rec.fileId)
                dirty = true
            }
        }
        incoming.values.toList().forEach { rec ->
            val f = File(rec.path)
            if (!f.exists() || f.lastModified() < cutoff) {
                f.delete()
                incoming.remove(rec.fileId)
                dirty = true
            }
        }
        incomingDir.listFiles()?.forEach { f ->
            val referenced = incoming.values.any { it.path == f.path }
            if (!referenced && f.lastModified() < cutoff) f.delete()
        }
        cacheDir.listFiles()?.forEach { dir ->
            if (dir.isDirectory && dir.name.startsWith("chat-session-") && dir.lastModified() < cutoff) {
                dir.deleteRecursively()
            }
        }
        if (dirty) save()
    }

    /** File name safe under [incomingDir]; fileId is already validator-restricted, belt and braces. */
    fun partialFile(fileId: String, ext: String): File {
        val safe = fileId.filter { it.isLetterOrDigit() || it == '-' }.take(48)
        val name = if (safe.isNotEmpty()) safe else "f${fileId.hashCode().toUInt()}"
        return File(incomingDir, "$name$ext.part")
    }

    private fun load(text: String) {
        val json = JSONObject(text)
        json.optJSONArray(KEY_OUTGOING)?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val rec = OutgoingRecord(
                    fileId = o.getString("fileId"),
                    kind = o.getString("kind"),
                    path = o.getString("path"),
                    total = o.getLong("total"),
                    sha256 = o.optString("sha256"),
                    durationMs = o.optInt("durationMs"),
                    purpose = o.optString("purpose"),
                    mediaId = o.optString("mediaId"),
                    waveform = o.optString("waveform"),
                )
                outgoing[rec.fileId] = rec
            }
        }
        json.optJSONArray(KEY_INCOMING)?.let { arr ->
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                val rec = IncomingRecord(
                    fileId = o.getString("fileId"),
                    path = o.getString("path"),
                    kind = o.getString("kind"),
                    total = o.getLong("total"),
                    sha256 = o.optString("sha256"),
                    durationMs = o.optInt("durationMs"),
                    purpose = o.optString("purpose"),
                    mediaId = o.optString("mediaId"),
                    waveform = o.optString("waveform"),
                )
                incoming[rec.fileId] = rec
            }
        }
        json.optJSONArray(KEY_COMPLETED)?.let { arr ->
            for (i in 0 until arr.length()) completed.addLast(arr.getString(i))
            while (completed.size > MAX_COMPLETED_IDS) completed.removeFirst()
        }
    }

    private fun save() {
        val json = JSONObject().apply {
            put(KEY_OUTGOING, JSONArray().apply {
                outgoing.values.forEach { rec ->
                    put(JSONObject().apply {
                        put("fileId", rec.fileId)
                        put("kind", rec.kind)
                        put("path", rec.path)
                        put("total", rec.total)
                        put("sha256", rec.sha256)
                        put("durationMs", rec.durationMs)
                        put("purpose", rec.purpose)
                        put("mediaId", rec.mediaId)
                        put("waveform", rec.waveform)
                    })
                }
            })
            put(KEY_INCOMING, JSONArray().apply {
                incoming.values.forEach { rec ->
                    put(JSONObject().apply {
                        put("fileId", rec.fileId)
                        put("path", rec.path)
                        put("kind", rec.kind)
                        put("total", rec.total)
                        put("sha256", rec.sha256)
                        put("durationMs", rec.durationMs)
                        put("purpose", rec.purpose)
                        put("mediaId", rec.mediaId)
                        put("waveform", rec.waveform)
                    })
                }
            })
            put(KEY_COMPLETED, JSONArray().apply { completed.forEach { put(it) } })
        }
        val payload = json.toString()
        runCatching {
            val tmp = File(root, "${ledgerFile.name}.tmp")
            java.io.FileOutputStream(tmp).use { out ->
                out.write(payload.toByteArray(Charsets.UTF_8))
                out.flush()
                // The old ledger must never be touched before the new bytes are durable, or a
                // crash in this window loses every resume record.
                out.fd.sync()
            }
            if (!tmp.renameTo(ledgerFile)) {
                // POSIX rename-over is atomic; this fallback covers filesystems that refuse to
                // replace. The temp file already holds the synced bytes, so a direct write is a
                // safe last resort if the second rename also fails.
                if (!(ledgerFile.delete() && tmp.renameTo(ledgerFile))) {
                    ledgerFile.writeText(payload)
                }
            }
        }
    }

    companion object {
        private const val MAX_COMPLETED_IDS = 128
        private const val DEFAULT_TTL_MS = 24 * 60 * 60 * 1000L
        private const val KEY_OUTGOING = "outgoing"
        private const val KEY_INCOMING = "incoming"
        private const val KEY_COMPLETED = "completed"

        @Volatile
        private var instance: TransferLedger? = null

        /** Process-wide singleton: concurrent sessions must not clobber each other's ledger writes. */
        fun get(context: Context): TransferLedger =
            instance ?: synchronized(this) {
                instance ?: TransferLedger(context.applicationContext.filesDir).also { instance = it }
            }
    }
}
