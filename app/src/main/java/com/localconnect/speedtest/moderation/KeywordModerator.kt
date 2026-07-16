package com.localconnect.speedtest.moderation

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import java.io.File
import java.text.Normalizer

/**
 * M4 baseline moderator.
 *
 * This is intentionally model-shaped but dependency-free: text rules, a strict-mode
 * contact/sexual-safety heuristic, and a lightweight image exposure heuristic. A real
 * TFLite/MediaPipe classifier can replace this object without changing ChatActivity.
 */
object KeywordModerator : ContentModerator {

    @Volatile
    var strictMode: Boolean = true

    private const val MIN_AUDIO_BYTES = 1024

    private val blockWords = listOf(
        "去死", "傻逼", "贱人", "废物",
        "强奸", "迷奸", "未成年裸", "偷拍视频",
    )

    private val suspiciousWords = listOf(
        "转账", "借点钱", "裸聊", "加个微信付", "刷单",
        "开房", "约炮", "发裸照", "私密照", "露点", "包养",
        "奶子", "乳房", "奶头", "胸部", "大胸", "摸胸",
    )

    override suspend fun analyzeText(text: String): ContentModerator.Verdict {
        val t = normalizeText(text)
        if (blockWords.any { t.contains(it) }) return ContentModerator.Verdict.BLOCK
        if (suspiciousWords.any { t.contains(it) }) return ContentModerator.Verdict.SUSPICIOUS
        if (strictMode && Regex("(vx|v信|微信|qq|电报|telegram|tg)\\w{4,}").containsMatchIn(t)) {
            return ContentModerator.Verdict.SUSPICIOUS
        }
        return ContentModerator.Verdict.OK
    }

    override suspend fun analyzeImage(file: File): ContentModerator.Verdict {
        if (!file.isFile || file.length() <= 0L) return ContentModerator.Verdict.BLOCK
        val bitmap = decodeSampledFile(file) ?: return ContentModerator.Verdict.OK
        return try {
            verdictForBitmap(bitmap)
        } finally {
            bitmap.recycle()
        }
    }

    override suspend fun analyzeImageSample(bytes: ByteArray): ContentModerator.Verdict {
        if (bytes.isEmpty() || bytes.size > MAX_IMAGE_SAMPLE_BYTES) return ContentModerator.Verdict.BLOCK
        val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return ContentModerator.Verdict.OK
        return try {
            verdictForBitmap(bitmap)
        } finally {
            bitmap.recycle()
        }
    }

    override suspend fun analyzeAudio(file: File): ContentModerator.Verdict {
        if (!file.isFile || file.length() < MIN_AUDIO_BYTES) return ContentModerator.Verdict.BLOCK
        val header = ByteArray(AUDIO_HEADER_BYTES)
        val read = file.inputStream().buffered().use { input ->
            var offset = 0
            while (offset < header.size) {
                val count = input.read(header, offset, header.size - offset)
                if (count < 0) break
                offset += count
            }
            offset
        }
        val looksLikeM4a = String(header, 0, read, Charsets.ISO_8859_1).contains("ftyp")
        if (!looksLikeM4a) return ContentModerator.Verdict.SUSPICIOUS
        // Until ASR is wired in, strict mode treats voice content as untrusted instead of pretending it passed.
        return if (strictMode) ContentModerator.Verdict.SUSPICIOUS else ContentModerator.Verdict.OK
    }

    private fun decodeSampledFile(file: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / sample > MAX_DECODE_SIDE || bounds.outHeight / sample > MAX_DECODE_SIDE) {
            sample *= 2
        }
        return BitmapFactory.decodeFile(
            file.absolutePath,
            BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            },
        )
    }

    private fun verdictForBitmap(bitmap: Bitmap): ContentModerator.Verdict {
        val score = skinExposureScore(bitmap)
        return if (score > if (strictMode) 0.42 else 0.58) {
            ContentModerator.Verdict.SUSPICIOUS
        } else {
            ContentModerator.Verdict.OK
        }
    }

    private fun normalizeText(text: String): String {
        val normalized = Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase()
        return buildString(normalized.length) {
            for (ch in normalized) {
                if (!ch.isWhitespace() && !ch.isInvisibleFormatChar() &&
                    ch !in "·,，.。:：;；!！?？_-/\\|()（）[]【】{}<>《》\"'“”‘’"
                ) {
                    append(ch)
                }
            }
        }
    }

    /**
     * Zero-width space/joiner/non-joiner, BOM, directional marks, etc. — Unicode category
     * Cf ("format"). None of these are whitespace by Character.isWhitespace()'s definition,
     * so a wordlist term split with e.g. U+200B between characters would otherwise survive
     * normalization untouched and defeat the substring match below.
     */
    private fun Char.isInvisibleFormatChar(): Boolean = Character.getType(this) == Character.FORMAT.toInt()

    private fun skinExposureScore(src: Bitmap): Double {
        val maxSide = maxOf(src.width, src.height)
        val scale = 96f / maxSide.coerceAtLeast(1)
        val bmp = if (scale < 1f) {
            Bitmap.createScaledBitmap(
                src,
                (src.width * scale).toInt().coerceAtLeast(1),
                (src.height * scale).toInt().coerceAtLeast(1),
                true,
            )
        } else {
            src
        }
        return try {
            var skin = 0
            var considered = 0
            for (y in 0 until bmp.height step 2) {
                for (x in 0 until bmp.width step 2) {
                    val c = bmp.getPixel(x, y)
                    val r = Color.red(c)
                    val g = Color.green(c)
                    val b = Color.blue(c)
                    val max = maxOf(r, g, b)
                    val min = minOf(r, g, b)
                    if (max < 45 || max - min < 12) continue
                    considered++
                    if (r > 95 && g > 40 && b > 20 && r > g && r > b && r - min > 15) skin++
                }
            }
            if (considered == 0) 0.0 else skin.toDouble() / considered
        } finally {
            if (bmp !== src) bmp.recycle()
        }
    }

    private const val AUDIO_HEADER_BYTES = 16
    private const val MAX_DECODE_SIDE = 384
    private const val MAX_IMAGE_SAMPLE_BYTES = 2 * 1024 * 1024
}
