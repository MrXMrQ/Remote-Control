# Android app

Android app for Remote Control. Kotlin, Jetpack Compose with Material 3, min SDK 29 (Android 10). Application id `de.mrxmrq.remotecontrol`.

| Status |
| --- |
| Finds PCs (mDNS), pairs once with a 6 digit code, then connects automatically. Control follows in v0.1.0 |

---

## Layout

```
android/
├── app/                  Entry point, wires modules together
├── core/
│   ├── protocol/         Message types, packet layout, constants
│   ├── network/          Discovery, TLS, UDP sender, reconnect
│   ├── crypto/           Keystore, ChaCha20-Poly1305, pairing proof
│   ├── data/             Paired hosts, settings
│   └── ui/               Theme, shared components
├── feature/              One module per feature (pairing, touchpad, keyboard, ...)
├── build-logic/          Gradle convention plugins (shared module setup)
└── gradle/
    └── libs.versions.toml  All dependency versions
```

Rules, enforced by Gradle:

- `core` modules never depend on `feature` modules or `app`.
- `feature` modules never depend on each other. Only `app` wires them together.

Every folder under `core/` or `feature/` with a `build.gradle.kts` is picked up automatically. Details: [docs/ARCHITECTURE.md](../docs/ARCHITECTURE.md).

---

## Development

Requirements: [Android Studio](https://developer.android.com/studio) (latest stable). It brings the JDK and the Android SDK.

1. In Android Studio, open the `android/` folder (not the repo root).
2. Wait for the Gradle sync. Install missing SDK packages if Android Studio asks.
3. Run the `app` configuration on a phone (USB debugging) or an emulator.

Command line, from `android/`:

| Command | Purpose |
| --- | --- |
| `./gradlew assembleDebug` | Build the debug APK (`app/build/outputs/apk/debug/`) |
| `./gradlew test` | Unit tests |
| `./gradlew ktlintCheck` | Code style |
| `./gradlew ktlintFormat` | Fix code style |

### New feature module

1. Create `feature/<name>/build.gradle.kts`:

   ```kotlin
   plugins {
       alias(libs.plugins.rc.android.feature)
   }
   ```

2. Add `implementation(projects.feature.<name>)` to `app/build.gradle.kts`.
