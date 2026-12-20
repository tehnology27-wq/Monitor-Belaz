#!/data/data/com.termux/files/usr/bin/bash
# Сборка в Termux: ./build.sh  (или bash build.sh)
set -e
cd "$(dirname "$0")"
export JAVA_HOME="${JAVA_HOME:-/data/data/com.termux/files/usr/lib/jvm/java-17-openjdk}"
export ANDROID_HOME="${ANDROID_HOME:-$HOME/android-sdk}"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
if [ ! -f local.properties ]; then
  echo "sdk.dir=$ANDROID_HOME" > local.properties
fi
# На /storage нет бита исполнения — запускаем gradlew через bash.
bash gradlew assembleDebug --offline
APK=app/build/outputs/apk/debug/app-debug.apk
cp "$APK" /storage/emulated/0/Download/MonitorBelaz.apk
cp "$APK" ./MonitorBelaz.apk
echo "Готово: /storage/emulated/0/Download/MonitorBelaz.apk"
ls -lh ./MonitorBelaz.apk
