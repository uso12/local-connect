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

    const val CHUNK = 64 * 1024
    const val CONNECT_RETRY = 15

    // Frame limits are deliberately type-specific. Control and JSON frames must never inherit
    // the legacy whole-video allowance: a corrupt length is checked before any ByteArray is made.
    const val MAX_HELLO_PAYLOAD = 16 * 1024
    const val MAX_PROFILE_PAYLOAD = 4 * 1024 * 1024
    const val MAX_TEXT_PAYLOAD = 16 * 1024
    const val MAX_CALL_SIGNAL_PAYLOAD = 1024
    const val MAX_FILE_CONTROL_PAYLOAD = 16 * 1024
    const val MAX_FILE_HEADER_PAYLOAD = 8 * 1024
    const val MAX_FILE_CHUNK_PAYLOAD = 4 + MAX_FILE_HEADER_PAYLOAD + CHUNK
    const val MAX_LEGACY_VOICE_PAYLOAD = 32 * 1024 * 1024
    const val MAX_LEGACY_IMAGE_PAYLOAD = 32 * 1024 * 1024
    const val MAX_LEGACY_VIDEO_PAYLOAD = 256 * 1024 * 1024
    const val MAX_UNKNOWN_PAYLOAD = 64 * 1024
    const val MAX_FILE_BYTES = 256L * 1024 * 1024

    fun maxPayloadFor(type: Byte): Int = when (type) {
        TYPE_HELLO -> MAX_HELLO_PAYLOAD
        TYPE_PROFILE -> MAX_PROFILE_PAYLOAD
        TYPE_TEXT -> MAX_TEXT_PAYLOAD
        TYPE_CALL_SIGNAL -> MAX_CALL_SIGNAL_PAYLOAD
        TYPE_FILE_CONTROL -> MAX_FILE_CONTROL_PAYLOAD
        TYPE_FILE_CHUNK -> MAX_FILE_CHUNK_PAYLOAD
        TYPE_VOICE -> MAX_LEGACY_VOICE_PAYLOAD
        TYPE_IMAGE -> MAX_LEGACY_IMAGE_PAYLOAD
        TYPE_VIDEO -> MAX_LEGACY_VIDEO_PAYLOAD
        else -> MAX_UNKNOWN_PAYLOAD
    }

    fun minPayloadFor(type: Byte): Int = when (type) {
        TYPE_VOICE -> 4 // durationMs prefix
        TYPE_FILE_CHUNK -> 5 // header length + at least one header byte
        TYPE_HELLO, TYPE_PROFILE, TYPE_FILE_CONTROL -> 2 // smallest JSON object: {}
        else -> 0
    }

    fun isPayloadLengthValid(type: Byte, length: Int): Boolean =
        length >= minPayloadFor(type) && length <= maxPayloadFor(type)

    fun requireValidPayloadLength(type: Byte, length: Int) {
        require(isPayloadLengthValid(type, length)) {
            "invalid frame length $length for type ${type.toInt()} " +
                "(${minPayloadFor(type)}..${maxPayloadFor(type)})"
        }
    }

    fun isFileChunkLayoutValid(payloadLength: Int, headerLength: Int): Boolean {
        if (!isPayloadLengthValid(TYPE_FILE_CHUNK, payloadLength)) return false
        if (headerLength !in 1..MAX_FILE_HEADER_PAYLOAD) return false
        val chunkLength = payloadLength - 4 - headerLength
        return chunkLength in 1..CHUNK
    }

    fun isKnownCallSignal(signal: String): Boolean = signal in KNOWN_CALL_SIGNALS

    private val KNOWN_CALL_SIGNALS = setOf(
        CALL_INVITE_AUDIO,
        CALL_INVITE_VIDEO,
        CALL_ACCEPT_AUDIO,
        CALL_ACCEPT_VIDEO,
        CALL_REJECT,
        CALL_BYE,
        CALL_BYE_AUDIO,
        CALL_BYE_VIDEO,
    )
}
