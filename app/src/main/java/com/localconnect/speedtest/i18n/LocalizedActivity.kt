package com.localconnect.speedtest.i18n

import android.content.Context
import androidx.appcompat.app.AppCompatActivity

open class LocalizedActivity : AppCompatActivity() {
    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleManager.wrap(newBase))
    }
}
