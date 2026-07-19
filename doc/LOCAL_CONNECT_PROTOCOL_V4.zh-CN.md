[English](LOCAL_CONNECT_PROTOCOL_V4.md) | **简体中文**

# Local Connect Protocol V4

> **文档状态：CURRENT（当前协议参考）**
> **最后核实：2026-07-16，依据 `phase2/core-ui` / `0941a8b`。**
> **已完成：** V4 长度前缀聊天帧、按帧类型上限、HELLO feature/schema 校验、Profile shell/schema 校验、`FILE_CHUNK`、SHA-256、进程存活期间的断点续传、SignalChannel 有界行读取、协商式 Voice waveform metadata。
> **未完成：** 会话身份认证与全链路加密、进程死亡后的续传、完整 BLE GATT schema、跨进程/跨平台测试向量。
> **已舍弃：** `PROFILE_CHUNK`（type 8，自 2026-07-08 起退役）、Profile 大媒体 base64 内联、将大媒体经 BLE 发送。
> **使用规则：** 本文只描述当前实现，不代表协议已经达到生产安全标准；项目总状态见 [CURRENT_STATE_AND_AUDIT.md](CURRENT_STATE_AND_AUDIT.zh-CN.md)。

This document describes the protocol currently implemented by the Android V4 app. It is intentionally narrower than the cross-platform roadmap.

## Transport

Discovery still starts from platform-specific pairing:

- BLE preview + encrypted Wi-Fi Direct credentials, or
- UDP discovery on port `45678`.

After an IP path exists, chat uses a TCP stream on the negotiated chat port. The legacy fallback chat port is `45680`.

## Frame Format

Every chat frame uses:

```text
[1 byte type][4 byte big-endian payload length][payload bytes]
```

Current frame types:

| Type | Name | Payload | Maximum payload |
| --- | --- | --- | --- |
| 1 | `PROFILE` | UTF-8 JSON profile shell (text fields + inline avatar/prompt-audio + media descriptors with thumbnails) | 4 MiB |
| 2 | `TEXT` | UTF-8 message text | 16 KiB |
| 3 | `VOICE` | 4 byte duration ms + m4a bytes | 32 MiB |
| 4 | `VIDEO` | mp4 bytes | 256 MiB |
| 5 | `IMAGE` | jpg bytes | 32 MiB |
| 6 | `CALL_SIGNAL` | UTF-8 allowlisted call command | 1 KiB |
| 7 | `HELLO` | UTF-8 JSON capabilities | 16 KiB |
| 8 | `PROFILE_CHUNK` | **retired** — profile media now streams over `FILE_CHUNK` (`purpose=profile`) | unknown-frame rule |
| 9 | `FILE_CHUNK` | 4 byte header length + UTF-8 JSON header + file bytes | 8 KiB header + 64 KiB data |
| 10 | `FILE_CONTROL` | UTF-8 JSON request/ack for resume | 16 KiB |

Unknown frame types are skipped only up to 64 KiB. Negative lengths, undersized structured frames,
and type-specific oversize lengths are rejected before allocating a payload buffer. A logical file
streamed across chunks may be at most 256 MiB.

## HELLO

Both peers send `HELLO` immediately after a chat TCP connection is established.

Example:

```json
{
  "type": "HELLO",
  "protocol": 4,
  "platform": "android",
  "role": "host",
  "features": ["file_chunk", "file_resume", "call_signal", "media_stats", "voice_waveform_v1"]
}
```

The Android implementation uses this frame for capability fallback:

- `file_chunk`: send profile media and chat voice/image/video as `FILE_CHUNK`; otherwise send legacy whole-file frames (and, without `file_chunk`, profile media is not sent — only the shell + thumbnails).
- `file_resume`: peer supports `FILE_CONTROL` request/ack resume.
- `file_nack`: peer may send `FILE_CONTROL {"cmd":"NACK"}` on checksum failure (2026-07-17).
- `voice_waveform_v1`: voice `FILE_CHUNK` headers may include the bounded `waveform` field below.
  A sender must omit that field for a peer that does not advertise this feature, because older
  strict-schema receivers reject unknown header fields.
- (`profile_manifest`, previously advertised, has been removed along with the retired `PROFILE_CHUNK` path — receivers must tolerate unknown feature strings.)

## Profile Transfer

Profile media (photos & videos) are **files**, not base64 in the profile JSON. The full-resolution
bytes live on disk (owner: `filesDir/profile-media/<mediaId>`; peer: session cache) and stream over
the same `FILE_CHUNK` protocol as chat media. This removes the OOM on large media and lets photos
stay full-res / videos stay 720p.

The profile JSON (`PROFILE` frame) is a **shell**: text fields, inline `avatar` (bounded ~768px
base64), inline `prompts[*].audio` (short clips), and for each media item a small descriptor with an
inline thumbnail:

```json
{
  "kind": "video",
  "thumb": "<~240px base64 cover/preview>",
  "mediaId": "abc123...",
  "mime": "video/mp4",
  "size": 3221225,
  "sha256": "hex",
  "label": "19s"
}
```

