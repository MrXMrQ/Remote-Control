# Documentation

| Document | Content |
| --- | --- |
| [CONCEPT.md](CONCEPT.md) | Goal, scope, features, roadmap |
| [ARCHITECTURE.md](ARCHITECTURE.md) | Components, design rules, threading, performance budgets, security |
| [CI.md](CI.md) | Workflows, benchmarks, releases, dependency updates |
| [PROTOCOL.md](PROTOCOL.md) | Wire format, pairing, messages, test vectors |
| SECURITY.md | Threat model and key handling (written alongside v0.1.0) |

---

## Where to find what

| Path | Content | Details |
| --- | --- | --- |
| `host/` | Windows host (Python) | [host/README.md](../host/README.md) |
| `android/` | Android app (Kotlin, Compose) | [android/README.md](../android/README.md) |
| `docs/` | Documentation | This file |
| `docs/assets/` | Diagrams and images used in the docs | |
| `.github/workflows/` | CI: lint, tests, benchmarks, release builds | |

---

## Feature to code

| Feature | Host | App |
| --- | --- | --- |
| Mouse | `native/` (Rust), `input/` | `:feature:touchpad` |
| Keyboard | `modules/keyboard/` | `:feature:keyboard` |
| Pairing, connection | `net/`, `tray/` | `:feature:pairing`, `:core:network` |
| Monitors and windows | `modules/monitors/` | `:feature:monitors` |
| Commands | `modules/commands/` | `:feature:commands` |
| Clipboard | `modules/clipboard/` | `:feature:clipboard` |
| Notifications | `modules/notifications/` | `:feature:notifications` |
| Files | `modules/files/` | `:feature:files` |
| Media | `modules/media/` | `:feature:media` |
| Find my phone, calls | `modules/phone/` | `:feature:phone` |
