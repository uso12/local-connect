package com.localconnect.speedtest.ai

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.time.LocalDate

/** Local UX quota. The gateway must enforce its own authoritative rate and spending limits. */
class AiUsageLedger internal constructor(
    baseDir: File,
    private val today: () -> String = { LocalDate.now().toString() },
) {
    private val root = File(baseDir, "ai").apply { mkdirs() }
    private val file = File(root, "usage.json")
    private var date = today()
    private var profileDraftCalls = 0

    init {
        runCatching {
            if (file.exists()) {
                val json = JSONObject(file.readText())
                date = json.optString("date", date)
                profileDraftCalls = json.optInt("profileDraftCalls", 0).coerceAtLeast(0)
            }
        }.onFailure {
            date = today()
            profileDraftCalls = 0
            file.delete()
        }
        rotateIfNeeded()
    }

    @Synchronized
    fun remainingProfileDrafts(): Int {
        rotateIfNeeded()
        return (PROFILE_DRAFTS_PER_DAY - profileDraftCalls).coerceAtLeast(0)
    }

    /** Consumes an attempt immediately before network dispatch. Provider work may still be billed on failure. */
    @Synchronized
    fun tryConsumeProfileDraft(): Boolean {
        rotateIfNeeded()
        if (profileDraftCalls >= PROFILE_DRAFTS_PER_DAY) return false
        profileDraftCalls += 1
        save()
        return true
    }

    private fun rotateIfNeeded() {
        val current = today()
        if (date != current) {
            date = current
            profileDraftCalls = 0
            save()
        }
    }

    private fun save() {
        val payload = JSONObject()
            .put("date", date)
            .put("profileDraftCalls", profileDraftCalls)
            .toString()
        val tmp = File(root, "${file.name}.tmp")
        FileOutputStream(tmp).use { out ->
            out.write(payload.toByteArray(Charsets.UTF_8))
            out.flush()
            out.fd.sync()
        }
        if (!tmp.renameTo(file) && !(file.delete() && tmp.renameTo(file))) {
            FileOutputStream(file).use { out ->
                out.write(payload.toByteArray(Charsets.UTF_8))
                out.flush()
                out.fd.sync()
            }
            tmp.delete()
        }
    }

    companion object {
        const val PROFILE_DRAFTS_PER_DAY = 10

        @Volatile
        private var instance: AiUsageLedger? = null

        fun get(context: Context): AiUsageLedger =
            instance ?: synchronized(this) {
                instance ?: AiUsageLedger(context.applicationContext.filesDir).also { instance = it }
            }
    }
}
