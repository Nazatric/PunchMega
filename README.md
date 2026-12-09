# PunchMega

PunchMega is an Android client for public MEGA links, written in Kotlin and Compose. It includes link parsing, AES key and attribute handling, a folder browser, a Room-backed download queue, parallel range transfers, resumable CTR streaming into pending MediaStore Downloads, a data-sync foreground service, and preference-backed settings.

The GitHub Actions workflow runs JVM unit tests and assembles debug and R8-minified release APKs. It produces ARM32, ARM64 and universal releases; signing activates when the four documented Android keystore secrets are configured. Failed build diagnostics are published to the repository's CI Failure Logs issue. No local Android SDK is required to inspect the sources.

Debug logging is opt-in. When enabled, logs are saved under `Downloads/PunchMega/Logs/`. Public link fragments are redacted, but logs may contain device information, file handles and stack traces; review before sharing.

**Limitations:** Live MEGA transfers, MediaStore behavior, layout at large font scales and performance have not been verified on physical devices. Downloads do not currently verify MEGA's file MAC; do not rely on downloaded data for integrity-sensitive use.

The MEGA brand vector is derived from the Simple Icons MEGA icon (https://github.com/simple-icons/simple-icons).

ZIP mode stages up to four small files in the app cache and streams larger files into an uncompressed ZIP. ZIP entries are committed individually to Room after their local record and data descriptor are durably written. Resuming truncates only an uncommitted tail, retains packed entries, and rewrites the ZIP64 central directory at completion; normal file downloads retain their per-segment resume state.
