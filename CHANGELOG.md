# Changelog

## v1.2 (versionCode 3)
- Fix: the monthly quota stayed frozen (e.g. 50 GB of 50 GB). The core now reads the live remaining-data value from the service (x-quota headers), refreshes it 90 s after connecting and then every 5 minutes, and the idle screen asks the service instead of showing the value saved at sign-in.

## v1.1 (versionCode 2)
- About (Settings → About & licenses): app name and version, "Developed by Vahid - 076one", short description, github.com/076one/076one-tv; license viewer kept.
- In-app updater: "Check for updates" in About, and an optional quiet check at app start at most once a day (Settings, on by default). Reads the latest GitHub release, compares its tag with the installed version, shows the release notes, downloads the APK for the TV's ABI (armeabi-v7a / arm64-v8a, universal as fallback) through the app's own SOCKS5 tunnel port when connected, else directly; checks size, SHA-256 and the signing certificate, then opens the system installer.
- New language: Simplified Chinese (简体中文); language picker: فارسی / English / 简体中文. Chinese and English use left-to-right layout.
- Manifest: `REQUEST_INSTALL_PACKAGES`, update APK provider, `android.hardware.screen.landscape` not required.

## v1.0 (versionCode 1)
- First release: Firefox mode only (own Firefox account), server picker, transport auto / HTTP/3 / HTTP/2, live speed and monthly quota, auto reconnect, Persian and English.

Developed by Vahid - 076one
