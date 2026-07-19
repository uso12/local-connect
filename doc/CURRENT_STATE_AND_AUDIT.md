**English** | [简体中文](CURRENT_STATE_AND_AUDIT.zh-CN.md)

# Local Connect current state and consolidated audit

> **Status:** primary source of truth for project state and backlog.
>
> **Audit baseline:** July 15, 2026, with implementation updates through July 19, 2026.

## Executive summary

The Android prototype has a coherent offline-first path: BLE presence and bounded preview, on-demand Wi-Fi Direct/LAN transport, stable peer identity, profile/chat/media transfer, the V4 framing foundation, sample-quality core UI, and a consent-gated AI Profile Studio MVP.

It is not production-secure or release-ready. The largest remaining engineering risks are complete two-device repeatability, user-verifiable session authentication, end-to-end key handoff and replay protection, process-death behavior, transport scheduling, production AI infrastructure, accessibility/device acceptance, CI/release signing, and reproducible distribution.

## Evidence rules

1. Code and reproducible test/build output outrank planning text.
2. An automated test does not prove an OEM radio or two-phone interaction.
3. A feature not run through [HARDWARE_TEST_MATRIX.md](HARDWARE_TEST_MATRIX.md) is “implemented, hardware validation pending,” not accepted.
4. Old documents under `doc/old/` are historical evidence only.
5. Security claims must describe the current mechanism, not the intended final design.

## Recoverable baseline and phase history

| Phase | Evidence | Result |
| --- | --- | --- |
| Phase 0 | Backup `backup/pre-phase0-20260716` / `e54d79d`; categorized Pairing/Security, Profile/Media, UI, Presence, Docs/Tests commits | The original working tree is reconstructable; see [PHASE0_BASELINE.md](PHASE0_BASELINE.md) |
| Phase 1 protocol defense | Type-specific bounds, bounded signal reads, strict JSON/schema validation, file metadata checks, streaming moderation | 18 initial JVM tests; see [PHASE1_PROTOCOL_DEFENSE.md](PHASE1_PROTOCOL_DEFENSE.md) |
| Phase 1 BLE preview | Progressive consent-screen update, bounded thumbnail/profile payload, privacy-safe BLE progress logs | 23 JVM tests at that slice; see [PHASE1_BLE_PROFILE_PROGRESSIVE.md](PHASE1_BLE_PROFILE_PROGRESSIVE.md) |
| Phase 1 lifecycle/lint | Process-wide scan lease and targeted advertiser recovery | 30 JVM tests and Android lint 0/0 at `e571d18`; see [PHASE1_BLE_LIFECYCLE_LINT.md](PHASE1_BLE_LIFECYCLE_LINT.md) |
| Phase 2 core UI | Profile, radar selected card, compact chat, real voice waveform, unified diagnostics | 41 JVM tests and lint 0/0 at `0941a8b`; see [PHASE2_CORE_UI.md](PHASE2_CORE_UI.md) |
| July 18 fixes | Minimal N1–N3/N7–N8 user-confirmed run; early ACK/NACK race fixed | Evidence was not sufficient to claim the full five-run matrix |
| July 19 AI MVP | Strict `output_language`, consent, local quota ledger, gateway schema, field-by-field review | K70 provider path partially verified; Mi 10 and cross-language two-phone validation remain open |

## What is implemented

### Presence and connection

- BLE advertising and scanning with a process scan coordinator.
- Stable peer identity and role-aware discovery.
- Bounded GATT profile preview with text-first progressive refresh.
- On-demand host/request flow and Wi-Fi Direct/LAN route confirmation.
- Privacy-safe structured BLE and direct-connect diagnostics.

### Profiles, chat, and media

- Strict profile shell validation and bounded inline preview data.
- Full photos/videos streamed as chunked files over the chat transport, not BLE.
- SHA-256 verification, ACK/NACK, in-process resume, and receiver-side process-death ledger.
- Text, image, video, and voice-message paths.
- Real microphone-amplitude waveform metadata negotiated through a HELLO feature.

### UI and diagnostics

- Multi-peer radar with selected-person summary instead of a single-person card stack.
- Progressive profile/detail UI and owner preview.
- Compact chat header/composer with connection/recovery state.
- Unified diagnostics with sanitized export and embedded Git SHA.

### Optional AI Profile Studio

- One Android `AiGateway` abstraction and a strict app-owned gateway contract.
- Explicit first-use consent plus a settings revocation path.
- User-entered notes and tone only; output language follows the active app locale.
- Suggestions are reviewed per field and never automatically saved.
- Debug loopback gateway via `adb reverse`; release endpoints require HTTPS.

## What is not complete

### Phase 1 security and reliability

- Persist request IDs and replay state across process death.
- Bind a KDF transcript to both peer IDs, public keys, request ID, and both nonces.
- Hand the established ECDH-derived session keys from BLE setup into chat, signal, file, audio, and video transports.
- Authenticate every socket's first frame, define HKDF/key lifecycle/rotation, and enforce replay protection.
- Rotate public peer IDs by time epoch while allowing paired peers to resolve them.
- Add GATT profile-preview access control consistent with the identity design.
- Complete process-wide cached discovery results and robust Bluetooth-state recovery.
- Run N1–N8 with swapped roles five times with zero failures and retained evidence.

### Phase 2–4 product work

- Hardware screenshot/accessibility/large-font acceptance for the sample UI.
- Priority scheduling so control/text frames cannot sit behind large profile media.
- Complete sender process-death recovery and authenticated resume semantics.
- Make a product decision on live calls and then harden or remove experimental paths.
- Finish accessibility, compatibility upgrades, CI enforcement, production signing, and reproducible releases.

### AI production work

- Production HTTPS deployment, authentication/device proof, durable server quotas, abuse controls, monitoring, and incident response.
- Privacy/retention/deletion documentation and regional compliance review.
- Mi 10 provider validation, A1–A5 evidence, and cross-language tests on both ROMs.

## Roadmap order

1. Preserve a reconstructable, tagged build baseline for every distributed APK.
2. Finish the full role-swapped two-device network matrix and remove repeatability blockers.
3. Design and implement authenticated session key handoff as one protocol, not isolated socket patches.
4. Finish sample UI hardware acceptance and media/process-death behavior.
5. Decide the live-call scope, complete accessibility/CI/signing, and establish a reproducible release pipeline.
6. Deploy AI only after the production gateway and policy boundary are ready.

## Explicitly retired or paused

- V3 manual Host/Client as the normal user flow.
- Fixed credentials, display-name identity, dual group creation at startup, and large media over BLE.
- `PROFILE_CHUNK` type 8 and large Profile media encoded inline as base64.
- Tinder-style one-person discovery as the current product direction.
- iOS/HarmonyOS implementation until relevant hardware is available.
- Putting provider keys in the APK, direct Android-to-provider calls, or unauthenticated LAN gateways.

For exact command history, implementation details, and older measurements, use the matching Chinese document or the specific phase record; do not use archived plans as a current promise.
