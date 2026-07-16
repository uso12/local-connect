# Local Connect Protocol V4

> **文档状态：CURRENT（当前协议参考）**
> **最后核实：2026-07-16，依据当前 `master-3` 工作树；本次修正 HELLO 示例中残留的已移除 feature。**
> **已完成：** V4 长度前缀聊天帧、HELLO feature 协商、Profile shell、`FILE_CHUNK`、SHA-256、进程存活期间的断点续传。
> **未完成：** 会话身份认证与全链路加密、按帧类型限制、SignalChannel 有界帧化、进程死亡后的续传、完整 `UserProfile`/BLE GATT schema 与测试向量。
> **已舍弃：** `PROFILE_CHUNK`（type 8，自 2026-07-08 起退役）、Profile 大媒体 base64 内联、将大媒体经 BLE 发送。
> **使用规则：** 本文只描述当前实现，不代表协议已经达到生产安全标准；项目总状态见 [CURRENT_STATE_AND_AUDIT.md](CURRENT_STATE_AND_AUDIT.md)。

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

| Type | Name | Payload |
| --- | --- | --- |
| 1 | `PROFILE` | UTF-8 JSON profile shell (text fields + inline avatar/prompt-audio + media descriptors with thumbnails) |
| 2 | `TEXT` | UTF-8 message text |
| 3 | `VOICE` | 4 byte duration ms + m4a bytes |
| 4 | `VIDEO` | mp4 bytes |
| 5 | `IMAGE` | jpg bytes |
| 6 | `CALL_SIGNAL` | UTF-8 call command |
| 7 | `HELLO` | UTF-8 JSON capabilities |
| 8 | `PROFILE_CHUNK` | **retired** — profile media now streams over `FILE_CHUNK` (`purpose=profile`) |
| 9 | `FILE_CHUNK` | 4 byte header length + UTF-8 JSON header + file bytes |
| 10 | `FILE_CONTROL` | UTF-8 JSON request/ack for resume |

## HELLO

Both peers send `HELLO` immediately after a chat TCP connection is established.

Example:

```json
{
  "type": "HELLO",
  "protocol": 4,
  "platform": "android",
  "role": "host",
  "features": ["file_chunk", "file_resume", "call_signal", "media_stats"]
}
```

The Android implementation uses this frame for capability fallback:

- `file_chunk`: send profile media and chat voice/image/video as `FILE_CHUNK`; otherwise send legacy whole-file frames (and, without `file_chunk`, profile media is not sent — only the shell + thumbnails).
- `file_resume`: peer supports `FILE_CONTROL` request/ack resume.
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

- `voice`: m4a voice note. `durationMs` is set.
- `image`: jpg image (chat message or profile photo).
- `video`: mp4 video (chat message or profile video).

Receiver behavior:

1. Buffer each file by `fileId`.
2. Append only if `offset` matches the current file length.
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

The independent signal channel is still line-based and is used for invite signaling plus the
pre-chat profile card:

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

## Still Missing

- Persistent resume after app process death.
- Cross-process/cross-platform test vectors for `HELLO`, `FILE_CHUNK`, and `FILE_CONTROL`.
- A language-neutral binary schema such as protobuf or CBOR.
- The `UserProfile` field schema itself (name/age/prompts/media/blocks/avatar) is still only defined
  in `UserProfile.kt`; a cross-platform implementer would need it documented here too.
