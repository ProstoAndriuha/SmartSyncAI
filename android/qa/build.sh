#!/usr/bin/env bash
set -euo pipefail
cd -- "$(dirname -- "$0")/.."
SDK=${ANDROID_SDK_ROOT:-${ANDROID_HOME:-}}
: "${SDK:?Set ANDROID_SDK_ROOT}"
KEYSTORE="${XDG_DATA_HOME:-$HOME/.local/share}/smartsync/android-debug.jks"
T="$SDK/build-tools/35.0.0"
mkdir -p qa/build/classes qa/build/dex
"$T/aapt2" link -I "$SDK/platforms/android-35/android.jar" --manifest qa/AndroidManifest.xml -o qa/build/base.apk
javac -source 8 -target 8 -bootclasspath "$SDK/platforms/android-35/android.jar:$T/core-lambda-stubs.jar" -cp build-qa/classes.jar -d qa/build/classes qa/src/ai/smartsync/mobile/*.java
jar cf qa/build/classes.jar -C qa/build/classes .
"$T/d8" --lib "$SDK/platforms/android-35/android.jar" --classpath build-qa/classes.jar --min-api 26 --output qa/build/dex qa/build/classes.jar
python - <<'PY'
from pathlib import Path
import zipfile
with zipfile.ZipFile('qa/build/base.apk','a') as z:
 for p in Path('qa/build/dex').glob('*.dex'):z.write(p,p.name)
PY
"$T/zipalign" -f 4 qa/build/base.apk qa/build/aligned.apk
"$T/apksigner" sign --ks "$KEYSTORE" --ks-key-alias debug --ks-pass pass:android --out qa/build/qa.apk qa/build/aligned.apk
