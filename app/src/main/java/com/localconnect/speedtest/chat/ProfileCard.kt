package com.localconnect.speedtest.chat

import android.app.Activity
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import com.localconnect.speedtest.R
import com.localconnect.speedtest.i18n.localizedGender
import com.localconnect.speedtest.model.UserProfile

/** 把资料填进 dialog_profile_preview 布局，供"加入前预览"和"进聊天邀请"两处复用。 */
object ProfileCard {

    fun build(activity: Activity, profile: UserProfile?, extraMeta: String?): View {
        val view = activity.layoutInflater.inflate(R.layout.dialog_profile_preview, null)
        val avatar = view.findViewById<ImageView>(R.id.dialogAvatar)
        val emoji = view.findViewById<TextView>(R.id.dialogEmoji)
        val name = view.findViewById<TextView>(R.id.dialogName)
        val meta = view.findViewById<TextView>(R.id.dialogMeta)
        val bio = view.findViewById<TextView>(R.id.dialogBio)

        val bmp = profile?.avatarBitmap()
        if (bmp != null) {
            avatar.setImageBitmap(bmp)
            avatar.visibility = View.VISIBLE
            emoji.visibility = View.GONE
        } else {
            avatar.visibility = View.GONE
            emoji.visibility = View.VISIBLE
            emoji.text = profile?.emoji?.ifBlank { "😀" } ?: "😀"
        }
        name.text = when {
            profile == null || profile.name.isBlank() -> activity.getString(R.string.profile_unknown_user)
            profile.age > 0 -> "${profile.name} · ${profile.age}"
            else -> profile.name
        }
        meta.text = listOfNotNull(
            profile?.gender?.ifBlank { null }?.let { activity.localizedGender(it) },
            profile?.interests?.ifBlank { null },
            extraMeta?.ifBlank { null },
        ).joinToString(" · ")
        bio.text = profile?.cardSummary(activity) ?: activity.getString(R.string.profile_empty_bio)
        return view
    }
}
