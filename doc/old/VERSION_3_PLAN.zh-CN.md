[English summary](VERSION_3_PLAN.md) | **简体中文原文**

# LocalConnect Version 3 Direct-Only Plan

> **文档状态：COMPLETED AS HISTORY / 历史归档。**
> **版本阶段：V3；自 2026-07-07 进入 V4 后不再作为当前实现计划。**
> **已完成：** Wi‑Fi Direct、legacy WPA2 加入、测速和基础诊断为 V4 提供了传输基线。
> **未完成：** V3 中未收敛的 OEM 兼容与 Wi‑Fi 恢复问题已转入 V4 当前 backlog。
> **已舍弃：** 手工固定主机/客户端作为普通用户主流程、固定凭据和预先建群；诊断功能仅保留为开发工具。
> **当前依据：** [../CURRENT_STATE_AND_AUDIT.md](../CURRENT_STATE_AND_AUDIT.zh-CN.md)。

## Corrected target

Version 3 is for Android-to-Android validation with no intermediary network device:

- No office/home router.
- No shared infrastructure Wi-Fi requirement.
- No manual personal-hotspot setup page.
- No assumption that both phones are already on the same LAN.

The direct validation path is **Android native Wi-Fi Direct**. It creates a peer-to-peer group between the two phones and then reuses the Version 1 TCP speed-test logic inside that group.

Google Nearby Connections is kept only as an optional GMS-based direct transport candidate. It should not be interpreted as "both phones must join the same Wi-Fi." Nearby can create offline nearby connections, but it depends on Google Play services and may choose slower underlying paths, so it is not the mainland-primary validation path.

## Branch and rollback

Version 3 starts from the Version 1 baseline, not from the Version 2 UI:

```powershell
git switch version-3
```

Rollback points:

```powershell
git switch master          # Version 1 baseline
git switch version-2       # Version 2 Nearby panel experiment
git switch version-3       # Version 3 V1 UI + dual transports
```

## UI decision

Version 3 does not add a new panel. It keeps the Version 1 host/client interaction model:

- Host screen starts a host transport and shows address/status, live speed, and logs.
- Client screen keeps discovery, RSSI, ping, download, upload, full test, chart, capability assessment, records, and CSV export.
- A small transport selector is added to the existing host/client connection area.

## Transport stack

Version 3 has two bottom protocols:

1. Android native Wi-Fi Direct
   - Primary Android-to-Android no-intermediary validation path.
   - Uses Android framework `WifiP2pManager`.
   - Does not depend on Google Play services.
   - Does not require both phones to join the same Wi-Fi router.
   - Creates a P2P group, then reuses the existing Version 1 TCP speed-test server/client.
   - This is the main candidate for mainland-compatible high-throughput testing.

2. Google Nearby Connections
   - Uses Google Play services `play-services-nearby`.
   - Uses `P2P_STAR`.
   - Suitable for devices with working GMS.
   - Not safe as the mainland China primary path.
   - Does not require a shared router/LAN, but the path is mediated by Google Play services.
   - Runs ping/download/upload over Nearby byte payloads, so throughput is expected to be lower than hotspot or Wi-Fi Direct TCP.

## Wi-Fi Direct friction reality

Wi-Fi Direct can avoid manual hotspot settings and can discover/connect inside the app, but it is not guaranteed to be fully frictionless.

Expected behavior:

- The app can call `discoverPeers()` and `connect()` directly.
- Android may still show a system Wi-Fi Direct invitation or confirmation dialog.
- Some devices remember prior peers/groups and become smoother after the first connection.
- OEM behavior varies a lot.
- `WifiP2pManager` failure reason `2` means `BUSY`. Version 3 now clears stale peer discovery, pending connect, and old groups, then retries once before asking the tester to wait/toggle Wi-Fi.

So Wi-Fi Direct is lower friction than manual hotspot, but it is not a guaranteed silent one-tap private connection on every Android device.

For the current Android-to-Android validation, this is acceptable: we are measuring whether the devices can connect directly without a router or manual hotspot setup. We separately record whether Android/OEM shows a connection confirmation.

## Why Nearby can be slower

Nearby Connections is a high-level Google Play services abstraction. It may choose Bluetooth, BLE, Wi-Fi, or other paths depending on device state and negotiation. Even when it uses Wi-Fi-class links, byte payload APIs add overhead and are not the same as raw TCP over a hotspot or Wi-Fi Direct group. For video, Nearby should be treated as discovery/signaling or a convenience path, not the assumed highest-throughput media path.

## Next validation

- Put both phones away from any shared Wi-Fi requirement.
- On host phone, choose Wi-Fi Direct and start host mode.
- On client phone, choose Wi-Fi Direct and tap discover.
- Record whether a system Wi-Fi Direct confirmation appears.
- Run latency, download, upload, and full test with the existing V1 controls.
- Compare V3 Wi-Fi Direct TCP against V1 manual hotspot TCP only as a throughput reference, not as a required network setup.
- Compare Google Nearby payload throughput later as an optional GMS direct path.
- Record whether each device pair shows a Wi-Fi Direct confirmation dialog.
- If Wi-Fi Direct throughput is good, use it as the mainland media transport candidate.
- If Wi-Fi Direct connection friction is unacceptable on target devices, consider BLE discovery plus LocalOnlyHotspot/WifiNetworkSpecifier as another native fallback.

## Cross-platform note

Android-to-iPhone direct networking cannot rely on Android Wi-Fi Direct because iOS does not expose a compatible public Wi-Fi Direct API for arbitrary third-party apps. Future cross-platform work likely needs a layered approach:

- BLE for discovery and identity handshake.
- Platform-native direct links where available.
- WebRTC/RTP once an IP path exists.
- A fallback path such as one device creating an app-managed local network if true peer-to-peer is not available.

That is future work. Version 3 validation is intentionally Android-to-Android direct first.
