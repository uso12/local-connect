package com.localconnect.speedtest.ble

import java.util.UUID

object BleConstants {
    /** 广播过滤与 GATT 服务共用的自定义 128-bit UUID */
    val SERVICE_UUID: UUID = UUID.fromString("c0de0001-1c0a-4b5e-9d2a-3c4d5e6f7a8b")

    /**
     * App-internal discriminator for the compact identity bytes in scan response manufacturer
     * data. Keeping the 128-bit service UUID out of scan response saves 16 bytes and prevents
     * legacy advertisers from rejecting otherwise valid emoji/CJK display names as too large.
     */
    const val IDENTITY_MANUFACTURER_ID = 0xFFFF

    /**
     * Minimal [role + peerId] carried in the primary advertisement. OEM scanners sometimes report
     * the primary packet without its scan response; this routing payload still lets a direct flow
     * distinguish Presence from Host and select the exact peer without waiting for a re-broadcast.
     */
    const val ROUTING_MANUFACTURER_ID = 0xFFFE

    /** 只读特征：返回入群凭据 JSON {ssid, pass, ip, name} */
    val CRED_CHAR_UUID: UUID = UUID.fromString("c0de0002-1c0a-4b5e-9d2a-3c4d5e6f7a8b")

    /** 只读特征：返回对方资料预览 JSON（含 128px 缩略图），供加入前查看 */
    val PROFILE_CHAR_UUID: UUID = UUID.fromString("c0de0003-1c0a-4b5e-9d2a-3c4d5e6f7a8b")

    /** 可写特征：客户端设置下一次资料分片读取的 byte offset */
    val PROFILE_CHUNK_OFFSET_CHAR_UUID: UUID = UUID.fromString("c0de0007-1c0a-4b5e-9d2a-3c4d5e6f7a8b")

    /** 只读特征：按 offset 返回资料预览 JSON 的 <=480B 分片，可携带头像缩略图 */
    val PROFILE_CHUNK_CHAR_UUID: UUID = UUID.fromString("c0de0008-1c0a-4b5e-9d2a-3c4d5e6f7a8b")

    /** 只读特征：主机本次 BLE 会话的 ECDH 公钥 */
    val HOST_KEY_CHAR_UUID: UUID = UUID.fromString("c0de0004-1c0a-4b5e-9d2a-3c4d5e6f7a8b")

    /** 可写特征：客户端本次 BLE 会话的 ECDH 公钥 */
    val CLIENT_KEY_CHAR_UUID: UUID = UUID.fromString("c0de0005-1c0a-4b5e-9d2a-3c4d5e6f7a8b")

    /** 只读特征：用 ECDH 派生密钥 AES-GCM 加密后的 Wi-Fi Direct 入群凭证 */
    val SECURE_CRED_CHAR_UUID: UUID = UUID.fromString("c0de0006-1c0a-4b5e-9d2a-3c4d5e6f7a8b")

    /**
     * 可写特征：客户端写入即"请你当主机"。presence 广播（无 Wi-Fi 群）收到后按需建群并发凭据，
     * 从而实现"双方都只 presence 广播、连接时才临时协商谁当主机"。
     */
    val HOST_REQUEST_CHAR_UUID: UUID = UUID.fromString("c0de0009-1c0a-4b5e-9d2a-3c4d5e6f7a8b")

    /** Compact manufacturer-data identity payload里的昵称最大字节数。 */
    const val MAX_NAME_BYTES = 18

    /** CLIENT_KEY 写入的 v2 版式：[版本][8B 请求 nonce][X.509 公钥]，把凭据发放绑定到已同意的请求 */
    const val CLIENT_KEY_VERSION: Byte = 0x02

    /** GATT 单次响应留出协议余量，避免撞上 ATT 512B 上限 */
    const val PROFILE_CHUNK_BYTES = 480
}
