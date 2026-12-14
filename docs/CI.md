# CI

How the repository is checked, benchmarked and released with GitHub Actions. Free options only.

| Part | Status |
| --- | --- |
| `ci.yml`, `CI result`, host | ✓ Active |
| android | ✓ Active |
| docs | Planned |
| bench | ✓ Active |
| release | Planned |
| Dependabot | Planned |

---

## Overview

```mermaid
flowchart LR
    PR["Pull request or push to dev, main"] --> Changes["changes: path filters"]
    Changes -->|"host/**"| Host["host: Python + Rust on Windows"]
    Changes -->|"android/**"| Android["android: Gradle on Ubuntu"]
    Changes -->|"*.md, docs/**"| Docs["docs: Markdown, links"]
    Changes -->|"host/native/**"| Bench["bench: base vs PR"]
    Host --> Gate["CI result"]
    Android --> Gate
    Docs --> Gate
    Bench --> Gate
    Gate --> Merge["Merge allowed"]

    Tag["Tag v*"] --> Release["release: exe + APK"]
    Release --> GH["GitHub Release"]
```

One workflow (`ci.yml`) runs on every pull request and on pushes to `dev` and `main`. A `changes` job decides which components are affected; only those run. A final `CI result` job always runs and fails if any started job failed. Branch protection requires only `CI result`, so skipped components never block a merge and the required check name never changes.

---

## Structure

```
.github/
├── workflows/
│   ├── ci.yml              Entry point: changes, component jobs, CI result
│   ├── release.yml         Tag triggered release
│   ├── _host.yml           Reusable: host lint, test
│   ├── _android.yml        Reusable: app lint, test, build
│   ├── _docs.yml           Reusable: Markdown lint, link check
│   └── _bench.yml          Reusable: benchmarks base vs PR
├── scripts/
│   └── bench_compare.py    Benchmark table and thresholds
├── filters.yml             Path filters per component
└── dependabot.yml
```

Each component has one reusable workflow (`workflow_call`). `ci.yml` only wires them together.

### Growing with the project

| Change | CI work |
| --- | --- |
| New feature module (host or app) | None. Tests, linters and benchmarks discover it: pytest by folder, Cargo workspace members, Gradle includes every module under `core/` and `feature/`. |
| New benchmark | None. Criterion picks up every file in `benches/`, pytest benchmarks are marked `bench`. |
| New component (for example a CLI or a second platform) | One entry in `filters.yml`, one reusable workflow, one job in `ci.yml`. |
| New Python or Rust version | One matrix value in the reusable workflow. |

---

## Jobs

| Job | Runner | Steps |
| --- | --- | --- |
| host | `windows-latest` | `ruff check`, `ruff format --check`, `cargo fmt --check`, `cargo clippy -D warnings`, `cargo test`, build `rc_input` with maturin, `pytest` |
| android | `ubuntu-latest` | `ktlintCheck`, `testDebugUnitTest`, `assembleDebug`, debug APK as artifact (7 days) |
| docs | `ubuntu-latest` | Markdown lint, link check |
| bench | `windows-latest` | Pull requests touching `host/native/`: builds base and PR in the same job, runs the benchmarks on both, compares |
| CI result | `ubuntu-latest` | Fails if any job above failed or was cancelled |

Android builds on Ubuntu because it needs nothing from Windows and starts faster. The host needs Windows for `SendInput` and the Win32 bindings.

---

## Benchmarks

Shared runners vary in speed from run to run. Comparing against numbers stored from an earlier run would produce false alarms. The bench job therefore runs base and PR on the same machine, one after the other, and compares relative results.

| Result | Action |
| --- | --- |
| Within tolerance | Nothing |
| Slower than +10 % (warning) | Comment on the pull request with the table |
| Slower than +25 % (failure) | Comment and job fails |

Differences below 20 ns are ignored as runner noise. The table is always in the job summary. Benchmarks: `host/native/benches/`, comparison: `.github/scripts/bench_compare.py`.

Covered: decryption, packet parsing, jitter buffer, acceleration curve, full packet to `SendInput` path with a stubbed `SendInput`. Budgets are in [ARCHITECTURE.md](ARCHITECTURE.md#budgets).

---

## Release

Triggered by a tag `v*` on `main`. The tag is the only version source for host and app.

1. Build `rc_input` (maturin, release profile) and bundle the host with PyInstaller on `windows-latest`.
2. Build the release APK on `ubuntu-latest`, signed with the keystore from repository secrets.
3. Create the GitHub Release with `.exe`, `.apk` and `SHA256SUMS.txt`. Notes are generated from merged pull requests.

| Secret | Content |
| --- | --- |
| `ANDROID_KEYSTORE_BASE64` | Release keystore, base64 encoded |
| `ANDROID_KEYSTORE_PASSWORD` | Keystore password |
| `ANDROID_KEY_ALIAS` | Key alias |
| `ANDROID_KEY_PASSWORD` | Key password |

> [!IMPORTANT]
> Keep a backup of the keystore outside GitHub. Without it, users cannot update the installed app; a new key means uninstalling first.

From v1.0.0 the `.exe` is signed through the SignPath Foundation as an extra step.

---

## Caching and speed

| What | How |
| --- | --- |
| Python packages | `astral-sh/setup-uv` with cache enabled |
| Rust build | `Swatinem/rust-cache` |
| Gradle | `gradle/actions/setup-gradle` |
| Duplicate runs | `concurrency` per branch, newer push cancels the older run |

---

## Security

- Default `permissions: contents: read`. Only the release job gets `contents: write`.
- Pull requests from forks run with `pull_request`, never `pull_request_target`, so they cannot read secrets.
- Secrets are only used in `release.yml`.
- Third party actions use major version tags for now. With Dependabot they are pinned to full commit SHAs, which Dependabot then keeps current.

---

## Dependency updates

Dependabot is free for all repositories and needs no runner of its own; only the CI checks on its pull requests use Actions minutes.

| Ecosystem | Folder | Schedule |
| --- | --- | --- |
| Cargo | `host/native/` | Weekly, grouped |
| Python (uv) | `host/` | Weekly, grouped |
| Gradle | `android/` | Weekly, grouped |
| GitHub Actions | `/` | Weekly, grouped |

- Pull requests target `dev` and go through the normal CI.
- Security updates are opened immediately, independent of the schedule.
- GitHub pauses version updates on its own when Dependabot pull requests stay untouched for a long time (currently 90 days). Security updates continue. If development pauses, nothing needs to be switched off.

---

## Branch protection

| Branch | Required |
| --- | --- |
| `main` | Pull request, `CI result` passes, no force push |
| `dev` | Pull request, `CI result` passes, no force push |

---

## Costs

GitHub hosted standard runners are free without a minute limit for public repositories, including Windows. Private repositories only get a monthly allowance on the free plan; path filters and cancelled duplicate runs keep usage low in that case.
