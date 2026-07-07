package com.localconnect.speedtest.model

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import com.localconnect.speedtest.R
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream

data class ProfilePrompt(
    val key: String = ProfileOptions.promptKeys.first(),
    val answer: String = "",
    val audioB64: String = "",
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("key", key)
        put("answer", answer)
        if (audioB64.isNotBlank()) put("audio", audioB64)
    }

    companion object {
        fun fromJson(o: JSONObject): ProfilePrompt = ProfilePrompt(
            key = o.optString("key").ifBlank { ProfileOptions.promptKeys.first() },
            answer = o.optString("answer"),
            audioB64 = o.optString("audio"),
        )
    }
}

object ProfileOptions {
    val promptKeys = listOf(
        "together_we_could",
        "simple_pleasures",
        "green_flags",
        "two_truths",
        "best_trip",
        "teach_me",
        "dating_goal",
        "unusual_skill",
        "perfect_sunday",
        "voice_intro",
    )
    val faithKeys = listOf("unspecified", "agnostic", "atheist", "buddhist", "christian", "muslim", "spiritual", "other")
    val lookingForKeys = listOf("unspecified", "life_partner", "long_term", "short_term_open", "new_friends", "figuring_out")
    val futureKeys = listOf("unspecified", "build_family", "career_growth", "travel_more", "creative_life", "settle_down", "still_exploring")

    fun promptLabel(context: Context, key: String): String = when (key) {
        "together_we_could" -> context.getString(R.string.prompt_together_we_could)
        "simple_pleasures" -> context.getString(R.string.prompt_simple_pleasures)
        "green_flags" -> context.getString(R.string.prompt_green_flags)
        "two_truths" -> context.getString(R.string.prompt_two_truths)
        "best_trip" -> context.getString(R.string.prompt_best_trip)
        "teach_me" -> context.getString(R.string.prompt_teach_me)
        "dating_goal" -> context.getString(R.string.prompt_dating_goal)
        "unusual_skill" -> context.getString(R.string.prompt_unusual_skill)
        "perfect_sunday" -> context.getString(R.string.prompt_perfect_sunday)
        "voice_intro" -> context.getString(R.string.prompt_voice_intro)
        else -> key
    }

    fun faithLabel(context: Context, key: String): String? = choiceLabel(
        context,
        key,
        mapOf(
            "agnostic" to R.string.faith_agnostic,
            "atheist" to R.string.faith_atheist,
            "buddhist" to R.string.faith_buddhist,
            "christian" to R.string.faith_christian,
            "muslim" to R.string.faith_muslim,
            "spiritual" to R.string.faith_spiritual,
            "other" to R.string.choice_other,
        ),
    )

    fun lookingForLabel(context: Context, key: String): String? = choiceLabel(
        context,
        key,
        mapOf(
            "life_partner" to R.string.looking_life_partner,
            "long_term" to R.string.looking_long_term,
            "short_term_open" to R.string.looking_short_term_open,
            "new_friends" to R.string.looking_new_friends,
            "figuring_out" to R.string.looking_figuring_out,
        ),
    )

    fun futureLabel(context: Context, key: String): String? = choiceLabel(
        context,
        key,
        mapOf(
            "build_family" to R.string.future_build_family,
            "career_growth" to R.string.future_career_growth,
            "travel_more" to R.string.future_travel_more,
            "creative_life" to R.string.future_creative_life,
            "settle_down" to R.string.future_settle_down,
            "still_exploring" to R.string.future_still_exploring,
        ),
    )

    private fun choiceLabel(context: Context, key: String, labels: Map<String, Int>): String? =
        if (key.isBlank() || key == "unspecified") null else labels[key]?.let { context.getString(it) } ?: key
}

/** 约会资料。仅存本地，连接建立后通过聊天协议 PROFILE 帧交换。 */
data class UserProfile(
    val name: String = "",
    val age: Int = 0,
    val gender: String = "保密",
    val emoji: String = "😀",
    val bio: String = "",
    val interests: String = "",
    val school: String = "",
    val work: String = "",
    val hometown: String = "",
    val faith: String = "",
    val lookingFor: String = "",
    val futurePlan: String = "",
    val prompts: List<ProfilePrompt> = emptyList(),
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
        put("school", school)
        put("work", work)
        put("hometown", hometown)
        put("faith", faith)
        put("lookingFor", lookingFor)
        put("futurePlan", futurePlan)
        put("prompts", JSONArray().apply {
            prompts.take(MAX_PROMPTS).forEach { put(it.toJson()) }
        })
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
        put("school", school.take(18))
        put("work", work.take(18))
        put("faith", faith)
        put("lookingFor", lookingFor)
        if (prompts.isNotEmpty()) {
            put("prompts", JSONArray().apply {
                prompts.take(2).forEach {
                    put(JSONObject().apply {
                        put("key", it.key)
                        put("answer", it.answer.take(32))
                    })
                }
            })
        }
        avatarPreviewB64()?.let { put("avatar", it) }
    }.toString()

    fun detailLines(context: Context): List<String> = listOfNotNull(
        school.takeIf { it.isNotBlank() }?.let { context.getString(R.string.profile_school_display, it) },
        work.takeIf { it.isNotBlank() }?.let { context.getString(R.string.profile_work_display, it) },
        hometown.takeIf { it.isNotBlank() }?.let { context.getString(R.string.profile_hometown_display, it) },
        ProfileOptions.faithLabel(context, faith)?.let { context.getString(R.string.profile_faith_display, it) },
        ProfileOptions.lookingForLabel(context, lookingFor),
        ProfileOptions.futureLabel(context, futurePlan)?.let { context.getString(R.string.profile_future_display, it) },
    )

    fun cardSummary(context: Context, maxPrompts: Int = 3): String {
        val lines = mutableListOf<String>()
        bio.ifBlank { null }?.let { lines.add(it) }
        detailLines(context).takeIf { it.isNotEmpty() }?.let { lines.add(it.joinToString(" · ")) }
        prompts.filter { it.answer.isNotBlank() || it.audioB64.isNotBlank() }
            .take(maxPrompts)
            .forEach { prompt ->
                val answer = prompt.answer.ifBlank {
                    context.getString(R.string.profile_voice_answer)
                }
                lines.add("${ProfileOptions.promptLabel(context, prompt.key)}\n$answer")
            }
        return lines.joinToString("\n\n").ifBlank { context.getString(R.string.profile_empty_bio) }
    }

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
            val promptArray = o.optJSONArray("prompts")
            val prompts = buildList {
                if (promptArray != null) {
                    for (i in 0 until promptArray.length().coerceAtMost(MAX_PROMPTS)) {
                        val item = promptArray.optJSONObject(i) ?: continue
                        add(ProfilePrompt.fromJson(item))
                    }
                }
            }
            UserProfile(
                name = o.optString("name"),
                age = o.optInt("age"),
                gender = o.optString("gender", "保密"),
                emoji = o.optString("emoji", "😀").ifBlank { "😀" },
                bio = o.optString("bio"),
                interests = o.optString("interests"),
                school = o.optString("school"),
                work = o.optString("work"),
                hometown = o.optString("hometown"),
                faith = o.optString("faith"),
                lookingFor = o.optString("lookingFor"),
                futurePlan = o.optString("futurePlan"),
                prompts = prompts,
                avatarB64 = o.optString("avatar"),
            )
        } catch (_: Exception) {
            UserProfile(name = "未知用户")
        }

        const val MAX_PROMPTS = 10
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
