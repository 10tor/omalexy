---
version: 1.0
name: Omalexy Android Companion
platform: Android (Phone-First, minSdk 28, targetSdk 35)
design-tool: Google Stitch (stitch.google.com)
design-system: Vercel-Inspired Monochrome Ink (Starts Dark; Light + Device Auto + Omarchy Sync)
default-mode: dark
icon-library: Phosphor Icons (https://phosphoricons.com/)
description: >
  Phone-first Android companion UI for Omalexy — a wireless bridge between an
  Android phone and an Omarchy Linux desktop. Uses a stark, minimalist,
  Vercel-inspired monochrome ink design system (full Light and Dark modes) as
  the default app theme, Phosphor Icons for crisp iconography, and seamlessly
  swaps palette tokens when synced to any Omarchy desktop theme.

# ─────────────────────────────────────────────────────────────────────────────
# 1. COLOR TOKENS (DEFAULT OMALEXY THEME — LIGHT & DARK + OMARCHY OVERRIDE)
# ─────────────────────────────────────────────────────────────────────────────
colors:
  light:
    primary: "#171717"          # Ink — primary buttons, active indicators
    on-primary: "#ffffff"
    ink: "#171717"              # Headings and primary text
    body: "#4d4d4d"             # Secondary text, labels
    mute: "#888888"             # Placeholders, subtle metadata
    canvas: "#ffffff"           # Elevated cards, sheets, dialogs
    canvas-soft: "#fafafa"      # Main app background
    canvas-soft-2: "#f5f5f5"    # Inset controls, keyboard keys, code/terminal surface
    hairline: "#ebebeb"         # 1dp card & list borders, dividers
    hairline-strong: "#a1a1a1"  # Active input borders, focus rings
    link: "#0070f3"             # Links, info badges, active connection tint
    success: "#0070f3"          # Connected / granted status
    success-soft: "#d3e5ff"
    warning: "#f5a623"          # Reconnecting / pending permission
    warning-soft: "#ffefcf"
    error: "#ee0000"            # Disconnect, power-off, find-phone alarm, PAM error
    error-soft: "#f7d4d6"

  dark:
    primary: "#ededed"          # Polarity-flipped bright ink for primary CTAs
    on-primary: "#0a0a0a"
    ink: "#ededed"              # Headings and primary text
    body: "#a1a1a1"             # Secondary text, labels
    mute: "#666666"             # Placeholders, subtle metadata
    canvas: "#141414"           # Cards, sheets, dialogs
    canvas-soft: "#0a0a0a"      # Main app background
    canvas-soft-2: "#1c1c1c"    # Inset controls, touchpad surface, terminal box
    hairline: "#262626"         # 1dp card & list borders, dividers
    hairline-strong: "#525252"  # Active input borders, focus rings
    link: "#3291ff"             # Links and active accents
    success: "#3291ff"          # Connected / granted status
    success-soft: "#0d2544"
    warning: "#f5a623"          # Reconnecting / pending permission
    warning-soft: "#332205"
    error: "#ff453a"            # Disconnect, power-off, find-phone alarm, PAM error
    error-soft: "#3b0d0c"

  # Used ONLY at hero scale on Onboarding / Pair Welcome screen (never on dense controls)
  hero-mesh-gradient:
    develop-start: "#007cf0"
    develop-end: "#00dfd8"
    preview-start: "#7928ca"
    preview-end: "#ff0080"
    ship-start: "#ff4d4d"
    ship-end: "#f9cb28"

  # Live Theme Sync Contract (maps fetched Omarchy desktop theme palettes onto the same UI roles)
  omarchy-sync-slots:
    bgTop: "blend(background, accent, 8%)"
    bgBottom: "background"
    surface: "card fill"
    surfaceHigh: "elevated sheet / chip fill"
    surfaceInset: "touchpad / terminal / input well"
    outline: "1dp hairline border derived from foreground"
    accent: "desktop accent (replaces primary CTA fill)"
    onAccent: "desktop accentForeground"
    accentSoft: "translucent accent chip fill"
    textPrimary: "desktop foreground"
    textSecondary: "muted foreground"
    danger: "desktop red"
    success: "desktop green"

# ─────────────────────────────────────────────────────────────────────────────
# 2. TYPOGRAPHY (GEIST / INTER + GEIST MONO / JETBRAINS MONO)
# ─────────────────────────────────────────────────────────────────────────────
typography:
  # Substitutes on Android if Geist isn't bundled: Inter (400/500/600) + JetBrains Mono (400/500)
  display-lg:
    fontFamily: Geist, Inter, sans-serif
    fontSize: 28px
    fontWeight: 600
    lineHeight: 34px
    letterSpacing: -1.1px
  display-md:
    fontFamily: Geist, Inter, sans-serif
    fontSize: 22px
    fontWeight: 600
    lineHeight: 28px
    letterSpacing: -0.7px
  title-sm:
    fontFamily: Geist, Inter, sans-serif
    fontSize: 17px
    fontWeight: 600
    lineHeight: 24px
    letterSpacing: -0.4px
  body-md:
    fontFamily: Geist, Inter, sans-serif
    fontSize: 15px
    fontWeight: 400
    lineHeight: 22px
  body-md-strong:
    fontFamily: Geist, Inter, sans-serif
    fontSize: 15px
    fontWeight: 500
    lineHeight: 22px
  body-sm:
    fontFamily: Geist, Inter, sans-serif
    fontSize: 13px
    fontWeight: 400
    lineHeight: 18px
    letterSpacing: -0.15px
  caption-mono:
    fontFamily: Geist Mono, JetBrains Mono, monospace
    fontSize: 11px
    fontWeight: 500
    lineHeight: 16px
    letterSpacing: 0.4px
    # Used for section eyebrows, IP/port, CPU/RAM stats, shortcut keys, FPS badges
  code-terminal:
    fontFamily: Geist Mono, JetBrains Mono, monospace
    fontSize: 12px
    fontWeight: 400
    lineHeight: 18px
  button-lg:
    fontFamily: Geist, Inter, sans-serif
    fontSize: 15px
    fontWeight: 500
    lineHeight: 20px
  button-sm:
    fontFamily: Geist, Inter, sans-serif
    fontSize: 13px
    fontWeight: 500
    lineHeight: 18px

# ─────────────────────────────────────────────────────────────────────────────
# 3. SHAPES, SPACING & ELEVATION
# ─────────────────────────────────────────────────────────────────────────────
rounded:
  xs: 4px       # Terminal/keyboard mini keys
  sm: 6px       # In-app action buttons, inputs, status badges, workspace pills
  md: 10px      # Standard feature cards, list items, touchpad surface
  lg: 14px      # Modal sheets, hero connection card, theme preview cards
  pill: 9999px  # Onboarding primary CTAs, bottom-nav active pill, status chips

spacing:
  xxs: 4px
  xs: 8px
  sm: 12px
  md: 16px
  lg: 20px
  xl: 24px
  2xl: 32px

elevation:
  flat: "Cardless default: sections sit directly on the main canvas, separated by whitespace (24–28px) and ultra-thin 1px dividers—never nested boxes"
  tonal-island: "At most 1 subtle tonal surface (#141414, no harsh border) per screen for a primary focal element or live stream"
  floating-dock: "Detached translucent pill dock (rgba(20,20,20,0.82) + backdrop blur + subtle 1px top rim rgba(255,255,255,0.08)) hovering 16px above bottom inset"
  sheet: "Bottom sheets / Unlock modal: translucent/tonal surface + soft ambient depth"

# ─────────────────────────────────────────────────────────────────────────────
# 4. ICONOGRAPHY (PHOSPHOR ICONS)
# ─────────────────────────────────────────────────────────────────────────────
icons:
  source: "https://phosphoricons.com/"
  default-weight: "regular (1.5px stroke)"
  active-weight: "fill (for selected bottom nav tab & active toggles like DND/Mute/Play)"
  sizes:
    nav-tab: 22px
    card-action: 20px
    inline-badge: 16px
    hero-empty-state: 36px

# ─────────────────────────────────────────────────────────────────────────────
# 5. PHONE-FIRST LAYOUT & NAVIGATION RULES
# ─────────────────────────────────────────────────────────────────────────────
layout:
  target-viewport: "390x844 (Android Phone-First; 360px–430px supported)"
  tablets: "Out of scope for this phase (phone-first ergonomics only)"
  page-gutter: 16px
  card-gap: 12px
  bottom-nav-height: 68px
  touch-target-min: 44px
  ime-rule: "Terminal, Wireless Keyboard, and Omarchy Search keep inputs pinned cleanly above the Android soft keyboard"
  edge-gesture-rule: "TouchpadView keeps horizontal inset padding so swiping doesn't accidentally trigger Android back gesture"
---

## 1. Design Philosophy (Next-Gen Cardless Vercel + Raycast/Linear Mobile)

- **Kill Card Fatigue (No Boxes Inside Boxes):** Avoid wrapping every section in a bordered rectangle. Content sits directly on the clean `#0A0A0A` (Dark) or `#FAFAFA` (Light) canvas, organized by **generous whitespace (`24–28px`)**, **editorial typography**, and **whisper-thin full-bleed `1px` row dividers**.
- **Single Focal Anchor + Open Flow:** Each screen should feel calm, editorial, and native—never like a cramped web dashboard. Use **soft circular/squircle quick-action buttons** (without heavy boxes) for frequent actions, and reserve filled tonal containers strictly for 1 hero status/media element or interactive canvas (`TouchpadView`, `Terminal`).
- **Floating Navigation Dock:** Primary 5-tab navigation lives in a sleek **detached floating pill dock** with subtle glass blur and a faint `1px` rim, hovering above the bottom edge so content flows underneath.
- **Weight Ceiling & Mono Precision:** Headings cap at weight `600` (SemiBold) with tight negative letter-spacing; technical values (IPs, CPU/RAM, shortcut keys, terminal text) use `Geist Mono` / `JetBrains Mono`.
- **Two Action Scales:**
  - **Primary Pill Actions & Quick Action Circles:** Full `9999px` pill/circle (`Lock Laptop`, `Scan QR`, `Send Files` icon circle).
  - **Compact Inline Controls:** Crisp `8px` soft-tonal chips without heavy borders (workspaces, monitor selectors, quick app launchers).
- **Gradient Discipline:** The multi-stop mesh gradient appears *only* behind the First-Time Welcome / Pair hero—never behind everyday controls.

---

## 2. Theme Lifecycle & Desktop Theme Fetching

1. **First Launch / Unpaired Default:** Always starts in **Dark Mode** (`#0A0A0A` canvas, `#141414` cards, `#EDEDED` primary ink) for a sleek, focused monochrome look.
2. **During Pairing & Setup (Screen 2):** Once connected to the Omarchy desktop, the phone automatically fetches **the active desktop theme AND the full list of all installed Omarchy themes** (with each theme's name, light/dark flag, background, foreground, and accent colors). Inside Setup, the user can immediately adjust their look:
   - Switch **Omalexy Default** between **Dark (default)**, **Light Mode**, or **Follow Device Setting (Auto)**
   - Or choose **Follow Desktop Live** / **Pick an Omarchy Theme**
3. **3 Theme Sources Available (in Setup & Settings):**
   - **Omalexy Default (Dark / Light / Device Auto):** Clean minimalist Vercel-inspired monochrome (starts Dark).
   - **Follow Desktop Live:** Automatically matches whichever Omarchy theme is currently active on the laptop in real time.
   - **Custom Desktop Theme:** Pick any specific Omarchy theme fetched from the laptop to render that palette on the phone independently.

---

## 3. Complete Screen Inventory (10 Phone-First Screens for Google Stitch)

### A. First-Time Setup Flow (2 Screens)

#### Screen 1 — `Pair & Connect` (Cardless + Subtle Hero Glow)
- **Visual mood:** Starts in Dark Mode (`#0A0A0A`) with the subtle Vercel-style atmospheric mesh glow strictly at the top behind the brand mark.
- **Includes:**
  - Centered **Omalexy interlocking-O logo** + crisp title (`Omalexy`) + muted subtitle (*"Wireless bridge for your Omarchy desktop"*)
  - Primary pill CTA: **Scan Pair QR** (Phosphor `QrCode`) + secondary tonal pill **Scan Wi-Fi** (`WifiHigh`)
  - **Nearby Laptops** (cardless hairline-separated rows showing laptop name + IP in mono + `Connect` pill)
  - Expandable **Manual Connect** inline section (`Laptop IP`, `Port 45921`, `6-digit Code`, `Connect & Pair` pill)

#### Screen 2 — `Setup: Permissions & Theme Sync` (Cardless Step Flow)
- **Shown immediately after first pairing; 2 open sections separated by whitespace & hairlines:**
  - **Step 1 — Phone Permissions:** Clean borderless rows separated by `1px` hairlines with Phosphor icons (`Bell`, `Phone`, `Bluetooth`, `Folder`), short rationale, and `Allow` / `Granted` status pills.
  - **Step 2 — Choose Your App Style:**
    - Clean segmented pill for default mode: **Dark (Default)** · **Light** · **Device Auto**
    - 3 clean selectable rows/swatches (minimalist tonal highlight on active choice, zero nested boxes):
      1. **Omalexy Default** (Clean Minimalist Monochrome)
      2. **Follow Omarchy Desktop Live** (updates automatically with your laptop)
      3. **Pick an Omarchy Theme** (horizontal scrollable palette swatches fetched from your desktop: `Tokyo Night`, `Catppuccin`, `Nord`, `Gruvbox`, etc., with `background / surface / accent` dots)
  - Sticky bottom pill CTA: **Continue to Omalexy**

---

### B. Main Everyday App — 5 Bottom Navigation Tabs

Bottom Navigation Bar (5 items, Phosphor `regular` when inactive, `fill` when active):
1. **Home** (`House`)
2. **Control** (`CursorClick` or `Desktop`)
3. **Remote** (`SlidersHorizontal`)
4. **Terminal** (`TerminalWindow`)
5. **Omarchy** (`Command` or `SquaresFour`)

---

#### Screen 3 — `Tab 1: Home (Connection & Quick Share)` — Cardless Next-Gen Layout
- **Minimal Open Top Bar (no boxed icons):**
  - Left: Subtle Omalexy monochrome logo mark + tiny green/blue live pulse dot + `Connected`
  - Right: Clean borderless icon triggers for **Lock** (`LockSimple`), **Power** (`Power`), and **Settings & Themes** (`GearSix`)
- **Open Editorial Hero (directly on `#0A0A0A` canvas, zero card box):**
  - Large tight heading: **ThinkPad-X1** (`28px` Geist SemiBold, `-1px` tracking)
  - Mono subline: `omarchy · 192.168.1.16 · TLS active`
  - Sleek action row: High-contrast white pill **Lock Laptop** + quiet muted text/ghost actions **Switch** · **Disconnect**
- **Quick Share Strip (Horizontal 4-icon row, zero square boxes):**
  - 4 clean circular/soft-tonal (`#161616`) icon buttons with crisp labels underneath: **Files** (`UploadSimple`), **Clipboard** (`ClipboardText`), **Open URL** (`LinkSimple`), **Ring** (`BellRinging`)
  - *(Conditional red pill banner only when Find-My-Phone alarm is ringing)*
- **Recent Clipboard (Cardless hairline list):**
  - Uppercase mono eyebrow `RECENT CLIPBOARD` + subtle `View all` link
  - Clean borderless rows separated only by whisper-thin `1px` `#1A1A1A` bottom hairlines; each row shows snippet in `Geist Mono` + right arrow/send icon
- **Quick Launch Strip (Horizontal scrolling pills, no outer card):**
  - Eyebrow `LAUNCH ON LAPTOP`
  - Soft borderless tonal pills (`Terminal`, `Browser`, `Files`, `Editor`)
- **Floating Translucent Pill Dock (hovering near bottom):**
  - 5 tabs (`Home`, `Control`, `Remote`, `Terminal`, `Omarchy`) inside a floating rounded pill (`rgba(20,20,20,0.84)` + subtle `1px` rim)
- **Sub-views (`Screen 3b` & `Screen 3c`):**
  - `Screen 3b — Full Clipboard History Sheet`: Searchable hairline-divided list with timestamps and tap-to-send triggers.
  - `Screen 3c — Home Offline & Alarm State`: Red `STOP FIND-MY-DEVICE ALARM` pill banner + `OFFLINE · SAVED` hero with white `Reconnect Now` pill.

#### Screen 4 — `Tab 2: Control (Live Screen, Touchpad & Keyboard)`
- **Open Header + Monitor Strip:** Monitor selector pills (`eDP-1`, `DP-1`), `10 FPS · Med` mono pill, **Touch-to-Click** toggle, **Fullscreen** (`ArrowsOutSimple`)
- **Live Laptop Screen Surface:** Single clean rounded (`12px`) video canvas (`16:10`) with tap-to-click cursor indicator and floating Play/Stop control
- **Wireless Touchpad (`TouchpadView`):** Sleek borderless tonal surface (`#141414`) occupying remaining thumb space, with subtle bottom split **Left Click** / **Right Click** bar
- **Expandable Wireless Keyboard Drawer:** Toggle pill (`Keyboard`) revealing sticky modifier chips (`Ctrl`, `Alt`, `Super`, `Shift`), `Esc / Tab / Arrows`, and live typing input
- **Floating Translucent Pill Dock** (Control active)
- **Sub-view variant (`Screen 4b — Fullscreen Landscape Stream`):** Full-bleed live screen with translucent top/bottom HUD bars, inline keyboard drawer, and quick volume/click pills.

#### Screen 5 — `Tab 3: Remote (Media, System & Hyprland)` — Cardless Flow
- **Editorial System Header:** Large `Remote` title + compact mono telemetry line (`CPU 14% · RAM 6.2G · BAT 84%`) directly on canvas
- **Now Playing Media Block (tonal spotlight or open block):** Track title, `artist · player` subtitle, sleek minimal progress scrubber with mono timestamps (`01:24 / 03:45`), and centered Phosphor transport buttons (`SkipBack`, white pill `Play/Pause`, `SkipForward`)
- **Audio & Brightness (open minimal sliders):** Volume slider + `SpeakerHigh`/`SpeakerSlash` mute trigger; Display Brightness slider + `Sun` icon—separated by whitespace, no box borders
- **Quick Toggles & Screenshot:** Horizontal pill toggles (**Night Light** `MoonStars`, **Stay Awake** `Coffee`, **DND** `BellSlash`) + clean **Take Screenshot** hairline row (`Camera`) with inline thumbnail preview when captured
- **Hyprland Workspaces & Windows:** Horizontal workspace pills (`1`–`9`, active in bright ink) + cardless hairline-divided list of open windows (tap to focus, move, or fullscreen)
- **Custom Commands:** Clean hairline list of quick-run laptop scripts + **Floating Pill Dock** (Remote active)

#### Screen 6 — `Tab 4: Terminal`
- **Minimal Top Toolbar:** `PTS/0 · CONNECTED` mono status dot, Font size (`A-` / `A+`), **Quick Snippets** (`Lightning`), **Clear / Reconnect**
- **Edge-to-Edge Monospace Canvas:** Clean `#0E0E0E` terminal output (`Geist Mono` / `JetBrains Mono`) taking maximum screen height
- **Pinned Extra Key Bar:** Horizontal scrollable strip (`Esc`, `Tab`, `Ctrl`, `Alt`, `/`, `-`, `↑`, `↓`, `←`, `→`) + clean mono command prompt with `PaperPlaneRight` send button + **Floating Pill Dock** (or tucked smoothly when keyboard is open)

#### Screen 7 — `Tab 5: Omarchy & Tools`
- **Omarchy Menu Browser (Cardless hairline list):**
  - Open header `Omarchy` + breadcrumb trail (`Root › Appearance › Theme`) + Back (`ArrowLeft`) + **Menu on Laptop** toggle pill
  - Clean borderless search bar (`MagnifyingGlass`)
  - Full-width hairline-divided menu rows with Phosphor `CaretRight`
  - Expandable inline live output preview when running an install/update item
- **Pro Tools Section (`PRO TOOLS` mono eyebrow):**
  - Clean hairline action rows (with Phosphor icons + `CaretRight`) opening full-page views for **Virtual MIDI Pad & CC Controller** (`MusicNotesSimple`) and **Focus / Pomodoro Timer** (`Timer`)
- **Floating Pill Dock** (Omarchy active)
- **Sub-view (`Screen 7b — Omarchy Live Output Sheet`):** Translucent bottom sheet streaming PTY output for install/update commands with quick `[Y/n]` prompt pills.

---

### C. Supporting Pages & Modals (3 Screens)

#### Screen 8 — `Settings & Theme Gallery` *(opened from Home gear icon)*
- **Cardless Settings List:**
  - **Appearance:** Segmented pill for default mode (**Dark** · **Light** · **Device Auto**), plus **Theme Source** selector (`Omalexy Default`, `Follow Desktop Live`, `Pick Desktop Theme`)
  - **Fetched Desktop Themes:** Clean horizontal or 2-column swatch grid of installed Omarchy themes (each showing minimal color dots + name + checkmark, no heavy nested boxes)
  - **Device & Permissions:** Hairline-divided rows for Paired Laptop, Switch/Forget Laptop, and Permissions status

#### Screen 9 — `Unlock Gate (Bottom Sheet)`
- Translucent dark bottom sheet (`#141414` with top `1px` rim):
  - Centered Phosphor `Fingerprint` / `LockKey` icon + `ThinkPad-X1` title
  - High-contrast white pill CTA: **Unlock with Fingerprint**
  - Clean hairline password input + **Unlock with Password** action
  - Conditional **Unlock Laptop Lock-Screen** secondary action

#### Screen 10 — `Pro Tools (MIDI Pad & Focus Timer Full Pages)`
- **10a — Virtual ALSA MIDI Pad:** Minimal top bar (`CH 1` pill + Back), clean 4×4 tactile velocity pad grid (`#141414` soft pads with subtle active glow), and minimal **CC Sliders** below.
- **10b — Focus / Pomodoro Timer:** Centered minimalist `25:00` mono countdown ring directly on `#0A0A0A` canvas, `Focus · Break` pills, `Start / Pause / Reset` pill buttons, and `Auto-Enable Laptop DND` hairline toggle row.

---

### D. Android Home-Screen Widgets (Vercel + Phosphor Monochrome Style)

Widgets follow the active theme (starting Dark `#0A0A0A` / `#141414` with `1dp` `#262626` hairline border, `16dp` outer corner radius, mono status captions, and Phosphor icons):

1. **Widget 1 — `Quick Unlock & Laptop Status` (4×2)**
   - **Header:** Small monochrome Omalexy mark + Laptop hostname + mono status line (`Locked · Ready for Fingerprint` / `Connected · Unlocked` / `Offline`)
   - **Primary Pill CTA:** `Unlock with Fingerprint` (Phosphor `Fingerprint`) or `Lock Laptop` (`LockSimple`)
2. **Widget 2 — `Media & Quick Mute` (4×2)**
   - **Top Row:** Track title + `artist · player` subtitle in muted text + connection status dot
   - **Control Row:** `SkipBack`, `Play` / `Pause` (inverted primary pill), `SkipForward`, `SpeakerSlash` (Mute), and `LockSimple` / `ArrowSquareOut` (Open App)
3. **Widget 3 *(Optional new addition)* — `Quick Actions Strip` (4×1)**
   - Compact 4-button monochrome action bar: **Push Clipboard** (`ClipboardText`), **Ring Laptop** (`BellRinging`), **Screenshot** (`Camera`), and **Open Touchpad** (`CursorClick`)

---

## 4. App Logo Direction

- **Style:** Pure, minimal, monochrome (crisp `#FFFFFF` symbol on `#0A0A0A` dark tile, with inverted `#0A0A0A` on `#FFFFFF` light variant).
- **Visual Language:** Geometric precision matching Vercel's stark ink aesthetic and Phosphor's clean `1.5px–2px` optical balance—legible at Android launcher icon sizes (`48dp`) with safe adaptive-icon padding.

---

### E. Omarchy Linux Desktop Companion (`1280×800`)

#### `Desktop: Omarchy Link — Connect & Pair`
- **Left Sidebar (`240px`, `#0E0E0E` with `1px` right hairline):**
  - Interlocking-O monochrome logo + `Omalexy` + live listener status (`Waiting on 192.168.1.16:45921` or connected phone + battery)
  - 6 keyboard-shortcut navigation rows (`Connect & Pair [1]`, `Share & Clipboard [2]`, `Device Files [3]`, `Notifications & SMS [4]`, `Mirror & Camera [5]`, `Remote & Security [6]`) + `? Shortcuts` hint
- **Main Content (`#0A0A0A` open canvas):**
  - Header: `Device & Omarchy Link` + pairing instructions
  - 2-column pairing area separated by a `1px` vertical hairline: **Pair Device QR** (`Code: 482910`, `Copy Code`, `New Code`) and **APK & Web Companion** (`http://192.168.1.16:45922/`, `Install APK via ADB`)
  - Hairline-separated **Laptop Call Audio (Bluetooth)** row + **Paired Devices** list
