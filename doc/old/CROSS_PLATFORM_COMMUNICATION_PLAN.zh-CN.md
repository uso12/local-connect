[English summary](CROSS_PLATFORM_COMMUNICATION_PLAN.md) | **简体中文原文**

# Local Connect Cross-Platform Communication Plan

> **文档状态：PAUSED / 历史归档。**
> **归档与暂停时间：2026-07-15。**
> **已完成：** 提出了平台专属发现 + 共享 IP 协议的分层思路；Android V4 已有部分 HELLO、Profile shell 与 FILE_CHUNK 基础。
> **未完成：** iOS、HarmonyOS、QR 配对、mDNS、跨平台测试向量、WebRTC 和任何非 Android 客户端。
> **已舍弃或暂停：** 在现有硬件条件下继续实施 iOS/HarmonyOS 路线。当前只有两台安卓手机和一台 Mac，没有 iPhone/HarmonyOS 真机，故自 2026-07-15 起不进入当前 backlog。
> **当前依据：** [../CURRENT_STATE_AND_AUDIT.md](../CURRENT_STATE_AND_AUDIT.zh-CN.md)。本文保留作未来拥有相应真机后的研究资料。

This document plans how Local Connect can communicate across Android, iOS, and HarmonyOS while keeping one shared application protocol.

## Goal

Build one Local Connect session protocol that can run over several platform-specific transports:

- Android <-> Android
- iOS <-> iOS
- HarmonyOS <-> HarmonyOS
- Android <-> iOS
- Android <-> HarmonyOS
- iOS <-> HarmonyOS

The key design rule: discovery/pairing can be platform-specific, but once two devices have an IP path, every platform should speak the same Local Connect protocol over TCP/UDP/WebRTC-style media channels.

## Current Android Baseline

Current Android implementation already has:

- BLE preview/profile discovery.
- Wi-Fi Direct group creation and connection.
- WifiNetworkSpecifier fallback for joining a host group as a local Wi-Fi network.
- TCP chat/profile/speed-test channels.
- Realtime voice/video over local media ports.

Current Android gaps before cross-platform work should start:

- `HELLO` capability/version frame now exists on the chat TCP protocol, but the independent signal channel still uses its older line-based format.
- Profile media now uses a manifest + chunk transfer on the chat TCP protocol.
- Chat voice/image/video messages now use a general `FILE_CHUNK` frame with SHA-256 verification.
- `FILE_CONTROL` request/ack now supports in-session retry/resume across TCP reconnects; resume after app process death is not implemented.
- Profile media is file-based: the chat path sends a bounded profile shell (descriptors + thumbnails) then streams media via `FILE_CHUNK`; the signal channel sends the same bounded shell (sharp avatar, no raw media); BLE preview sends a size-capped preview JSON.
- UDP discovery still uses an ad hoc `LC_HOST|name|speed|signal|chat|audio|video` string.
- Realtime media currently uses private TCP length-prefixed PCM/JPEG frames, not WebRTC/RTP/H.264.

Android references:

- Wi-Fi Direct supports nearby peer connections without a router and uses normal Java sockets after connection: https://developer.android.com/develop/connectivity/wifi/wifi-direct
- Android 10+ WifiNetworkSpecifier is for peer/local network requests; requests must be released with `unregisterNetworkCallback` when done: https://developer.android.com/develop/connectivity/wifi/wifi-bootstrap
- Android local-only hotspot is another possible local AP path: https://source.android.com/docs/core/connect/wifi-softap

## Apple Platform Reality

iOS does not expose Android-style Wi-Fi Direct APIs. The native Apple-to-Apple path should use Apple networking:

- MultipeerConnectivity for Apple <-> Apple discovery/session bootstrap.
- Network.framework with Bonjour and `includePeerToPeer` for lower-level Apple peer-to-peer sockets if we need more control.
- NEHotspotConfiguration to join a Wi-Fi network created by a non-Apple host, with user permission.

Apple references:

- MultipeerConnectivity uses infrastructure Wi-Fi, peer-to-peer Wi-Fi, and Bluetooth PAN under the hood: https://developer.apple.com/documentation/multipeerconnectivity
- Apple Network framework can opt into peer-to-peer Wi-Fi with `includePeerToPeer`: https://developer.apple.com/documentation/technotes/tn3151-choosing-the-right-networking-api
- NEHotspotConfiguration describes credentials required to connect to Wi-Fi networks: https://developer.apple.com/documentation/networkextension/nehotspotconfiguration

