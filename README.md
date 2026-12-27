<div align="center">
  <img src="docs/assets/openphotos-logo.svg" width="112" height="112" alt="OpenPhotos Logo" />
  <h1>OpenPhotos</h1>
  <p>
    A free, open-source Android photo &amp; video gallery with Google Photos–style unified timeline, albums, and automated cloud backup powered by your own Telegram account via TDLib.
  </p>

  <p>
    <a href="LICENSE"><img src="https://img.shields.io/badge/License-MIT-blue.svg" alt="License: MIT" /></a>
    <img src="https://img.shields.io/badge/Platform-Android%208.0%2B%20(API%2026%E2%80%9335)-green.svg" alt="Platform: Android 8.0+" />
    <img src="https://img.shields.io/badge/Kotlin-2.0.21-7F52FF.svg" alt="Kotlin 2.0.21" />
    <img src="https://img.shields.io/badge/UI-Jetpack%20Compose%20%2F%20Material%203-4285F4.svg" alt="Jetpack Compose / Material 3" />
    <a href="https://github.com/Yadavallitejas/OpenPhotos/releases"><img src="https://img.shields.io/github/v/release/Yadavallitejas/OpenPhotos?include_prereleases&label=Release" alt="Latest Release" /></a>
  </p>
</div>

---

## Table of Contents

