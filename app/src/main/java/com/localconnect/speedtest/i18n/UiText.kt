package com.localconnect.speedtest.i18n

import android.content.Context
import com.localconnect.speedtest.R

fun Context.localizedGender(value: String?): String = when (value?.trim()) {
    "男", "male", "Male" -> getString(R.string.gender_male)
    "女", "female", "Female" -> getString(R.string.gender_female)
    "保密", "secret", "private", "Private" -> getString(R.string.gender_secret)
    else -> value.orEmpty()
}
