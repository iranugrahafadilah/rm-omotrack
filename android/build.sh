#!/usr/bin/env bash
# Build APK OmoTrack tanpa Gradle: aapt2 + javac + d8 + zipalign + apksigner.
set -euo pipefail
cd "$(dirname "$0")"

ROOT=".."
SDK="${ANDROID_HOME:-$HOME/android/sdk}"
BT="$SDK/build-tools/34.0.0"
PLATFORM="$SDK/platforms/android-34/android.jar"
export JAVA_HOME="${JAVA_HOME:-$HOME/tools/jdk}"
export PATH="$JAVA_HOME/bin:$PATH"

[ -x "$BT/aapt2" ] || { echo "build-tools tidak ditemukan di $BT"; exit 1; }
[ -f "$PLATFORM" ] || { echo "android.jar tidak ditemukan di $PLATFORM"; exit 1; }

OUT=build
rm -rf "$OUT"
mkdir -p "$OUT/classes" "$OUT/dex" "$OUT/gen" assets/www/fonts assets/www/icons res/mipmap

# --- 1. aset web dari index.html repo ---
cp "$ROOT/index.html" assets/www/index.html
cp "$ROOT"/icons/icon-192.png "$ROOT"/icons/icon-512.png assets/www/icons/
cp android-assets/fonts/*.woff2 assets/www/fonts/
cp android-assets/archivo.css assets/www/archivo.css
cp "$ROOT"/icons/icon-192.png res/mipmap/ic_launcher.png

# ganti font Google dengan font lokal supaya APK jalan tanpa internet
python3 - <<'PY'
import re
p = 'assets/www/index.html'
h = open(p).read()
h = re.sub(r'\s*<link rel="(?:preconnect|manifest)"[^>]*>', '', h)
h = h.replace(
    '<link href="https://fonts.googleapis.com/css2?family=Archivo:wght@400;500;600;700&display=swap" rel="stylesheet">',
    '<link href="archivo.css" rel="stylesheet">')
open(p, 'w').write(h)
PY

# --- 2. resource + manifest -> base.apk ---
"$BT/aapt2" compile --dir res -o "$OUT/res.zip"
"$BT/aapt2" link \
  -o "$OUT/base.apk" \
  -I "$PLATFORM" \
  --manifest AndroidManifest.xml \
  -A assets \
  --java "$OUT/gen" \
  "$OUT/res.zip"

# --- 3. java -> dex ---
javac -nowarn -source 8 -target 8 -bootclasspath "$PLATFORM" \
  -d "$OUT/classes" $(find src "$OUT/gen" -name '*.java')
"$BT/d8" --lib "$PLATFORM" --min-api 24 --output "$OUT/dex" \
  $(find "$OUT/classes" -name '*.class')

# --- 4. paket + tanda tangan ---
python3 - "$OUT" <<'PY'
import shutil, sys, zipfile
out = sys.argv[1]
shutil.copy(out + '/base.apk', out + '/unsigned.apk')
with zipfile.ZipFile(out + '/unsigned.apk', 'a', zipfile.ZIP_DEFLATED) as z:
    z.write(out + '/dex/classes.dex', 'classes.dex')
PY

"$BT/zipalign" -f -p 4 "$OUT/unsigned.apk" "$OUT/aligned.apk"

KS="$(pwd)/.keystore"
if [ ! -f "$KS" ]; then
  keytool -genkeypair -keystore "$KS" -storepass omotrack -keypass omotrack \
    -alias omotrack -keyalg RSA -keysize 2048 -validity 10000 \
    -dname "CN=OmoTrack, OU=Dev, O=OmoTrack, L=Yogyakarta, C=ID" >/dev/null 2>&1
fi

"$BT/apksigner" sign --ks "$KS" --ks-pass pass:omotrack --key-pass pass:omotrack \
  --out "$ROOT/OmoTrack-1.4.apk" "$OUT/aligned.apk"
"$BT/apksigner" verify --print-certs "$ROOT/OmoTrack-1.4.apk" | head -3
rm -f "$ROOT/OmoTrack-1.3.apk"
ls -lh "$ROOT/OmoTrack-1.4.apk"
