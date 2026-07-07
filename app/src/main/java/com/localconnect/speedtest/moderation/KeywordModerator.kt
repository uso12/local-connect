package com.localconnect.speedtest.moderation

/**
 * M4 步骤 0：规则词表基线审查器。
 * 作用是让 ChatActivity 审查管线的三种 Verdict（OK / SUSPICIOUS / BLOCK）
 * 从第一天起就有真实的 UI 表现；M4 步骤 1 将替换为端侧文本分类模型，
 * 上层调用方式不变。
 *
 * 词表仅为演示样例，产品化时应外置为可更新的数据文件。
 */
object KeywordModerator : ContentModerator {

    private val blockWords = listOf(
        "去死", "傻逼", "贱人", "废物",
    )

    private val suspiciousWords = listOf(
        "转账", "借点钱", "裸聊", "加个微信付", "刷单",
    )

    override suspend fun analyzeText(text: String): ContentModerator.Verdict {
        val t = text.lowercase()
        if (blockWords.any { t.contains(it) }) return ContentModerator.Verdict.BLOCK
        if (suspiciousWords.any { t.contains(it) }) return ContentModerator.Verdict.SUSPICIOUS
        return ContentModerator.Verdict.OK
    }

    override suspend fun analyzeImage(bytes: ByteArray): ContentModerator.Verdict =
        ContentModerator.Verdict.OK // M4 步骤 2：NSFW 抽帧检测

    override suspend fun analyzeAudio(bytes: ByteArray): ContentModerator.Verdict =
        ContentModerator.Verdict.OK // M4 步骤 3：端侧 ASR + 文本审查
}
