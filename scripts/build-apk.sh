#!/usr/bin/env bash
set -euo pipefail

# Lightweight wrapper delegating to unified android-dev CLI when available,
# or running the shared GHCR builder image directly for standalone OSS builds.

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"
cd "${PROJECT_DIR}"

if command -v android-dev >/dev/null 2>&1; then
    exec android-dev build "$@"
fi

IMAGE_NAME="${ANDROID_BUILDER_IMAGE:-ghcr.io/hunter-ta/android-builder:sdk35}"
GRADLE_CACHE_DIR="${ANDROID_GRADLE_CACHE:-${HOME}/.cache/android-gradle}"
APP_NAME="$(basename "${PROJECT_DIR}")"
BUILD_TYPE="${1:-debug}"

mkdir -p "${PROJECT_DIR}/dist" "${GRADLE_CACHE_DIR}"

GRADLE_TASK="testDebugUnitTest lintDebug assembleDebug"
APK_SOURCE="app/build/outputs/apk/debug/app-debug.apk"
APK_DEST="dist/${APP_NAME}-debug.apk"

if [[ "${BUILD_TYPE}" == "release" ]]; then
    GRADLE_TASK="testDebugUnitTest lintDebug assembleRelease"
    APK_SOURCE="app/build/outputs/apk/release/app-release.apk"
    APK_DEST="dist/${APP_NAME}-release.apk"
fi

docker run --rm \
    -u "$(id -u):$(id -g)" \
    -e HOME=/tmp/gradle-home \
    -e ANDROID_USER_HOME=/tmp/android-home \
    -e GRADLE_USER_HOME=/tmp/gradle-cache \
    -e APP_VERSION_NAME="${APP_VERSION_NAME:-0.1.0}" \
    -e APP_VERSION_CODE="${APP_VERSION_CODE:-1}" \
    -e ANDROID_KEYSTORE_PATH="${ANDROID_KEYSTORE_PATH:-}" \
    -e ANDROID_KEYSTORE_PASSWORD="${ANDROID_KEYSTORE_PASSWORD:-}" \
    -e ANDROID_KEY_ALIAS="${ANDROID_KEY_ALIAS:-}" \
    -e ANDROID_KEY_PASSWORD="${ANDROID_KEY_PASSWORD:-}" \
    -v "${PROJECT_DIR}:/workspace" \
    -v "${GRADLE_CACHE_DIR}:/tmp/gradle-cache" \
    "${IMAGE_NAME}" \
    bash -c "mkdir -p /tmp/gradle-home /tmp/android-home && ./gradlew --no-daemon ${GRADLE_TASK}"

cp "${PROJECT_DIR}/${APK_SOURCE}" "${PROJECT_DIR}/${APK_DEST}"
(cd "${PROJECT_DIR}/dist" && sha256sum "$(basename "${APK_DEST}")" > "$(basename "${APK_DEST}").sha256")
echo "==> Build succeeded: ${APK_DEST}"
cat "${PROJECT_DIR}/${APK_DEST}.sha256"
