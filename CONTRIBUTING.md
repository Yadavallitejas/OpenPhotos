# Contributing to OpenPhotos

Thank you for your interest in contributing to **OpenPhotos**! Every bug report, documentation improvement, test, and pull request helps make the project better.

By participating in this project, you agree to abide by our [Code of Conduct](CODE_OF_CONDUCT.md).

---

## Ways to Contribute

- **Report bugs** using the [Bug Report](.github/ISSUE_TEMPLATE/bug_report.yml) template.
- **Suggest features** using the [Feature Request](.github/ISSUE_TEMPLATE/feature_request.yml) template.
- **Improve documentation** (README, KDoc, setup guides, screenshots without personal data).
- **Write tests** for repositories, backup engines, ViewModels, or Room migrations.
- **Fix bugs or implement approved features** via pull requests.

> For security vulnerabilities, **do not** open a public issue. Follow [`SECURITY.md`](SECURITY.md).

---

## Development Setup

### Prerequisites

- **JDK 17 or 21** (Gradle daemon JVM targets 21; Kotlin/Java bytecode targets 17)
- **Android Studio Ladybug (2024.2)+** recommended
- **Android SDK** with platform `35` and build-tools `35.0.0` (Min SDK `26`)
- A personal Telegram `api_id` and `api_hash` from [my.telegram.org](https://my.telegram.org) if testing against Telegram

### Clone & Build

```bash
git clone https://github.com/Yadavallitejas/OpenPhotos.git
cd OpenPhotos
chmod +x gradlew
./gradlew :app:assembleDebug
```

### Run Tests & Lint

```bash
./gradlew :app:testDebugUnitTest
./gradlew :app:lintDebug
```

For instrumented tests on a connected device/emulator:

```bash
./gradlew :app:connectedDebugAndroidTest
```

---

## Making Changes

1. **Check existing issues and PRs** to avoid duplicate work. For large changes or new features, open an issue first to discuss the approach.
2. **Fork and create a branch** from `main`:
   ```bash
   git checkout -b fix/short-description
   # or
   git checkout -b feat/short-description
   ```
3. **Keep changes focused** and follow the repository's existing architecture:
   - Keep TDLib calls encapsulated inside `TelegramClient` and the data/repository layer (`ViewModel`s and Compose UI should not import `org.drinkless.tdlib.*`).
   - Follow standard Kotlin official code style (`kotlin.code.style=official` in `gradle.properties`).
   - Never hardcode or commit API keys, phone numbers, keystores, `.env` files, or personal media.
   - If you modify any Room `@Entity` or `@Database` version, include a proper `Migration` and commit the updated exported schema JSON under `app/schemas/`.
4. **Add or update unit tests** for any new or changed behavior in `app/src/test/`.
5. **Verify locally** that unit tests and the debug build pass before opening your PR.

---

## Commit Message Guidelines

We recommend concise [Conventional Commits](https://www.conventionalcommits.org/):

- `feat:` new feature
- `fix:` bug fix
- `docs:` documentation updates
- `test:` adding or updating tests
- `refactor:` code restructuring without behavior changes
- `ci:` GitHub Actions / workflow changes
- `chore:` maintenance tasks

Example: `fix(vault): prevent duplicate channel creation on login`

---

## Submitting a Pull Request

1. Push your branch to your fork and open a pull request targeting `main`.
2. Fill out the [Pull Request template](.github/PULL_REQUEST_TEMPLATE.md), describing *what* changed, *why*, and how you tested it.
3. Ensure the CI workflow passes (`unit tests` and `debug build`).
4. Respond to review feedback constructively.

---

## License

By contributing, you agree that your contributions will be licensed under the project's [MIT License](LICENSE).
