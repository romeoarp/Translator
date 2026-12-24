#!/usr/bin/env bash
# Membuat TigaBahasa.apk di Ubuntu 24.04, tanpa Android Studio.
#   sudo apt install aapt apksigner zipalign dalvik-exchange libandroid-23-java openjdk-21-jdk-headless
#   KEYSTORE=kunci.p12 KEYPASS=... android/build.sh
# Naikkan versionCode di AndroidManifest.xml untuk setiap APK baru dan pakai
# kunci yang sama. Tanpa kunci yang sama, Android menolak memperbarui aplikasi.
set -euo pipefail
cd "$(dirname "$0")"
: "${KEYSTORE:?isi path file kunci}" "${KEYPASS:?isi sandi kunci}"
export KEYPASS
JAR=/usr/lib/android-sdk/platforms/android-23/android.jar
T=$(mktemp -d); trap 'rm -rf "$T"' EXIT
mkdir -p "$T"/{gen,cls,assets}
cp ../index.html "$T/assets/"
aapt package -f -M AndroidManifest.xml -S res -A "$T/assets" -I "$JAR" -J "$T/gen" -F "$T/a.apk"
javac -Xlint:-options -source 8 -target 8 -encoding UTF-8 -bootclasspath "$JAR" -d "$T/cls" $(find src "$T/gen" -name '*.java')
dalvik-exchange --dex --min-sdk-version=24 --output="$T/classes.dex" "$T/cls"
(cd "$T" && aapt add a.apk classes.dex >/dev/null)
zipalign -f -p 4 "$T/a.apk" "$T/b.apk"
apksigner sign --ks "$KEYSTORE" --ks-type PKCS12 --ks-pass env:KEYPASS --out ../TigaBahasa.apk "$T/b.apk"
rm -f ../TigaBahasa.apk.idsig
apksigner verify --verbose ../TigaBahasa.apk
