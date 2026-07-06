# LocalConnect Version 3 Plan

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

1. Google Nearby Connections
   - Uses Google Play services `play-services-nearby`.
   - Uses `P2P_STAR`.
   - Suitable for devices with working GMS.
   - Not safe as the mainland China primary path.
   - Runs ping/download/upload over Nearby byte payloads, so throughput is expected to be lower than hotspot or Wi-Fi Direct TCP.

2. Android native Wi-Fi Direct
   - Uses Android framework `WifiP2pManager`.
   - Does not depend on Google Play services.
   - Creates a P2P group, then reuses the existing Version 1 TCP speed-test server/client.
   - This is the main candidate for mainland-compatible high-throughput testing.

## Wi-Fi Direct friction reality

Wi-Fi Direct can avoid manual hotspot settings and can discover/connect inside the app, but it is not guaranteed to be fully frictionless.

Expected behavior:

- The app can call `discoverPeers()` and `connect()` directly.
- Android may still show a system Wi-Fi Direct invitation or confirmation dialog.
- Some devices remember prior peers/groups and become smoother after the first connection.
- OEM behavior varies a lot.

So Wi-Fi Direct is lower friction than manual hotspot, but it is not a guaranteed silent one-tap private connection on every Android device.

## Why Nearby can be slower

Nearby Connections is a high-level Google Play services abstraction. It may choose Bluetooth, BLE, Wi-Fi, or other paths depending on device state and negotiation. Even when it uses Wi-Fi-class links, byte payload APIs add overhead and are not the same as raw TCP over a hotspot or Wi-Fi Direct group. For video, Nearby should be treated as discovery/signaling or a convenience path, not the assumed highest-throughput media path.

## Next validation

- Compare V1 manual hotspot TCP versus V3 Wi-Fi Direct TCP on the same phone pair.
- Compare V3 Google Nearby payload throughput on the same pair.
- Record whether each device pair shows a Wi-Fi Direct confirmation dialog.
- If Wi-Fi Direct throughput is good, use it as the mainland media transport candidate.
- If Wi-Fi Direct connection friction is unacceptable on target devices, consider BLE discovery plus LocalOnlyHotspot/WifiNetworkSpecifier as another native fallback.
