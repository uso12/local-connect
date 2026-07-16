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

/**
 * A profile photo or video. The full-resolution bytes live in a file (see [ProfileMediaStore]),
 * referenced here by [mediaId]; only a small [thumbB64] preview is inline for instant display.
 * [localPath] is a runtime-only resolved path to the full file (owner: filesDir; peer: the file
 * received over FILE_CHUNK) and is never serialized.
 */
data class ProfileMedia(
    val kind: String = KIND_PHOTO,
    val thumbB64: String = "",
    val mediaId: String = "",
    val mime: String = "",
    val size: Long = 0L,
    val sha256: String = "",
    val label: String = "",
    val localPath: String = "",
) {
    /** Wire/persistence descriptor — small: thumbnail + file reference, no full bytes. */
    fun toJson(): JSONObject = JSONObject().apply {
        put("kind", kind)
        put("thumb", thumbB64)
        put("mediaId", mediaId)
        put("mime", mime)
        put("size", size)
        put("sha256", sha256)
        put("label", label)
    }

    companion object {
        const val KIND_PHOTO = "photo"
        const val KIND_VIDEO = "video"

        fun fromJson(o: JSONObject): ProfileMedia = ProfileMedia(
            kind = o.optString("kind").ifBlank { KIND_PHOTO },
            thumbB64 = o.optString("thumb"),
            mediaId = o.optString("mediaId"),
            mime = o.optString("mime"),
            size = o.optLong("size"),
            sha256 = o.optString("sha256"),
            label = o.optString("label"),
        )
    }
}

