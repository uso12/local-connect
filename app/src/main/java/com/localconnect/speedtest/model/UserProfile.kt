package com.localconnect.speedtest.model

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import org.json.JSONObject
import java.io.ByteArrayOutputStream

/** 约会资料。仅存本地，连接建立后通过聊天协议 PROFILE 帧交换。 */
data class UserProfile(
    val name: String = "",
    val age: Int = 0,
    val gender: String = "保密",
    val emoji: String = "😀",
    val bio: String = "",
    val interests: String = "",
    /** 头像照片：512px JPEG 的 base64（约 30-80KB），空串表示未设置，回退 emoji */
    val avatarB64: String = "",
) {
    fun isComplete(): Boolean = name.isNotBlank()

    fun avatarBitmap(): Bitmap? = try {
        if (avatarB64.isBlank()) null
        else {
            val bytes = Base64.decode(avatarB64, Base64.NO_WRAP)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }
    } catch (_: Exception) {
        null
    }

    fun toJson(): String = JSONObject().apply {
        put("name", name)
        put("age", age)
        put("gender", gender)
        put("emoji", emoji)
        put("bio", bio)
        put("interests", interests)
        put("avatar", avatarB64)
    }.toString()

    /**
     * 加入前经 BLE 传输的资料预览。
     * 硬约束：ATT 协议规定单个 GATT 特征值最大 512 字节（Android 底层强制），
     * 无法携带照片——预览只含截短的文字字段（全中文最坏情况约 320B），
     * 完整资料（含照片）在入群后经信令通道走 WiFi 交换。
     */
    fun toPreviewJson(): String = JSONObject().apply {
        put("name", name.take(16))
        put("age", age)
        put("gender", gender)
        put("emoji", emoji)
        put("bio", bio.take(36))
        put("interests", interests.take(18))
        avatarPreviewB64()?.let { put("avatar", it) }
    }.toString()

    private fun avatarPreviewB64(): String? = try {
        val src = avatarBitmap() ?: return null
        val maxSide = maxOf(src.width, src.height)
        val bmp = if (maxSide > 96) {
            val scale = 96f / maxSide
            Bitmap.createScaledBitmap(
                src,
                (src.width * scale).toInt().coerceAtLeast(1),
                (src.height * scale).toInt().coerceAtLeast(1),
                true,
            )
        } else {
            src
        }
        val baos = ByteArrayOutputStream()
        bmp.compress(Bitmap.CompressFormat.JPEG, 68, baos)
        Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
    } catch (_: Exception) {
        null
    }

    companion object {
        fun fromJson(json: String): UserProfile = try {
            val o = JSONObject(json)
            UserProfile(
                name = o.optString("name"),
                age = o.optInt("age"),
                gender = o.optString("gender", "保密"),
                emoji = o.optString("emoji", "😀").ifBlank { "😀" },
                bio = o.optString("bio"),
                interests = o.optString("interests"),
                avatarB64 = o.optString("avatar"),
            )
        } catch (_: Exception) {
            UserProfile(name = "未知用户")
        }
    }
}

object ProfileStore {
    private const val PREFS = "user_profile"
    private const val KEY = "json"

    fun load(context: Context): UserProfile {
        val json = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, null) ?: return UserProfile()
        return UserProfile.fromJson(json)
    }

    fun save(context: Context, profile: UserProfile) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY, profile.toJson()).apply()
    }
}
