# Host

Windows host for Remote Control. Python 3.12+ with uv, input path in Rust (PyO3, maturin).

| Status |
| --- |
| In development for v0.1.0 |

---

## Layout

```
host/
├── src/remote_control/
│   ├── __main__.py       Entry point
│   ├── app.py            Startup and wiring
│   ├── core/             Config, logging, event bus, module registry
│   ├── net/              Discovery, control and bulk servers, sessions, crypto
│   ├── input/            Python side of the input path
│   ├── modules/          One package per feature
│   ├── platform/win32/   ctypes bindings for Win32 and WinRT
│   ├── tray/             Tray icon and menu
│   ├── window/           Window process (pywebview), page in web/
│   └── desktop.py        Wires host, tray and window together
├── native/               Rust crate rc_input: UDP, decryption, input loop, SendInput
│   ├── src/
│   └── Cargo.toml
├── tests/
├── tools/                Developer scripts, e.g. mouse demo without the app
└── pyproject.toml
```

Rules for modules, threads and performance budgets: [docs/ARCHITECTURE.md](../docs/ARCHITECTURE.md).

---

## Development

Requirements: [uv](https://docs.astral.sh/uv/), Rust via [rustup](https://rustup.rs/), on Windows the Visual Studio Build Tools with "Desktop development with C++".

| Task | Command (in `host/`) |
| --- | --- |
| Install, build native module | `uv sync` |
| Run with tray icon | `uv run remote-control` |
| Run in the console only | `uv run remote-control --no-tray` |
| Tests | `uv run pytest` |
| Lint, format | `uv run ruff check .`, `uv run ruff format .` |
| Rust lint, tests (in `native/`) | `cargo clippy --all-targets -- -D warnings`, `cargo test` |
| Mouse demo, moves the cursor in a circle | `uv run python tools/demo_motion.py` |

`uv sync` and `uv run` rebuild the native module automatically when files in `native/` change.

The host keeps its certificate, key and paired devices in `%APPDATA%\RemoteControl` (`RC_DATA_DIR` overrides it). Deleting the folder removes all pairings. Logs are in its `logs` folder, also reachable from the tray menu.

---

## Tray

| Entry | Function |
| --- | --- |
| Icon | Grey: waiting for a phone · Blue: phone connected. Left click opens the window |
| Paired devices | Lists devices, `Remove` deletes the pairing |
| Settings → Start with Windows | Entry under `HKCU\…\Run`, starts without a console window |
| Quit | Stops the host |

The window (devices, pairing, settings) runs as its own process only while it is open, so it costs nothing when closed. Its page lives in `window/web/`: plain HTML, CSS and JS, no build step. When a phone starts pairing, the window opens and shows the code. Only one host runs per Windows user.