data class ProfileBlock(
    val kind: String = KIND_PROMPT,
    val prompt: ProfilePrompt? = null,
    val media: ProfileMedia? = null,
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("kind", kind)
        when (kind) {
            KIND_MEDIA -> media?.let { put("media", it.toJson()) }
            else -> prompt?.let { put("prompt", it.toJson()) }
        }
    }

    companion object {
        const val KIND_PROMPT = "prompt"
        const val KIND_MEDIA = "media"

        fun fromJson(o: JSONObject): ProfileBlock? {
            val kind = o.optString("kind").ifBlank { KIND_PROMPT }
            return when (kind) {
                KIND_MEDIA -> o.optJSONObject("media")?.let {
                    ProfileBlock(kind = KIND_MEDIA, media = ProfileMedia.fromJson(it))
                }
                else -> o.optJSONObject("prompt")?.let {
                    ProfileBlock(kind = KIND_PROMPT, prompt = ProfilePrompt.fromJson(it))
                }
            }
        }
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
    val media: List<ProfileMedia> = emptyList(),
    val blocks: List<ProfileBlock> = emptyList(),
    /** 头像照片：最长边 768px JPEG(86) 的 base64（约 60-200KB），空串表示未设置，回退 emoji */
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

    fun orderedBlocks(): List<ProfileBlock> = blocks.ifEmpty {
        buildList {
            prompts.take(MAX_PROMPTS).forEach {
                add(ProfileBlock(kind = ProfileBlock.KIND_PROMPT, prompt = it))
            }
            media.take(MAX_MEDIA).forEach {
                add(ProfileBlock(kind = ProfileBlock.KIND_MEDIA, media = it))
            }
        }
    }

    /** Every distinct media item in this profile (media list + block media), deduped by mediaId. */
    fun allMedia(): List<ProfileMedia> =
        (media + orderedBlocks().mapNotNull { it.media })
            .filter { it.mediaId.isNotBlank() }
            .distinctBy { it.mediaId }

    /** Map every media item's [ProfileMedia.localPath] (owner side: resolve mediaId → filesDir file). */
    fun withResolvedMediaPaths(context: Context): UserProfile {
        fun resolve(m: ProfileMedia): ProfileMedia =
            if (m.mediaId.isNotBlank() && ProfileMediaStore.exists(context, m.mediaId)) {
                m.copy(localPath = ProfileMediaStore.file(context, m.mediaId).absolutePath)
            } else {
                m
            }
        return copy(
            media = media.map(::resolve),
            blocks = blocks.map { b ->
                if (b.kind == ProfileBlock.KIND_MEDIA && b.media != null) b.copy(media = resolve(b.media)) else b
            },
        )
    }

    /** Return a copy with the given media id's [localPath] set (used when a peer file arrives). */
    fun withMediaPath(mediaId: String, path: String): UserProfile {
        fun patch(m: ProfileMedia): ProfileMedia =
            if (m.mediaId == mediaId) m.copy(localPath = path) else m
        return copy(
            media = media.map(::patch),
            blocks = blocks.map { b ->
                if (b.kind == ProfileBlock.KIND_MEDIA && b.media != null) b.copy(media = patch(b.media)) else b
            },
        )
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
        put("media", JSONArray().apply {
            media.take(MAX_MEDIA).forEach { put(it.toJson()) }
        })
        put("blocks", JSONArray().apply {
            orderedBlocks().forEach { put(it.toJson()) }
        })
        put("avatar", avatarB64)
    }.toString()

    /**
     * 加入前经 BLE 传输的资料预览。
     * 硬约束：ATT 协议规定单个 GATT 特征值最大 512 字节（Android 底层强制），
     * 所以这里只放截短文字、低清 JPEG 预览和极短语音；完整资料和可播放媒体
     * 在入群后经 Wi-Fi 聊天协议分块交换。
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
            var includedAudio = false
            put("prompts", JSONArray().apply {
                prompts.take(PREVIEW_MAX_PROMPTS).forEach {
                    put(JSONObject().apply {
                        put("key", it.key)
                        put("answer", it.answer.take(32))
                        if (!includedAudio && canIncludePreviewAudio(it.audioB64)) {
                            put("audio", it.audioB64)
                            includedAudio = true
                        }
                    })
                }
            })
        }
        val previewMedia = media.ifEmpty {
            orderedBlocks().mapNotNull { it.media }.take(MAX_MEDIA)
        }
        if (previewMedia.isNotEmpty()) {
            put("media", JSONArray().apply {
                previewMedia.take(PREVIEW_MAX_MEDIA).forEach { item ->
                    put(JSONObject().apply {
                        put("kind", item.kind)
                        // The thumbnail is already small; downscale further for the BLE/preview budget.
                        put("thumb", previewImageB64(item.thumbB64))
                        put("label", item.label)
                    })
                }
            })
        }
        // 128px/q58 ≈ 4-8KB base64 — noticeably sharper than the old 96px/q48 while keeping the
        // BLE chunked read (480B/read) around 1-2s for the whole preview payload.
        avatarPreviewB64(maxSide = 128, quality = 58)?.let { put("avatar", it) }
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

    private fun avatarPreviewB64(maxSide: Int, quality: Int): String? = try {
        val src = avatarBitmap() ?: return null
        val sourceMaxSide = maxOf(src.width, src.height)
        val bmp = if (sourceMaxSide > maxSide) {
            val scale = maxSide.toFloat() / sourceMaxSide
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
        bmp.compress(Bitmap.CompressFormat.JPEG, quality, baos)
        Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
    } catch (_: Exception) {
        null
    }

    private fun previewImageB64(sourceB64: String): String {
        return try {
        if (sourceB64.isBlank()) return ""
        val bytes = Base64.decode(sourceB64, Base64.NO_WRAP)
        val src = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return ""
        val maxSide = maxOf(src.width, src.height)
        val bmp = if (maxSide > PREVIEW_MEDIA_MAX_SIDE) {
            val scale = PREVIEW_MEDIA_MAX_SIDE.toFloat() / maxSide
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
        bmp.compress(Bitmap.CompressFormat.JPEG, 64, baos)
        Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
        } catch (_: Exception) {
            ""
        }
    }

    private fun canIncludePreviewAudio(audioB64: String): Boolean =
        audioB64.isNotBlank() && audioB64.length <= PREVIEW_AUDIO_MAX_BASE64_CHARS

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
            val mediaArray = o.optJSONArray("media")
            val media = buildList {
                if (mediaArray != null) {
                    for (i in 0 until mediaArray.length().coerceAtMost(MAX_MEDIA)) {
                        val item = mediaArray.optJSONObject(i) ?: continue
                        add(ProfileMedia.fromJson(item))
                    }
                }
            }
            val blockArray = o.optJSONArray("blocks")
            val blocks = buildList {
                if (blockArray != null) {
                    for (i in 0 until blockArray.length().coerceAtMost(MAX_PROMPTS + MAX_MEDIA)) {
                        val item = blockArray.optJSONObject(i) ?: continue
                        ProfileBlock.fromJson(item)?.let { add(it) }
                    }
                }
            }
            val derivedPrompts = prompts.ifEmpty {
                blocks.mapNotNull { it.prompt }.take(MAX_PROMPTS)
            }
            val derivedMedia = media.ifEmpty {
                blocks.mapNotNull { it.media }.take(MAX_MEDIA)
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
                prompts = derivedPrompts,
                media = derivedMedia,
                blocks = blocks,
                avatarB64 = o.optString("avatar"),
            )
        } catch (_: Exception) {
            UserProfile(name = "未知用户")
        }

        const val MAX_PROMPTS = 10
        const val MAX_MEDIA = 6
        private const val PREVIEW_MAX_PROMPTS = 3
        private const val PREVIEW_MEDIA_MAX_SIDE = 220
        private const val PREVIEW_MAX_MEDIA = 2
        private const val PREVIEW_AUDIO_MAX_BYTES = 96 * 1024
        private const val PREVIEW_AUDIO_MAX_BASE64_CHARS = PREVIEW_AUDIO_MAX_BYTES * 4 / 3 + 8
    }
}

object ProfileStore {
    private const val PREFS = "user_profile"
    private const val KEY = "json"

    // load() is called from both Activity onCreate (main thread) and SignalChannel's background
    // profileProvider; synchronize so the one-time legacy migration can't run twice concurrently
    // (which would mint duplicate media files and race the prefs write).
    @Synchronized
    fun load(context: Context): UserProfile {
        val raw = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY, null) ?: return UserProfile()
        // One-time migration: older builds inlined full media as base64 ("image"/"video"). Move
        // those bytes out to files so we never load a giant base64 string into memory again.
        val migrated = runCatching { migrateLegacyMediaIfNeeded(context, raw) }.getOrDefault(raw)
        if (migrated !== raw) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, migrated).apply()
        }
        return UserProfile.fromJson(migrated).withResolvedMediaPaths(context)
    }

    @Synchronized
    fun save(context: Context, profile: UserProfile) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY, profile.toJson()).apply()
        // Sweep media files no longer referenced by this profile.
        ProfileMediaStore.gc(context, profile.allMedia().map { it.mediaId }.toSet())
    }

    /**
     * If any media object still carries legacy inline base64, decode it into a file and rewrite
     * the media object as a descriptor. Best-effort: an item that fails to migrate is dropped
     * (its bytes are lost, but the app doesn't crash and stops carrying the base64).
     */
    private fun migrateLegacyMediaIfNeeded(context: Context, raw: String): String {
        val root = JSONObject(raw)
        var changed = false
        // Legacy toJson carried the same media in BOTH the "media" array and "blocks" — dedupe by
        // content so one photo doesn't become two files with two different mediaIds.
        val migratedByContent = HashMap<String, JSONObject>()
        fun migrateMediaObj(m: JSONObject): JSONObject? {
            if (m.optString("mediaId").isNotBlank()) return m // already new format
            val image = m.optString("image")
            val video = m.optString("video")
            if (image.isBlank() && video.isBlank()) return m
            changed = true
            val contentKey = if (video.isNotBlank()) video else image
            migratedByContent[contentKey]?.let { return it }
            return runCatching {
                val kind = m.optString("kind").ifBlank { ProfileMedia.KIND_PHOTO }
                val bytes = Base64.decode(contentKey, Base64.NO_WRAP)
                val mediaId = ProfileMediaStore.saveBytes(context, bytes)
                val file = ProfileMediaStore.file(context, mediaId)
                val thumb = if (video.isNotBlank()) image else downscaleB64(image, 256)
                JSONObject().apply {
                    put("kind", kind)
                    put("thumb", thumb)
                    put("mediaId", mediaId)
                    put("mime", if (video.isNotBlank()) "video/mp4" else "image/jpeg")
                    put("size", file.length())
                    put("sha256", ProfileMediaStore.sha256(file))
                    put("label", m.optString("label"))
                }.also { migratedByContent[contentKey] = it }
            }.getOrNull() // drop on failure
        }
        root.optJSONArray("media")?.let { arr ->
            val out = JSONArray()
            for (i in 0 until arr.length()) {
                arr.optJSONObject(i)?.let { migrateMediaObj(it)?.let(out::put) }
            }
            root.put("media", out)
        }
        root.optJSONArray("blocks")?.let { arr ->
            for (i in 0 until arr.length()) {
                val b = arr.optJSONObject(i) ?: continue
                if (b.optString("kind") == ProfileBlock.KIND_MEDIA) {
                    val migrated = b.optJSONObject("media")?.let(::migrateMediaObj)
                    if (migrated != null) b.put("media", migrated) else b.remove("media")
                }
            }
        }
        return if (changed) root.toString() else raw
    }

    private fun downscaleB64(sourceB64: String, maxSide: Int): String = try {
        if (sourceB64.isBlank()) "" else {
            val bytes = Base64.decode(sourceB64, Base64.NO_WRAP)
            val src = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return ""
            val longEdge = maxOf(src.width, src.height)
            val bmp = if (longEdge > maxSide) {
                val scale = maxSide.toFloat() / longEdge
                Bitmap.createScaledBitmap(src, (src.width * scale).toInt().coerceAtLeast(1), (src.height * scale).toInt().coerceAtLeast(1), true)
            } else {
                src
            }
            val baos = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 62, baos)
            Base64.encodeToString(baos.toByteArray(), Base64.NO_WRAP)
        }
    } catch (_: Throwable) {
        ""
    }
}
