# Omarlexy

Wireless bridge between a Samsung S25 (Android companion APK) and an Omarchy Linux laptop over the local Wi-Fi network.

## Features

- **QR & LAN Auto-Discovery**: Scan the pairing QR or discover the laptop over UDP broadcast (`45920`). All control, terminal, and file traffic runs over TLS (`45921`) with SHA-256 certificate pinning.
- **APK Self-Hosting**: Scan the second QR code on the Connect tab (`http://<laptop-ip>:45922/omarlexy.apk`) or click **Install via ADB** to push the Android app directly onto your S25.
- **Two-Way File & Clipboard Sync**: Live clipboard synchronization, drag-and-drop file sending, `xdg-desktop-portal` file picker, and wireless S25 storage browsing.
- **Notifications, SMS & Calls**: Live notification mirroring with inline replies, incoming call alerts, SMS thread viewer, and SMS sending.
- **Screen Mirror & Camera**: Wireless/USB ADB management, `scrcpy` screen mirroring and camera-as-webcam, plus direct Wi-Fi JPEG camera streaming.
- **Vice-Versa Laptop Control & Full PTY Terminal (PAM-Protected)**: From the S25, unlock with your actual Linux laptop password (verified via PAM) to access:
  - Interactive shell terminal (real Linux PTY with `Ctrl+C`/`Ctrl+D`/`Ctrl+Z`/`Tab`/history)
  - Wireless Wayland touchpad (1-finger move/tap, 2-finger scroll/right-click) & remote keyboard
  - Volume, mute, MPRIS media controls, Hyprland workspace switcher, live laptop stats, instant laptop screenshot capture, and custom shell commands.
- **Find My Phone & Find My Laptop**: Ring the S25 at alarm volume with flashlight strobe, or ping the laptop from the phone.

## Keyboard Shortcuts

| Key | Action |
| --- | --- |
| `1` – `6` | Switch section |
| `Space` | Primary action for current section |
| `F` | Send files to Samsung S25 |
| `C` | Push desktop clipboard to S25 |
| `R` | Ring Samsung S25 |
| `M` | Mirror S25 screen via `scrcpy` |
| `L` | Lock remote laptop & terminal access |
| `?` / `F1` | Show or hide the shortcuts overlay |
| `Escape` | Close popup or return to Connect & Pair |
| `Q` / `Ctrl+Q` | Quit |

## Build & Test

```bash
./bin/test
cmake --install build --prefix ~/.local
```

Optional Arch packages for screen mirroring (`scrcpy`):

```bash
omarchy pkg add scrcpy android-tools
```
