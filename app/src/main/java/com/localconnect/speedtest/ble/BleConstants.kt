package com.localconnect.speedtest.ble

import java.util.UUID

object BleConstants {
    /** 广播过滤与 GATT 服务共用的自定义 128-bit UUID */
    val SERVICE_UUID: UUID = UUID.fromString("c0de0001-1c0a-4b5e-9d2a-3c4d5e6f7a8b")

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

    /** ScanResponse ServiceData 里昵称的最大字节数（31B 预算内的安全值） */
    const val MAX_NAME_BYTES = 18

    /** GATT 单次响应留出协议余量，避免撞上 ATT 512B 上限 */
    const val PROFILE_CHUNK_BYTES = 480
}
