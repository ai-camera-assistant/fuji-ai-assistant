#!/bin/bash
# 无 Gradle 构建：aapt2 → javac → d8 → zipalign → apksigner
# 依赖：JDK 17、Android SDK（build-tools + platform android-34）。路径可用环境变量覆盖。
set -e
export JAVA_HOME=${JAVA_HOME:-$HOME/android/jdk-17.0.21.1+2}
export PATH=$JAVA_HOME/bin:$PATH
SDK=${ANDROID_SDK:-$HOME/android/sdk}
BT=${BUILD_TOOLS:-$(ls -d "$SDK"/build-tools/* 2>/dev/null | sort -V | tail -1)}
AJ=${ANDROID_JAR:-$SDK/platforms/android-34/android.jar}
HERE=$(cd "$(dirname "$0")" && pwd)
APP=$HERE/app
OUT=$HERE/out
KEYSTORE=${KEYSTORE:-$HERE/fuji.keystore}
mkdir -p "$OUT" "$APP/build/gen" "$APP/build/classes" "$APP/build/dex"

cd "$APP"

echo "== aapt2 compile"
$BT/aapt2 compile --dir res -o build/res.zip

echo "== aapt2 link"
$BT/aapt2 link -o build/app-unsigned.apk -I "$AJ" --manifest AndroidManifest.xml \
  --java build/gen --min-sdk-version 26 --target-sdk-version 34 -A assets build/res.zip

echo "== javac"
javac --release 8 -classpath "$AJ:build/gen" -d build/classes \
  src/com/hermes/fujiapp/*.java build/gen/com/hermes/fujiapp/R.java > build/javac.log 2>&1 || { grep -v warning build/javac.log; exit 1; }

echo "== d8"
find build/classes -name '*.class' > build/classes.list
$BT/d8 --lib "$AJ" --min-api 26 --output build/dex $(cat build/classes.list)

echo "== add dex"
python3 - <<'EOF'
import zipfile, os
apk = 'build/app-unsigned.apk'
with zipfile.ZipFile(apk, 'a', zipfile.ZIP_DEFLATED) as z:
    z.write('build/dex/classes.dex', 'classes.dex')
print('dex added', os.path.getsize(apk))
EOF

echo "== zipalign"
$BT/zipalign -f 4 build/app-unsigned.apk build/app-aligned.apk

echo "== keystore"
if [ ! -f "$KEYSTORE" ]; then
  keytool -genkeypair -keystore "$KEYSTORE" -alias fuji -keyalg RSA -keysize 2048 \
    -validity 10000 -storepass android -keypass android -dname "CN=FujiApp" >/dev/null 2>&1
fi

echo "== sign"
$BT/apksigner sign --ks "$KEYSTORE" --ks-key-alias fuji \
  --ks-pass pass:android --key-pass pass:android --out "$OUT/fuji-app.apk" build/app-aligned.apk

echo "== verify"
$BT/apksigner verify --print-certs "$OUT/fuji-app.apk" | head -5
ls -la "$OUT/fuji-app.apk"
