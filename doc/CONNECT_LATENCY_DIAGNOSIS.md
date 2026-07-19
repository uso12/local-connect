**English** | [简体中文](CONNECT_LATENCY_DIAGNOSIS.zh-CN.md)

# Why Connecting Feels Slow — Diagnosis & Fix (2026-07-16)

> Scope: the on-demand connect flow (radar tap → chat). Written after tracing the full
> pipeline in `ClientActivity`, `HostActivity`, `WifiDirectTransport`, `GroupJoiner`,
> `BleScanner`, `BleHostAdvertiser`, and reviewing the uncommitted changes on
> `fix/phase2-device-regressions`.

## 1. The core misunderstanding

Physical distance is irrelevant to connect time. Two phones touching each other get the
same latency as two phones 10 m apart, because **nothing in the pipeline is
radio-strength-limited**. The time goes to serial protocol round trips, fixed `postDelayed`
waits, BLE address-rotation rescans, and — worst of all — **two human approval gates**.
Signal bars don't make any of those faster.

## 2. Where the time actually goes (measured against the code)

Radar tap → chat crosses **13 sequential stages**. Best-case timeline with zero glitches:

| # | Stage | Code | Cost |
|---|-------|------|------|
| 1 | BLE GATT connect + write request to peer's presence server | `sendHostRequest` | ~1.5–3 s |
| 2 | **Peer reads request and taps Accept** | `MainActivity.onHostRequested` | human, 2–10 s |
| 3 | HostActivity launch + stale-P2P cleanup | `clearStaleP2pState`, 500 ms settle | ~0.7 s |
| 4 | `createGroup` (2.4 GHz pinned, BUSY retries ×1.2 s backoff) | `createGroupWithRetry` | 1–3 s (worst ≫10 s) |
| 5 | Fetch group credentials, restart BLE advertiser as HOST role (new random MAC) | `armBlePayload` | ~0.5–1 s |
| 6 | Client fixed wait after request delivered | `sendHostRequest` line ~518 | **2.0 s, hardcoded** |
| 7 | Client rescans for HOST-role advertisement (3 s window, **1 s idle between rounds**) | `rescanDirectTarget` | 1–8 s |
| 8 | GATT connect + credentials-only read | `fetchCredentialsOnly` | ~2 s; on miss retry after **1.5 s** |
| 9 | Join via `WifiNetworkSpecifier.requestNetwork` | `GroupJoiner.join` | see §3 |
| 10 | **System "device to connect" dialog on client** | Android platform | human, 2–5 s |
| 11 | Platform scans for the SSID, associates, provisions | Android platform | 3–8 s |
| 12 | TCP route probe (up to N candidates × 900 ms) | `confirmHostRoute` | 0.3–2.7 s |
| 13 | Signal channel + enter-chat handshake | `SignalChannel` | ~0.5 s |

**Machine time alone is ~15–25 s; with the two human gates a normal run is 25–40 s.**
The 45 s `DIRECT_TOTAL_BUDGET_MS` is regularly close to exhausted, which is why marginal
runs feel like they "barely make it" or die at the deadline.

## 3. The single biggest structural problem: the specifier join (stages 9–11)

The client joins the host's group as a plain Wi-Fi network via `WifiNetworkSpecifier`.
That path has two built-in costs:

1. **The system dialog is unavoidable and unskippable.** Android only waives the
   specifier approval dialog for an SSID the user previously approved *for the same app* —
   but `generateSessionCredentials()` creates a **random SSID + passphrase per host
   session** (`DIRECT-LC-XXXX`). The approval cache can never hit. Every single connect,
   forever, shows the dialog.
2. **The specifier path is slow by design.** The platform runs its own full Wi-Fi scan
   to find the SSID before it even shows the dialog entry, then associates and provisions.
   That's the 3–8 s of stage 11, on top of the human tap.

