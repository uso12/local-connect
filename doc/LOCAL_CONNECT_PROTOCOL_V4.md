**English** | [简体中文](LOCAL_CONNECT_PROTOCOL_V4.zh-CN.md)

# Local Connect Protocol V4

> **Status:** current Android protocol reference. Last verified against the Phase 2 line.
>
> Implemented validation does not make the protocol production-secure. Session authentication, complete encryption/key lifecycle, replay protection, and cross-platform vectors remain open.

## Transport

Discovery begins with BLE preview and Wi-Fi Direct credentials, with UDP port `45678` retained for diagnostics/compatibility. Once an IP path exists, chat uses TCP on the negotiated port; legacy fallback is `45680`.

## Chat frame

```text
[1-byte type][4-byte big-endian payload length][payload]
```

| Type | Name | Payload | Maximum |
| --- | --- | --- | --- |
| 1 | `PROFILE` | UTF-8 JSON profile shell | 4 MiB |
| 2 | `TEXT` | UTF-8 text | 16 KiB |
| 3 | `VOICE` | legacy duration + m4a | 32 MiB |
| 4 | `VIDEO` | legacy mp4 | 256 MiB |
| 5 | `IMAGE` | legacy jpg | 32 MiB |
| 6 | `CALL_SIGNAL` | allowlisted UTF-8 command | 1 KiB |
| 7 | `HELLO` | UTF-8 JSON capabilities | 16 KiB |
| 8 | `PROFILE_CHUNK` | retired | rejected as unknown |
| 9 | `FILE_CHUNK` | bounded JSON header + data | 8 KiB header + 64 KiB data |
| 10 | `FILE_CONTROL` | request/ack/nack JSON | 16 KiB |

Unknown types are skipped only when at most 64 KiB. Negative, undersized, or type-specific oversized frames are rejected before payload allocation. One logical file may be at most 256 MiB.

## HELLO and feature negotiation

```json
{
  "type": "HELLO",
  "protocol": 4,
  "platform": "android",
  "role": "host",
  "features": ["file_chunk", "file_resume", "file_nack", "call_signal", "voice_waveform_v1"]
}
```

- `file_chunk` enables chunked profile/chat media.
- `file_resume` enables `FILE_CONTROL` offset negotiation.
- `file_nack` permits explicit checksum rejection.
- `voice_waveform_v1` permits bounded waveform metadata on voice chunks.

A sender must omit fields tied to features the peer did not advertise because older receivers use strict schemas.

## Profile transfer

The `PROFILE` frame is a bounded shell: text, inline avatar, short prompt audio, and up to six media descriptors with small thumbnails. Raw full-resolution photo/video bytes are files and never belong in BLE preview or the profile JSON.

```json
{
  "kind": "video",
  "thumb": "<small base64 cover>",
  "mediaId": "stable-id",
  "mime": "video/mp4",
  "size": 3221225,
  "sha256": "lowercase-hex",
  "label": "19s"
}
```

The receiver validates allowed fields, JSON depth/token count, scalar types, string lengths, counts, kinds, IDs, sizes, and SHA-256 shape before constructing a profile.

Transfer order:

1. Send the profile shell so text and previews render immediately.
2. If `file_chunk` is supported, stream each full media file with `purpose="profile"` and its `mediaId`.
3. Verify SHA-256, write to session cache, patch the matching media slot, and refresh progressively.

## Chat file chunks

```json
{
  "fileId": "uuid",
  "kind": "video",
  "mime": "video/mp4",
  "offset": 0,
  "total": 2097152,
  "sha256": "lowercase-hex",
  "durationMs": 0,
  "purpose": "chat",
  "mediaId": ""
}
```

The receiver accepts only the expected next offset and requires metadata to remain identical across chunks. On completion it verifies SHA-256 before dispatching the media.

For voice, negotiated `waveform` contains 1–48 normalized amplitude bytes encoded as 2–96 lowercase hexadecimal characters. It is valid only for `kind="voice"`.

## Resume and acknowledgement

```json
{"cmd":"REQUEST","fileId":"uuid","offset":131072}
{"cmd":"ACK","fileId":"uuid"}
{"cmd":"NACK","fileId":"uuid"}
```

- The sender keeps a file until end-to-end ACK.
- A reconnect replays unacknowledged files; the receiver requests its verified offset.
- NACK means checksum failure and requires a clean restart.
- Completed duplicate chunks return ACK without duplicating the message UI.
- Receiver-side partial state can survive process death through `TransferLedger`; authenticated sender replay across a new session remains incomplete.

## Signal channel

The independent compatibility channel is bounded UTF-8 line framing:

```text
ENTER_CHAT
LEAVE_CHAT
PROFILE|<profile-shell-json>
```

Its reader is bounded to the 4 MiB Profile budget plus prefix, rejects malformed UTF-8/NUL/unknown commands, and applies the same strict Profile schema. It does not send raw photo/video bytes.

## Missing protocol work

- User-verifiable peer authentication and authenticated first frames on every socket.
- HKDF transcript binding, session key handoff/lifecycle, rotation, and replay protection.
- A complete language-neutral UserProfile/GATT schema.
- Cross-process and cross-platform conformance vectors.
- A language-neutral binary schema such as protobuf or CBOR.
