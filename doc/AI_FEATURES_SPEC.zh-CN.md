[English](AI_FEATURES_SPEC.md) | **简体中文**

# AI Features Spec: Profile Studio, Icebreakers, Diary, Report Judge

## 中文摘要

本文是 AI 功能实施规格，不是“已经完成”的证明。2026-07-19 只有需明确同意的 AI Profile Studio 进入 MVP；破冰建议、相遇日记、举报裁判/陪审团仍是规划。

全局约束：

1. 离线优先 P2P 是核心，AI/网络不可用时附近发现、手写 Profile 和聊天必须继续工作。
2. 所有 AI 请求统一经过 `AiGateway` 和自有 gateway；provider key 不得进入 APK。
3. 云处理默认关闭，每次只发送当前任务必需字段。
4. UI 不得声称尚未实现的加密、AI 审核或“全网删除”。
5. 新协议必须用 HELLO feature gate，旧对端不能收到无法理解的帧。
6. 客户端额度只是 UX 控制，生产成本上限必须由服务端持久化执行。

Profile Studio 当前只发送当次 notes、tone 和当前 App 语言；结果逐字段审阅，Apply 不等于 Save。英文 UI + 中文 notes 必须输出英文，中文 UI + 英文 notes 必须输出简体中文。其余 AI 功能在完成代码、隐私文案、自动测试和真机证据前都只能标记为 planned。

> **Audience:** an AI coding agent (Codex/GPT) implementing these features in this repo.
> **Status:** active implementation spec. 2026-07-19 已落地安全 AI 网关 + AI Profile Studio MVP，并完成 K70 单次真实 provider 链路；输出语言已改为严格跟随当前 App/系统语言，双机语言交叉验收仍待完成。后续 feature 仍是规划，不得据此声称代码已存在。
> **Read first:** [CURRENT_STATE_AND_AUDIT.md](CURRENT_STATE_AND_AUDIT.zh-CN.md) for architecture and honesty rules,
> [LOCAL_CONNECT_PROTOCOL_V4.md](LOCAL_CONNECT_PROTOCOL_V4.zh-CN.md) for the wire protocol.

---

## 0. Hard constraints (apply to every feature)

1. **Offline-first is the product.** BLE presence + on-demand Wi-Fi Direct + local storage is the core.
   Cloud AI (GPT-5.6 via OpenAI API) is an *optional enhancement* that runs only on explicit user action
   or clearly disclosed, user-enabled automation. No feature may break when there is no internet.
