# Handoff: LocalConnect — Modern UI (full app restyle)

## Overview
LocalConnect is an Android app (Kotlin, classic Views/XML) that started as a Wi-Fi Direct /
BLE speed-test tool and is pivoting to a near-field, offline dating app. This handoff
covers the full modern restyle: home/discover screen, peer detail, connecting ceremony,
chat, profile editor, settings sheet, and a merged Diagnostics console that keeps the
old speed-test tooling one tap away (and one hidden row away from a clean release build).

Target codebase: `Local Connect/app/` — Android XML layouts + Kotlin activities
(`MainActivity`, `HostActivity`, `ClientActivity`, `ChatActivity`, `ProfileActivity`).
Recreate these designs there using Android idioms (themes/styles, drawables, Material
components where sensible). The chosen lead direction is **1a "Ember"** (card stack +
aurora glow); 1b (Radar) and 1c (Editorial) are alternates kept for reference.

## About the Design Files
The files in `design_files/` are **design references created in HTML** — they show the
intended look and behavior, they are not production code. Do not port the HTML/CSS
directly; recreate the screens in the Android project's existing environment.

- `design_files/Modern UI Mockups.html` + `modern-ui.css` — the canvas of all 9 screens.
  Open in a browser. Toolbar toggles EN/中文 copy and the accent color (violet is default).
- `design_files/Modern UI Mockups (standalone).html` — same thing, single-file, offline.
- `tokens/*.css` + `styles.css` — the design-token source of truth (values repeated below).

## Fidelity
**High-fidelity.** Colors, type sizes, radii, spacing, and copy are final. Recreate
pixel-perfectly within Android conventions (dp ≈ px here; the mockups are drawn at
412×892 dp, standard Android reference size).

## Design language in one paragraph
Dark-first, warm near-black surfaces separated by **tone steps, not shadows** ("以色代影").
One violet accent used as a gradient on primary actions. Fully-rounded pill buttons.
System font only (Roboto), CJK-aware. Lucide icons (https://lucide.dev — use the
`lucide-android` artifact or export the SVGs to vector drawables), never emoji.
Motion limited to three families: shared-element page transitions, card drag/spring
physics, press micro-feedback. No idle/looping decoration.

## Design tokens

### Color (dark theme; this app is dark-only)
Base palette:
- `black-1` `#0E0D12` — app background (windowBackground)
- `black-2` `#17151E` — card surface
- `black-3` `#1F1C28` — elevated surface / incoming bubble
- `black-4` `#1B1723` — profile canvas panel
- `black-5` `#14111B` — input field fill
- `line-1` `#3B3348` — panel stroke · `line-2` `#30293B` — field stroke (1dp)
- `white-1` `#F5F3F8` — primary text · `white-2` `#F8FAFC` — headlines
- `grey-1` `#A9A4B8` — secondary text · `grey-3` `#6E6880` — tertiary · `grey-4` `#7C738E` — placeholder
- `violet-1` `#C7B9FF` — light accent (eyebrow labels, prompt questions)
- `violet-2` `#8A6BFF` — primary accent · pressed `#7A58F0`
- success `#4ADE80` · warning `#FBBF24` · danger `#FB7185`

Accent gradient (all primary buttons, outgoing bubbles, send button):
`linear-gradient(135deg, #9D7BFF 0%, #7A58F0 100%)`.
Alternate accents explored (tweakable, not chosen): rose `#F06BA8`
(grad `#FF85BC→#E0508F`), teal `#3FC3B2` (grad `#5ADCCB→#2BA898`).

Aurora glow (discover + connecting screens): a ~560×420dp radial gradient pinned
top-center, `radial-gradient(closest-side, rgba(138,107,255,0.28), transparent 70%)`.