## HarmonyOS Reality

HarmonyOS/OpenHarmony has its own distributed communication stack:

- DSoftBus / distributed soft bus for Harmony <-> Harmony discovery, authentication, and transport.
- LAN TCP/UDP as the cross-platform fallback once devices are on the same network.
- For Huawei phones running Android-compatible app layers, the Android transport may work only if the device exposes the needed Android Wi-Fi/BLE APIs.

Harmony reference:

- HarmonyOS DSoftBus provides device discovery and transport interfaces for nearby devices over LAN-like links: https://support.huaweicloud.com/intl/en-us/usermanual-iothub/iot_02_2154.html

## Shared Protocol Layer

Define a transport-independent Local Connect protocol:

- `HELLO`: app version, platform, device role, supported transports, feature flags.
- `PROFILE_PREVIEW`: small profile, avatar thumbnail, pairing code.
- `PROFILE_FULL`: full profile blocks, prompt audio, media previews.
- `CHAT`: text, voice note metadata, image/video file metadata.
- `FILE_CHUNK`: chunked transfer with id, offset, total, checksum.
- `CALL_SIGNAL`: invite, accept, reject, bye, capability negotiation.
- `MEDIA_STATS`: bitrate, fps, packet loss, jitter, audio TX/RX peak.

Every platform should serialize these frames the same way. Current JSON framing is fine for M1; a later version can move to CBOR or protobuf once the schema stabilizes.

Implementation note: this section is the target shared protocol. The Android app now has `HELLO` feature fallback, profile-specific chunks, general `FILE_CHUNK` for chat media, and `FILE_CONTROL` retry/resume for reconnects. Before starting iOS/HarmonyOS clients, this should be promoted into a language-neutral protocol spec with test vectors.

## Transport Matrix

| Pair | Discovery | Link setup | Data path | Recommendation |
| --- | --- | --- | --- | --- |
| Android <-> Android | BLE preview + Wi-Fi Direct | Wi-Fi Direct or WifiNetworkSpecifier fallback | TCP/UDP over local IP | Keep current path, harden restore and media |
| iOS <-> iOS | MultipeerConnectivity or Bonjour | Multipeer session or Network.framework peer-to-peer | Multipeer streams or NWConnection | Use Apple-native path |
| Harmony <-> Harmony | DSoftBus | DSoftBus trusted session | DSoftBus stream or LAN TCP | Use Harmony-native path |
| Android <-> iOS | BLE/QR/Nearby metadata | One side creates local AP; other joins with system prompt | TCP/UDP over local IP | Prefer Android host local AP + iOS NEHotspotConfiguration |
| Android <-> Harmony | BLE/QR or LAN broadcast | Wi-Fi Direct if Android APIs exist; otherwise local AP/LAN | TCP/UDP over local IP | Treat Harmony as Android only after API verification |
| iOS <-> Harmony | QR/BLE/LAN broadcast | Harmony local AP or existing shared Wi-Fi | TCP/UDP over local IP | Avoid Apple peer-to-peer assumptions |

## Recommended Architecture

### 1. Session Broker

Create a `SessionBroker` abstraction with the same callbacks on every platform:

- `advertise(profilePreview, capabilities)`
- `scan(onPeerFound)`
- `connect(peer)`
- `openReliableChannel(name)`
- `openDatagramChannel(name)`
- `disconnect()`

Android implementation can wrap BLE + Wi-Fi Direct + Nearby. iOS implementation can wrap MultipeerConnectivity and Network.framework. Harmony implementation can wrap DSoftBus.

### 2. IP Session Mode

For cross-platform pairs, prefer an IP session after pairing:

- Host opens TCP ports for control/profile/chat/file.
- Host opens UDP or WebRTC-like media ports for audio/video.
- Client joins host network or shared LAN.
- Client discovers host via QR/BLE credentials, mDNS/Bonjour, or UDP broadcast.

This avoids trying to make Wi-Fi Direct, MultipeerConnectivity, and DSoftBus interoperate directly. They usually cannot.