2. **Do not touch the P2P protocol unless a section explicitly says so.** The only protocol change in this
   spec is diary sharing (§4.6), and it must be feature-gated via a HELLO feature flag, following the
   existing `file_nack` precedent (old peers must never receive frames/commands they don't understand).
3. **Honesty rule (from the audit):** UI copy must never claim more than the code does. No "encrypted"
   without encryption, no "AI-checked" on paths that don't call a model, no "deleted everywhere" for data
   already delivered to a peer.
4. **All AI calls go through one abstraction (§1).** No feature may call the OpenAI SDK/HTTP directly.
5. **Privacy default is OFF/private.** Sharing, cloud processing, and logging are opt-in per feature.
6. **No ad SDKs.** Monetization in this spec is limited to the credits economy notes (§1.3); ad
   integration is a separate future decision.

---

## 1. Cross-cutting AI architecture

### 1.1 `AiGateway` abstraction — leave space for local models

Create a single interface all AI features depend on, e.g. `ai/AiGateway.kt`:

```kotlin
interface AiGateway {
    suspend fun complete(task: AiTask): AiResult      // structured task in, structured result out
    fun capabilities(): Set<AiCapability>             // TEXT_GEN, TRANSCRIBE, MODERATE, TRANSLATE
    val processingLocation: ProcessingLocation        // CLOUD or ON_DEVICE
}
```

- `AiTask` is a sealed type per feature: `ProfileDraft`, `Icebreakers`, `DiaryEntry`, `ModerationVerdict`,
  `Transcription`, `Translation`. Each carries only the minimum data the task needs (data minimization —
  never pass whole profiles/chats when an excerpt suffices).
- 当前实现是 `RemoteAiGateway`：Android 只请求 app-owned gateway，绝不持有或直连 provider key。
  Mac 开发网关默认使用 `gpt-5.6-luna` + Responses API Structured Outputs；模型 id 由服务端环境变量控制。
  生产 gateway 必须 HTTPS 并承担认证、持久化额度和全局预算，详见 [AI_GATEWAY_SETUP.md](AI_GATEWAY_SETUP.zh-CN.md)。
- **Reserve the seam for an `OnDeviceGateway` implementation later** (small local LLM / on-device ASR /
  on-device NSFW classifier). Design requirements that must hold today:
  - 当前 cloud prompt/schema 位于 `tools/ai-proxy/server.py`，Android 镜像同一 response bounds；request
    还严格携带 `output_language=en|zh-Hans`，不得根据 notes 猜语言。在加入
    `OnDeviceGateway` 前必须抽出可生成/共享的 contract，不能让两份 schema 继续手工漂移。
  - Every feature reads `processingLocation` and shows it in the UI ("Processed in cloud" /
    "Processed on this device").
  - Settings has a **Privacy → AI processing** screen with a disabled "On-device only" option and copy:
    *"On-device AI is planned. Until then, AI features send only the text/audio you choose to the cloud."*
  - No feature may assume network inside `AiGateway` callers; when the gateway reports no capability
    (offline, quota exhausted), the UI degrades gracefully（当前 Profile Studio 保留 disabled button + 明确 hint，手写路径始终可用）。

### 1.2 Consent, transparency, and data flow

- First use of any AI feature shows a one-time sheet: what is sent, where (cloud), that nothing is sent
  automatically, and a link to the Privacy → AI processing screen.
- Every AI-triggering button gets a small cloud glyph until on-device processing exists.
- Never log prompt contents; diagnostics may record counts/latency/failure codes only, and must follow
  the existing safe-export rules (no profile content, no message text).
- Profile Studio gateway requests disclose and send one daily rotating random client id for rate limits;
  never reuse stable P2P `peerId` or profile identity as a cloud identifier.

### 1.3 Cost control and low-cost entry (design in now, even if unmetered at first)

API cost is the main scaling risk for a free app. Bake in the shape of the solution:

- **Metering:** a local `AiUsageLedger` (reuse the fsync-then-rename pattern from
  [TransferLedger](../app/src/main/java/com/localconnect/speedtest/chat/TransferLedger.kt)) counts calls
  per feature per day. All quotas are constants in one file, generous defaults for now
  (e.g. diary 3/day, icebreakers 5/match, profile drafts 10/day, moderation uncapped — safety is never
  paywalled).
- **Caching:** icebreakers cached per (my profile hash, peer profile hash); diary entry cached per
  (day, inputs hash); regenerate only on explicit user tap. Never re-bill an unchanged input.
- **Small payloads:** send compact structured summaries, not raw dumps; cap voice memos at 60 s.
- **Credits teaser (future, do not build yet):** one currency where jury duty (§5) or rewarded actions
  earn credits; credits fund metered AI use above the free tier. Goal: entry stays free/cheap for users
  even if API cost is high; heavy AI users subsidize via participation or payment. Add a credits
  interface only when its first real caller is implemented; do not create an unused stub now.
- **Model tiering:** the gateway may route cheap tasks (moderation pre-screen, translation) to a cheaper
  model tier than long-form generation. Keep the model id per `AiTask` type in one config object.

---

## 2. Feature priority stack

Implement in this order. Each feature is independently shippable.

1. **AI Profile Studio** — non-negotiable; it is the compliance anchor (mandatory GPT-5.6 usage for
   Build Week) and demos the app's best existing UI.
2. **Icebreakers on match** — the mid-demo emotional beat; uses P2P-synced profile data.
3. **Diary *or* Report Judge — if forced to choose, diary first.** The diary is the better demo (two
   people meet, chat, and that night each phone writes the memory). The report judge is the better
   impact/safety story; if it loses the slot, it ships as §5.2 (AI judge) only, described in the README
   safety section.
4. **Transcription/translation** — build only if the pipeline falls out of the diary's voice-memo work
   anyway (§6).

---

## 3. Feature: AI Profile Studio

**Where:** owner profile editor (ProfileActivity).

- Entry point: "Draft with AI" button near the bio/prompt editors.
- Input sheet: free-text notes field ("29, engineer, climbing, cooking, new in town…"), optional tone
  picker (warm / witty / direct).
- One `AiTask.ProfileDraftTask` call returns JSON aligned to the existing `UserProfile` model:
  `{ bio, interests, work, school, hometown, prompts: [{key, answer}] (≤3) }`. `key` must be one of the
  existing text prompt keys; `voice_intro` is excluded because AI cannot synthesize its audio. The Mac
  gateway and Android both validate exact fields, types, prompt keys, item counts, response bytes, and
  per-field length caps before profile state is touched.
- Results land as **editable suggestions** — diff-style accept per field, never auto-save. Regenerate
  respects the §1.3 quota.
- Offline / unconfigured / quota exhausted: button remains visible but disabled with an honest hint;
  the profile stays editable by hand.
- Gateway requests use `store=false`; do not claim this means no provider-side processing or blanket
  zero retention. Drafts persist only after the user accepts fields and taps the existing Profile Save.

**Current status (2026-07-19):** code path complete for explicit consent, notes/tone input, effective
App/system output language, cloud-location copy, local quota, gateway call, strict validation, per-field
editable acceptance, settings revocation, and no-auto-save behavior. Automated validator/ledger/policy/
language tests pass. K70 completed a real provider call plus per-field rejection and no-auto-save restart
checks. Still required before marking the feature fully done: K70/Mi10 cross-language generation,
Mi10 real call, offline/error evidence on both ROMs, saved Profile P2P sync, and the 10-attempt boundary
using [AI_GATEWAY_SETUP.md](AI_GATEWAY_SETUP.zh-CN.md).

---

## 4. Feature: Encounter Diary

The flagship. Not a generic notes app: the diary is grounded in the day's *real* encounters, and its
sharing model is **paired reading with a per-peer time window**, inspired by 你的日记 (nideriji.cn):
a calm, minimal list-of-days reading flow where paired people read each other's diaries.

### 4.1 Event log (fuel for entries)

- Append-only local JSONL log (`diary/events-YYYY-MM.jsonl`, app-private storage), fsync-then-rename
  on rotation, capped size with oldest-month cleanup.
- Log **only what the user already saw on screen**: first sighting of a peer that day (display name),
  match/consent, chat started/ended, media exchanged (type + count, never content), call attempted.
- Never log: locations, RSSI, raw peerIds of non-matched peers (use display label only), message text.
- A Settings toggle "Track my day for the diary" (default ON, one-line explanation, clearing wipes
  the log).

### 4.2 Journal UI (nideriji-inspired)

- Entry point: "Journal" row in Settings and/or a home tab.
- **List of days**, newest first: date, first line of the entry (or "no entry yet"), tiny icons for
  that day's moments (met ✕2, chatted ✕1). Minimal, calm, lots of whitespace; reuse existing Material3
  styling — no new design system.
- **Day screen:** timeline of auto-collected moments (read-only) above the entry editor. Entry is plain
  text with the day's photos user chooses to attach (references into existing media storage, not copies).
- Writing flow: "Write today's entry" → user writes by hand, **or** taps "Let AI draft it" →
  `AiTask.DiaryEntry` gets (events summary + optional mood line + optional voice memo transcript §6)
  and returns a short first-person draft the user edits and saves. AI is a ghostwriter, never an
  auto-publisher.
- Voice memo input reuses the existing recorder + amplitude waveform, capped 60 s.

### 4.3 Storage & privacy

- Entries: one file per day (`diary/entries/YYYY-MM-DD.json`), local only, editable, deletable.
- At-rest encryption is a **future TODO** — until then the UI says "stored privately on this device",
  never "encrypted".
- Deleting a day deletes entry + that day's attachments references (media files themselves follow
  existing media cache policy).

