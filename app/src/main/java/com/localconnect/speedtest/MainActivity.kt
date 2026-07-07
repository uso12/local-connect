package com.localconnect.speedtest

import android.content.Intent
import android.os.Bundle
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.localconnect.speedtest.i18n.LocaleManager
import com.localconnect.speedtest.i18n.LocalizedActivity
import com.localconnect.speedtest.client.ClientActivity
import com.localconnect.speedtest.databinding.ActivityMainBinding
import com.localconnect.speedtest.host.HostActivity

class MainActivity : LocalizedActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        binding.buttonHost.setOnClickListener {
            startActivity(Intent(this, HostActivity::class.java))
        }
        binding.buttonClient.setOnClickListener {
            startActivity(Intent(this, ClientActivity::class.java))
        }
        binding.buttonProfile.setOnClickListener {
            startActivity(Intent(this, ProfileActivity::class.java))
        }
        binding.buttonLanguage.setOnClickListener { showLanguageDialog() }
    }

    private fun showLanguageDialog() {
        val tags = LocaleManager.supportedTags
        val labels = arrayOf(
            getString(R.string.language_system),
            getString(R.string.language_chinese),
            getString(R.string.language_english),
        )
        val selected = tags.indexOf(LocaleManager.currentTag(this)).coerceAtLeast(0)
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.language_title)
            .setSingleChoiceItems(labels, selected) { dialog, which ->
                LocaleManager.setLanguage(this, tags[which])
                dialog.dismiss()
                recreate()
            }
            .show()
    }
}