Yet Android has a documented API-29+ path that skips all of it:
`manager.connect(channel, WifiP2pConfig.Builder().setNetworkName(ssid).setPassphrase(pass).build())`
joins an **existing** P2P group directly — no peer discovery, no group-owner-side
confirmation, **no system dialog**, and it does not hijack the phone's infrastructure
Wi-Fi the way the specifier bind does. We already require API 29+ for joining
(`client_android_q_required`), and we already transmit exactly the needed SSID+passphrase
over BLE. Everything for the fast path is already in place; it just wasn't used.

## 4. Secondary losses: hardcoded pacing on the client

All in `ClientActivity`, all serial, all on the critical path:

- **2,000 ms** dead wait after the request is delivered, before the first host poll.
  The scan-first design makes early polling harmless (a scan that sees no HOST-role
  advertisement just re-arms) — the pause buys nothing.
- **1,000 ms** idle between rescan rounds while the host may already be advertising.
- **1,500 ms** `DIRECT_RETRY_MS` after a credential-less read.

Together these add ~3–5 s of pure sleep to a typical run.

## 5. What this branch's earlier changes do (and don't)

The uncommitted diff (`GroupJoiner.JoinState`, ceremony status wiring,
`requestNetwork` exception guard) plus commits `6cffc60` (role-aware discovery) and
`7f31f1f` (media off control lane) are **correctness and visibility work**: the join can
no longer hang silently, dead addresses are avoided, the user sees which stage is active.
All worth keeping — but none of it shortens the critical path. The flow is exactly as
slow as before; it just narrates the wait better. That's why the branch didn't make
connecting feel smoother.

## 6. Fix plan

### Implemented now

1. **Pacing cuts**: post-delivery wait 2,000 → 400 ms; inter-rescan idle 1,000 → 400 ms;
   `DIRECT_RETRY_MS` 1,500 → 800 ms. *Expected effect: −3 s typical.*

### Implemented, then reverted by product decision (2026-07-16)

A **P2P credentials fast-join** (`WifiP2pConfig.Builder().setNetworkName().setPassphrase()`,
API 29+) was implemented and then removed the same day: it eliminates the client-side
system dialog entirely, and the product decision is that **joining must keep a
human-in-the-loop confirmation on the client**. The specifier path's system dialog
currently serves as that confirmation. If a future in-app consent step replaces it, this
fast-join is the right transport underneath it. Design that was verified to compile:
`WifiDirectTransport.joinGroupByCredentials(ssid, pass)` (plain `manager.connect` with the
credentials config, reported through the existing `onGroupOwnerIp` path), tried first by
`joinWithCredentials` with a 9 s timeout falling back to `GroupJoiner`, plus a
two-consecutive-failures preference flag that routes fast-join-hostile devices straight
to the fallback.

### Recommended next (not in this change)

3. **Pre-warm the group during consent.** Start `createGroup` when the request arrives,
   not after Accept — group formation runs in parallel with the human reading the
   request card (stages 2–5 collapse into stage 2). Needs a teardown path for rejected
   requests; medium risk, ~3–5 s win.
4. **Per-install (instead of per-session) group credentials** would additionally let the
   specifier-fallback approval cache hit on Android 11+. Privacy trade-off (stable SSID
   = trackable identifier); only worth it if fast-join proves unreliable in the field.
5. **Instrument the stages.** `logDirectState` already timestamps client stages; add the
   same on the host (`accept → group formed → creds armed`) and log a one-line summary
   at chat entry so future regressions are measurable from logcat instead of felt.

## 7. How to verify

Both phones, debug build, `adb logcat -s LocalConnect.Direct`:

1. Radar tap on phone A targeting phone B, accept on B, time to chat. Repeat 5×.
2. Expect: no system Wi-Fi dialog on A; `state=host_route_ready` within ~8–12 s of
   accept (was ~20–30 s); no run near the 45 s budget.
3. Regression check: force fast-join failure (set the skip flag / test on a non-Xiaomi
   device) and confirm the specifier fallback still connects.
