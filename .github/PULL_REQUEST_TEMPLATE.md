## Summary

<!-- Describe what this PR changes and why. -->

## Related Issues

<!-- e.g., Closes #123 -->

## Type of Change

- [ ] Bug fix (non-breaking change that fixes an issue)
- [ ] New feature (non-breaking change that adds functionality)
- [ ] Breaking change (fix or feature causing existing behavior or database schema to change)
- [ ] Documentation / repository configuration
- [ ] Refactor / cleanup / tests

## Testing Performed

<!-- Describe how you verified this change (commands run, device/emulator used). -->

- [ ] `./gradlew :app:testDebugUnitTest`
- [ ] `./gradlew :app:assembleDebug`
- [ ] `./gradlew :app:lintDebug` (optional until AGP `8.7.3` / `NonNullableMutableLiveDataDetector` crash is resolved)
- [ ] Tested on emulator / physical device (Android version: `___`)

## Checklist

- [ ] My changes follow the project's Kotlin/Compose style and repository architecture (`ViewModel`s do not import TDLib directly).
- [ ] No API keys, credentials, phone numbers, keystores, `.env` files, or personal media are included.
- [ ] If Room entities or database version changed, I added a migration and committed the updated schema under `app/schemas/`.
- [ ] I updated unit tests and/or documentation where relevant.
- [ ] My changes are licensed under the project's MIT License.