The Android receiver validates the root field allowlist, JSON depth/token budget, scalar types,
string lengths, prompt/media/block counts, media kind, file size, IDs, and SHA-256 shape before
constructing a `UserProfile`. Current headline limits include 10 prompts, 6 media items, a 64
character name, a 2,000 character bio, a 2 MiB base64 avatar string, a 512 KiB base64 string per
prompt audio clip, and a 256 KiB base64 thumbnail string. The overall 4 MiB frame limit still wins.

Sender behavior:

1. Send the shell as `PROFILE` (thumbnails give the peer an instant placeholder).
2. If the peer advertises `file_chunk`, stream each media file whose `mediaId`/local file exists via
   `FILE_CHUNK` with `purpose="profile"` and the item's `mediaId` in the header. `fileId` is
   `profile-<mediaId>` (stable) so reconnect resends dedupe and resume via `FILE_CONTROL`.

Receiver behavior:

1. Display the shell profile immediately (thumbnails).
2. As each profile `FILE_CHUNK` completes (SHA-256 verified), write it to the session cache and patch
   the peer profile's matching `mediaId` slot with the file path, then refresh the card — photos
   sharpen to full-res / videos become playable progressively, without waiting for the whole transfer.

## Chat File Transfer

New outgoing voice, image, and video messages use `FILE_CHUNK` when the peer advertises `file_chunk`. The legacy whole-file `VOICE`, `IMAGE`, and `VIDEO` frames remain as compatibility paths.

Chunk header example:

```json
{
  "fileId": "uuid",
  "kind": "video",
  "mime": "video/mp4",
  "offset": 0,
  "total": 2097152,
  "sha256": "hex",
  "durationMs": 0,
  "purpose": "chat",
  "mediaId": ""
}
```

`purpose` is `chat` (default, routes to the message UI) or `profile` (routes to the peer profile via
`mediaId`). Supported `kind` values:

- `voice`: m4a voice note. `durationMs` is set. When both peers advertise
  `voice_waveform_v1`, `waveform` contains 1–48 normalized recorder amplitudes as 2 lowercase hex
  characters per bar (2–96 characters total, byte `00`–`ff`). It is allowed only for `kind=voice`.
- `image`: jpg image (chat message or profile photo).
- `video`: mp4 video (chat message or profile video).

Receiver behavior:

1. Buffer each file by `fileId`.
2. Validate the header allowlist/types/ranges and append only if `offset` matches the current file
   length and all metadata—including `durationMs` and `waveform`—is unchanged from previous chunks.
3. When `total` bytes have arrived, verify SHA-256.
4. Dispatch to the existing voice/image/video UI path.

## File Resume

`FILE_CONTROL` is a UTF-8 JSON control frame.

Resume request:

```json
{
  "cmd": "REQUEST",
  "fileId": "uuid",
  "offset": 131072
}
```

Completion acknowledgement:

```json
{
  "cmd": "ACK",
  "fileId": "uuid"
}
```

Checksum rejection (only sent to peers advertising the `file_nack` feature — older builds
disconnect on unknown control commands):

```json
{
  "cmd": "NACK",
  "fileId": "uuid"
}
```

`NACK` means every byte arrived but the SHA-256 check failed: the receiver deleted the file, and
the transfer must restart fresh rather than resume. Senders treat ACK/NACK/timeout — not the local
socket write — as the end-to-end result surfaced to the UI.

Sender behavior:

1. Keep outgoing files in memory until `ACK`.
2. If a transfer fails before ACK, keep the file record.
3. On reconnect, replay each unacked file from offset `0`.
4. If the receiver already has bytes, it responds with `REQUEST` and the sender continues from that offset.

Receiver behavior:

1. Keep partial incoming files in the session cache directory.
2. On reconnect, send `REQUEST` for each partial file with current file length.
3. If a duplicate chunk arrives for a completed `fileId`, send `ACK` and do not re-render the message.

## Signal Channel

The independent signal channel remains line-based for V4 compatibility and is used for invite
signaling plus the pre-chat profile card:

```text
ENTER_CHAT
LEAVE_CHAT
PROFILE|<profile-shell-json>
```

Since 2026-07-08 it sends the **full profile shell** (`UserProfile.toJson()`): text fields, inline
avatar (~768px, bounded), inline prompt audio clips, and media descriptors with small thumbnails —
but **never raw photo/video bytes**, so the payload stays bounded (typically tens to a few hundred
KB) and the invite dialog shows a sharp photo. Full-resolution media still transfers exclusively via
the chat TCP `FILE_CHUNK` path above.

The reader is byte-bounded to 4 MiB plus the `PROFILE|` prefix, rejects malformed UTF-8/NUL,
disconnects on unknown commands, and applies the same strict Profile schema before dispatch. It no
longer uses unbounded `BufferedReader.readLine()`.

## Still Missing

- Persistent resume after app process death.
- Cross-process/cross-platform test vectors for `HELLO`, `FILE_CHUNK`, and `FILE_CONTROL`.
- A language-neutral binary schema such as protobuf or CBOR.
- A complete language-neutral `UserProfile` schema document; the enforced Android limits are in
  `ProfileJsonValidator.kt` and summarized above, but are not yet a standalone interoperability spec.
