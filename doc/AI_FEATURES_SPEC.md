**English** | [简体中文](AI_FEATURES_SPEC.zh-CN.md)

# AI feature specification

> **Audience:** coding agents and maintainers implementing AI features in this repository.
>
> **Status:** Profile Studio has an MVP as of July 19, 2026. Icebreakers, Encounter Diary, and Report Judge/Jury remain plans and must not be described as implemented.

Read [CURRENT_STATE_AND_AUDIT.md](CURRENT_STATE_AND_AUDIT.md) for engineering truth and [LOCAL_CONNECT_PROTOCOL_V4.md](LOCAL_CONNECT_PROTOCOL_V4.md) before proposing a wire change.

## Global constraints

1. Offline-first P2P is the product. Cloud AI is optional and cannot break discovery, manual Profiles, or chat.
2. Every cloud action requires explicit user action or separately disclosed opt-in automation.
3. All AI calls go through `AiGateway`; Android features must not call a provider SDK/endpoint directly.
4. Provider keys live only in an app-owned gateway environment.
5. Privacy defaults are off/private. Send only fields needed for the current task.
6. UI claims must match code: no “encrypted,” “AI checked,” or “deleted everywhere” without the corresponding mechanism.
7. Protocol changes are feature-gated through HELLO so old peers never receive unknown commands.
8. Client quotas are UX controls, not cost-security boundaries. Production enforcement belongs on the server.

## Shared AI abstraction

```kotlin
interface AiGateway {
    suspend fun profileDraft(input: ProfileDraftInput): ProfileDraftResult
}
```

The abstraction should expose typed task/results, capability availability, bounded error categories, and cancellation. Provider model names and raw transport responses must not leak into feature UI.

Development uses the loopback gateway documented in [AI_GATEWAY_SETUP.md](AI_GATEWAY_SETUP.md). Production requires HTTPS, authentication/device proof, durable quotas, monitoring, and reviewed policy.

## Profile Studio — MVP implemented

### Input contract

```json
{
  "task": "profile_draft",
  "notes": "user-entered notes, max 1000 characters",
  "tone": "warm | witty | direct",
  "output_language": "en | zh-Hans"
}
```

The language follows the active app locale rather than guessing from notes. Full Profiles, photos, recordings, chats, and stable peer IDs are excluded.

### Review behavior

- The user reviews every proposed field.
- Suggestions can be edited or excluded independently.
- Applying suggestions updates the current edit form but does not press Save.
- Invalid/oversized/unknown response fields change nothing.
- Manual editing stays available when AI is unavailable.

### Acceptance

- Canceling consent sends no request.
- English UI + Chinese notes produces English output.
- Simplified Chinese UI + English notes produces Simplified Chinese output.
- Apply-without-save does not survive restart; explicit Save uses the normal Profile persistence/P2P path.
- Revoking consent in Settings requires consent again.

## Icebreakers — planned

Goal: suggest short conversation starters based only on content both parties have already chosen to expose in the current interaction.

Requirements:

- User explicitly requests suggestions.
- Show the exact data categories used and permit regeneration/deletion.
- Never send private chat history or hidden Profile fields by default.
- Suggestions remain drafts; the user sends the final message.
- Add no wire command unless both peers advertise a feature that requires it.

## Encounter Diary — planned

Goal: keep a private, local-first memory of an encounter and optionally share a bounded recent-day window with the same peer.

Requirements:

- Local by default, with separate consent for cloud summarization and peer sharing.
- Sharing must identify exact fields, recipient, and date window.
- Use a HELLO feature flag and strict schema/size/count limits.
- Old peers must receive no diary frames.
- “Delete” copy must distinguish local deletion from data already delivered to another device.

## Report Judge/Jury — planned and high risk

AI must not silently make final safety, moderation, or account decisions.

- Preserve an explicit human appeal/review path.
- Separate on-device prechecks, provider analysis, and actual enforcement.
- Store the minimum evidence for a defined retention period.
- Prevent report text from being exposed to the reported peer.
- Build abuse/rate-limit protections and region-specific legal review before launch.
- UI must state whether a model, a human, or both reviewed a report.

## Testing and release gates

- Unit-test strict request/response schemas, length/count limits, cancellation, and quota races.
- Test every supported app language independently of input language.
- Test gateway unavailable, timeout, invalid JSON, invalid schema, rate limit, and provider error.
- Ensure logs contain identifiers/status/latency only, never prompts or generated content.
- Confirm P2P features still pass with no internet and no AI consent.
- Do not mark a planned feature complete until code, automated evidence, privacy copy, and relevant hardware tests agree.
