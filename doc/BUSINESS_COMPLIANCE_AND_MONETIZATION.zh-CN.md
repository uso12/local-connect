[English](BUSINESS_COMPLIANCE_AND_MONETIZATION.md) | **简体中文**

# Business Notes: Liability, Regulation, Capacity, and Monetization

## 中文摘要

本文是商业与合规研究，不是法律意见，也不代表当前代码已经满足任何地区的发布要求。正式上线前必须针对目标地区取得法律、隐私、安全、税务和应用商店政策方面的专业复核。

主要原则：

- 离线近场通信是产品核心；账号、云匹配和付费 AI 不得成为基础 P2P 的依赖。
- 上线前需完成主体/开发者账号、隐私政策、用户条款、举报申诉、年龄政策、数据清单、保留/删除、事件响应和安全审查。
- 美国、欧盟英国、中国大陆应视为不同合规与运营范围，不能默认共用同一网关、广告 SDK、数据保留或跨境方案。
- “一百万用户”必须拆成 MAU/DAU、峰值并发、AI token、媒体存储/流量、留存、监控、审核与客服等可计算变量，并设置服务端预算。
- 基础发现和直连消息应保持可用；收费只针对明确的可选价值，安全能力不应成为付费墙。
- 广告、积分和订阅需要单独的 SDK/隐私/商店政策审查，不属于当前已实现范围。

当前原型还不能声称已完成身份验证、完整加密、生产审核、地区合规或可发布签名流程。

> **Doc status: CURRENT / business & compliance planning reference.**
> **Written: 2026-07-18, from strategy discussion (Claude, claude-fable-5).**
> **Nature:** planning notes, **not legal advice**. Every regulatory claim below must be
> confirmed by counsel (one US, one PRC — they are different worlds) before launch.
> All numbers are order-of-magnitude estimates with stated assumptions; re-run them with
> real telemetry.
> **Companion docs:** product/AI feature design in [AI_FEATURES_SPEC.md](AI_FEATURES_SPEC.zh-CN.md);
> engineering state in [CURRENT_STATE_AND_AUDIT.md](CURRENT_STATE_AND_AUDIT.zh-CN.md).

---

## 1. Background and strategy decisions

- **Two-build strategy (core decision).** The global build stays genuinely serverless
  (BLE + Wi-Fi Direct, data on device — this is the brand and the GDPR asset). Mainland
  China requires a **separate China flavor** with real-name login, server sync of content,
  mainland hosting, and a licensed domestic AI model. One codebase, two builds, geo-split
  distribution, *different consent screens* — the two products make opposite privacy
  promises and must never share copy.
- **OpenAI Build Week (July 2026) IP status:** per the official Devpost rules, submissions
  remain the entrant's IP. OpenAI receives only a non-exclusive license to judge the entry
  plus promotional rights (name/likeness, 3 years). No restriction on the entrant
  commercializing afterward. Entering does not encumber the startup. (Repo visibility
  choice: public, or private shared with testing@devpost.com and build-week-event@openai.com.)
- **Launch order:** US → EU (minus UK) → UK after Online Safety Act work → mainland China
  only as the redesigned variant, if ever. Do not softly drift into Chinese users on the
  serverless build.

## 2. Universal liability hedges (before any launch, anywhere)

1. **Entity first.** Never ship under a personal name. Delaware C-Corp (if fundraising) or
   LLC (solo). The entity owns the app, store listings, accounts, API keys.
