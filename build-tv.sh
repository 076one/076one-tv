#!/usr/bin/env bash
# 076one TV: Gradle-free build (same pipeline as 076one's build.sh, Firefox mode only).
#   Go cores (libfpn + o76core svpn) -> lib/<abi>/*.so executables, aapt2 -> resources, javac + d8 -> dex,
#   zipalign, apksigner v1+v2(+v3). Outputs a universal APK and one APK per ABI.
# Env (defaults = this sandbox):
#   REPO   076one-vpn checkout with fpn/ and core/      GO     Go >= 1.26 (built with 1.27.4)
#   GO_BUILD=0 reuses $LIBS (prebuilt cores)            KS_PASS keystore password (README-local.md)
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
TOP="$(cd "$HERE/.." && pwd)"
REPO="${REPO:-$TOP/repo}"
OUT="${OUT:-$TOP}"
B="${BUILD_DIR:-/tmp/o76tvbuild}"
LIBS="${LIBS:-$TOP/build/lib}"
T=/workspace/work/tools
GO="${GO:-/tmp/t/go/bin/go}"
JAVA_HOME="${JAVA_HOME:-$T/jdk-17.0.21.1+2}"
ANDROID_JAR="${ANDROID_JAR:-$T/x/android-34/android.jar}"
AAPT2="${AAPT2:-$T/aapt2q}"                 # x86-64 aapt2 34 via qemu-user on aarch64 hosts
ZIPALIGN="${ZIPALIGN:-/usr/bin/zipalign}"
D8_JAR="${D8_JAR:-$T/x/android-14/lib/d8.jar}"
APKSIGNER_JAR="${APKSIGNER_JAR:-$T/x/android-14/lib/apksigner.jar}"
KS="${KS:-$TOP/tv.jks}"
: "${KS_PASS:?set KS_PASS (see README-local.md)}"
export KS_PASS
VER="${VER:-1.0}"
MIN_SDK=21
J="$JAVA_HOME/bin"

rm -rf "$B"; mkdir -p "$B"/{gen,classes,dex} "$OUT"
if [ "${GO_BUILD:-1}" = 1 ]; then
  echo "== Go cores (libfpn = Predator VPN core v2.0.7 GPL-3.0; o76core svpn) both ABIs"
  mkdir -p "$LIBS/arm64-v8a" "$LIBS/armeabi-v7a"
  export CGO_ENABLED=0 GOFLAGS=-mod=mod
  FL='-s -w -buildid= -X github.com/sagernet/sing-box/constant.Version=1.12.0'
  ( cd "$REPO/fpn"
    GOOS=android GOARCH=arm64 "$GO" build -trimpath -tags with_gvisor -ldflags="$FL" -o "$LIBS/arm64-v8a/libfpn.so" .
    GOOS=linux GOARCH=arm GOARM=7 "$GO" build -trimpath -tags with_gvisor -ldflags="$FL" -o "$LIBS/armeabi-v7a/libfpn.so" . )
  ( cd "$REPO/core"
    GOOS=android GOARCH=arm64 "$GO" build -trimpath -ldflags="-s -w -buildid=" -o "$LIBS/arm64-v8a/libo76core.so" ./o76core
    GOOS=linux GOARCH=arm GOARM=7 "$GO" build -trimpath -ldflags="-s -w -buildid=" -o "$LIBS/armeabi-v7a/libo76core.so" ./o76core )
fi
mkdir -p "$B/lib"; cp -r "$LIBS/arm64-v8a" "$LIBS/armeabi-v7a" "$B/lib/"; chmod 755 "$B"/lib/*/*.so

echo "== resources"
"$AAPT2" compile --dir "$HERE/res" -o "$B/res.zip"
"$AAPT2" link -I "$ANDROID_JAR" --manifest "$HERE/AndroidManifest.xml" -A "$HERE/assets" \
  --java "$B/gen" -o "$B/base.apk" "$B/res.zip" --min-sdk-version $MIN_SDK --target-sdk-version 33

echo "== java"
"$J/javac" -encoding UTF-8 --release 11 -nowarn -Xlint:-options -cp "$ANDROID_JAR" -d "$B/classes" \
  $(find "$HERE/java" "$B/gen" -name '*.java')
"$J/java" -cp "$D8_JAR" com.android.tools.r8.D8 --release --min-api $MIN_SDK --lib "$ANDROID_JAR" \
  --output "$B/dex" $(find "$B/classes" -name '*.class')

sign_apk() {
  "$ZIPALIGN" -f -p 4 "$1" "$B/aligned.apk"
  "$J/java" -jar "$APKSIGNER_JAR" sign --ks "$KS" --ks-pass env:KS_PASS --key-pass env:KS_PASS --ks-key-alias o76tv \
    --min-sdk-version $MIN_SDK --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true \
    --v4-signing-enabled false --out "$OUT/$2" "$B/aligned.apk"
  rm -f "$OUT/$2.idsig"
  "$J/java" -jar "$APKSIGNER_JAR" verify --verbose --min-sdk-version $MIN_SDK "$OUT/$2" | grep -E "Verifies|Verified using"
  ( cd "$OUT" && sha256sum "$2" > "$2.sha256" )
  echo "APK: $OUT/$2 ($(du -h "$OUT/$2" | cut -f1))"
}

echo "== package"
NAME="076one-TV-v$VER"
cp "$B/base.apk" "$B/u.apk"; ( cd "$B/dex" && zip -q -X "$B/u.apk" classes.dex ); ( cd "$B" && zip -q -X -r "$B/u.apk" lib )
sign_apk "$B/u.apk" "$NAME.apk"
if [ "${SPLITS:-1}" = 1 ]; then
  for abi in arm64-v8a armeabi-v7a; do
    cp "$B/base.apk" "$B/u-$abi.apk"; ( cd "$B/dex" && zip -q -X "$B/u-$abi.apk" classes.dex ); ( cd "$B" && zip -q -X -r "$B/u-$abi.apk" "lib/$abi" )
    sign_apk "$B/u-$abi.apk" "$NAME-$abi.apk"
  done
fi
