# Architecture

How the Android app and the Windows host are built and how they talk to each other. Goals, scope and roadmap are in [CONCEPT.md](CONCEPT.md).

---

## Overview

![Components of the Android app and the Windows host](assets/architecture.svg)

Two channels, both encrypted:

- **UDP** for pointer motion and scroll, encrypted with ChaCha20-Poly1305. Lost packets are not resent; the next packet carries newer data anyway.
- **TCP with TLS 1.3** for everything that must arrive: pairing, clicks, keys, commands, monitor data, thumbnails, later clipboard and files. Small control messages and bulk data (thumbnails, files) use separate connections, so a file transfer never delays a click.

---

## Design rules

These rules keep the project fast and extendable as features are added.

| Rule | Reason |
| --- | --- |
| The input path (touch → UDP → input loop → `SendInput`) has no dependency on any feature module. | New features cannot slow down the mouse. |
| Every feature is a module with its own message namespace, on both sides. | A feature is added without touching core code or other modules. |
| Modules do not import each other. They communicate through the core event bus. | Modules can be removed or rewritten in isolation. |
| Modules only do work while a client subscribes (thumbnails, notifications, media). | Idle CPU and battery stay near zero, regardless of the number of features. |
| The input path on the host is written in Rust and runs without the Python GIL. Heavy work (capture, encoding) runs in a worker process. | Python code, garbage collection and other features cannot delay input. |
| Control messages are JSON, everything high rate or large is binary. | No base64 or JSON parsing on hot paths. |
| Host and app exchange their module list and versions on connect. | Older apps hide features the host lacks and the other way round; no hard breaks. |
| Performance budgets are measured in CI ([CI.md](CI.md#benchmarks)). | Regressions show up in the pull request that causes them. |

In KDE Connect, pointer motion shares one JSON over TLS connection with all other plugins. This project separates the input path from everything else for that reason.

---

## Components

### Host: `host/`

Python for everything except the input path, which is a Rust extension module (`host/native/`, built with maturin and PyO3).

| Package | Content |
| --- | --- |
| `__main__.py`, `app.py` | Entry point, startup, wiring of all parts |
| `core/` | Config, logging, event bus, module registry |
| `net/` | mDNS discovery, control server, bulk server, sessions, crypto |
| `input/` | Python side of the input path: starts the native engine, passes session keys, settings, clicks and keys |
| `host/native/` (Rust crate `rc_input`) | UDP receive, decryption, replay check, jitter buffer, acceleration curve, input loop, `SendInput` |
| `modules/<name>/` | One package per feature: `keyboard`, `monitors`, `commands`, `clipboard`, `notifications`, `files`, `media`, `phone` |
| `platform/win32/` | ctypes bindings for Win32 and WinRT calls, shared by all modules |
| `tray/` | Tray icon, pairing window, settings |

A host module implements one interface:

```python
class Module(Protocol):
    name: str      # message namespace, e.g. "monitors"
    version: int   # announced on connect

    def start(self, ctx: Context) -> None: ...
    def stop(self) -> None: ...
    async def handle(self, session: Session, message: Message) -> None: ...
```

### App: `android/`

Gradle multi module project. Feature modules depend on core modules, never on each other.

| Module | Content |
| --- | --- |
| `:app` | Navigation, dependency wiring, foreground service |
| `:core:protocol` | Message types, binary packet layout, capability list |
| `:core:network` | Discovery, TLS connection, UDP sender, reconnect |
| `:core:crypto` | Keystore access, ChaCha20-Poly1305, CPace for pairing |
| `:core:data` | DataStore: paired hosts, settings |
| `:core:ui` | Theme and shared Compose components |
| `:feature:<name>` | One module per feature: `pairing`, `touchpad`, `keyboard`, `monitors`, `commands`, later `clipboard`, `notifications`, `files`, `media`, `phone` |

### Adding a feature

1. Define its messages under a new namespace in `docs/PROTOCOL.md`.
2. Add `modules/<name>/` on the host and `:feature:<name>` in the app.
3. Register both. The capability exchange makes the feature visible only when both sides have it.

Core, input path and other modules stay unchanged.

---

## Threading and performance

### Host

| Thread or process | Work | Priority |
| --- | --- | --- |
| Input thread (Rust) | UDP receive, decrypt, jitter buffer, curve, `SendInput` | High, registered with MMCSS |
| Event loop thread | asyncio: control and bulk servers, module handlers | Normal |
| Main thread | Tray icon and menu (pystray) | Normal |
| Window process | pywebview (WebView2) window, only while it is open; JSON lines over its stdin and stdout | Normal |
| Capture worker process | Screen capture and thumbnail encoding | Below normal |

The input thread is a native Rust thread. It never takes the GIL, does not allocate per packet, does not log on the hot path and never waits for the event loop. Clicks and keys reach it from Python through a lock free queue.

### App

Touch events are collected on the main thread and handed to a dedicated UDP sender thread. No coroutine dispatcher or allocation sits between touch event and socket write.

### Budgets

| Metric | Budget |
| --- | --- |
| Host processing, packet received to `SendInput` (without jitter buffer) | < 1 ms |
| Input loop tick jitter | < 0.5 ms (p99) |
| Motion packet rate | Touch sample rate of the phone, up to 240 Hz |
| Host CPU, idle / during mouse use | < 0.5 % / < 3 % |
| Host memory | < 100 MB |
| App battery, connected and idle | < 3 % per day |

---

## Windows host (Python)

| Concern | Approach |
| --- | --- |
| Runtime | Python 3.12+, managed with uv |
| Input path | Rust (stable), PyO3, built with maturin |
| Input injection | `SendInput` via the `windows-sys` crate |
| Timing | High resolution waitable timer, input loop at 1 kHz |
| Monitor layout | `EnumDisplayMonitors`, `GetMonitorInfo`, per monitor DPI awareness v2 |
| Thumbnails | dxcam (DXGI Desktop Duplication), mss as fallback; JPEG via libjpeg-turbo, 2 fps, 5 fps while dragging |
| Windows | `EnumWindows`, `MonitorFromWindow`, `SetWindowPos` |
| Primary monitor | `SetDisplayConfig` / `ChangeDisplaySettingsEx` with `CDS_SET_PRIMARY` |
| Tray | pystray |
| Toasts | Windows toast notifications (windows-toasts) |
| Media | System Media Transport Controls via WinRT, volume via pycaw |
| Crypto | `ssl` (TLS 1.3), DPAPI for keys at rest; ChaCha20-Poly1305 in Rust (`chacha20poly1305` crate) |
| Packaging | PyInstaller first, Nuitka if startup time or antivirus false positives require it; the Rust module is bundled as a compiled extension |

### Mouse pipeline

```mermaid
sequenceDiagram
    participant T as Touch surface
    participant U as UDP
    participant C as TCP + TLS
    participant B as Jitter buffer
    participant L as Input loop

    T->>U: seq 41, total x, y
    T->>U: seq 42, total x, y
    U->>B: 41, 42 (burst)
    B->>L: deltas spread over ticks
    L->>L: SendInput (relative)
    T->>C: click, after seq 42
    C->>L: click waits until seq 42 applied
    L->>L: SendInput (button)
```

1. The phone sends one UDP packet per touch frame: sequence number, timestamp and the running totals of motion and scroll since session start.
2. The host drops packets older than the last applied sequence number and applies the difference to the last applied totals. A lost packet loses no motion, because the next packet contains it.
3. Wi-Fi delivers packets in bursts. The jitter buffer maps the phone timestamps to the host clock and plays each sample one packet interval plus a tolerance after it was taken (tolerance default one frame, configurable up to 16 ms). The input loop ticks at 1 kHz while motion is buffered and interpolates between samples, so bursts become even motion. This trades a few milliseconds of latency for smoothness. Clicks wait until their motion was played.
4. The host applies its own acceleration curve and calls `SendInput` with relative motion. Windows "Enhance pointer precision" also affects relative input; the settings screen notes this.
5. Clicks travel over TCP and carry the last UDP sequence number sent before them. The host applies a click only after that motion has been applied, so a click never lands at an old position.

### Known limits

- Input into elevated windows (UIPI) only works when the host runs elevated.
- The secure desktop (UAC prompts, lock screen) is not reachable from a user process.

---

## Android app (Kotlin)

| Concern | Approach |
| --- | --- |
| UI | Jetpack Compose, Material 3 |
| Touch | `pointerInput` with historical events to get the full sample rate |
| Networking | Coroutines, `DatagramSocket` for UDP, TLS socket for control |
| Discovery | `NsdManager` (mDNS) |
| Storage | DataStore for paired hosts and settings |
| Background | Foreground service keeps the connection open (from v0.4.0) |
| Phone integration | `NotificationListenerService`, phone state for calls |
| Crypto | Conscrypt TLS 1.3, `javax.crypto` ChaCha20-Poly1305, Android Keystore for keys at rest |
| Min SDK | 28 (Android 9.0), first version with ChaCha20-Poly1305 in `javax.crypto` |

The app is distributed via GitHub Releases, later possibly F-Droid. No Google Play account is needed, and its restrictions on call and SMS permissions do not apply.

---

## Security and pairing

All traffic is encrypted, including mouse motion. Keystrokes, clipboard, notifications and calls are sensitive, and a home network is not a trusted network (guests, IoT devices, shared flats).

```mermaid
sequenceDiagram
    participant A as Android app
    participant H as Windows host
    participant User

    H-->>A: mDNS announce _remotecontrol._tcp
    A->>H: TLS 1.3 connect (self signed certificates)
    A->>H: pair start
    H->>User: host window shows a 6 digit code
    User->>A: types the code
    A->>H: CPace with the code, bound to both certificates
    H-->>A: paired
    Note over A,H: both store the other's certificate fingerprint
    A->>H: session start
    H-->>A: session id, random 256 bit UDP key
    A->>H: UDP packets encrypted with ChaCha20-Poly1305
```

- The host announces itself via mDNS (`_remotecontrol._tcp`), using the zeroconf package.
- Pairing: the PC shows a 6 digit code, the user types it into the app. The code is the password of a CPace run (PAKE) that binds both certificates, so a device in the middle gets one guess per attempt and cannot test codes offline. Afterwards both sides pin the other's certificate.
- TCP: TLS 1.3 only, mutual authentication with the pinned certificates. For pairing the app connects without a certificate and sends it in the first pairing message; such connections are only accepted for pairing.
- UDP: after login the host sends a random session key over TLS. Each packet is encrypted and authenticated with ChaCha20-Poly1305. The header (version, session id, sequence number) stays in clear and is authenticated as associated data. The nonce is built from direction and sequence number and is never reused; the key rotates on every reconnect and before the sequence counter overflows.
- Replay: packets with a sequence number at or below the last applied one are dropped.
- Keys at rest: the host's private key is protected with DPAPI, the app's private key lives in the Android Keystore.
- Logs never contain keystrokes, clipboard content, notification text or phone numbers.
- Commands and input are only accepted from paired devices. Pairing can be revoked from the tray menu.

### Pair once

Pairing happens once per phone and PC. After that the connection sets itself up:

- The app connects to the last used host on start, without any input.
- Hosts are identified by their certificate, not by IP address. A new IP from the router is found again via mDNS.
- Updates of host or app keep the pairing. Certificates and keys survive reinstalls of the host (stored in `%APPDATA%`) and app updates.
- Pairing is only needed again after it was revoked, the app data was cleared or the host's keys were deleted.

---

## Protocol

| Channel | Format | Used for |
| --- | --- | --- |
| UDP | Fixed size binary packet: clear header (version, session id, sequence), encrypted running totals, 16 byte tag | Motion, scroll |
| Control (TLS 1.3) | Frames: length, type byte, payload. JSON messages with a namespace, e.g. `pointer.button` | Pairing, session, clicks, keys, settings, module messages |
| Bulk (TLS 1.3) | Same framing, binary payloads, second connection on the same port | Thumbnails, files |

On connect both sides send protocol version and their module list with versions. Messages for unknown namespaces are ignored.

Wire format and all messages: [PROTOCOL.md](PROTOCOL.md).
