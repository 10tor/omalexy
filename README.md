# Omalexy

Wireless multi-device & cross-platform bridge between Android phones/tablets, web browsers (iOS, macOS, Windows, Linux), and an Omarchy Linux laptop over local Wi-Fi.

## Features

- **QR & LAN Auto-Discovery**: Scan the pairing QR or discover the laptop over UDP broadcast (`45920`). All control, terminal, screen, and file traffic runs over TLS (`45921`) with SHA-256 certificate pinning.
- **APK Self-Hosting & Cross-Platform Web Companion**: Scan the Web & APK QR (`http://<laptop-ip>:45922/`) from any device to download `Omalexy.apk` (with HTTP `HEAD` and `Range` support) or open the browser-based **Web Companion** for iOS, macOS, Windows, and Linux (clipboard sync, file upload, URL sharing, ring laptop, and media controls).
- **Android Material You & Live Theme Sync**: Choose between **Android Dynamic (Material You)**, **Match Laptop (Omarchy)** live theme sync, or built-in dark presets.
- **Live Laptop Screen & Touch-to-Click**: Stream your laptop Wayland screen live to your phone with selectable FPS/quality and monitor picker, and tap or drag directly on the live screen to move/click the cursor.
- **Remote Omarchy Menu Access**: Browse Omarchy's menu tree, switch Omarchy themes, toggle Night Light / Stay Awake / DND, or toggle the on-screen Omarchy Menu directly from your phone.
- **Two-Way File & Clipboard Sync**: Live clipboard synchronization, drag-and-drop file sending, `xdg-desktop-portal` file picker, and wireless Android storage browsing.
- **Notifications, SMS & Calls**: Live notification mirroring with inline replies, incoming call alerts, and SMS thread viewer/sender.
- **Screen Mirror & Camera**: Wireless/USB ADB management, `scrcpy` screen mirroring and camera-as-webcam, plus direct Wi-Fi JPEG camera streaming.
- **PAM-Protected Remote Control, PTY Terminal, Media & Virtual MIDI**:
  - Interactive shell terminal (real Linux PTY with quick snippets & font controls)
  - Wireless Wayland touchpad & remote keyboard
  - Synced Volume & Brightness sliders, Now Playing MPRIS Media controls with seek, dynamic Hyprland workspace & window switcher, instant laptop screenshot (view & save to phone), custom commands, and a **Pro Virtual ALSA MIDI Pad & CC Controller**.

## Keyboard Shortcuts

| Key | Action |
| --- | --- |
| `1` – `6` | Switch section |
| `Space` | Primary action for current section |
| `F` | Send files to connected device |
| `C` | Push desktop clipboard to device |
| `R` | Ring connected device |
| `M` | Mirror phone screen via `scrcpy` |
| `L` | Lock remote laptop & terminal access |
| `?` / `F1` | Show or hide the shortcuts overlay |
| `Escape` | Close popup or return to Connect & Pair |
| `Q` / `Ctrl+Q` | Quit |

## Build & Test

```bash
./bin/test
cmake --install build --prefix ~/.local
```

## One-Line Install (Copy & Paste)

Install Omalexy onto another Omarchy Linux laptop with a single command:

```bash
bash <(curl -fsSL https://raw.githubusercontent.com/10tor/omalexy/main/install.sh)
```

While the repository is private (using GitHub CLI auth):

```bash
bash <(curl -fsSL -H "Authorization: Bearer $(gh auth token)" https://raw.githubusercontent.com/10tor/omalexy/main/install.sh)
```

To also replicate the full Omarchy laptop setup (`10tor/omarchy-setup`: packages, shell/Hyprland configs, Superwhisper, AI tools, gaming stack, and services) alongside Omalexy, pass `--full`:

```bash
bash <(curl -fsSL -H "Authorization: Bearer $(gh auth token)" https://raw.githubusercontent.com/10tor/omalexy/main/install.sh) --full
```

## Setup on Another Omarchy Laptop (`.omalexy`)

Generate a self-contained `.omalexy` dotfile script (bundles source, Omarchy bar & lock plugins, systemd unit, TTS worker, browser handoff, and `Omalexy.apk` when built):

```bash
./bin/build-dotfile ~/.omalexy
```

Copy `~/.omalexy` to another Omarchy Linux laptop and run it:

```bash
chmod +x ~/.omalexy && ~/.omalexy
```

Or from a fresh clone of this repository:

```bash
git clone https://github.com/10tor/omalexy.git ~/Work/omalexy
cd ~/Work/omalexy
./bin/build-dotfile --no-apk ~/.omalexy && ~/.omalexy
```

Optional Arch packages for screen mirroring (`scrcpy`):

```bash
omarchy pkg add scrcpy android-tools
```
