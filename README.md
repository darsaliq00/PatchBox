<div align="center">
  <img src="assets/patchbox_logo.svg" width="128" height="128" alt="PatchBox logo" />

  <h1>PatchBox</h1>

  <p><strong>An open-source Android app patcher with a built-in APK downloader.</strong><br/>
  Fetch the exact target APK inside the app, apply patches locally on your device, and install — no root required.</p>

  <p>
    <a href="https://github.com/darsaliq00/PatchBox/releases"><img alt="Releases" src="https://img.shields.io/github/v/release/darsaliq00/PatchBox?label=Release&color=4F46E5" /></a>
    <a href="LICENSE"><img alt="License: GPL-3.0" src="https://img.shields.io/badge/License-GPL--3.0-10B981" /></a>
    <img alt="Android 8.0+" src="https://img.shields.io/badge/Android-8.0%2B-0EA5E9" />
  </p>

  <p>
    <a href="https://github.com/darsaliq00/PatchBox/releases/latest"><strong>→ Download Latest Release</strong></a>
    &nbsp;·&nbsp;
    <a href="docs/README.md"><strong>Guides</strong></a>
    &nbsp;·&nbsp;
    <a href="#-credits--attribution"><strong>Credits</strong></a>
    &nbsp;·&nbsp;
    <a href="#-license--trademark-compliance"><strong>License</strong></a>
  </p>
</div>

---

## ✨ Overview