### Typography (system font / Roboto; no custom typeface)
- Display 28sp/700 — name+age on cards (mockups push to 34px on the photo card; 46px on Editorial)
- Title 20sp/600 · Body 16sp/400 (never under 15sp) · Caption 13sp/500
- Eyebrow label 11sp/600, UPPERCASE, letter-spacing 0.08em, color `violet-1`
- Mono (`ui-monospace`/`monospace`) for diagnostics numbers, dBm, pairing metadata
- Line-height 1.4

### Shape
- Canvas panel 28dp · cards 20dp (photo cards 24dp in mockups) · fields 16dp ·
  images-in-cards 16dp · bubbles 18dp (6dp on the grouped corner) · buttons = pill (999dp)
- Borders 1dp. No shadows except `0 8dp 24dp rgba(0,0,0,0.35)` for controls floating
  over full-bleed photos, and `0 8dp 28dp rgba(138,107,255,0.35)` under the primary CTA.

### Spacing scale
4 / 8 / 12 / 16 / 20 / 24 / 32 / 48 / 64 dp. Screen gutter 20dp; card padding 16–18dp.

### Motion
- easing standard `cubic-bezier(0.4,0,0.2,1)`; spring/overshoot `cubic-bezier(0.34,1.56,0.64,1)`
- durations: micro 120ms · base 200ms · page transition 320ms · press scale 0.97

## Screens

### 1. Discover — home screen (replaces MainActivity's menu)
The app opens straight into Discover; the old "host / client / profile" main menu is gone.
- Top app bar (20dp gutter): wordmark (24dp mark + "LocalConnect" 17sp/700), spacer,
  a "Discoverable" status chip (pill, `rgba(23,21,30,0.8)` fill, 1dp `line-2` stroke,
  7dp green dot), and a 40dp round settings icon button (`black-3` fill, `line-2` stroke).
- Status chip on the photo card (top-left): pre-match it shows **people count only**
  ("3 people nearby" / "附近 3 人", users icon). **Never show distance/RSSI before both
  users accept the connection** — see Privacy rules below.
- Card stack fills the body (20dp side margins): two "ghost" cards behind
  (`black-3`, 1dp `#262130` stroke, rotated ±1.5–2.5°, offset 5–10dp), the front card
  is a full-bleed photo, radius 24dp, with a scrim
  `linear-gradient(180deg, rgba(14,13,18,0.28), transparent 26% 46%, rgba(14,13,18,0.92) 88%)`.
- On the card bottom: name 34sp/700 white + age 400 at 75% white; below it a translucent
  "prompt strip" (fill `rgba(23,21,30,0.72)`, 1dp `rgba(255,255,255,0.08)` stroke,
  radius 16dp): question in eyebrow style (10.5sp, uppercase, `violet-1`), answer 15sp `white-1`.
- Action row: 58dp round "skip" (X icon, `black-2` fill, `line-1` stroke) + a full-width
  pill "Say hi / 打招呼" with heart icon, accent gradient, violet glow shadow.
- Bottom tab bar: 2 tabs (Discover=radar icon, Me=user icon), 22dp icons, 11sp/600
  labels, active = accent, 1dp top border `#221D2C`.
- Aurora glow behind the top half.

### 2. Peer detail (replaces the preview dialog)
Full-screen scrollable: 330dp cover photo with scrim, back button floating top-left
(40dp round, `rgba(23,21,30,0.7)`), name+age overlaid bottom-left. Then, 20dp gutter:
"About me" eyebrow + 16sp body; chip row (briefcase/school/pin icons); a prompt card
(`black-2` fill, `line-2` stroke, radius 20dp, eyebrow question + 17sp/500 answer);
a second photo (radius 16dp). Bottom action row: skip + "Make a connection / 发起连接"
(same styles as Discover). Age line reads "27 · nearby" — no distance pre-match.

### 3. Connecting ceremony (new screen; wraps the whole BLE→credential→socket pipeline)
Centered column, aurora at top:
- Two 92dp avatars joined by a dashed 84dp line with a pulsing accent dot.
- "Making your direct link / 正在建立直连" 24sp/700; subtitle 14sp `grey-1`:
  "Check that both phones show the same code".
