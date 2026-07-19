**English** | [简体中文](BUSINESS_COMPLIANCE_AND_MONETIZATION.zh-CN.md)

# Business, compliance, capacity, and monetization notes

> **Status:** planning research, not legal advice and not evidence of implemented product behavior.
>
> Any launch decision requires qualified legal, privacy, security, tax, and platform-policy review for the target region.

## Product boundary

Local Connect's differentiator is offline-first nearby communication. The core P2P path should not depend on accounts, cloud matching, or paid AI. Optional cloud features must remain visibly separate, consent-gated, and replaceable.

The current prototype is not ready for claims of verified identity, guaranteed safety, complete encryption, legal compliance, or production moderation.

## Risk ownership

Before public release, establish:

- A legal entity and appropriate developer/platform accounts.
- Terms, privacy notice, acceptable-use rules, reporting/appeal process, and age policy.
- Documented data inventory, processors/subprocessors, retention/deletion schedule, and incident plan.
- Security review of pairing, transport authentication/encryption, local storage, logs, and the AI gateway.
- Product copy that distinguishes local P2P data, optional cloud processing, and data already delivered to another device.

An LLC, disclaimer, or store listing does not eliminate developer liability or platform obligations.

## Regional planning

### United States

Review federal and state privacy/consumer-protection obligations, children's/teen protections, biometric/location implications, breach duties, subscriptions, and advertising disclosures for the actual launch states and feature set.

### European Union and United Kingdom

Map controller/processor roles, lawful bases, consent withdrawal, data-subject rights, international transfers, DPIA needs, age assurance, platform rules, and automated-decision safeguards before collecting production data.

### Mainland China

Treat a China distribution as a separate operational design. Review local entity/filing requirements, PIPL/Data Security/Cybersecurity obligations, cross-border transfers, real-name/age requirements where applicable, content governance, mobile-store requirements, maps/location, encryption, and local AI/provider rules.

Do not assume a global gateway, analytics stack, ad SDK, or retention policy can be reused unchanged.

## China storage-and-forward variant — future design only

If store-and-forward messaging is introduced for a regional build:

- Keep it feature-gated and separate from nearby direct mode.
- Encrypt content end-to-end only after the identity/key design is complete and reviewed.
- Minimize envelope metadata and define strict TTL/deletion behavior.
- Keep durable quotas, abuse controls, auditability, and legal-hold exceptions explicit.
- Never describe server deletion as removal from recipient devices.

No such production service is implemented by the current Android prototype.

## Capacity and cost model

Model capacity using measurable drivers rather than one “one million users” number:

- Monthly/daily active users and peak concurrent sessions.
- AI attempts per active user, input/output tokens, cache hit rate, and model mix.
- Stored media bytes, egress, retention days, and replication.
- Push/notification, moderation, support, observability, and abuse load.
- Regional infrastructure and compliance operations.

Create low/base/high scenarios and enforce server-side global/per-user budgets. The client's daily counter is not a financial control.

## Monetization principles

1. Core nearby discovery and direct messaging should remain useful without payment or AI.
2. Charge for clear optional value, such as additional AI drafting or advanced local organization, not for safety essentials.
3. Avoid dark patterns around consent, quotas, subscriptions, deletion, or reports.
4. Keep virtual credits understandable: show price, consumption rule, expiry/refund policy, and whether failed attempts count.
5. Advertising requires a separate decision and SDK/privacy/security review. No ad SDK belongs in the current AI feature specification.
6. Regional builds may need different stores, payment providers, ad networks, and policy copy.

## Release decision checklist

- Hardware acceptance and reproducible signed release completed.
- Pairing/session security and threat model reviewed.
- Production gateway deployed without provider secrets in clients.
- Privacy/terms/reporting/appeal/age policies published and reflected in UI.
- Data inventory and deletion/retention behavior tested.
- Cost limits, monitoring, incident response, and customer support operating.
- Store metadata and screenshots make no unsupported security, AI, or availability claims.

See [AI_FEATURES_SPEC.md](AI_FEATURES_SPEC.md) for feature-level constraints and [CURRENT_STATE_AND_AUDIT.md](CURRENT_STATE_AND_AUDIT.md) for what is actually implemented.