**PatchBox** is an independent, GPLv3-licensed Android app patcher based on [`MorpheApp/morphe-manager`](https://github.com/MorpheApp/morphe-manager) and integrated with [`AuroraOSS/gplayapi`](https://gitlab.com/AuroraOSS/gplayapi).

It patches compatible Android apps locally on your device and eliminates manual APK hunting with a built-in multi-stage downloader:

1. **Google Play Store (`gplayapi` 4.0.1)** — anonymous checkin by default (no Google account or external dispenser required), plus optional Google account / AAS token sign-in.
2. **Direct HTTP & GitHub Releases** — fetches direct APK/archive links and ABI-matched GitHub release assets with live progress.
3. **In-app WebView fallback** — opens fallback pages (APKMirror, Uptodown, APKCube, etc.) inside PatchBox, automatically intercepts the APK download (with cookies, `User-Agent`, and `Referer` preserved), and hands the file straight into verification and patching.

PatchBox uses its own distinct **name**, **package ID** (`com.msinfotech.patchbox`), **launcher icon**, **notification icons**, and **wordmark**, so it installs cleanly side-by-side with official Morphe Manager.

---

## 📲 Download & Install

1. Go to the **[Releases page](https://github.com/darsaliq00/PatchBox/releases)**.
2. Download `PatchBox-<version>-release.apk` under **Assets**.
3. Open the APK on your Android device (Android 8.0+) and tap **Install**.
4. Enable **Install unknown apps** if prompted by Android.

> *Note: GitHub Actions release builds are signed with the default debug keystore unless you supply a custom `keystore.jks` secret. Always download APKs from this repository's Releases page.*

---

## ⬇️ Built-in APK Downloader

When patching an app and tapping **"Yes, help me find the APK"**, PatchBox automatically runs:

| Stage | Source | Notes |
| --- | --- | --- |
| 1 | **Google Play (`gplayapi` 4.0.1)** | Requests the exact `deviceVersionCode` declared by the patch bundle (falling back across compatible `versionCodes` or latest version). Uses a TV profile (`bravia_vu2`) automatically for Android TV builds. Packs split APKs into `.apks` when split archives are allowed. |
| 2 | **Direct HTTP / GitHub Releases** | Downloads direct `.apk`/`.apkm`/`.apks`/`.xapk` links and ABI-matched GitHub release assets directly inside the app with live progress. |
| 3 | **In-app WebView fallback** | Opens fallback pages inside PatchBox. Once a download starts (including after any interactive check you complete yourself), `DownloadListener` captures the file and streams it inside the app. |

Every downloaded file still passes through the standard **package name**, **version**, and **signature** checks before patching begins.

### Configuring the Downloader

Open **Settings → Files → Built-in APK downloader**:

- **Download from Google Play first** — toggle Play-first resolution on/off.
- **In-app browser fallback** — automatically open fallback web pages inside PatchBox.
- **Authentication mode:**
  - **Anonymous mode** *(default)* — direct anonymous Play checkin; no Google account or token dispenser server needed.
  - **Google account** — sign in via the embedded `accounts.google.com/EmbeddedSetup` WebView, or enter an email + long-lived AAS token (`aas_et/…`).
- **Test connection** — verify anonymous checkin or validate your saved Google session.
- **Device profile** — choose which bundled device profile Google Play serves builds for (default: `Pixel 9a`).

> **Account safety note:** If you enable Google account mode, use a **throwaway/burner Google account** rather than your primary account. Google may flag accounts used with unofficial Play clients. Auth tokens remain strictly on your device and are never included in settings backups.

---

## 🔧 Features

- **Simple & Expert patching modes** — one-tap curated defaults or full per-patch selection, options, and real-time logs.
- **Split APK & architecture optimization** — handles `.apk`, `.apks`, `.apkm`, and `.xapk`, stripping unused native libraries if enabled.
- **Batch patching** — queue multiple apps in one run.
- **Multiple installers** — Standard Android installer, Shizuku / Shizuku+ / Sui, Root mount (Magisk / KernelSU), Play Store installer variants, and third-party installers.
- **Patch sources** — add compatible patch bundles via URL or local `.mpp` files, with prerelease toggles and sorting/categories.
- **Customization** — Material You, Pure Black OLED theme, custom accent colors, custom app icons/names/header logos for patched apps, and animated backgrounds.
- **Backups & keystore management** — JSON settings import/export (excluding auth credentials) and signing keystore import/export.
- **Built-in file picker & storage manager** — manage saved original and patched APKs cleanly.
- **Privacy & independence** — upstream Firebase Cloud Messaging / `google-services` is disabled in PatchBox; patching happens locally on your device.

> Step-by-step usage guides from upstream are available in [`docs/`](docs/README.md).

---

## 🏗️ Building from Source

### Via GitHub Actions (Recommended)

Run **Actions → Build PatchBox APK** manually with:

- **`variant`**: `release` *(default — R8 minified, resource shrunk)* or `debug`
- **`release_tag`** *(optional)*: publish the built APK straight to a GitHub Release (e.g., `v2.13.0-patchbox.2`)
- **`existing_run_id`** *(optional)*: reuse an already-built APK artifact from a previous run instead of rebuilding

### Locally

Requirements:
- JDK 17, JDK 21, and JDK 25 (see [`.github/actions/setup-build/action.yml`](.github/actions/setup-build/action.yml))
- Android SDK (`platforms;android-37.1`, `build-tools;36.0.0`, NDK `28.2.13676358`)
- Either a `GITHUB_TOKEN` with `read:packages` access for `app.morphe:morphe-patcher`, or a sibling checkout of [`MorpheApp/morphe-patcher`](https://github.com/MorpheApp/morphe-patcher) at tag `v2.9.2` (automatically picked up as a composite build by [`settings.gradle.kts`](settings.gradle.kts)).

```bash
./gradlew :app:assembleRelease
```

---

## 🙏 Credits & Attribution

PatchBox is built on the work of these open-source projects and contributors:

- **[Morphe Manager](https://github.com/MorpheApp/morphe-manager)** (`MorpheApp`) — core Android patcher application, UI architecture, batch patcher, installer integrations, and embedded JVM runtime. *(GPL-3.0 + Section 7)*
- **[Aurora OSS — `gplayapi`](https://gitlab.com/AuroraOSS/gplayapi)** (v4.0.1) — Kotlin Google Play Store API library powering built-in anonymous and authenticated APK delivery. *(GPL-3.0-or-later)*
- **[ReVanced Manager](https://github.com/ReVanced/revanced-manager)** & **[Universal ReVanced Manager (URV)](https://github.com/Jman-Github/Universal-ReVanced-Manager)** — upstream foundations acknowledged by Morphe Manager.
- **Additional libraries:** [ARSCLib](https://github.com/REAndroid/ARSCLib), [libsu](https://github.com/topjohnwu/libsu), [Shizuku](https://github.com/RikkaApps/Shizuku-API), [Ktor](https://ktor.io/), [Koin](https://insert-koin.io/), [Coil](https://coil-kt.github.io/coil/), [Haze](https://github.com/chrisbanes/haze), and AndroidX / Jetpack Compose. Full dependency disclosures live in [`app/licenses/licenses.json`](app/licenses/licenses.json) and the in-app Licenses screen.
- **Notification badge shapes:** Google Material Design Icons (`check_circle`, `error`) — Apache-2.0.

---

## 📜 License & Trademark Compliance

PatchBox is distributed under the **[GNU General Public License v3.0](LICENSE)** (with `gplayapi` under **GPL-3.0-or-later**). Complete upstream notices and modification disclosures are in **[`NOTICE`](NOTICE)**.

### Compliance with upstream terms

1. **Morphe GPLv3 Section 7c (Origin & Modification Marking):**
   - PatchBox is clearly identified as a modified derivative work based on `MorpheApp/morphe-manager`.
   - All changes are documented in [`NOTICE`](NOTICE) and preserved in this repository's Git history.
2. **Morphe GPLv3 Section 7e (Name, Logo & Trademark Rights):**
   - PatchBox does **not** use the "Morphe" name or any Morphe logos, wordmarks, or branding assets.
   - All copyrighted `morphe-branding` vector/SVG files have been replaced with original PatchBox artwork (`assets/patchbox_logo.svg`, launcher icons, notification icons, and Compose wordmark).
   - PatchBox uses its own package ID (`com.msinfotech.patchbox`) and is not affiliated with or endorsed by Morphe.
3. **Aurora OSS `gplayapi` (GPL-3.0-or-later):**
   - Credited in this README, [`NOTICE`](NOTICE), and [`app/licenses/licenses.json`](app/licenses/licenses.json).
   - Source code of PatchBox remains publicly available under GPLv3.
   - PatchBox does **not** use AuroraOSS's public token dispenser servers (anonymous mode uses `gplayapi` 4.x's native direct anonymous checkin).
   - PatchBox is not affiliated with or endorsed by Aurora OSS.
4. **Original Copyright Headers & Disclaimers:**
   - All existing copyright and license headers in upstream source files are preserved.
   - Software is provided **"AS IS"**, without warranty of any kind.

---

## ⚠️ Disclaimer

PatchBox is provided for personal, educational, and interoperability use. You are responsible for complying with applicable laws and the terms of service of any app or platform you interact with. PatchBox does not host or redistribute copyrighted third-party APKs.
