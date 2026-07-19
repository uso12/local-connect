package com.localconnect.speedtest

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import android.widget.FrameLayout
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.localconnect.speedtest.diagnostics.DiagnosticsActivity
import com.localconnect.speedtest.ai.AiConsentStore
import com.localconnect.speedtest.i18n.LocaleManager
import com.localconnect.speedtest.moderation.KeywordModerator

/**
 * Settings bottom sheet — discoverable / strict mode / language, plus one privacy-safe
 * diagnostics surface. Raw Host/Client tooling is exposed from that surface only in debug builds.
 */
class SettingsSheet : BottomSheetDialogFragment() {

    override fun getTheme(): Int = R.style.Theme_LocalConnect_BottomSheet

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, saved: Bundle?): View =
        inflater.inflate(R.layout.layout_settings_sheet, container, false)

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val ctx = requireContext()

        view.findViewById<MaterialSwitch>(R.id.switchDiscoverable).apply {
            // "Let others discover me" = the Discover home's presence advertising (no Wi-Fi group,
            // so you stay discoverable AND keep scanning). Mirrors the home's Discoverable chip.
            isChecked = (activity as? MainActivity)?.isDiscoverable() == true
            setOnCheckedChangeListener { _, checked ->
                (activity as? MainActivity)?.setDiscoverable(checked)
            }
        }

        view.findViewById<MaterialSwitch>(R.id.switchStrict).apply {
            isChecked = KeywordModerator.strictMode
            setOnCheckedChangeListener { _, checked -> KeywordModerator.strictMode = checked }
        }

        view.findViewById<TextView>(R.id.textLanguageValue).text = currentLanguageLabel()
        view.findViewById<View>(R.id.rowLanguage).setOnClickListener { showLanguageDialog() }
        view.findViewById<View>(R.id.rowAiProcessing).setOnClickListener { showAiPrivacyDialog() }

        view.findViewById<View>(R.id.rowDiagnostics).setOnClickListener {
            startActivity(Intent(ctx, DiagnosticsActivity::class.java))
            dismiss()
        }
    }

    private fun currentLanguageLabel(): String {
        val tag = LocaleManager.currentTag(requireContext())
        return when (tag) {
            "zh" -> getString(R.string.language_chinese)
            "en" -> getString(R.string.language_english)
            else -> getString(R.string.language_system)
        }
    }

    private fun showLanguageDialog() {
        val ctx = requireContext()
        val tags = LocaleManager.supportedTags
        val labels = arrayOf(
            getString(R.string.language_system),
            getString(R.string.language_chinese),
            getString(R.string.language_english),
        )
        val selected = tags.indexOf(LocaleManager.currentTag(ctx)).coerceAtLeast(0)
        MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.language_title)
            .setSingleChoiceItems(labels, selected) { dialog, which ->
                LocaleManager.setLanguage(ctx, tags[which])
                dialog.dismiss()
                dismiss()
                activity?.recreate()
            }
            .show()
    }

    private fun showAiPrivacyDialog() {
        val ctx = requireContext()
        val consented = AiConsentStore.hasCloudConsent(ctx)
        val view = layoutInflater.inflate(R.layout.dialog_ai_privacy, FrameLayout(ctx), false)
        view.findViewById<TextView>(R.id.textAiPrivacyMessage).setText(
            if (consented) R.string.ai_privacy_message_on else R.string.ai_privacy_message_off,
        )
        val builder = MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.ai_privacy_title)
            .setView(view)
            .setPositiveButton(android.R.string.ok, null)
        if (consented) {
            builder.setNegativeButton(R.string.ai_privacy_revoke) { _, _ ->
                AiConsentStore.setCloudConsent(ctx, false)
                Toast.makeText(ctx, R.string.ai_privacy_revoked, Toast.LENGTH_SHORT).show()
            }
        }
        builder.show()
    }

    companion object {
        const val TAG = "settings_sheet"
    }
}
