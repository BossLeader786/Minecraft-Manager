# Minecraft Manager

Native Android app for controlling a self-hosted Paper Minecraft server.

- **Android:** Kotlin + Jetpack Compose, Android 7.0+
- **Authentication:** existing PC control API Bearer token entered when you tap Start; token stays in app memory only and is never stored in GitHub or Android preferences.
- **Control:** Start/stop, process state polling, configurable HTTPS tunnel endpoint.
- **Telemetry:** player join times, durations, CPU and RAM are displayed when the PC API supplies `/players` and `/metrics`; the existing `/status`, `/start`, `/stop` API does **not** supply those data yet. No estimated or fabricated player activity.
- **Network:** PC must be on and running the control API and Cloudflare tunnel. A power-off PC cannot be remotely booted by this app.

## Build

GitHub Actions builds a debug-installable APK and attaches it to a GitHub Release. For local builds install Android SDK / Gradle 8.13 and run `gradle :app:assembleDebug`.

## Usage

Open app > Settings to update your temporary Cloudflare HTTPS control URL whenever it changes. Tap START SERVER, enter the existing admin token, and confirm. The token is kept in volatile memory until the app process dies. Use Stop with confirmation for graceful world saving.

Note: The default URL is a temporary Cloudflare quick tunnel, not a permanent endpoint. This repository contains no API secrets. The release APK is debug-signed and intended only for personal testing, not Play Store publication.
