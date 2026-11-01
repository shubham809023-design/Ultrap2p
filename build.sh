#!/data/data/com.termux/files/usr/bin/bash
set -e
DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
export JAVA_HOME="/data/data/com.termux/files/usr/lib/jvm/java-17-openjdk"
export ANDROID_HOME="$HOME/android-sdk"
export ANDROID_SDK_ROOT="$ANDROID_HOME"
export PATH="$JAVA_HOME/bin:$ANDROID_HOME/platform-tools:$ANDROID_HOME/build-tools/35.0.0:$PATH"
GRADLE="$HOME/ultrap2p-tools/gradle-8.7/bin/gradle"

echo "=== Building UltraP2P 2.0 (Debug APK) ==="
"$GRADLE" -p "$DIR" --no-daemon --max-workers=2 :app:assembleDebug "$@"

echo
echo "=== BUILD SUCCESSFUL ==="
if [ -f "$DIR/app/build/outputs/apk/debug/app-debug.apk" ]; then
    ls -lh "$DIR/app/build/outputs/apk/debug/app-debug.apk"
fi
