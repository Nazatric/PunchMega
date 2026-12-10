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

<p align="center"><a href="https://nazatric.github.io/PunchMega/"><strong>Support PunchMega via UPI →</strong></a></p>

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

<p><strong>Enjoying PunchMega?</strong> <a href="https://nazatric.github.io/PunchMega/">Sponsor the project via UPI</a>.</p>

### Start a download

1. Open PunchMega and paste a public MEGA link, or share a MEGA link to PunchMega from another app.
2. Browse the folder. Use search or the folder actions menu to find the files you want.
3. Select files or choose a folder action. You can download items individually or package a folder/selection as a ZIP. Multiple links pasted together can be queued in one step.
4. Follow progress and manage transfers from **Downloads**. Files are saved under `Download/PunchMega/`. Compatible media can be streamed to an installed player without downloading the whole file first.

ZIP archives are stored as uncompressed ZIP64 files. Large archives can take a while; the queue displays packed-file progress and can resume from committed archive entries after an interruption.

## Features

- **Explore and batch links.** Open links from the clipboard, pasted chat text, or Android Share/Open flows; detect multiple MEGA links and queue them together.
- **Choose what to save.** Download files or folders, or package a selection as a resumable ZIP64 archive.
- **Keep transfers manageable.** See status, progress, speed, and estimated time remaining. Pause, resume, retry, cancel, share completed files, or open their destination.
- **Verify integrity.** MEGA CBC-MAC verification is enabled by default; pending files are checked before publication and ZIP entries before commit.
- **Recover quota automatically.** Resume after a validated network/IP change, or configure SmartProxy for direct-first fallback, proxy testing, and feed refresh.
- **Stream media locally.** Send supported audio/video links to an installed player through a token-protected `127.0.0.1` HTTP range server.
- **Fit the app to your device.** Adjust OLED/dynamic appearance, save mode, concurrency, proxy preferences, battery guidance, and optional debug logging.
- **Continue in the background.** Transfers run in foreground services with notification controls, configurable Wake/Wi-Fi locks, and an active-stream stop action.

## Downloads and resuming

PunchMega writes files into Android's Downloads collection under `Download/PunchMega/`. The app keeps an on-device Room queue with transfer state so it can continue supported downloads after a pause or process restart.

If MEGA rate-limits a transfer, Android network-change auto-resume (on by default) can retry quota-paused work after connectivity is restored or the network changes; retry remains available manually. SmartProxy supports multiple feeds, periodic refresh, concurrent endpoint testing, health/ban tracking, and direct-first or proxy-forced routing. A quota notification/banner also offers a refresh/retry action. MEGA's transfer quota is controlled by MEGA, not by PunchMega.

Before a downloaded file is published, PunchMega compares its computed MEGA CBC-MAC with the metadata MAC. Verification is enabled by default and failures are retried within the configured limits; data that cannot be verified is not marked complete. Segmented downloads and ZIP entries share the verifier so retries do not commit corrupt partial data.

For supported media, the app starts a foreground playback service and a random-token authenticated HTTP server bound only to loopback. The player requests byte ranges; PunchMega fetches encrypted CDN ranges, decrypts requested data, and refreshes expired signed links once. Stop playback from the app or the foreground notification to release the server and service.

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
- SmartProxy endpoints are user-configured remote services and can observe network metadata; use only feeds and proxies you trust. Proxy failures and MEGA availability can still interrupt transfers.
- Streaming requires an installed media player that accepts HTTP URLs and byte ranges; only the local player connection is served, and CDN/network availability still applies.
- Transfer availability, quota, and link validity depend on MEGA and the network connection.

## Contributing

Bug reports, clear reproduction steps, and focused pull requests are welcome. For a transfer issue, include the app version, Android version, whether it was a regular download or ZIP, and a debug log only after reviewing it for sensitive details.

The Android build workflow is the project's source of truth for tests and APK validation. A change is not considered verified until that workflow passes.

## License and acknowledgements

PunchMega is licensed under the [Apache License 2.0](LICENSE).

The MEGA brand vector is derived from the [Simple Icons MEGA icon](https://github.com/simple-icons/simple-icons). PunchMega is an independent project and is not affiliated with MEGA.
