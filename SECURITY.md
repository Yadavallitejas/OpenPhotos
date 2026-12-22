# Security Policy

## Supported Versions

Security fixes are applied to the latest commit on `main` and the most recent tagged release.

| Version | Supported |
| --- | --- |
| `1.0.x` (`main`) | Yes |
| Older commits | No |

## Reporting a Vulnerability

**Please do not report security vulnerabilities through public GitHub issues, discussions, or pull requests.**

To report a vulnerability privately:

1. Open the repository's **Security** tab on GitHub:
   <https://github.com/Yadavallitejas/OpenPhotos/security/advisories/new>
2. Click **Report a vulnerability** (GitHub Private Vulnerability Reporting).
3. Include as much detail as possible:
   - Affected version / commit SHA
   - Steps to reproduce or proof-of-concept
   - Impact assessment (what an attacker could access or modify)
   - Suggested remediation, if known

> **Maintainer note:** Ensure **Private vulnerability reporting** is enabled in
> **Settings → Code security and analysis** on GitHub.

### What to Expect

- **Acknowledgement:** Best-effort within 72 hours.
- **Triage & Assessment:** We will reproduce and assess the report, then share a plan or ask clarifying questions.
- **Fix & Disclosure:** Once a fix is prepared, we will coordinate disclosure timing with you and credit you in the advisory/changelog if desired.

## Security Model & Scope

### In Scope
- Local credential protection (`SecureStore`, Android Keystore AES-256-GCM handling, DataStore storage)
- TDLib session handling, logout cleanup, and API credential persistence
- Android backup/data-extraction exclusions and `FileProvider` exposure
- Room database integrity, media deletion logic (ensuring unintended cloud/local deletions cannot occur)
- GitHub Actions workflow permissions and supply-chain security
- Vulnerabilities in bundled dependencies (`com.github.tdlibx:td`, AndroidX, Coil, Media3)

### Known Architectural Boundaries (Out of Scope)
- **No end-to-end zero-knowledge media encryption:** Files uploaded to your private Telegram vault channel are protected in transit by MTProto and at rest by Telegram's servers—not encrypted with a separate user-held key before upload.
- **Telegram server-side security and account compromise:** Please enable Two-Step Verification (2FA) on your Telegram account and keep your `api_id` / `api_hash` private.
- **Official release signing:** Current pre-release CI builds produce unsigned/debug APKs. Users who build from source or sideload APKs should verify the build source.
