package com.localconnect.speedtest.ai

import android.content.Context

object AiConsentStore {
    private const val PREFS = "ai_privacy"
    private const val KEY_CLOUD_CONSENT = "cloud_consent_v1"

    fun hasCloudConsent(context: Context): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_CLOUD_CONSENT, false)

    fun setCloudConsent(context: Context, accepted: Boolean) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_CLOUD_CONSENT, accepted)
            .apply()
    }
}