### 4.4 Bridge to profile

- On any entry: "Turn a line into a profile prompt" → picks a sentence into one of the 10 prompt slots
  via the existing profile editor. One button, no new UI system.

### 4.5 Sharing model — per-peer day window (core differentiator)

- **Default: fully private.** Sharing is configured per matched peer, in the peer's profile/chat
  settings sheet: **"Diary window: Off / last 1 / 3 / 7 / 30 days / All"** (an integer window, UI may
  present presets). 0/Off is default forever until changed.
- Semantics: a **rolling window at read time** — peer with window N may receive entries whose date is
  within the last N days *at the moment of sync*. Older entries fall out of the window on their side
  going forward (see honesty rule below for already-delivered copies).
- Both directions are independent: my window for them ≠ their window for me. Show both in the sheet
  ("You share: last 3 days · They share: last 7 days").
- **Reading a peer's diary:** a "Their journal" section (reachable from chat header / peer profile)
  with the same list-of-days UI, clearly labeled with the granting window. Read-only.
- Per-entry override: an entry can be marked "Never share" regardless of windows; window sync must
  filter these.
- **Revocation honesty:** lowering a window (or Off) stops future syncs immediately. Copies already
  delivered to the peer's device cannot be recalled — the confirmation dialog must say exactly that.
  On revoke, send a best-effort `diary_revoke` notice; a compliant peer hides/deletes the affected
  cached days, but the UI must not promise the peer complied.

### 4.6 Sharing transport (the one protocol change)

- Gate everything behind a HELLO feature flag `diary_share` (mirror the `file_nack` gating). Peers
  without the flag never see diary frames; the "Their journal" UI shows "Their app version doesn't
  support diary sharing".
