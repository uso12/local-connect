# LocalConnect Design System

## What this is
LocalConnect ("LocalConnect 测速" internally, i.e. "LocalConnect Speed Test") is an
Android prototype that connects two phones **directly, with no router and no
internet** — Wi-Fi Direct / Google Nearby for the data link, BLE for discovery and
pairing. It began as a pure network-testing tool (throughput, latency, RSSI) and, as
of "V4", is growing a **near-field dating app** on top of that link: a profile page,
BLE-based "people nearby" discovery, a 6-digit pairing ceremony, and a chat with
text/voice/image/video messages plus live audio/video calls — all peer-to-peer, all
on-device, nothing touches a server.

The product is genuinely mid-pivot: the shipped screens are still the "engineering
tool" UI (plain Material3 defaults, hardcoded debug colors), but the team has written
a detailed internal redesign brief — `UI_REDESIGN_PLAN.md` — that specifies the
target visual language: an Apple-restrained, Hinge/Tinder-adjacent dark UI. **This
design system builds out that target language**, not the current debug screens, since
the plan is the explicit, deliberate direction and the current screens are labelled
as the thing being replaced.

## Sources
- Attached codebase: `Local Connect/` (mounted via Import), an Android/Kotlin/Gradle
  project. Key files referenced while building this system:
  - `Local Connect/README.md` — architecture & experiment protocol
  - `Local Connect/UI_REDESIGN_PLAN.md` — **primary source for the visual language**
    (color, type scale, shape, motion) — everything in `tokens/` traces back to this
  - `Local Connect/app/src/main/res/layout/*.xml` — current (pre-redesign) screens:
    `activity_main.xml`, `activity_profile.xml`, `activity_chat.xml`,
    `dialog_profile_preview.xml`, `item_message.xml`
  - `Local Connect/app/src/main/res/drawable/*.xml` — current shape drawables
    (`bg_profile_canvas.xml`, `bg_profile_field.xml`, `bg_bubble.xml`) and the launcher
    glyph (`ic_launcher_foreground.xml`)
  - `Local Connect/app/src/main/res/values/strings.xml` +
    `Local Connect/app/src/main/res/values-en/strings.xml` — all product copy, in
    Simplified Chinese (default) and English
  - No Figma file, no slide deck, and no logo/brand asset were attached.
- No public repo URL or Figma link was given — this system was built entirely from
  the mounted local folder above.

## Index
- `styles.css` — root stylesheet, `@import`s everything under `tokens/`
- `tokens/` — `colors.css`, `typography.css`, `spacing.css`, `shape.css`, `motion.css`
- `assets/` — `icon-mark.svg` (transparent glyph), `app-icon.svg` (glyph on its
  rounded-square background) — see Iconography below
- `guidelines/` — foundation specimen cards (`.html`, shown in the Design System tab)
- `components/core/` — Button, IconButton, TextField, Toggle, Chip, Card, Avatar,
  PairingCodeBadge, MessageBubble, PromptCard
- `ui_kits/localconnect-app/` — click-through recreation of the target app: Discover
  card stack → profile detail → connecting ceremony → chat
- `SKILL.md` — portable skill file for Claude Code / other agent contexts

## Content fundamentals
- **Locale**: Simplified Chinese is the source locale; English is a parallel
  localization, not a translation afterthought — copy in both reads like it was
  written natively, not machine-translated. Author copy in Chinese first when the
  audience is the app's real (Chinese) test users; use the English strings as the
  register/tone reference for design-system prose.
- **Address**: second person, direct and instructional — "先填「我的主页」→ 「作为主机」" ("Fill in your profile first → tap Host"). English mirrors this: "Fill this before chat", "Connect to the host hotspot first." No "we/our" corporate voice.
- **Tone**: plainspoken and technical-honest, not salesy. The app tells users exactly
  what's happening and why, including uncomfortable truths — the empty-bio state
  reads "This person has not written anything yet" (mildly wry, not cutesy), and
  moderation is disclosed plainly: "messages are checked on device (keyword rules)".
  Nothing is hyped; nothing oversells the product.