### 3. Pairing and Security

Use a short pairing code plus key exchange:

- Discovery advertises only preview profile and pairing code.
- On connect, both devices run X25519 key exchange.
- Pairing code confirms the public keys and prevents accidental nearby joins.
- All protocol frames after handshake use an authenticated encrypted session.

### 4. Media Strategy

M1:

- Keep current local audio/video implementation per platform.
- Send adaptive JPEG/H.264 frames over the Local Connect media channel.
- Expose stats: bitrate, fps, queue, dropped frames, audio TX/RX peak.

M2:

- Move realtime media to WebRTC where platform support is practical.
- Keep Local Connect protocol for signaling.
- Use WebRTC data channels only if they outperform existing TCP/file paths.

## Implementation Phases

### Phase A: Stabilize Android

- Finish Wi-Fi restore on exit.
- Separate control/chat/media ports cleanly.
- Add a capability frame so future platforms can negotiate transport and media support.
- Make profile transfer chunked and resumable.

### Phase B: iOS Prototype

- Build iOS profile editor and local session shell.
- Implement iOS <-> iOS with MultipeerConnectivity.
- Implement iOS joining Android host via NEHotspotConfiguration or manual QR Wi-Fi join.
- Speak the same Local Connect JSON frames over TCP.

### Phase C: Cross-Platform IP Mode

- Add QR payload: SSID, passphrase, host IP, ports, pairing code, session public key.
- Add BLE advertisement for the same payload when allowed.
- Add mDNS/Bonjour service `_localconnect._tcp` on shared LAN.
- Test Android host + iOS client first, because this is the most likely mixed-device pair.

### Phase D: HarmonyOS Prototype

- Verify target device class: OpenHarmony app, Huawei HarmonyOS app, or Android-compatible APK.
- If DSoftBus is available, build Harmony <-> Harmony native transport.
- For cross-platform, prioritize LAN/local AP + Local Connect TCP frames.

## Near-Term Tasks

1. Add `TransportCapabilities` to Android `HELLO`.
2. Write a schema document for Local Connect frames.
3. Add chunked profile/media transfer independent of chat.
4. Prototype mDNS/Bonjour advertisement for shared LAN mode.
5. Prototype Android local AP host mode for iOS/Harmony clients.
6. Prototype iOS client join via NEHotspotConfiguration and connect to Android TCP ports.

## 2026-07-08 Interaction Plan Update (Android ⇄ iOS ⇄ HarmonyOS)

This section reflects the protocol as it exists now (HELLO capability frame, FILE_CHUNK streaming
with resume, file-based profile media, shell-profile JSON, PROFILE_CHUNK retired) and turns the
transport matrix above into a concrete interaction design. Priority order: Android⇄iOS first
(largest mixed-device population), then HarmonyOS.

### Principle: three interaction phases, only phase 1 is platform-specific

1. **发现/配对 (platform-specific)** — how two phones find each other and exchange join credentials.
2. **IP 会话 (shared)** — once both ends have an IP path, everything speaks the Local Connect TCP
   protocol in `LOCAL_CONNECT_PROTOCOL_V4.md` (HELLO → PROFILE shell → FILE_CHUNK media → chat/call
   frames). This layer must never grow new platform-specific behavior.
3. **实时音视频 (shared, needs upgrade)** — currently a private TCP MJPEG/PCM protocol; the
   cross-platform milestone moves this to WebRTC (libwebrtc on Android, native WebRTC on iOS,
   OHOS WebRTC port on HarmonyOS) with our CALL_SIGNAL frames as the SDP/ICE signaling channel.

### Android ⇄ iOS interaction

Roles are NOT symmetric on this pair and the UI must say so upfront:

- **Android is always the network host.** iOS cannot create a Wi-Fi Direct group or a programmatic
  peer AP. Android keeps the existing legacy group (`DIRECT-LC-xxxx` + random WPA2 passphrase) —
  an iPhone joins it like a normal WPA2 AP.
