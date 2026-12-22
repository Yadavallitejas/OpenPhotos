# Changelog

All notable changes to **OpenPhotos** will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

### Added
- Open-source community documentation: `CONTRIBUTING.md`, `CODE_OF_CONDUCT.md`, `SECURITY.md`, `CHANGELOG.md`, and `.env.example`.
- GitHub issue templates (Bug Report, Feature Request), Pull Request template, and Dependabot configuration for Gradle and GitHub Actions.
- CI workflow checks for JVM unit tests and least-privilege separation between CI builds and tagged releases (`lintDebug` temporarily deferred due to an AGP `8.7.3` / `NonNullableMutableLiveDataDetector` crash).

### Changed
- Standardized project license references to **MIT License** across `README.md` and `SettingsScreen.kt` to match the existing `LICENSE` file.
- Updated repository URLs in `README.md` and `SettingsScreen.kt` from `open-photos` to `OpenPhotos`.
- Updated `SettingsScreen.kt` to read the displayed app version dynamically from `BuildConfig.VERSION_NAME` (`v1.0`).
- Consolidated duplicate documentation files under `docs/` (`design_system copy.md` merged into `design_system.md`; superseded `DRD.md` removed in favor of `detailed_requirements_document.md`).
- Expanded `.gitignore` to exclude signing keys, keystores, `.env.*` files, and native build directories.

### Security
- Wired `backup_rules.xml` and `data_extraction_rules.xml` into `AndroidManifest.xml` to exclude encrypted credential DataStore (`openphotos_secure.preferences_pb`), TDLib session files (`tdlib/`), and the local Room database (`vault_db`) from Android Auto Backup and device-to-device transfers.

## [1.0.0] - 2026-09-12

Initial public release of OpenPhotos.

### Added
- Android application scaffold (`com.qaxlabs.openphotos`) with Kotlin, Jetpack Compose, Material 3, Hilt, Room, WorkManager, DataStore, Media3 ExoPlayer, Coil 3, and TDLib (`com.github.tdlibx:td`).
- First-run Telegram authentication flow (API credentials, phone number, OTP, optional 2FA password) and real TDLib logout.
- Hardware-backed on-device credential encryption (`SecureStore` with Android Keystore AES-256-GCM + DataStore).
- Dedicated private Telegram vault channel discovery and reuse (`OpenPhotos Vault`), with fix to prevent duplicate channel creation on login (#4).
- API credential persistence improvements and debug APK naming (`openphotos-debug.apk`) (#3).
- Unified local and cloud media gallery, Collections (Favorites, Trash, Videos, Cloud Only, device folders, custom albums), Metadata Search, Backup & Storage Dashboard, and full-screen media viewer with pinch/double-tap zoom and explicit MediaStore export.
- Adaptive continuous backup engine with `MediaStore` discovery scanner, `ContentObserver`, priority queue (`P0`–`P4`) with anti-starvation, MTProto `FLOOD_WAIT` backoff, orphaned upload reconciler, and Vault Index V2 (snapshots + journal deltas).
- Automated GitHub Actions debug APK build workflow (#1, #2).
- Unit test suite covering repositories, backup engine, scheduler, discovery scanner, index migration, and gallery filtering.

[Unreleased]: https://github.com/Yadavallitejas/OpenPhotos/compare/v1.0.0...HEAD
[1.0.0]: https://github.com/Yadavallitejas/OpenPhotos/releases/tag/v1.0.0
