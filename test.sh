#!/data/data/com.termux/files/usr/bin/bash
set -e
DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
export JAVA_HOME="/data/data/com.termux/files/usr/lib/jvm/java-17-openjdk"
export PATH="$JAVA_HOME/bin:$PATH"
export _JAVA_OPTIONS="-Xms128m -Xmx1024m -XX:+UseSerialGC"
export GRADLE_OPTS="-Dorg.gradle.jvmargs='-Xmx1024m -XX:+UseSerialGC' -Dorg.gradle.parallel=false -Dorg.gradle.workers.max=2"
GRADLE="$HOME/ultrap2p-tools/gradle-8.7/bin/gradle"

echo "=== Running UltraP2P 2.0 Unit Tests ==="
"$GRADLE" -p "$DIR" --no-daemon :app:testDebugUnitTest "$@"

echo
echo "=== ALL TESTS PASSED ==="
