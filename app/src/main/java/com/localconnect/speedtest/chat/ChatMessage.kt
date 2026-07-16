package com.localconnect.speedtest.chat

import java.io.File

/** 聊天界面的一条消息。 */
data class ChatMessage(
    val direction: Int,       // DIR_IN / DIR_OUT / DIR_SYSTEM
    val type: Byte,           // ChatProtocol.TYPE_*（系统消息忽略）
    val text: String,         // 文本内容或媒体消息的展示文案
    val file: File? = null,   // 语音/视频/图片的本地文件
    val durationMs: Int = 0,
    val time: String,
    /** Normalized real recorder amplitudes; null only for legacy peers without the metadata. */
    val waveform: FloatArray? = null,
    /** 图片被审查判定为敏感 → 打码显示，点击可查看 */
    var blurred: Boolean = false,
) {
    companion object {
        const val DIR_IN = 0
        const val DIR_OUT = 1
        const val DIR_SYSTEM = 2
    }
}
