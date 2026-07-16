package com.localconnect.speedtest.chat

/**
 * 聊天协议（TCP，与测速端口并存）。
 * 帧格式：[1B 类型][4B 负载长度][负载]
 *  - HELLO:   UTF-8 JSON 能力协商
 *  - PROFILE: UTF-8 JSON 资料 shell（描述符 + 缩略图，无大媒体）
 *  - TEXT:    UTF-8 文本
 *  - VOICE/VIDEO/IMAGE: legacy whole-file frames, receive-only compatibility path
 *  - FILE_CHUNK: 4B headerLen + UTF-8 JSON header + file bytes（purpose=chat|profile）
 *  - FILE_CONTROL: UTF-8 JSON request/ack for resumable file transfer
 *  - 类型 8（原 PROFILE_CHUNK）已退役，勿复用该字节值
 */
object ChatProtocol {
    const val PROTOCOL_VERSION = 4

    const val PORT = 45680
    const val CALL_MEDIA_PORT = 45682
    const val VIDEO_MEDIA_PORT = 45683

    const val TYPE_PROFILE: Byte = 1
    const val TYPE_TEXT: Byte = 2
    const val TYPE_VOICE: Byte = 3
    const val TYPE_VIDEO: Byte = 4
    const val TYPE_IMAGE: Byte = 5
    const val TYPE_CALL_SIGNAL: Byte = 6
    const val TYPE_HELLO: Byte = 7
    // 8 was PROFILE_CHUNK (retired) — do not reuse.
    const val TYPE_FILE_CHUNK: Byte = 9
    const val TYPE_FILE_CONTROL: Byte = 10

    const val CALL_INVITE_AUDIO = "CALL_INVITE_AUDIO"
    const val CALL_INVITE_VIDEO = "CALL_INVITE_VIDEO"
    const val CALL_ACCEPT_AUDIO = "CALL_ACCEPT_AUDIO"
    const val CALL_ACCEPT_VIDEO = "CALL_ACCEPT_VIDEO"
    const val CALL_REJECT = "CALL_REJECT"
    const val CALL_BYE = "CALL_BYE"
    const val CALL_BYE_AUDIO = "CALL_BYE_AUDIO"
    const val CALL_BYE_VIDEO = "CALL_BYE_VIDEO"

    // 收发两端均为 64KB 分块流式读写，不占整块内存；
    // 国产相机常忽略低画质/时长参数，录出大文件，上限给足
    const val MAX_PAYLOAD = 256 * 1024 * 1024
    const val CHUNK = 64 * 1024
    const val CONNECT_RETRY = 15
}