2. **Contract stack:** ToS (limitation of liability, warranty disclaimers, user
   indemnification; US: arbitration clause + class-action waiver), accurate Privacy
   Policy, Community Guidelines, and an explicit **assumption-of-risk clause for
   real-world meetings** ("no background checks" — standard dating-app language; in-person
   harm is the #1 liability vector for a proximity app).
3. **18+ only at launch.** Store rating 17+/18+, ToS age term, onboarding gate. Ducks
   COPPA, grooming/CSAM exposure, children's codes (UK/EU), and China's minor regime.
4. **Insurance** once the entity exists: tech E&O + cyber first; general liability; D&O
   when investors arrive.
5. **Document the architecture as a safety feature** (data minimization by design, no
   central content store): it is a GDPR Art. 25 asset, a smaller breach surface, and less
   to subpoena.
6. **Never overclaim safety** (FTC deception risk). The audit honesty rule doubles as
   legal protection: "AI-assisted review of reported content" — yes; "we keep you safe" — no.

## 3. United States

- **Section 230** shields the developer from liability for user-to-user content; the P2P
  design means we don't even host it. Keep the report-judge flow **user-initiated**, not
  proactive monitoring, to stay in classic intermediary posture.
- **CSAM is the sharp edge.** Once the cloud report-judge pipeline can put reported media
  in front of our systems, we can acquire "actual knowledge" → **mandatory NCMEC report**
  (18 U.S.C. § 2258A). A written workflow (detect → preserve → report → never
  redistribute) must exist **before** the report feature ships. Per-violation fines.
- **State privacy laws** (CCPA/CPRA etc.): mostly out of scope early (volume thresholds),
  but disclosures about sending reported excerpts/profile text to OpenAI must be accurate.
- **DMCA agent** registration (~$6) once users share media. Apple/Google UGC rules require
  report + block + filter mechanisms — already in the product spec.

## 4. Mainland China

### 4.1 Why the serverless build cannot ship there

- 实名制 (real-name) is mandatory for social/messaging; random peerIds structurally fail it.
- Unmonitored P2P communication is itself the sensitive category (precedent: AirDrop
  "everyone" restricted; Bridgefy-type mesh apps unavailable). Political-risk category —
  and potentially **personal** risk for an identifiable individual developer.
- OpenAI doesn't serve mainland China, and public-facing AI must use filed (备案) models.
- PIPL forbids quietly routing Chinese users' content to a US API.
- Distribution needs a local entity + ICP/app 备案; stores also expect 软著 (software
  copyright certificate).

### 4.2 The store-and-forward redesign (China flavor)

Offline P2P chat still works; all content is logged on-device and **synced to mainland
servers as soon as connectivity exists**, scanned by a moderation API, tied to a
real-name-bound account, retained for a fixed window, then hard-deleted. This moves the
app from "unmonitorable mesh chat" (prohibited) to "IM with delayed sync" (reviewable).

- **Freshness lock (required):** offline chat only works if the account synced within the
  last N hours (24–72h). Past that, new offline conversations are disabled until
  check-in. Converts "offline forever" into "offline briefly, always eventually
  auditable" — directly answers the AirDrop/Bridgefy concern.
- **The real gate:** a stranger-discovery chat app has 舆论属性/社会动员能力 → CAC/public-
  security **security assessment** (2018 rules) of exactly this offline mechanism before
  launch. No precedent exists for an offline-first hybrid; treat as plausible, not proven.
  PRC counsel pre-consultation is non-negotiable.

### 4.3 Retention: logs vs. content (they are different obligations)

| Data | Retention | Basis |
| --- | --- | --- |
| Identity/login/connection/sync logs (metadata) | ≥ 6 months | Cybersecurity Law Art. 21 (网络日志 = technical logs, **not** message content) |
| Message text + images (synced content) | 60–180 days, then hard-delete | ICP Measures (互联网信息服务管理办法) Art. 14 sets the 60-day content-records baseline; private-IM windows are assessment-driven practice, not a single statute |

Design consequences: **two physically separate stores with separate expiry jobs** (a log
job must never extend content retention); after content expires, the metadata that a
message existed still survives to 6 months — the privacy policy states both numbers.
PIPL pushes prompt deletion after the mandate: "kept exactly as long as law requires,
then deleted" is both compliant and the best available privacy story in that market.

### 4.4 Purchasable compliance stack (all fee-based APIs)

| Need | Alibaba | Baidu | Others |
| --- | --- | --- | --- |
| Real-name (实名制) | 号码认证服务 (one-tap phone auth — SIMs are already real-name); 实人认证 (ID+face vs. police DB) | 实名认证 APIs | Tencent equivalents |
| Content moderation | 内容安全 (text/image/audio/video, regulator-tuned) | 内容审核 | Tencent 天御, NetEase 易盾, 数美 (易盾/数美 popular with startups) |
| Licensed LLM (swap into `AiGateway`) | 通义千问/Qwen via 百炼 (Model Studio) | 文心/ERNIE via 千帆 (Qianfan) | — |
| Hosting (data localization) | Aliyun mainland regions | Baidu Cloud | Tencent Cloud |

Plus: local entity, ICP/app 备案, 软著, security assessment. The `AiGateway` seam in
[AI_FEATURES_SPEC.md](AI_FEATURES_SPEC.zh-CN.md) §1.1 exists precisely so the China build can
swap OpenAI → Qwen/ERNIE (or on-device) without touching features.

## 5. Europe / UK / rest of world

- **GDPR:** the serverless architecture genuinely shines (most data never leaves the
  device). Still needed: lawful-basis analysis, **DPIA** (stranger proximity + AI
  moderation = higher-risk processing), accurate OpenAI-transfer disclosures (their
  standard DPA covers SCCs), 13–16 age-of-consent variation (mooted by 18+ gate).
- **DSA:** under 45M users the heavy tier doesn't apply; any platform still needs
  notice-and-action (the report flow) and transparent ToS.
- **UK Online Safety Act: applies to user-to-user services regardless of size** — risk
  assessments, children's-access assessment, age-assurance expectations. Legitimate hedge:
  delay UK availability until this work is done.
- **EU AI Act:** our uses are limited-risk → transparency labels ("AI transcript",
  "AI-drafted"), already mandated by the feature spec.

## 6. Capacity & cost model — China build at 1M users

Assumptions (linear scaling; tune with real telemetry): 1M registered → ~200k DAU (20%);
per active user/day ~50 texts (~1 KB stored), ~3 images (~500 KB), ~5 voice notes
(~50 KB opus), ~0.3 videos (~10 MB); content retained 90 days, logs 180 days.

**Storage (90-day steady state):**

| Scenario | Daily ingest | Steady state |
| --- | --- | --- |
| Text + voice only | ~60 GB/day | ~5 TB |
| + images (recommended baseline) | ~360 GB/day | ~33 TB |
| + full videos | ~1 TB/day | ~90 TB |

Logs/metadata: ~5–8 GB/day → ~1–1.5 TB for 6 months; ~1B metadata rows (~1 TB with
indexes). **Biggest lever:** sync video bytes vs. hash + thumbnail only (−60% storage;
whether thumbnail+hash satisfies the assessment is a counsel question).

**Fleet (Aliyun terms):** SLB → 4–6 app/sync servers (8 vCPU/16 GB; ~115 msg/s avg,
~1k/s peak — trivial), PolarDB/RDS + Redis, small MQ + 2–4 moderation workers, OSS with
lifecycle rules (standard → IA at 30 days → delete at expiry), SLS logs, separate expiry
crons for content vs. logs. **~10–15 modest instances + managed services.** No fan-out
delivery load and ~zero egress: recipients already got content via P2P — the server copy
is compliance-only. This is the architecture's quiet economic advantage.

**Monthly cost:** OSS ¥4–11k; compute/DB/MQ ¥12–18k; **moderation API dominates:
¥30–60k** (~600k images + 10M texts + voice minutes per day — negotiate volume pricing
early). Real-name verification ~¥0.5–1 per signup, one-time. **Total ≈ ¥70–130k
(~$10–18k)/month ≈ 1 US cent per registered user per month.** Compliance services cost
several times the infrastructure.

## 7. Monetization

### 7.1 Rules already decided

- **No ad SDK in the current build** (hackathon/demo phase): ads hurt design scoring and
  the privacy story; monetization lives in docs until post-launch.
- Safety/moderation features are **never paywalled** (feature spec §1.3).
- Credits economy stub: jury duty or rewarded actions earn credits; credits fund metered
  AI use. Keeps entry free even if API costs run high; a rewarded view (~$0.02 revenue)
  funding a few GPT calls (~$0.01 cost) closes the loop profitably.
- On-brand alternative to surveillance ads: **local business promotions** (the café hosts
  the meetup, pays to be the sponsored pin on the radar) — contextual, no tracking.

### 7.2 Global build — AdMob

Formula: **revenue/day = DAU × impressions/DAU × eCPM ÷ 1000.** Registered users never
appear in it — DAU is the whole game.

Minimal-distraction load (~2–3 imps/DAU/day: native on radar-idle, 1 exit interstitial,
opt-in rewarded). eCPM reality 2025–26: US/tier-1 native $3–8, interstitial $8–15,
rewarded $15–25; emerging markets ÷ 4–10.

| Audience mix (200k DAU, ~500k imps/day) | Blended eCPM | Monthly |
| --- | --- | --- |
| Mostly US/tier-1 | ~$8 | ~$120k |
| 50/50 tier-1/emerging | ~$4 | ~$60k |
| Mostly emerging | ~$1.5 | ~$22k |

≈ $1.5–7 per DAU per year — normal for a small ad-supported social app. Caveats:
personalized ads need consent flows (Google UMP in EU) that sit awkwardly next to the
privacy pitch; **non-personalized pays 30–60% less** than the table. Doubling ad load
roughly doubles revenue but taxes a product whose pitch is calm and intimacy.

### 7.3 China build — AdMob does not work (no Google Play services)

Equivalent ecosystem (羊了个羊 is the case study: rewarded-video-only monetization via
WeChat's 流量主 system → reportedly millions of RMB/day at viral peak; every ad was the
user *choosing* value-for-attention — exactly our credits model):

| Network | Owner | Notes |
| --- | --- | --- |
| 穿山甲 (Pangle) | ByteDance | Market leader; strongest rewarded eCPM; default first choice |
| 优量汇 (ex-广点通) | Tencent | Powered 羊了个羊 via WeChat 流量主 |
| 快手联盟 | Kuaishou | Good fill in lower-tier cities |
| 百度联盟/百青藤 | Baidu | Search intent; weaker for social |
| 华为 Ads, 小米/OPPO/vivo 联盟 | OEMs | Matter because distribution runs through OEM stores |

Use a **mediation layer** (TopOn or GroMore) across several networks (+20–40% revenue).
Joining requires the same compliance stack as the China build itself: 营业执照 (no
individual devs), app 备案, usually 软著; the ad SDK must be declared in the privacy
filing. Rewarded eCPM for social ≈ ¥20–60. Example: 200k China DAU × 2 rewarded/day ×
¥30 ≈ ¥12k/day ≈ **¥360k/month (~$50k)** — comparable to the global mid case.

Platform note: the WeChat **mini-program** path (羊了个羊's distribution trick) is
largely closed to us — no Wi-Fi Direct, and Tencent review is hostile to stranger-social
inside WeChat. China variant = native app on OEM stores.

### 7.4 Cross-check

Mid-scenario ad revenue (~$60k/mo global or ~¥360k/mo China) covers the China-build
compliance infra (~$10–18k/mo) several times over; the serverless global build costs
almost nothing to run beyond AI API calls. At 1M users the business model is not the
risk — reaching ~200k genuine DAU is.

## 8. Counsel checklist (open questions)

1. US: NCMEC workflow review; ToS/arbitration enforceability; state-law scan at scale.
2. PRC: pre-consultation on the offline-window design + freshness lock; private-IM
   content retention window (60–180d envelope); video bytes vs. hash+thumbnail; entity
   structure (WFOE vs. partner/JV); security-assessment strategy.
3. EU/UK: DPIA sign-off; OSA scoping and UK launch timing; AI Act label audit.
4. Trademark search on "Local Connect" (generic-risk) in target markets.
5. Insurance broker: E&O/cyber quotes once entity exists.
