# PunchMega

PunchMega is a work-in-progress Android client for public MEGA links, written in Kotlin and Compose. The project includes public-link parsing, AES key and attribute handling, an API client, a folder browser, a Room-backed download queue, resumable CTR streaming into pending MediaStore Downloads, a data-sync foreground service, and preference-backed settings.

The GitHub Actions workflow runs JVM unit tests and assembles a debug APK. It uses the runner's Android SDK; no local Android SDK is required to inspect the sources. Its issue-based failure log bridge may publish build diagnostics to the repository's CI Failure Logs issue.

**Status:** Functional behavior on Android devices and against live MEGA endpoints has not yet been verified. Transfers do not currently verify MEGA's file MAC; do not rely on downloaded data for integrity-sensitive use. Some requested UX and background reliability features remain incomplete.

The MEGA brand vector is derived from the Simple Icons MEGA icon (https://github.com/simple-icons/simple-icons).