- **Casing**: sentence case throughout, including buttons ("Enter chat", "Join and
  chat"). Section eyebrows in the redesign plan are the one deliberate exception —
  short all-caps labels with letter-spacing (e.g. "ABOUT ME"-style headers), used only
  as block dividers, never as running text.
- **Emoji**: used sparingly today as *functional icon substitutes* on buttons/messages
  — 💬 (enter chat), 🎤 (voice), 📷/📹 (photo/video), ✅ (success state), ❌ (failure),
  ⚠️ (content warning). The redesign plan replaces these with a real icon system (see
  Iconography) — emoji-as-icon is a known stopgap, not the intended long-term look.
  Emoji as *expression* (in running copy) does not appear.
- **Error/status copy**: specific and actionable, never a bare "Error." e.g. "Video
  file unavailable or not fully received yet", "Peer address is not ready yet. Try
  again in a second." Status lines explain *what to do next*, not just what broke.
- **Privacy framing is a recurring beat**: copy repeatedly reassures that data never
  leaves the two devices — "所有数据只在两台设备间传输，不经过互联网，完全可在断网环境下使用" ("All data travels only between the two devices, never through the internet"). Any
  new copy for this product should keep surfacing that guarantee near connection/
  privacy moments.
- **Content moderation is disclosed, not hidden**: blocked-message and blurred-image
  states are shown to the user in plain language rather than silently dropped
  ("Blocked a suspicious harassment message"), reinforcing the honest, unflashy tone.

## Visual foundations
Everything below encodes `UI_REDESIGN_PLAN.md` §二 (design language) plus concrete
values still visible in the current layouts/drawables — see inline citations to
token files.

- **Color**: dark-first (the plan calls dating apps "night-first" — evenings are peak
  usage). Warm near-black background `#0E0D12`, two tone-steps up for surfaces
  (`#17151E`, `#1F1C28`) — depth comes from *tone*, not shadow. Exactly **one** accent
  color, a warmed violet `#8A6BFF` (up from a colder `#7C4DFF` seen in the old debug
  UI), reserved for the primary CTA, progress, and selection states only. Functional
  colors (success/warning/danger) appear only in system/moderation messages, never as
  decoration. Text is a 3-step grey ramp, light-on-dark (`#F5F3F8` → `#A9A4B8` →
  `#6E6880`). See `tokens/colors.css`, "Colors" cards.
- **Type**: no custom typeface — deliberately the OS system font (Roboto / SF),
  imitating Apple's restraint by leaning entirely on a strict size/weight scale
  instead of font personality: Display 28/700 (name·age on a card), Title 20/600,
  Body 16/400 (body text is never smaller than 15), Caption 13/500, and an all-caps
  tracked Label 11/600 used as a Hinge-style section eyebrow ("ABOUT ME"). Line height
  1.4 throughout. See `tokens/typography.css`.
- **Spacing**: an 4px-rooted but non-strict scale actually in use in the shipped
  layouts — 4/8/12/16/20/24/32/48/64 — not a rigid 8pt grid (note the plan explicitly
  forbids snapping to 4/8px defaults when the source uses a different number; several
  of these differ from a "clean" 8pt multiple, e.g. 20dp screen padding, 14dp/18dp card
  padding — kept as-is). See `tokens/spacing.css`.
- **Shape**: rounded and stacked, radius scales by container size — canvas panel
  28px, card 20px, input field 16px, photo-in-card 16px, message bubble 18px, and
  every button fully pill-shaped (`radius: 999px`). See `tokens/shape.css`.
- **Depth / shadow**: shadows are almost entirely avoided by design — the plan states
  layering should come from surface tone steps, not shadow ("以色代影"). The one
  exception is a soft floating shadow for controls that sit directly on top of
  full-bleed photography (e.g. a mini local-video tile), where a tone step alone
  isn't legible against a photo.
- **Backgrounds / imagery**: full-bleed photography is central to the target design —
  the Discover screen is a stack of full-bleed profile photo cards (Tinder-style),
  each with a bottom gradient scrim for name/age legibility over the image, not a
  card-on-card-on-background composition. No illustrations, no repeating patterns or
  textures, no decorative gradients elsewhere — gradients are functional (scrims)
  only, never brand decoration.
- **Animation**: intentionally minimal — exactly three animation families and nothing
  else ("宁缺毋滥" — better absent than superfluous): (1) page transitions via shared
  element (a list avatar grows into the full detail photo), (2) card physics — the
  discover-stack drag-and-release uses a spring, not an ease curve, so it visibly
  overshoots/settles, (3) micro-feedback — a like button "heartbeats" (scale pulse),
  buttons compress to 0.97 scale on press. No idle/looping decoration, no fade-heavy
  transitions elsewhere.
- **Hover / press states**: this is a touch-first Android app, so there is no hover
  state; the one interaction state is **press**, expressed as a scale-down to 0.97
  (never a color change) — see `--press-scale` in `tokens/motion.css`.
- **Borders**: subtle 1px hairlines on panels/fields at low-contrast greys
  (`#3B3348` on canvas panels, `#30293B` on input fields) — a border, not a shadow, is
  how a field or panel separates from its surface.
- **Blur / transparency**: not used in the current build; the redesign plan's
  "blur-up" mention is specifically about a *progressive image load* effect (a BLE
  profile preview loads as a blurred low-res avatar, then sharpens once the full photo
  arrives over the direct link) — not a persistent chrome/glass treatment. Do not add
  frosted-glass panels; this brand doesn't use them.
- **Imagery color vibe**: no real photography is included in the source (profile
  photos are user-supplied at runtime). Use warm-neutral, naturally-lit placeholder
  photography — nothing color-graded or stylized — since the product's whole premise
  is "real, near you," not curated/aspirational.
- **Layout rules**: chat has one fixed element — the input bar pinned to the bottom;
  everything else scrolls. The Discover screen is edge-to-edge/full-bleed (status bar
  aside); form screens (profile editor) are calm, padded, single-column, never
  full-bleed.
- **Cards**: two distinct card treatments coexist — (1) a bordered, flat "panel" card
  (canvas/profile editor, chat peer strip) — solid dark fill + 1px hairline + large
  radius, no shadow; (2) a full-bleed "photo" card (Discover stack, detail view) — the
  image *is* the card, cropped to the card's radius, with a bottom scrim, no border,
  no shadow.

## Iconography
- **No dedicated icon system today.** The shipped UI uses **emoji as functional
  icons** on buttons and message previews (💬 🎤 📷 📹 🔍 📡 ⏹ ✅ ❌ ⚠️), which the
  redesign plan flags as a gap to fix, not a style to keep.
- **The only real icon asset in the codebase** is the launcher glyph — a minimal
  line-art "radiating signal" mark (two concentric arcs + a dot, echoing both
  "connection" and a radar ping). Copied into `assets/icon-mark.svg` (transparent) and
  `assets/app-icon.svg` (on its dark rounded-square background). This is the one
  authentic brand mark available; nothing else was invented.
- **No logo wordmark exists.** Wherever a lockup would go, set the product name
  ("LocalConnect") in the Display/Title type styles rather than drawing a wordmark.
- **Recommended substitution for real icons**: none of Lucide/Heroicons/Material
  Symbols is in the codebase today, so this is a flagged gap, not a copied asset.
  **Lucide** is the suggested CDN substitute — its regular stroke weight (1.5–2px)
  and rounded caps match the redesign plan's soft, unbold aesthetic and the existing
  6dp rounded-cap strokes in the launcher mark. Load it from
  `https://unpkg.com/lucide@latest` when a UI kit screen needs a real glyph (call,
  camera, mic, send, back, close, more, radar/scan). Flagging this now — please
  confirm Lucide is acceptable, or provide the team's actual icon source if one
  exists (a Figma icon page, an SVG sprite, a different icon font) so it can replace
  this substitution.

## Fonts
No webfont/TTF files were found in the codebase — the app deliberately ships **no
custom typeface**, relying on the OS default (Roboto on Android, SF on iOS) per
`UI_REDESIGN_PLAN.md`. No substitution is needed or wanted here; `tokens/typography.css`
declares a system-font stack (`-apple-system, ... Roboto, PingFang SC, Noto Sans SC ...`)
rather than linking a webfont, and CJK fallbacks are included since the source
locale is Simplified Chinese.

## Components
Because no Figma file or component library shipped with the code (styling lives
inline in XML layouts, not as a reusable widget set), this system authors a small
standard primitive set sized to what the product actually needs, per the "no source
inventory → author from scratch" rule:
- **Button** — primary (accent pill) / secondary (outlined pill) / tonal / text —
  mirrors the `MaterialButton` style variants actually used in the layouts
- **IconButton** — round icon-only button, used for camera/voice/video actions
- **TextField** — the dark bordered field from `bg_profile_field.xml`
- **Toggle** — switch, used for Strict Mode / "let others discover me"
- **Chip** — interest tag, used for the comma-separated interest list
- **Card** — the two card treatments described above (panel vs. photo)
- **Avatar** — circular/rounded photo or emoji fallback
- **PairingCodeBadge** — the 6-digit BLE confirmation code display, called out
  explicitly in the redesign plan as a "ceremony" moment worth designing well
- **MessageBubble** — incoming/outgoing chat bubble, text/image/voice/video variants
- **PromptCard** — a profile text-prompt block (question + answer), the core unit of
  the profile editor and the detail view

### Intentional additions
- **IconButton**, **Toggle**, **Chip**, **Avatar**, **PairingCodeBadge** — not
  explicit widgets in the codebase, but each maps to a concrete, repeated need in the
  actual layouts (icon-only camera/mic buttons, the strict-mode switch, interest
  tags, avatar photo-or-emoji fallback, the BLE confirmation code) — added because
  the product needs them, not because a "standard kit" usually has them.

## Caveats — please help me iterate
1. **This system builds the *target* redesign, not the shipped screens.** The
   current app is still plain Material3 defaults; I treated `UI_REDESIGN_PLAN.md` as
   ground truth since it's the team's own explicit direction. If you'd rather the
   design system mirror today's shipped screens exactly (bugs and all), tell me and
   I'll rebuild from the as-built XML instead.
2. **No logo wordmark exists** — only the launcher glyph. If there's a real logo
   somewhere else, please attach it.
3. **Iconography is a placeholder substitution (Lucide)** — the app has no real icon
   system yet, only emoji. Confirm Lucide, or point me to the team's actual icon
   source.
4. **No Figma, no slide deck, no photography** were attached — profile photos, any
   marketing site, and any deck material are all still missing. If those exist,
   attach them and I'll fold them in.
