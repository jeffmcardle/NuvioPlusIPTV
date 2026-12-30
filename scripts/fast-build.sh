#!/usr/bin/env bash
# Quick armeabi-v7a test build: scripts/fast-build.sh [extra Gradle options, e.g. --build-cache]
# Runs Kotlin in its own process so it only recompiles what changed; gradle.properties turns that off
# for 16 GB build machines. Needs about 12 GB of free memory. Kotlin hangs with 4 GB, so keep the 8.
set -euo pipefail
cd "$(dirname "$0")/.."
export ANDROID_HOME="${ANDROID_HOME:-$HOME/Android/Sdk}"
export JAVA_HOME="${JAVA_HOME:-/usr/lib/jvm/java-21-openjdk-amd64}"
if [[ -z "${NUVIO_GO:-}" && -x "$HOME/scratch/tools/go/bin/go" ]]; then export NUVIO_GO="$HOME/scratch/tools/go/bin/go"; fi

./gradlew :app:assembleFullFast \
    "-Dorg.gradle.jvmargs=-Xmx4g -XX:MaxMetaspaceSize=2048m -Dfile.encoding=UTF-8" \
    -Pkotlin.compiler.execution.strategy=daemon \
    -Pkotlin.daemon.jvmargs=-Xmx8g \
    "$@"
ls -lh app/build/outputs/apk/full/fast/app-full-armeabi-v7a-fast.apk
