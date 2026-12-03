# Host

Windows host for Remote Control. Python 3.12+ with uv, input path in Rust (PyO3, maturin).

| Status |
| --- |
| Planned for v0.1.0 |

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
│   └── tray/             Tray icon, pairing window, settings
├── native/               Rust crate rc_input: UDP, decryption, input loop, SendInput
│   ├── src/
│   └── Cargo.toml
├── tests/
└── pyproject.toml
```

Rules for modules, threads and performance budgets: [docs/ARCHITECTURE.md](../docs/ARCHITECTURE.md).

---

## Development

Instructions follow with the project setup.
