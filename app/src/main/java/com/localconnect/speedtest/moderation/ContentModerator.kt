package com.localconnect.speedtest.moderation

import java.io.File

/**
 * 预留接口：未来接入端侧 AI 内容审查（防骚扰）。
 *
 * 规划中的实现路径：
 *  - 文本：MediaPipe LLM Inference / TensorFlow Lite 文本分类模型
 *  - 图片/视频抽帧：TFLite 图像分类（NSFW/暴力检测）
 *  - 音频：先经端侧 ASR 转文本再走文本审查
 *
 * 当前 V4 使用 [KeywordModerator] 规则基线；[NoopModerator] 仅保留给测试/实验分支。
 * 上层收发管线从一开始就按"消息必须先过审查器"的结构编写，后续替换实现即可。
 */
interface ContentModerator {

    enum class Verdict { OK, SUSPICIOUS, BLOCK }

    suspend fun analyzeText(text: String): Verdict

    /** Implementations must sample/decode from the file without copying the whole file to heap. */
    suspend fun analyzeImage(file: File): Verdict

    /** For already-sampled video frames; callers must not pass an original media file here. */
    suspend fun analyzeImageSample(bytes: ByteArray): Verdict

    /** Implementations inspect a bounded header/stream and must not call File.readBytes(). */
    suspend fun analyzeAudio(file: File): Verdict
}

object NoopModerator : ContentModerator {
    override suspend fun analyzeText(text: String) = ContentModerator.Verdict.OK
    override suspend fun analyzeImage(file: File) = ContentModerator.Verdict.OK
    override suspend fun analyzeImageSample(bytes: ByteArray) = ContentModerator.Verdict.OK
    override suspend fun analyzeAudio(file: File) = ContentModerator.Verdict.OK
}