- [Purpose](#purpose)
- [Setup &amp; Demo Video](#setup--demo-video)
- [Security &amp; Storage Disclosure](#security--storage-disclosure)
- [Features](#features)
- [Technology Stack](#technology-stack)
- [Architecture Overview](#architecture-overview)
- [Prerequisites](#prerequisites)
- [Installation &amp; Getting Started](#installation--getting-started)
- [Environment Configuration](#environment-configuration)
- [Development Setup &amp; Running Locally](#development-setup--running-locally)
- [Build Instructions](#build-instructions)
- [Testing](#testing)
- [Known Limitations](#known-limitations)
- [Community &amp; Follow](#community--follow)
- [Contributing](#contributing)
- [License](#license)
- [Acknowledgements](#acknowledgements)

---

## Purpose

OpenPhotos lets you organize, browse, and back up your device's photos and videos using your own private Telegram broadcast channel—without running a dedicated backend server or paying for third-party cloud storage. Media is uploaded as full-quality documents alongside lightweight JPEG thumbnails so a fresh install or secondary device can rebuild and display your gallery on demand.

---

## Setup & Demo Video

Watch the complete **OpenPhotos Setup & App Demo** walkthrough (creating Telegram API credentials, signing in, backing up media, and exploring cloud features):

<div align="center">
  <a href="https://www.youtube.com/watch?v=AE-6YAgOUVE" title="Watch OpenPhotos Setup & Demo on YouTube">
    <img src="https://img.youtube.com/vi/AE-6YAgOUVE/maxresdefault.jpg" alt="OpenPhotos Setup & Demo Video" width="720" />
  </a>
  <br />
  <sub>Click the preview above or <a href="https://www.youtube.com/watch?v=AE-6YAgOUVE">watch directly on YouTube</a>.</sub>
</div>

---

## Security & Storage Disclosure

> [!IMPORTANT]
> **On-Device Credential Security:**
> Local credentials (`api_id`, `api_hash`, phone number, cached vault channel/index IDs, synced album IDs, and the TDLib database encryption key) are encrypted on-device using **AES-256-GCM** with a key generated inside **Android Keystore** (`SecureStore`), stored in Jetpack DataStore Preferences. Encrypted credentials, TDLib session files, and the local Room database are excluded from Android Auto Backup and device-to-device transfer.
>
> **Telegram Storage Model:**
> Media files are stored in a dedicated private broadcast channel (`OpenPhotos Vault` / marker `vault-marker:openphotos-v1`) under your own Telegram account as raw Documents.
> - **Transport:** Protected by Telegram's **MTProto** protocol.
> - **At Rest:** Stored on Telegram's servers inside your private channel and protected by your Telegram account security (enable Two-Step Verification / 2FA). **OpenPhotos does not provide end-to-end zero-knowledge client-side encryption for uploaded media.**

To report a security vulnerability, please follow [`SECURITY.md`](SECURITY.md).

---

## Features

- **Telegram Onboarding & Account Controls:**
  - Runtime setup for personal `api_id` and 32-character hexadecimal `api_hash` from `my.telegram.org`, with inline validation and the ability to go back and edit credentials anytime without reinstalling.
  - Searchable all-countries calling code dropdown (`+91`, `+1`, `+44`, etc.) with automatic locale detection and E.164 formatting.
  - Supports **5–8 digit** OTP verification codes, optional 2FA cloud password, keyboard-safe scrolling, and real TDLib logout that preserves your Telegram vault data.
- **Unified Local & Cloud Timeline (`Photos` tab):** Material 3 Google Photos–style chronological grid merging local device items and Telegram cloud backups with clear backup status indicators (`LOCAL_ONLY`, `PENDING_BACKUP`, `UPLOADING`, `BACKED_UP`, `REMOTE_ONLY`).
- **Collections & Cross-Device Albums (`Collections` tab):** Browse Favorites, Trash, Videos, Cloud Only items, on-device MediaStore folders, and custom user albums (create, rename, delete, cover thumbnails, and multi-album memberships synced across devices via Vault Index V2).
- **Metadata Search (`Search` tab):** Fast, non-AI local search and filtering by filename, MIME type, folder path, month/year, and quick presets (Videos, Photos, Favorites, Screenshots, Cloud Only, Not Backed Up, Large Files >= 25 MB).
- **Backup & Storage Hub (`Backup` tab):** Inspect backed-up vs. local storage counts, launch the manual picker, monitor upload progress/errors, and run **Free Up Space** (using Android 11+ `MediaStore.createDeleteRequest` consent) to remove local copies only after verifying cloud backup.
- **Adaptive Continuous & Anti-Spam Backup Engine:**
  - Lightweight batched `MediaStore` discovery scanner and real-time `ContentObserver`.
  - Foreground `WorkManager` (`dataSync`) execution with live silent progress & completion notifications.
  - Sequential anti-spam pacing with jitter, periodic batch cooldowns, full TDLib `420`/`429` (`FLOOD_WAIT` / `SLOWMODE_WAIT`) detection, automatic delayed `WorkManager` resume, and urgent queue-top prioritization when you tap **Back up** on specific items mid-session.
- **Vault Index V2 (Pinned Snapshot & Deltas):** Stores incremental journal deltas (`openphotos_journal_<seq>.json`) and pinned compacted snapshots (`openphotos_index_v2.json`) inside your private vault channel, plus an orphaned-upload reconciler.
- **Full-Screen Detail Viewer:** Swipe navigation, pinch/double-tap zoom, Media3 ExoPlayer video playback, on-demand full-resolution download with expired `file_reference` recovery, and explicit MediaStore export (**Download**).
- **Independent Storage Actions:** Manage local and cloud copies independently (*Delete Device Copy*, *Delete Cloud Copy*, *Delete Everywhere*).

---

## Technology Stack

| Layer | Technology |
| --- | --- |
| Language | Kotlin `2.0.21` |
| UI Framework | Jetpack Compose (BOM `2024.12.01`), Material 3, Material Icons Extended |
| Navigation | Navigation Compose `2.9.8` |
| Architecture | Single-activity MVVM with Hilt DI (`2.57.1`) and Kotlin Coroutines (`1.10.1`) |
| Telegram Client | TDLib prebuilt AAR (`com.github.tdlibx:td:1.8.56` via JitPack) |
| Local Database | Room `2.6.1` (schema v4, exported JSON schemas in `app/schemas/`) |
| Preferences & Crypto | Jetpack DataStore Preferences `1.1.4` + Android Keystore (`AES/GCM/NoPadding`) |
| Serialization | `kotlinx-serialization-json` `1.7.3` |
| Background Work | WorkManager `2.10.1` + Hilt-Work `1.2.0` |
| Media & Thumbnails | Media3 ExoPlayer `1.5.1`, Coil 3 (`3.2.0`) |
| Build System | Gradle `8.11.1`, Android Gradle Plugin `8.7.3`, KSP `2.0.21-1.0.28` |
| Bundled Fonts | Space Grotesk, Inter, JetBrains Mono |
| Testing | JUnit 4 (`4.13.2`), AndroidX Test JUnit / Espresso |

---

## Architecture Overview

```mermaid
graph TD
    subgraph UI ["Presentation Layer (Jetpack Compose & Material 3)"]
        Nav[AppNavGraph]
        Auth[Auth Flow Screens]
        Gallery["Photos / Collections / Search / Detail"]
        BackupUI["Media Picker / Upload Queue / Storage Dashboard"]
        Settings[SettingsScreen]
    end

    subgraph Data ["Domain & Repository Layer"]
        TAR[TelegramAuthRepository]
        VCR[VaultChannelRepository]
        IR[IndexRepository & VaultIndexJournalEngine]
        UR["UploadRepository / AdaptiveUploadScheduler"]
        VR[ViewerRepository]
        MR["MediaRepository / MediaDiscoveryScanner"]
        SMR[StorageManagementRepository]
        AR[AlbumRepository]
    end

    subgraph Infra ["Local Storage & Background Services"]
        TC["TelegramClient (TDLib Wrapper)"]
        SS["SecureStore (Keystore AES-256-GCM)"]
        Room[("Room VaultDatabase v4")]
        WM["AdaptiveBackupWorker / MediaWatcherWorker"]
    end

    subgraph Telegram ["Telegram Cloud (User Account)"]
        Vault["Private Channel: OpenPhotos Vault"]
        Index["Pinned Snapshot & Journal Deltas"]
        Docs["Raw Media Documents & Thumbnails"]
    end

    Nav --> Auth & Gallery & BackupUI & Settings
    Auth & Gallery & BackupUI & Settings --> TAR & VCR & IR & UR & VR & MR & SMR & AR
    TAR & VCR & IR & UR & VR & SMR --> TC
    SS --> TAR & VCR & IR & AR
    Room <--> IR & UR & VR & MR & SMR & AR
    WM --> UR & MR

    TC <==>|MTProto| Vault
    Vault --> Index
    Vault --> Docs
```

### Project Layout

```text
OpenPhotos/
├── app/
│   ├── schemas/                  # Exported Room database schemas (v1–v4)
│   └── src/
│       ├── main/java/com/qaxlabs/openphotos/
│       │   ├── data/             # Repositories, TDLib client, SecureStore, Preferences
│       │   │   ├── db/           # Room entities, DAOs, VaultDatabase
│       │   │   ├── di/           # Hilt DI modules
│       │   │   ├── engine/       # Adaptive backup engine, scheduler, journal, notifications
│       │   │   └── util/         # MediaStore scanner, observer, thumbnail generator
│       │   └── ui/               # Compose screens, ViewModels, theme, components
│       ├── main/res/             # Adaptive icons, brand vectors, fonts, XML rules
│       ├── test/                 # JVM unit tests
│       └── androidTest/          # Instrumented tests
├── docs/                         # Specs and branding assets (`docs/assets/openphotos-logo.svg`)
├── gradle/                       # Gradle wrapper & catalog
├── .github/                      # Issue/PR templates, CI workflow, Dependabot config
├── build.gradle.kts
├── settings.gradle.kts
└── app/build.gradle.kts
```

Additional design and product documentation lives in [`docs/`](docs/):
- [`docs/tech_stack.md`](docs/tech_stack.md)
- [`docs/detailed_requirements_document.md`](docs/detailed_requirements_document.md)
- [`docs/design_system.md`](docs/design_system.md)
- [`docs/telegram_storage_android_prd.md`](docs/telegram_storage_android_prd.md)

---

## Prerequisites

- **JDK:** Java 17 or Java 21 (the Gradle daemon JVM config targets JDK 21; bytecode targets JVM 17)
- **Android Studio:** Ladybug (2024.2) or newer recommended
- **Android SDK:**
  - `compileSdk`: `35` (Android 15)
  - `targetSdk`: `35` (Android 15)
  - `minSdk`: `26` (Android 8.0)
- **Network Access:** Needed on first build to fetch dependencies from Google Maven, Maven Central, and JitPack (`com.github.tdlibx:td`).
- **Telegram API Credentials:** Create a free `api_id` and `api_hash` at [my.telegram.org](https://my.telegram.org) (entered in the app at runtime, never committed to code — see the [Setup & Demo Video](https://www.youtube.com/watch?v=AE-6YAgOUVE)).

---

## Installation & Getting Started

> Prefer watching a walkthrough? Check out the **[Setup & Demo Video](https://www.youtube.com/watch?v=AE-6YAgOUVE)** first.

### Option A: Install Prebuilt APK (Fastest)
1. Download the latest `openphotos-debug.apk` from the [GitHub Releases](https://github.com/Yadavallitejas/OpenPhotos/releases) page.
2. Install it on your Android device (Android 8.0 / API 26+).

### Option B: Build from Source
1. **Clone the repository:**
   ```bash
   git clone https://github.com/Yadavallitejas/OpenPhotos.git
   cd OpenPhotos
   ```
2. **Ensure Gradle wrapper is executable (macOS/Linux):**
   ```bash
   chmod +x gradlew
   ```
3. **Build and install the debug APK** on a connected Android device or emulator:
   ```bash
   ./gradlew :app:installDebug
   ```

### First Launch Setup
1. Open **OpenPhotos** on your device.
2. Enter your personal Telegram `api_id` and 32-character `api_hash` from [my.telegram.org](https://my.telegram.org).
3. Choose your country from the dropdown and sign in with your phone number, 5–8 digit OTP code, and 2FA cloud password (if enabled).
4. Grant photo/video and notification permissions when prompted.

---

## Environment Configuration

OpenPhotos requires **no `.env` file** for local builds or development. Telegram credentials are entered at runtime inside the app and encrypted via Android Keystore.

See [`.env.example`](.env.example) for placeholder documentation covering runtime credentials and optional release signing variables if you choose to configure signed release builds.

---

## Development Setup & Running Locally

1. Open the cloned `OpenPhotos` folder in **Android Studio**.
2. Wait for Gradle sync to finish (Android Studio will configure `local.properties` with your local `sdk.dir` automatically; `local.properties` is gitignored).
3. If building from the command line without Android Studio, set `ANDROID_HOME` (or create `local.properties` with `sdk.dir=/path/to/android/sdk`).
4. Select an emulator or physical device running Android 8.0 (API 26) or higher and click **Run** (or execute `./gradlew :app:installDebug`).

---

## Build Instructions

### Debug APK
```bash
./gradlew :app:assembleDebug
```
Output: `app/build/outputs/apk/debug/openphotos-debug.apk`

### Release APK (unsigned)
```bash
./gradlew :app:assembleRelease
```
> **Note:** Release minification (`isMinifyEnabled`) is currently disabled and no signing configuration is committed in `app/build/gradle.kts`. Configure your own keystore locally or via CI secrets before distributing production builds.

### Android Lint
```bash
./gradlew :app:lintDebug
```
> **Known issue:** On the current AGP `8.7.3` + AndroidX dependency combination, `:app:lintDebug` crashes in `androidx.lifecycle.lint.NonNullableMutableLiveDataDetector` (`IncompatibleClassChangeError` on `KaCallableMemberCall`). Aligning AGP/AndroidX versions (or disabling `NullSafeMutableLiveData` in `android.lint`) is required before re-enabling lint as a blocking CI check.

---

## Testing

### JVM Unit Tests
```bash
./gradlew :app:testDebugUnitTest
```
Unit tests are located in `app/src/test/java/com/qaxlabs/openphotos/` and cover auth/country-code validation, the backup engine, adaptive upload scheduler & rate-limit parsing, priority queue, journal engine, orphaned upload reconciler, media discovery scanner, repositories, gallery filters, and index V2 migration helpers.

### Instrumented Tests (device or emulator required)
```bash
./gradlew :app:connectedDebugAndroidTest
```

---

## Known Limitations

- **No end-to-end client-side media encryption:** Media is protected in transit by MTProto and stored in your private Telegram channel, not encrypted with a separate user-held key.
- **Database migration `3 -> 4`:** `VaultDatabase.MIGRATION_3_4` is currently out of sync with the exported v4 schema (`backup_sessions` table and updated `backup_tasks` columns). Because `fallbackToDestructiveMigration()` is enabled, upgrading directly from v3 may need alignment before production upgrades.
- **Release build configuration:** `app/build.gradle.kts` currently sets `isMinifyEnabled = false` and references `proguard-rules.pro` (not yet present; default keep rules live in `app/src/main/keepRules/rules.keep`).
- **Pre-release signing:** Official release APKs are currently debug builds without a release signing key.

---

## Community & Follow

Follow **Qax Labs** for OpenPhotos releases, setup guides, and updates:

- **YouTube:** [youtube.com/@Qaxlabs](https://www.youtube.com/@Qaxlabs)
- **Instagram:** [@qaxlabs](https://www.instagram.com/qaxlabs/)
- **X:** [@QaxLabs](https://x.com/QaxLabs)
- **Threads:** [@qaxlabs](https://www.threads.com/@qaxlabs)
- **GitHub:** [Yadavallitejas/OpenPhotos](https://github.com/Yadavallitejas/OpenPhotos/)

---

## Contributing

Contributions are welcome! Please read [`CONTRIBUTING.md`](CONTRIBUTING.md) and [`CODE_OF_CONDUCT.md`](CODE_OF_CONDUCT.md) before opening an issue or pull request.

See [`CHANGELOG.md`](CHANGELOG.md) for release history.

---

## License

This project is licensed under the **MIT License**. See [`LICENSE`](LICENSE) for the full text.

---

## Acknowledgements

OpenPhotos is built on top of open-source software and typefaces:

- [TDLib](https://github.com/tdlib/td) (Boost Software License 1.0) and [tdlibx/td](https://github.com/tdlibx/td) for the prebuilt Android AAR
- [AndroidX](https://developer.android.com/jetpack), Jetpack Compose, Room, Hilt, WorkManager, DataStore, and Media3 (Apache License 2.0)
- [Coil](https://github.com/coil-kt/coil) for image and video thumbnail loading (Apache License 2.0)
- [Kotlin Coroutines & kotlinx.serialization](https://github.com/Kotlin) (Apache License 2.0)
- [Inter](https://github.com/rsms/inter), [Space Grotesk](https://github.com/floriankarsten/space-grotesk), and [JetBrains Mono](https://github.com/JetBrains/JetBrainsMono) (SIL Open Font License 1.1)
