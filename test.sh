#!/data/data/com.termux/files/usr/bin/bash
set -e
DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"

# Auto-detect JAVA_HOME: keep existing valid value, else Termux JDK 17, else derive from java.
DEFAULT_JAVA_HOME="/data/data/com.termux/files/usr/lib/jvm/java-17-openjdk"
if [ -n "${JAVA_HOME:-}" ] && [ -x "$JAVA_HOME/bin/java" ]; then
    :
elif [ -x "$DEFAULT_JAVA_HOME/bin/java" ]; then
    JAVA_HOME="$DEFAULT_JAVA_HOME"
else
    JAVA_BIN="$(command -v java 2>/dev/null || true)"
    if [ -n "$JAVA_BIN" ]; then
        JAVA_REAL="$(readlink -f "$JAVA_BIN" 2>/dev/null || printf '%s' "$JAVA_BIN")"
        JAVA_BIN_DIR="$(dirname "$JAVA_REAL")"
        if [ "$(basename "$JAVA_BIN_DIR")" = "bin" ]; then
            JAVA_HOME="$(dirname "$JAVA_BIN_DIR")"
        else
            JAVA_HOME="$JAVA_BIN_DIR"
        fi
    fi
fi
if [ -n "${JAVA_HOME:-}" ]; then
    export JAVA_HOME
fi

# Auto-detect ANDROID_HOME: keep existing valid directory, else ~/android-sdk, else /opt/android-sdk.
if [ -n "${ANDROID_HOME:-}" ] && [ -d "$ANDROID_HOME" ]; then
    :
elif [ -d "$HOME/android-sdk" ]; then
    ANDROID_HOME="$HOME/android-sdk"
elif [ -d "/opt/android-sdk" ]; then
    ANDROID_HOME="/opt/android-sdk"
else
    unset ANDROID_HOME
fi
if [ -n "${ANDROID_HOME:-}" ]; then
    export ANDROID_HOME
    export ANDROID_SDK_ROOT="$ANDROID_HOME"
else
    unset ANDROID_SDK_ROOT
fi

PATH_PREFIX=""
if [ -n "${JAVA_HOME:-}" ]; then
    PATH_PREFIX="$JAVA_HOME/bin"
fi
if [ -n "${ANDROID_HOME:-}" ]; then
    PATH_PREFIX="${PATH_PREFIX:+$PATH_PREFIX:}$ANDROID_HOME/platform-tools:$ANDROID_HOME/build-tools/35.0.0"
fi
export PATH="${PATH_PREFIX:+$PATH_PREFIX:}$PATH"

export _JAVA_OPTIONS="-Xms128m -Xmx1024m -XX:+UseSerialGC"
export GRADLE_OPTS="-Dorg.gradle.jvmargs='-Xmx1024m -XX:+UseSerialGC' -Dorg.gradle.parallel=false -Dorg.gradle.workers.max=2"
if [ -x "$HOME/ultrap2p-tools/gradle-8.7/bin/gradle" ]; then
    GRADLE="$HOME/ultrap2p-tools/gradle-8.7/bin/gradle"
else
    GRADLE="$(command -v gradle 2>/dev/null || true)"
fi

echo "=== Running UltraP2P 2.0 Unit Tests ==="
"$GRADLE" -p "$DIR" --no-daemon :app:testDebugUnitTest "$@"

echo
echo "=== ALL TESTS PASSED ==="
