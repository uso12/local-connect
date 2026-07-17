package com.localconnect.speedtest.ble

import android.content.Context
import java.security.SecureRandom

/**
 * Stable device identity + advertisement payload codec.
 *
 * Identity used to be "the advertised nickname" matched with contains() — identical names
 * deadlocked arbitration, Ann/Anna could cross-match, and CJK names truncated by the 18-byte
 * advertising budget stopped matching at all. Now every install carries a persistent random
 * 4-byte peerId; scanning, dedupe, crossed-tap arbitration and credential issuance all compare
 * IDs exactly, and the name is display-only.
 *
 * Compact advertisement identity layout (scan response manufacturer data):
 *   [0x02 version][1B role][4B peerId][UTF-8 display name, truncated to whole code points]
 * Version 1 service-data payloads remain readable during a rolling upgrade.
 */
object PeerIdentity {

    const val ADV_VERSION: Byte = 0x02
    private const val ADV_VERSION_V1: Byte = 0x01
    private const val ID_BYTES = 4
    private const val NAME_BUDGET = 13
    private const val PREFS = "peer-identity"
    private const val KEY_ID = "id"

    enum class Role(val wireValue: Byte) {
        UNKNOWN(0x00),
        PRESENCE(0x01),
        HOST(0x02),
        ;

        companion object {
            fun fromWire(value: Byte): Role = entries.firstOrNull { it.wireValue == value } ?: UNKNOWN
        }
    }

    data class AdvInfo(val peerId: String, val name: String, val role: Role = Role.UNKNOWN)

    /** Persistent 8-hex-char peer id for this install. */
    fun id(context: Context): String {
        val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.getString(KEY_ID, null)?.let { return it }
        val bytes = ByteArray(ID_BYTES).also { SecureRandom().nextBytes(it) }
        val hex = bytes.joinToString("") { "%02x".format(it) }
        prefs.edit().putString(KEY_ID, hex).apply()
        return hex
    }

    /** Fresh random nonce (16 hex chars) binding one connection request to one credential grant. */
    fun newNonce(): String {
        val bytes = ByteArray(8).also { SecureRandom().nextBytes(it) }
        return bytes.joinToString("") { "%02x".format(it) }
    }

    fun pack(context: Context, displayName: String, role: Role): ByteArray =
        pack(id(context), displayName, role)

    fun packRouting(context: Context, role: Role): ByteArray = packRouting(id(context), role)

    /** Five-byte primary-packet routing hint; format is selected by ROUTING_MANUFACTURER_ID. */
    internal fun packRouting(peerId: String, role: Role): ByteArray {
        val idBytes = hexToBytes(peerId)
        require(idBytes.size == ID_BYTES) { "peerId must be 4 bytes" }
        return byteArrayOf(role.wireValue) + idBytes
    }

    internal fun pack(peerId: String, displayName: String, role: Role): ByteArray {
        val idBytes = hexToBytes(peerId)
        require(idBytes.size == ID_BYTES) { "peerId must be 4 bytes" }
        var name = displayName
        while (name.isNotEmpty() && name.toByteArray(Charsets.UTF_8).size > NAME_BUDGET) {
            name = name.dropLast(1)
        }
        return byteArrayOf(ADV_VERSION, role.wireValue) + idBytes + name.toByteArray(Charsets.UTF_8)
    }

    fun unpack(payload: ByteArray?): AdvInfo {
        if (payload == null) return AdvInfo("", "", Role.UNKNOWN)
        if (payload.size >= 2 + ID_BYTES && payload[0] == ADV_VERSION) {
            val idHex = payload.copyOfRange(2, 2 + ID_BYTES).joinToString("") { "%02x".format(it) }
            val name = String(payload, 2 + ID_BYTES, payload.size - 2 - ID_BYTES, Charsets.UTF_8)
            return AdvInfo(idHex, name, Role.fromWire(payload[1]))
        }
        if (payload.size >= 1 + ID_BYTES && payload[0] == ADV_VERSION_V1) {
            val idHex = payload.copyOfRange(1, 1 + ID_BYTES).joinToString("") { "%02x".format(it) }
            val name = String(payload, 1 + ID_BYTES, payload.size - 1 - ID_BYTES, Charsets.UTF_8)
            return AdvInfo(idHex, name, Role.UNKNOWN)
        }
        return AdvInfo("", String(payload, Charsets.UTF_8), Role.UNKNOWN)
    }

    fun unpackRouting(payload: ByteArray?): AdvInfo {
        if (payload == null || payload.size != 1 + ID_BYTES) return AdvInfo("", "", Role.UNKNOWN)
        val idHex = payload.copyOfRange(1, 1 + ID_BYTES).joinToString("") { "%02x".format(it) }
        return AdvInfo(idHex, "", Role.fromWire(payload[0]))
    }

    fun hexToBytes(hex: String): ByteArray =
        ByteArray(hex.length / 2) { ((hex[it * 2].digitToInt(16) shl 4) or hex[it * 2 + 1].digitToInt(16)).toByte() }
}
