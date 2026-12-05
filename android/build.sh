#!/usr/bin/env bash
set -euo pipefail
cd -- "$(dirname -- "$0")"
SDK=${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}
: "${SDK:?Set ANDROID_SDK_ROOT to your Android SDK directory}"
TOOLS="$SDK/build-tools/35.0.0"
if [[ -n ${SMARTSYNC_ANDROID_KEYSTORE:-} ]]; then
  KEYSTORE=$SMARTSYNC_ANDROID_KEYSTORE
  KEY_ALIAS=${SMARTSYNC_ANDROID_KEY_ALIAS:-release}
  : "${SMARTSYNC_ANDROID_KEYSTORE_PASSWORD:?Set the release keystore password}"
else
  KEYSTORE="${XDG_DATA_HOME:-$HOME/.local/share}/smartsync/android-debug.jks"
  KEY_ALIAS=debug
  export SMARTSYNC_ANDROID_KEYSTORE_PASSWORD=android
  if [[ ! -f "$KEYSTORE" ]]; then
    umask 077
    mkdir -p "$(dirname "$KEYSTORE")"
    keytool -genkeypair -keystore "$KEYSTORE" -storepass android -alias debug \
      -keyalg RSA -keysize 2048 -validity 10000 -dname 'CN=SmartSync Development'
  fi
fi
export SMARTSYNC_ANDROID_KEYSTORE_PASSWORD
export SMARTSYNC_ANDROID_KEY_PASSWORD=${SMARTSYNC_ANDROID_KEY_PASSWORD:-$SMARTSYNC_ANDROID_KEYSTORE_PASSWORD}
OUTPUT=build
if [[ ${SMARTSYNC_ANDROID_TEST:-0} == 1 ]]; then OUTPUT=build-qa; fi
mkdir -p "$OUTPUT/classes" "$OUTPUT/generated/ai/smartsync/mobile" "$OUTPUT/dex"
export SMARTSYNC_ANDROID_TEST
python - "$OUTPUT" <<'PYCODE'
from pathlib import Path
import os,sys
out=Path(sys.argv[1]); qa=os.environ.get('SMARTSYNC_ANDROID_TEST')=='1'
(out/'generated/ai/smartsync/mobile/Endpoint.java').write_text(
    'package ai.smartsync.mobile; final class Endpoint { static final String URL="http://127.0.0.1:18796"; }')
(out/'AndroidManifest.xml').write_text(Path('AndroidManifest.xml').read_text())
PYCODE
"$TOOLS/aapt2" compile --dir res -o "$OUTPUT"/resources.zip
"$TOOLS/aapt2" link -I "$SDK/platforms/android-35/android.jar" --manifest "$OUTPUT/AndroidManifest.xml" --custom-package ai.smartsync.mobile --java "$OUTPUT"/generated -o "$OUTPUT"/resources.apk "$OUTPUT"/resources.zip
mapfile -d '' java_sources < <(find src "$OUTPUT/generated" -name '*.java' -print0)
javac -encoding UTF-8 -source 8 -target 8 -bootclasspath "$SDK/platforms/android-35/android.jar:$TOOLS/core-lambda-stubs.jar" -d "$OUTPUT"/classes "${java_sources[@]}"
jar cf "$OUTPUT"/classes.jar -C "$OUTPUT"/classes .
"$TOOLS/d8" --lib "$SDK/platforms/android-35/android.jar" --min-api 26 --output "$OUTPUT"/dex "$OUTPUT"/classes.jar
cp "$OUTPUT"/resources.apk "$OUTPUT"/unsigned.apk
export OUTPUT
python - <<'PYCODE'
import zipfile,os
from pathlib import Path
with zipfile.ZipFile(Path(os.environ['OUTPUT'])/'unsigned.apk','a',compression=zipfile.ZIP_DEFLATED) as z:
 for p in (Path(os.environ['OUTPUT'])/'dex').glob('classes*.dex'): z.write(p,p.name)
PYCODE
"$TOOLS/zipalign" -f -p 4 "$OUTPUT"/unsigned.apk "$OUTPUT"/aligned.apk
"$TOOLS/apksigner" sign --ks "$KEYSTORE" --ks-key-alias "$KEY_ALIAS" \
  --ks-pass env:SMARTSYNC_ANDROID_KEYSTORE_PASSWORD --key-pass env:SMARTSYNC_ANDROID_KEY_PASSWORD \
  --out "$OUTPUT/SmartSyncAI-Android.apk" "$OUTPUT/aligned.apk"
"$TOOLS/apksigner" verify "$OUTPUT"/SmartSyncAI-Android.apk
printf 'Android APK ready: %s\n' "$PWD/"$OUTPUT"/SmartSyncAI-Android.apk"