- 6-digit pairing code: 44×58dp cells, `black-2` fill, `line-1` stroke, radius 14dp,
  28sp/700 mono. (Derive the code on both ends from a hash of the session credentials
  so it matches — it's a confirmation ritual, not an input.)
- 3 checklist steps (26dp round icon chips):
  1. "Found each other" — done (green on `rgba(74,222,128,0.14)`), sub in mono: "BLE · -54 dBm"
  2. "Securing the channel" — active (accent on `rgba(138,107,255,0.18)`), sub:
     "Keys exchanged on-device · ports randomized"
  3. "Checking the link" — pending (`black-3`/tertiary), sub: "Quick speed check —
     unlocks voice & 1080p video". **This is where the speed test lives in the user flow**:
     run the existing quick throughput/RTT check silently here and store the result as
     the session's capability profile.
- Footer: shield icon + "Everything travels device to device. Nothing touches the internet."

### 4. Chat (restyle of ChatActivity)
- Header: 40dp avatar, name 16sp/600 + 8dp green presence dot, status line 12sp
  "Connected · direct link / 已连接 · 设备直连"; phone / video / overflow as 40dp round
  icon buttons. 1dp bottom border `#221D2C`. No debug/protocol text anywhere in the
  transcript (route it to Logcat / Diagnostics).
- System notices as centered pill "syslines" (12sp, `black-2` fill, `line-2` stroke),
  e.g. moderation notice with shield icon.
- Bubbles: max-width 76%, 15.5sp, padding 10×14dp, radius 18dp with 6dp grouped corner
  (consecutive same-sender bubbles share the tight corner). Incoming `black-3`/`white-1`
  (left), outgoing accent-gradient/white (right). Media bubbles: 4dp padding, image
  200×150dp radius 14dp; video adds centered 40dp play chip + mono duration badge.
  Voice: play icon + waveform bars + mono duration. Timestamps 10.5sp `grey-3` after
  each group; day divider centered 11.5sp.
- Composer: plus icon, pill input (44dp, `black-5` fill, `line-2` stroke, 15sp,
  placeholder `grey-4`), 44dp round gradient mic/send button. 1dp top border.

### 5. Profile editor (restyle of ProfileActivity)
Title "My profile / 我的主页" 24sp/700 with privacy subtitle 12.5sp ("Stays on this
phone · sent directly after pairing"); gradient "Save" pill top-right.
Sections (16dp gaps), each with an eyebrow label:
- **Vitals**: one `black-2` card (radius 20dp), rows 15sp with leading 17dp icon +
  chevron, 1dp `#241F2E` row dividers. Empty rows show placeholder color.
- **Photos & videos**: 2-column grid, 10dp gap, 4:5 tiles radius 16dp; first tile has
  a "Cover" pill tag; "Add · up to 6" tile is 1.5dp dashed `line-1` border.
- **Prompts**: answered prompt as a card (eyebrow question + 17sp/500 answer);
  "Add a prompt · up to 10" as a dashed pill row.
Bottom tab bar as on Discover (Me active).

### 6. Settings bottom sheet
Standard bottom sheet: `black-2`, top radius 28dp, grab handle 40×4dp. Rows 15.5sp with
19dp leading icon, 1dp `#241F2E` dividers:
- "Let others discover me" (radar icon) — switch, on = accent track
- "Strict mode" (shield icon, "On-device keyword screening") — switch
- "Language" (languages icon) — value + chevron
- "Diagnostics & speed test" (wrench icon, "Throughput, latency, RSSI, logs") —
  amber mono `DEV` chip + chevron. **Release build: hide this one row only**
  (`BuildConfig.DEBUG` guard); everything else ships as-is.
Switch spec: 46×28dp pill, off `black-5`/`line-2` with `grey-3` thumb; on accent with white thumb.

### 7. Diagnostics console (merges HostActivity + ClientActivity speed tooling)
Reached only from the Settings DEV row. App bar: back, "Diagnostics" 19sp/600, amber
`DEV` chip, export/download icon. Body = stacked `black-2` cards (radius 20dp, eyebrow
headers), all numbers in mono:
- **Live signal**: 4-stat grid — RSSI dBm, link Mbps, band GHz, RTT ms (17sp mono values,
  10.5sp uppercase captions).
- **Throughput**: pill test buttons (Latency / Down / Up / Full — Full is gradient);
  live bar chart (accent gradient bars, 96dp tall); mono summary line
  "↓ avg 42.3 · p10 31.6 · max 58.1 Mbps".
- **Capability**: rows with status icon (green check / amber timer), 14sp title +
  12sp mono-ish note, e.g. "1080p live video — Floor ≥6 Mbps · RTT <400 ms".
- **Records**: mono 11sp log lines + "Export CSV" link (accent).
A full-width segmented control at top switches transport: "Wi-Fi Direct | Google Nearby"
(pill segments, active = `black-3` + `line-1` stroke).

## Privacy rules (behavioral requirement)
1. Pre-match, the UI may show **only the count** of nearby people ("3 people nearby"),
   plus names/profiles. Never RSSI, dBm, or estimated meters.
2. RSSI stays internal: keep collecting it for sorting/de-dup, just don't render it.
3. "Both ends accepted" = host-side accept gate on the BLE credential characteristic
   (client's "Say hi" writes a like characteristic; host refuses credential reads until
   its user accepts). Only after that may distance ("~12 m") appear — e.g. in the chat
   header area or match screen.
4. dBm/meters remain visible inside Diagnostics (DEV-gated) only.

## Interactions & motion
- Card stack: horizontal drag with spring settle (`ease-spring`, 320ms); skip flings
  left, "Say hi" pops the heart (scale 1→1.15→1, 320ms spring) then advances.
- All buttons: press scale 0.97, 120ms.
- Screen changes: shared-element where a photo persists (card → peer detail → chat
  avatar), otherwise 320ms fade/slide.
- Connecting steps tick sequentially; the pulse dot travels the dashed link
  (this is the one permitted "waiting" animation).
- Locale: every string exists in zh (default) and en — see `values/strings.xml` and
  `values-en/strings.xml` in the codebase; new strings introduced by this design are
  in the mockup's `data-en`/`data-zh` attributes.

## State management (suggested)
- `DiscoverViewModel`: `nearbyCount: Int`, `peers: List<PeerProfile>` (no distance field
  exposed), `discoverable: Boolean`.
- `ConnectionViewModel`: `stage: Found | Securing | LinkCheck | Ready`,
  `pairingCode: String(6)`, `capability: {voiceOk, video1080Ok, mbpsDown, rttMs}`.
- Chat: existing pipeline; add `capability` to gate call buttons.
- Diagnostics reuses existing speed-test state as-is, restyled.

## Assets
- App/wordmark icon: `assets/icon-mark.svg`, `assets/app-icon.svg` (violet rounded-square mark).
- Icons: Lucide (`radar, user-round, settings, x, heart, bluetooth, wifi, battery-full,
  users, arrow-left, briefcase, graduation-cap, map-pin, check, lock, gauge, shield-check,
  phone, video, ellipsis, play, plus, mic, image-plus, chevron-right, languages, wrench,
  eye-off, download, timer`). Export as vector drawables or use a Lucide Android lib.
- Photos in mockups are Unsplash placeholders — replace with user content.

## Files
- `design_files/Modern UI Mockups.html` — all 9 frames (1a–1c home options; 2a–2f flow)
- `design_files/modern-ui.css` — mockup stylesheet (component-level values live here)
- `design_files/Modern UI Mockups (standalone).html` — single-file offline version
- `design_files/styles.css` + `design_files/tokens/*.css` — token source of truth
- `design_files/readme.md` — the design system's own documentation