- Reuse existing machinery: entry JSON via the signal channel with a new command + schema-validated
  bounds (follow Phase 1 limits discipline: caps on entry length, days per sync, attachments per entry);
  attached media via `FILE_CHUNK(purpose=diary)` reusing TransferLedger resume + ACK/NACK semantics.
- Sync triggers: on connect (after profile sync, lower priority than chat/control) and on local edit
  while connected. Receiver caches into `diary/peers/<peerId>/`, subject to window + revocation notices.
- Received diary content follows the same cache-cleanup rules as received chat media.

**Done when:** two devices can each write (hand or AI) a day entry; each grants the other a different
window; each sees exactly the granted days and nothing else; revoke stops future days and shows the
honest dialog; legacy peer without the flag sees the unsupported note; all new JSON paths have
validator tests in the ChatJsonValidatorTest style.

---

## 5. Feature: Report Judge (AI now, peer jury later)

### 5.1 Report flow

- Long-press message(s) in chat → "Report". Selection capped (≤10 messages or ≤60 s audio).
- Consent screen (mandatory, explicit): "The selected messages — and only these — will be sent for
  review. Reviewers see them without names or photos." Reporting is the reporter's disclosure choice
  of a private conversation; the copy must make that plain.
- Bundle: excerpt text/audio refs + coarse context (relationship age bucket, message direction), with
  identities stripped to "Person A / Person B".

### 5.2 AI judge (build now)

- `AiTask.ModerationVerdict` → GPT-5.6 with a fixed rubric prompt (in `ai/prompts/`): output one of
  `harassment | not_harassment | needs_human_review` + one-sentence reason + confidence.
- Verdict screen shows result + reason. On `harassment`: offer one-tap **Block peer** (existing block
  path) + hide reported content; on `needs_human_review` or offline: fall back to manual tools
  (block/unmatch always available without any AI).
- Moderation calls are **never quota-blocked** (§1.3). Verdicts stored locally per peerId in a small
  trust store; **all consequences are local** — no global ban exists in a serverless system, and no UI
  copy may imply one.

### 5.3 Peer jury (design now, build later — requires ≥3 devices to demo)

- Trigger: accused disputes an AI verdict, or reporter is offline for cloud AI.
- **Three jurors, majority of 3.** Eligible: nearby/recently-seen peers who are neither party and have
  no chat history with either. Anonymized excerpt only, view-once (not persisted on juror device),
  never forwardable.
- **Reward participation, not verdicts:** jurors earn a fixed credit (§1.3 economy) for completing a
  review regardless of vote — no incentive to rubber-stamp. Jury duty rate-limited (e.g. 3/day) and
  declinable without penalty.
- Verdict effects remain local to the parties (block/tag), same as §5.2.
- Transport rides the existing BLE/P2P channels behind its own HELLO flag (`peer_jury`) when built.
- Legal note for that phase: distributing one user's messages to third parties requires the §5.1
  consent to be airtight, juror copies view-once, and a minimum-age gate on jury participation.

**Done when (5.1–5.2):** report → consent → AI verdict → block/hide works end-to-end on one device
with the other as the reported party; offline path degrades to manual block; no verdict text overclaims.

---

## 6. Feature: Icebreakers on match + Transcription/Translation

### 6.1 Icebreakers

- Trigger: both consented, profiles synced (existing path). Chat empty-state shows a "Why you two"
  card: `AiTask.Icebreakers` on (my profile summary, their synced profile summary) → shared-interest
  line + 3 tappable openers (tap = prefill composer, user still hits send).
- Cache per profile-hash pair (§1.3); regenerate button metered. Offline/quota-exhausted: card simply
  absent — chat works as today. Zero protocol changes: the AI runs on already-synced local data.
- Connectivity caveat: while in a Wi-Fi Direct group, internet must route via cellular; if unavailable,
  generate at consent time (before group formation) and cache.

### 6.2 Transcription/Translation (conditional — only if diary voice memos are built)

- Shared pipeline: audio file → `AiTask.Transcription` → text (+ `AiTask.Translation` when target
  language ≠ source). Consumers: (a) diary voice memo → entry draft input; (b) received voice message
  "Transcribe" button; (c) optional per-conversation "Translate incoming" toggle for text.
- Receiver-side only, operates on already-received files/messages: zero protocol changes. Every
  transcript/translation is labeled ("AI transcript — may contain errors").

---

## 7. Non-goals (do not build)

- Ad SDK integration, banners, interstitials (future decision; credits economy is the placeholder).
- Global reputation/ban systems, server-side anything.
- Auto-sharing of diary content, diary cloud backup.
- Real-time AI in calls; WebRTC migration (separate decision, see audit).
- Claiming at-rest encryption, E2E encryption, or "AI safety guarantees" in any UI copy before the
  corresponding code exists.
