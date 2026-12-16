# 076one TV

Android TV VPN app (package `com.o76one.tv`) with **Firefox mode only**: sign in with your own Firefox account, pick a server and connect with the remote. No config links needed.

- Android 5.0+ (minSdk 21), arm64-v8a and armeabi-v7a (most TVs are armeabi-v7a)
- Leanback launcher + banner, D-pad friendly 10-foot UI, Persian (RTL) and English
- Transport: auto / HTTP/3 / HTTP/2, server picker, live speed and monthly quota
- Auto reconnect with backoff (2/5/10/20/30 s); the password is never stored, only the account tokens

## Download
See [Releases](../../releases).

## How it works
`libfpn` (from [076one-vpn](https://github.com/076one/076one-vpn) `fpn/`, Predator VPN core, GPL-3.0) runs the authenticated tunnel as a local SOCKS5 port;
`libo76core svpn` carries the Android TUN into it. Both are Go executables shipped as `lib*.so`.

## Build
`KS_PASS=... GO_BUILD=1 ./build-tv.sh` (Go cores are built from the 076one-vpn sources; see the script header). Use your own keystore.

## License
GPL-3.0-or-later (bundled components: libfpn/Predator GPL-3.0, usque MIT). See `assets/licenses/`.

Developed by Vahid - 076one
