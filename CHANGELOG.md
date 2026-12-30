## [2.17.0](https://github.com/darsaliq00/PatchBox/releases/tag/v2.17.0) (2026-12-30)

### Features

* **Battery & Thermal Guard:** Monitors battery %, charging state, and temperature; safely pauses background queue runs when low or warm (configurable thresholds).
* **Multi-Mirror Fallback Order:** Customize the priority order of APKMirror, APKPure, and Uptodown fallback search buttons in `AutoApkDownloadDialog`.
* **Upgraded Auto-Queue Notification:** Adds a 1-tap **Patch outdated** action on background queue completion notifications while respecting battery & thermal limits.
* **Patch Conflict & Dependency Checker:** Scans enabled sources for duplicate patches across bundles, multiple clone/rename providers, and missing MicroG/GmsCore companions.
* **App Cloning Helper:** Lists apps whose loaded bundles include package-rename patches and copies suggested side-by-side package IDs with one tap.
* **Split APK Merger:** Combines `.apks` / `.xapk` / `.apkm` split bundles into a single APK (preserving native library alignment, stripping stale signatures, and signing with PatchBox's internal keystore).

## [2.16.0](https://github.com/darsaliq00/PatchBox/releases/tag/v2.16.0) (2026-12-30)

### Features

* **DNS-over-HTTPS & Proxy:** Choose Cloudflare, Google, Quad9, or AdGuard DoH plus optional HTTP or SOCKS5 proxy (applied immediately via live OkHttp hooks).
* **Local Wi-Fi Quick Share:** Built-in temporary HTTP LAN server to share any installed app (`.apk`/`.apks`) or local file via QR code with live download counter.
* **WebDAV Cloud Sync:** Configure Nextcloud/OwnCloud/Synology/WebDAV credentials to test, upload, and restore full AES-256-GCM encrypted `.patchbox` backups.
* **Patch Diff Viewer:** Save baseline snapshots of loaded patch sources and inspect added/removed patches and version changes after updates.
* **Run History & Speed Log:** Ring-buffered local log recording downloads (with average MB/s), installs, and rollbacks.
* **1-Tap Rollback:** Automatically snapshots previous single-APK builds before updates (up to 8 apps) for quick restoration.
* **Quick Settings Tile & Home-Screen Widget:** Jump straight into **Discover** from Quick Settings, or pin the compact status widget showing patched/source counts with **Apps** and **Discover** shortcuts.
* **Icon & Branding Studio:** Quick hub to switch PatchBox's launcher icon and create custom adaptive icons and headers for patched apps.

## [2.15.0](https://github.com/darsaliq00/PatchBox/releases/tag/v2.15.0) (2026-12-30)

### Features

* **Discover Tab (4th Main Tab):** Scans installed apps (including preinstalled/updated apps like YouTube, YouTube Music, and Gboard), checks both your added sources and PatchBox's online directory (`sources-directory.json` + optional deep scan), and lets you consent-add recommended third-party patch bundles with one tap.
* **Full `.patchbox` Restore:** Encrypted `.patchbox` restore now restores settings, sources, and patch selections alongside presets and your internal patching keystore.
* **Presets & QR Upgrade:** Added 1-tap **Apply Preset** and **Scan QR image** (decodes QR codes directly from gallery images via ZXing without needing camera permissions).
* **`arm64-v8a`-Aware In-App Updater:** `app-release.json` now includes `arm64_download_url`, and the updater automatically downloads the smaller `arm64-v8a` APK on 64-bit ARM devices.
* **APK Extractor (Split-Aware):** Export any installed app directly as a single `.apk` or split `.apks` archive from **PatchBox Tools**.
* **MicroG / GmsCore Helper:** Detects installed GmsCore/MicroG version, flags battery optimization issues, and offers quick links to settings and official releases.
* **Source Signing-Key Pinning:** Trust-on-first-use signing key tracking for remote patch sources with alerts if a key changes.
* **Duplicate Guard & Auto-Cleanup:** Added SHA-256 duplicate lookup helper in `ApkVerifier` and optional auto-delete of cached stock APKs after successful installs.

## [2.14.0](https://github.com/darsaliq00/PatchBox/releases/tag/v2.14.0) (2026-12-28)

### Features

* **Faster APKMirror & Mirror Downloads:** Added a dedicated HTTP/2 download client with wider per-host connection pooling, 64 KB buffers, live `MB/s` speed display, and 4-connection parallel HTTP `Range` downloads (with automatic single-stream fallback when a CDN restricts multi-connection requests).
* **Pre-Patch APK Verifier:** Verifies package name, version, ABI compatibility, SHA-256 hash, and signing certificate before patching downloaded APKs and split bundles.
* **Native Source Directory:** Added an in-app searchable source catalog backed by `sources-directory.json` with verified repos (`Morphe Patches`, `Piko`, `Gboard Patches`) and 1-tap add.
* **Patch Presets & QR Sharing:** Save reusable source profiles locally, export/import preset JSON, and generate scannable QR codes via ZXing.
* **Encrypted `.patchbox` Backup:** Single-file AES-256-GCM (PBKDF2-HMAC-SHA256) password-protected backup bundling settings, presets, and the internal app-patching keystore.
* **Play Store Inspector & Version Picker:** Inspect split APK files/sizes before downloading and pull specific version codes manually.
* **Standalone Split Installer:** Directly install `.apk`, `.apks`, `.xapk`, and `.apkm` bundles via `PackageInstaller.Session`.
* **Auto-Download Queue:** Scheduled background APK pre-downloading every 12h with Wi-Fi-only and charging-only constraints plus ready-to-patch notifications.
* **Health & Overview Dashboard:** Live summary of configured sources, patched apps, and cached APK storage inside **Settings → PatchBox Tools**.
* **`arm64-v8a` Lightweight Builds:** Added `-PtargetAbi=arm64-v8a` support and published an `arm64-v8a` APK alongside the universal build on GitHub Releases.

## [2.13.1](https://github.com/darsaliq00/PatchBox/releases/tag/v2.13.1) (2026-12-28)

### Features

* **Release Signing:** First build signed with PatchBox's dedicated 4096-bit RSA release keystore. All future releases will update cleanly in place.
* **In-App Updates & Notifications:** Switched to clean semantic version tags (`v2.13.1`, `v2.13.2`, …) and added automatic version stamping in CI so background update notifications and the in-app updater detect new releases reliably.

## [2.13.0-patchbox.5](https://github.com/darsaliq00/PatchBox/releases/tag/v2.13.0-patchbox.5) (2026-12-28)

### Features

* **Custom Deep Links:** Registered native `patchbox://add-source` deep-link handling and updated shared source links to emit `patchbox://add-source?...`.
* **Download Resume:** Added HTTP `Range` resume support for interrupted direct/WebView APK downloads (preserving `.part` files on transient network errors).
* **Quick Mirror Search:** Added one-tap **APKMirror**, **APKPure**, and **Uptodown** search shortcuts inside the automatic download fallback dialog.
* **Static Update Feed:** Added `app-release.json` auto-updated by GitHub Actions and switched update checks to read it first with direct fallback to PatchBox's GitHub Releases API (removing upstream Morphe API update/blocklist calls).
* **Optional Release Signing:** Wired optional `KEYSTORE_BASE64` / password / alias GitHub Actions secrets into the release workflow.

### Bug Fixes

* **Release Notes:** Fixed the workflow release notes template to report `com.msinfotech.patchbox`.

## [2.13.0-patchbox.4](https://github.com/darsaliq00/PatchBox/releases/tag/v2.13.0-patchbox.4) (2026-12-27)

### Features

* **Auto-Add Third-Party Sources:** Opened community patch directories inside PatchBox's in-app WebView and intercepted both `https://morphe.software/add-source` and explicit-package `intent://` links so third-party repos open directly in PatchBox's Add Source dialog.
* **Share Sheet Support:** Added `text/plain` share handling so `add-source` and GitHub/GitLab/Codeberg repository links shared from other apps can be added directly into PatchBox.
* **Package Name:** Changed Android application ID to `com.msinfotech.patchbox`.

## [2.13.0-patchbox.3](https://github.com/darsaliq00/PatchBox/releases/tag/v2.13.0-patchbox.3) (2026-12-27)

### Features

* **Rebranding:** Replaced remaining user-facing Morphe references across all 69 locale string files, settings labels, backup/export/log filenames, About dialog links, and Easter egg text with PatchBox.
* **Updates & Changelogs:** Pointed manager update checks and changelog loading directly to PatchBox's GitHub Releases and repository changelog.
* **Credits:** Updated the Contributors dialog to display PatchBox and upstream project credits (`Morphe`, `Aurora gplayapi`, `URV`, `ReVanced`) instead of fetching the upstream live contributor/supporter API.
* **Language Picker:** Removed the link to the upstream translation website.

### Bug Fixes

* **Root Installer:** Updated root mount status messages to reference PatchBox.
* **Update Errors:** Updated download error fallback text to reference PatchBox.

## [2.13.0-patchbox.2](https://github.com/darsaliq00/PatchBox/releases/tag/v2.13.0-patchbox.2) (2026-12-27)

### Features

* **Standalone Repository:** Published PatchBox as its own repository (`darsaliq00/PatchBox`) with full GPLv3, upstream attribution, and third-party license compliance in `NOTICE` and `README.md`.
* **Icons & Branding:** Replaced all launcher, adaptive, monochrome, notification, `.mpp`, and wordmark icons with original PatchBox isometric cube artwork.

## [2.13.0-patchbox.1](https://github.com/darsaliq00/PatchBox/releases/tag/v2.13.0-patchbox.1) (2026-12-27)

### Features

* **Built-in APK Downloader:** Added automatic in-app APK downloading powered by Aurora OSS `gplayapi` 4.0.1 (anonymous check-in and Google account/AAS login), direct HTTP / GitHub Releases downloads, and an in-app WebView fallback with download capture.
* **Side-by-Side Install:** Changed application ID to `com.darsaliq.patchbox` and disabled Firebase/Google Services so PatchBox installs alongside upstream builds.
* **Base:** Initial standalone release derived from `MorpheApp/morphe-manager` v2.13.0.
