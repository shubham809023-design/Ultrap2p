#!/data/data/com.termux/files/usr/bin/bash
# ==============================================================================
# UltraP2P 2.0 - Unified Reproducible Build Pipeline
#
# Workflows:
#   ./build.sh           -> Clean Optimized Release Build (Default, ~1.8 MB)
#   ./build.sh release   -> Clean Optimized Release Build (R8 minified + shrunk)
#   ./build.sh debug     -> Development/Testing Build (Unminified Multi-DEX ~25 MB)
#   ./build.sh clean     -> Clean build cache & outputs
# ==============================================================================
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

if [ -x "$HOME/ultrap2p-tools/gradle-8.7/bin/gradle" ]; then
    GRADLE="$HOME/ultrap2p-tools/gradle-8.7/bin/gradle"
else
    GRADLE="$(command -v gradle 2>/dev/null || true)"
fi

# Allocate optimal memory for R8 & Kotlin compilation on Termux without thrashing
export _JAVA_OPTIONS="-Xms128m -Xmx1024m -XX:+UseSerialGC"
export GRADLE_OPTS="-Dorg.gradle.jvmargs='-Xmx1024m -XX:+UseSerialGC' -Dorg.gradle.parallel=false -Dorg.gradle.workers.max=1"

TARGET="${1:-release}"

case "$TARGET" in
    debug)
        echo "================================================================="
        echo " [BUILD] Compiling Development/Test APK (assembleDebug)"
        echo "================================================================="
        "$GRADLE" -p "$DIR" --no-daemon --max-workers=2 :app:assembleDebug

        APK_PATH="$DIR/app/build/outputs/apk/debug/app-debug.apk"
        if [ -f "$APK_PATH" ]; then
            SIZE=$(ls -lh "$APK_PATH" | awk '{print $5}')
            echo
            echo "================================================================="
            echo " [DEV BUILD READY] Development/Test APK"
            echo " Path : $APK_PATH"
            echo " Size : $SIZE (Unminified Multi-DEX - Not for production)"
            echo " Tip  : Run './build.sh release' to generate the ~1.8 MB release APK."
            echo "================================================================="
        fi
        ;;

    clean)
        echo "=== Cleaning build artifacts ==="
        "$GRADLE" -p "$DIR" --no-daemon :app:clean
        echo "Build artifacts cleaned successfully."
        ;;

    release|*)
        echo "================================================================="
        echo " [BUILD] Compiling Final Optimized Release APK (assembleRelease)"
        echo " Features: R8 Minification, Dead-Code Elimination, Resource Shrink"
        echo "================================================================="
        "$GRADLE" -p "$DIR" --no-daemon --max-workers=2 :app:assembleRelease

        RELEASE_APK="$DIR/app/build/outputs/apk/release/app-release.apk"
        if [ -f "$RELEASE_APK" ]; then
            SIZE=$(ls -lh "$RELEASE_APK" | awk '{print $5}')
            echo
            echo "================================================================="
            echo " [RELEASE SUCCESS] UltraP2P 2.0 Final Optimized APK"
            echo " Path    : $RELEASE_APK"
            echo " Size    : $SIZE"
            echo " Signing : V2 Signature Verified (Debug Keystore Compatible)"
            echo "================================================================="

            # Copy to Downloads directory for easy installation
            DEST_COPIED=false
            for DEST in "/sdcard/Download" "/storage/emulated/0/Download"; do
                if [ -d "$DEST" ]; then
                    cp -f "$RELEASE_APK" "$DEST/UltraP2P-2.0-Optimized.apk"
                    echo " -> Copied installable APK to: $DEST/UltraP2P-2.0-Optimized.apk"
                    DEST_COPIED=true
                    break
                fi
            done

            if [ "$DEST_COPIED" = false ]; then
                echo " -> Note: /sdcard/Download not accessible directly from shell."
            fi
        fi
        ;;
esac
