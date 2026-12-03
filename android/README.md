# Android app

Android app for Remote Control. Kotlin, Jetpack Compose, min SDK 28. Application id `de.mrxmrq.remotecontrol`.

| Status |
| --- |
| Planned for v0.1.0 |

---

## Layout

```
android/
├── app/                  Navigation, wiring, foreground service
├── core/
│   ├── protocol/         Message types, packet layout, capabilities
│   ├── network/          Discovery, TLS, UDP sender, reconnect
│   ├── crypto/           Keystore, ChaCha20-Poly1305, pairing proof
│   ├── data/             Paired hosts, settings
│   └── ui/               Theme, shared components
└── feature/              One module per feature (pairing, touchpad, keyboard, monitors, commands, ...)
```

Feature modules depend on core modules, never on each other. Details: [docs/ARCHITECTURE.md](../docs/ARCHITECTURE.md).

---

## Development

Instructions follow with the project setup.
