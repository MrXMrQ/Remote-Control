# Concept

Remote Control lets an Android phone control a Windows PC over the local network. Focus: low latency mouse input and multi monitor handling.

| Component | Status |
| --- | --- |
| Windows host | Planned |
| Android app | Planned |
| Protocol | Planned |

---

## Goal

Replace KDE Connect on Windows. Development starts with controlling the PC from the couch or bed, where three problems are most noticeable:

- **Mouse input feels slow.** KDE Connect on Windows feels like about 20 updates per second. Target: deltas sent at the phone's touch sample rate (120 Hz or more), applied on the PC without visible stepping.
- **Custom commands are awkward.** They should be created and edited in the app, not in config files.
- **Other monitors are invisible.** Changing the primary monitor or moving a window to another screen requires seeing the layout. The app shows all monitors with live thumbnails and their windows.

After that, the app covers the phone integration known from KDE Connect: notifications in both directions, clipboard, files, media control, find my phone and call notifications.

### Out of scope

- Linux or macOS hosts. The host uses Win32 APIs directly.
- iOS app.
- Compatibility with the KDE Connect protocol. The own protocol separates input from everything else, which KDE Connect's does not.
- Access over the internet. LAN only; a VPN such as WireGuard or Tailscale works without changes.
- Anything that costs money: paid services, store accounts, certificates. Building, signing and distribution use free options only.

### Undecided

- Screen streaming (remote desktop). Thumbnails in v0.2.0 are low rate previews. A full stream needs hardware encoding and a video pipeline; evaluated after v1.0.0.

---

## Features

| Area | Feature | Milestone |
| --- | --- | --- |
| Input | Touchpad: move, tap, right click, drag, two finger scroll | v0.1.0 |
| Input | Sensitivity and acceleration curve | v0.1.0 |
| Input | Keyboard: text input, modifiers, special keys | v0.1.0 |
| Connection | Discovery, pairing, encrypted transport | v0.1.0 |
| Host | Tray icon, start with Windows | v0.1.0 |
| Monitors | Layout view with live thumbnails | v0.2.0 |
| Monitors | Window list per monitor, move window by drag | v0.2.0 |
| Monitors | Set primary monitor | v0.2.0 |
| Commands | Buttons for programs, key combos, shell commands | v0.3.0 |
| Commands | Macros (sequences with delays), editor in the app | v0.3.0 |
| Sync | Clipboard in both directions | v0.4.0 |
| Sync | Windows notifications on the phone | v0.4.0 |
| Sync | Phone notifications on the PC | v0.4.0 |
| Sync | Quick reply to phone notifications (SMS, messengers) from the PC | v0.4.0 |
| Connection | Background connection on the phone | v0.4.0 |
| Files | Send files in both directions | v0.5.0 |
| Media | Control PC media and volume from the phone | v0.6.0 |
| Phone | Find my phone (ring from the PC) | v0.6.0 |
| Phone | Incoming calls shown on the PC, media pauses | v0.6.0 |
| Display | Screen streaming | Undecided |

---

## Architecture

The host is a Python tray application that injects input with `SendInput`. The app is written in Kotlin with Jetpack Compose. Mouse motion travels over encrypted UDP, everything else over TLS 1.3. Details, diagrams and the security model are in [ARCHITECTURE.md](ARCHITECTURE.md).

---

## Repository layout

```
remote-control/
├── host/                     Windows host (Python, input path in Rust)
│   ├── src/remote_control/
│   ├── native/
│   ├── tests/
│   └── pyproject.toml
├── android/                  Android app (Gradle, Kotlin)
│   ├── app/
│   ├── core/
│   └── feature/
├── docs/                     Index in docs/README.md
├── .github/workflows/        Lint, tests, benchmarks, release builds
├── LICENSE
└── README.md
```

Components and their names are listed in [ARCHITECTURE.md](ARCHITECTURE.md#components), a map from feature to code in [docs/README.md](README.md).

One repository for both sides keeps protocol changes in a single pull request. GitHub Releases ship the host as `.exe` and the app as `.apk`, versioned together. The APK is signed with a self generated key. The `.exe` is unsigned until v1.0.0, so Windows SmartScreen warns on first start; for v1.0.0 the project applies for free signing through the SignPath Foundation.

Tooling: ruff and pytest for Python, cargo clippy and cargo test for Rust, ktlint and Gradle tests for the app.

---

## Roadmap

| Release | Content | Done when |
| --- | --- | --- |
| v0.1.0 | Mouse, keyboard, pairing, tray | Mouse feels as smooth as a physical touchpad on a 144 Hz monitor |
| v0.2.0 | Monitor view, window moving, primary monitor | Window moved and primary changed without looking at the PC |
| v0.3.0 | Custom commands and macros | Commands created and edited only in the app |
| v0.4.0 | Clipboard, notifications both ways, background connection | Phone notifications appear on the PC with the app closed |
| v0.5.0 | File transfer | Files sent in both directions |
| v0.6.0 | Media control, find my phone, call notifications | Phone rings from the tray menu, even in silent mode |
| v1.0.0 | Installer, stable protocol, documentation | Protocol frozen for 1.x |
| Later | Screen streaming (undecided) | Decision after a prototype |

Each release has a milestone on the project board. Work happens on `feature/*` branches merged into `dev`; `dev` is merged into `main` per release.
