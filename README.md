# 076one TV

Android TV VPN app (package `com.o76one.tv`) with **Firefox mode only**: sign in with your own Firefox account, pick a server and connect with the remote. No config links needed.

- Android 5.0+ (minSdk 21), arm64-v8a and armeabi-v7a (most TVs are armeabi-v7a)
- Leanback launcher + banner, D-pad friendly 10-foot UI
- Languages: Persian (RTL), English and Simplified Chinese (简体中文), switchable in Settings
- Transport: auto / HTTP/3 / HTTP/2, server picker, live speed and monthly quota
- Auto reconnect with backoff (2/5/10/20/30 s); the password is never stored, only the account tokens
- In-app updater (Settings → About → Check for updates, plus an optional quiet check at start, at most once a day): reads the latest GitHub release, downloads the APK for the TV's ABI (through the tunnel when connected, else direct), checks its SHA-256 and that it is signed with the same certificate, then opens the system installer

## Download
See [Releases](../../releases): `076one-TV-vX-armeabi-v7a.apk` (most TVs), `076one-TV-vX-arm64-v8a.apk` (64-bit TVs) or the universal `076one-TV-vX.apk`.
Signing certificate SHA-256: `3c02be5e274ee523d91bd2e79435a3fcca9b0c16ccf1e90173a802bf0373c2f5`. Changes: [CHANGELOG.md](CHANGELOG.md).

## How it works
`libfpn` (from [076one-vpn](https://github.com/076one/076one-vpn) `fpn/`, Predator VPN core, GPL-3.0) runs the authenticated tunnel as a local SOCKS5 port;
`libo76core svpn` carries the Android TUN into it. Both are Go executables shipped as `lib*.so`.

## Build
`KS_PASS=... GO_BUILD=1 ./build-tv.sh` (Go cores are built from the 076one-vpn sources; see the script header). Use your own keystore.

## License
GPL-3.0-or-later (bundled components: libfpn/Predator GPL-3.0, usque MIT). See `assets/licenses/`.

Developed by Vahid - 076one


v1.2 builds libfpn from 076one-vpn `fpn/` with `patches/076one-vpn-fpn-quota-v1.2.patch` applied (live Firefox quota). Apply it with `git apply` in the 076one-vpn checkout before `GO_BUILD=1 ./build-tv.sh`.
