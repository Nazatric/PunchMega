<p align="center">
  <img src="app/src/main/res/mipmap-xxxhdpi/ic_launcher.png" alt="PunchMega app icon" width="112" />
</p>

<h1 align="center">PunchMega</h1>

<p align="center">
  A straightforward Android app for browsing public MEGA links and getting their files onto your device.
  <br />
  Paste a link, choose what you need, and keep an eye on the download queue while PunchMega does the work.
</p>

<p align="center">
  <a href="https://github.com/Nazatric/PunchMega/actions/workflows/android-build.yml"><img src="https://github.com/Nazatric/PunchMega/actions/workflows/android-build.yml/badge.svg" alt="Android build status" /></a>
  <img src="https://img.shields.io/badge/Android-10%2B-3DDC84?logo=android&logoColor=white" alt="Android 10 and later" />
  <img src="https://img.shields.io/badge/Kotlin-Compose-7F52FF?logo=kotlin&logoColor=white" alt="Kotlin and Jetpack Compose" />
  <a href="LICENSE"><img src="https://img.shields.io/badge/License-Apache--2.0-blue.svg" alt="Apache 2.0 license" /></a>
</p>

<p align="center">
  <a href="#quick-start">Quick start</a> ·
  <a href="#features">Features</a> ·
  <a href="#downloads-and-resuming">Downloads and resuming</a> ·
  <a href="#builds-and-validation">Builds and validation</a> ·
  <a href="#privacy-and-known-limitations">Privacy and limitations</a>
</p>

## What it does

PunchMega is an independent Android client for **public MEGA links**. Browse a shared folder, select individual files or folders, and download them to your device. The queue stays in the app, so you can pause, resume, retry, or cancel work without losing track of what is happening.

It is not affiliated with or endorsed by MEGA.

## Quick start

### Install the app

For a ready-to-install build, open [Releases](https://github.com/Nazatric/PunchMega/releases/latest) and download an APK. The **universal** APK is the simplest choice for most devices; `arm64` and `arm32` are available for devices with a known ABI. For a development build, use the **debug APK** from a successful [Android build run](https://github.com/Nazatric/PunchMega/actions/workflows/android-build.yml).

Install on Android 10 (API 29) or newer. Android may ask you to allow installation from the app you used to open the APK. Release APKs are signed when the repository's signing secrets are configured; otherwise they are unsigned.

### Start a download

1. Open PunchMega and paste a public MEGA link, or share a MEGA link to PunchMega from another app.
2. Browse the folder. Use search or the folder actions menu to find the files you want.
3. Select files or choose a folder action. You can download items individually or package a folder/selection as a ZIP.
4. Follow progress and manage transfers from **Downloads**. Files are saved under `Download/PunchMega/`.

ZIP archives are stored as uncompressed ZIP64 files. Large archives can take a while; the queue displays packed-file progress and can resume from committed archive entries after an interruption.

## Features

- **Explore public links.** Open links from the clipboard, pasted text, or Android's Share/Open flows; revisit recent links, search a folder, and navigate its breadcrumbs.
- **Choose what to save.** Download a file, a folder, selected items, or a folder/selection as a ZIP archive.
- **Keep transfers manageable.** See status, progress, speed, and estimated time remaining. Pause, resume, retry, cancel, share completed files, or open their destination.
- **Resume long work.** Regular file downloads retain segment checkpoints. ZIP downloads record completed entries and recover an incomplete trailing entry on resume.
- **Fit the app to your device.** Adjust appearance, save mode, concurrent-file and per-file thread limits, battery optimization guidance, and optional debug logging in Settings.
- **Continue in the background.** Transfers run in a foreground service with notification controls and configurable wake/Wi-Fi locks.

## Downloads and resuming

PunchMega writes files into Android's Downloads collection under `Download/PunchMega/`. The app keeps an on-device Room queue with transfer state so it can continue supported downloads after a pause or process restart.

If MEGA rate-limits a transfer, a link expires, or connectivity stays unavailable, the queue may need you to retry or resume after the underlying issue clears. MEGA's transfer quota is controlled by MEGA, not by PunchMega.

For ZIP mode, small files are staged in the app cache and larger files stream into the archive. Completed entries are checkpointed; after an interruption, PunchMega retains those entries, discards only an unfinished tail, and writes the ZIP64 directory when the archive is complete.

## Builds and validation

The [Android build workflow](.github/workflows/android-build.yml) runs on pushes and can also be started manually. It provisions JDK 17 and the Android SDK, runs JVM unit tests, builds the debug APK, and assembles and verifies release APKs.

The workflow produces three release variants:

| Variant | ABI |
| --- | --- |
| `arm32` | `armeabi-v7a` |
| `arm64` | `arm64-v8a` |
| `universal` | Both supported ARM ABIs |

The unit-test task is `./gradlew testDebugUnitTest`; CI runs it before packaging. Release APK signing uses the repository secrets `ANDROID_KEYSTORE_BASE64`, `KEYSTORE_PASSWORD`, `KEY_ALIAS`, and `KEY_PASSWORD` when they are configured. Otherwise, the workflow marks and uploads the release APKs as unsigned.

## Privacy and known limitations

- PunchMega works with public links; it does not ask for a MEGA account password.
- A public MEGA link can contain the decryption key in its fragment. Treat the full link as sensitive and share it only with people you trust.
- Debug logging is off by default. When enabled, logs are saved under `Downloads/PunchMega/Logs/`. Link fragments are redacted, but a log can still contain device details, file handles, and stack traces. Review it before sharing.
- PunchMega currently does not verify MEGA's file MAC after download. Do not use it as the sole integrity check for data where corruption would have serious consequences.
- Transfer availability, quota, and link validity depend on MEGA and the network connection.

## Contributing

Bug reports, clear reproduction steps, and focused pull requests are welcome. For a transfer issue, include the app version, Android version, whether it was a regular download or ZIP, and a debug log only after reviewing it for sensitive details.

The Android build workflow is the project's source of truth for tests and APK validation. A change is not considered verified until that workflow passes.

## License and acknowledgements

PunchMega is licensed under the [Apache License 2.0](LICENSE).

The MEGA brand vector is derived from the [Simple Icons MEGA icon](https://github.com/simple-icons/simple-icons). PunchMega is an independent project and is not affiliated with MEGA.
