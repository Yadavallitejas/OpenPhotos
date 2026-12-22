# Changelog

All notable changes to **OpenPhotos** will be documented in this file.

The format is based on [Keep a Changelog](https://keepachangelog.com/en/1.1.0/),
and this project adheres to [Semantic Versioning](https://semver.org/spec/v2.0.0.html).

## [Unreleased]

## [1.1.0] - 2026-12-22

### Added
- Google Photos-inspired Material 3 UX overhaul across Photos timeline, Collections (Favorites, Trash, Videos, Cloud Only, Device Folders, User Albums), Metadata Search, and Backup/Storage hub.
- Cross-device album synchronization via Vault Index V2 snapshots (pinned in the vault channel and discoverable via server-side search) and backward-compatible incremental `VaultIndexDelta` album payloads.
- Telegram anti-spam pacing and automatic recovery: sequential upload pacing with jitter and periodic batch cooldowns, full detection of TDLib `420`/`429` (`FLOOD_WAIT` / `SLOWMODE_WAIT`) and account restrictions, and automatic delayed `WorkManager` resume.
- Live foreground backup progress & completion notifications (`BackupNotificationHelper`, `AdaptiveBackupWorker`) with Android 13+ `POST_NOTIFICATIONS` support.
- Urgent queue-top prioritization: opening or selecting queued/pending items and tapping Back up promotes them immediately ahead of bulk Backup All queues.
- Crisp vector OpenPhotos branding (`ic_brand_mark`, `ic_brand_cloud_badge`, adaptive launcher icon) across launcher, splash, onboarding, top app bar, and Settings.
- Open-source community documentation (`CONTRIBUTING.md`, `CODE_OF_CONDUCT.md`, `SECURITY.md`, `.env.example`), GitHub issue/PR templates, and Dependabot configuration.
- CI workflow checks for JVM unit tests, updated GitHub Actions (`checkout@v7`, `setup-java@v6`, `upload-artifact@v7`, `download-artifact@v8`), and least-privilege tag-only release publishing (`lintDebug` temporarily deferred due to an AGP `8.7.3` / `NonNullableMutableLiveDataDetector` crash).

### Changed
- Batched Room media discovery diffs and chunked ID queries (500-item batches) to eliminate main-thread freezes, SQLite variable-limit errors, and UI lag during large backups.
- Reduced RAM and SQLite churn while uploading via SQL session progress aggregation, throttled DB progress updates (`2.5s`), incremental delta index pushes (`deltaMediaIds`), and `RGB_565` thumbnail decoding.
- Standardized project license references to **MIT License** across `README.md` and `SettingsScreen.kt`.
- Updated `SettingsScreen.kt` to read the displayed app version dynamically from `BuildConfig.VERSION_NAME` (`v1.1.0`) and canonical `OpenPhotos` links.
- Consolidated duplicate documentation files under `docs/` (`design_system copy.md` merged into `design_system.md`; superseded `DRD.md` removed in favor of `detailed_requirements_document.md`).
- Expanded `.gitignore` to exclude signing keys, keystores, `.env.*` files, and native build directories.

### Fixed
- Fixed EXIF thumbnail orientation, Telegram thumbnail/full-res `file_reference` refresh (`GetChatHistory`), `UpdateMessageSendSucceeded` temp message ID race, and single-item failure handling so queues continue instead of stalling.
- Fixed Android 11+ free-up-space device deletion consent (`MediaStore.createDeleteRequest`) and Android 14+ selected photos permission support (`READ_MEDIA_VISUAL_USER_SELECTED`).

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

[Unreleased]: https://github.com/Yadavallitejas/OpenPhotos/compare/v1.1.0...HEAD
[1.1.0]: https://github.com/Yadavallitejas/OpenPhotos/compare/v1.0.0...v1.1.0
[1.0.0]: https://github.com/Yadavallitejas/OpenPhotos/releases/tag/v1.0.0