- **Discovery/credentials, two ladders:**
  - *BLE (preferred, automatic)*: iPhone as GATT **central** reads the same characteristics
    `BleHostAdvertiser` already serves (chunked profile preview, ECDH key exchange, AES-GCM
    encrypted credentials). CoreBluetooth supports this without special entitlements. Precondition:
    the GATT protocol (UUIDs in `ble/BleConstants.kt`, 480B chunk reads, curve/KDF in
    `ble/BleCrypto.kt`, 6-digit pairing code derivation) must be written up as a language-neutral
    spec — today it exists only as Kotlin.
  - *QR fallback (manual, always works)*: Android host renders a QR encoding
    `{ssid, pass, hostIp, ports (SessionPorts JSON), pairingCode, hostPubKey}`; iPhone scans, joins
    via `NEHotspotConfiguration` (one system prompt), connects straight to the TCP ports. QR removes
    every BLE/OEM variable and should be built FIRST as the reference path — it also helps
    Android⇄Android when an OEM BLE stack misbehaves.
- **iOS client stack**: `NEHotspotConfiguration` (join) → `Network.framework` `NWConnection` (the
  frame codec is trivial: 1-byte type + 4-byte big-endian length) → `Codable` for the shell profile
  JSON → AVFoundation for capture. Foreground-only is acceptable for v1 (matches current Android
  behavior and avoids App Store background-networking review risk).
- **iOS ⇄ iOS** (later): MultipeerConnectivity for discovery/transport, but keep byte-identical
  Local Connect framing inside MC streams so app logic stays one codebase.

### Android ⇄ HarmonyOS (NEXT) interaction

- Target is HarmonyOS NEXT (纯血鸿蒙, no Android compat layer) — a separate ArkTS app speaking the
  same wire protocol.
- **Harmony as client of an Android host** (first milestone): BLE central via `@ohos.bluetooth.ble`
  (supports GATT reads) → join the Android AP via `@ohos.wifiManager` candidate-network/connect APIs
  (**highest-risk API — verify on a real device early**; if blocked, the QR + manual Wi-Fi join in
  system settings still works) → TCP via `@ohos.net.socket`.
- **Harmony ⇄ Harmony** (later): DSoftBus discovery/transport with Local Connect framing inside.
- **iOS ⇄ HarmonyOS**: no direct P2P assumptions — QR + one side's AP + shared TCP protocol only.

### Build order

1. **Protocol spec extraction** — BLE GATT pairing protocol + `UserProfile` JSON schema into
   `LOCAL_CONNECT_PROTOCOL_V4.md` with test vectors (blocks any non-Kotlin client today).
2. **QR pairing on Android** (host renders; client scans) — reference pairing path for every pair.
3. **AP-mode verification** — confirm iPhone/Harmony devices can join the Wi-Fi Direct legacy group
   SSID in practice; fallback = LocalOnlyHotspot (Android 8+, credentials readable programmatically).
4. **iOS MVP client**: QR → join → HELLO/PROFILE/FILE_CHUNK/text chat; then BLE; then calls.
5. **WebRTC migration for realtime A/V** — shared milestone across all three platforms; replaces the
   private MJPEG/PCM pipes; CALL_SIGNAL carries SDP/ICE.
6. **HarmonyOS MVP client** mirroring the iOS one (ArkTS).

### Capability negotiation rules (already implemented — keep them honest)

`HELLO.features` gates everything (`file_chunk`, `file_resume`, …); a peer lacking `file_chunk`
gets shell profiles with thumbnails only. New platforms MUST send `platform` accurately
("ios"/"harmony"); `protocol` bumps on breaking changes; unknown frame types are skipped, not
fatal (implemented) — this is what makes gradual cross-platform rollout safe.

## Open Questions

- ~~Should Android cross-platform hosting use Wi-Fi Direct legacy group credentials, LocalOnlyHotspot, or ordinary hotspot/manual Wi-Fi?~~ → Decision: try the existing Wi-Fi Direct legacy group first (zero new code); verify iPhone can join it; fall back to LocalOnlyHotspot if OEMs hide P2P SSIDs (build order step 3).
- ~~Do we need App Store-safe background behavior?~~ → Foreground-only for v1 on all platforms.
- ~~Will Harmony target be OpenHarmony native or Android-compatible?~~ → HarmonyOS NEXT native (ArkTS), per 2026-07-08 plan.
- ~~Is realtime video required cross-platform in v1?~~ → No; cross-platform v1 ships profile/chat/file, realtime A/V lands with the WebRTC milestone.
