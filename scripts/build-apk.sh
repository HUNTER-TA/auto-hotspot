#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"
IMAGE_NAME="bt-auto-tether-builder:sdk35"
BUILD_TYPE="${1:-debug}"

cd "${PROJECT_DIR}"

echo "==> Building Docker builder image (${IMAGE_NAME})..."
docker build -f Dockerfile.build -t "${IMAGE_NAME}" .

mkdir -p "${PROJECT_DIR}/dist" "${HOME}/.cache/bt-auto-tether-gradle"

GRADLE_TASK="testDebugUnitTest lintDebug assembleDebug"
APK_SOURCE="app/build/outputs/apk/debug/app-debug.apk"
APK_DEST="dist/bt-auto-tether-debug.apk"

if [[ "${BUILD_TYPE}" == "release" ]]; then
    GRADLE_TASK="testDebugUnitTest lintDebug assembleRelease"
    APK_SOURCE="app/build/outputs/apk/release/app-release.apk"
    APK_DEST="dist/bt-auto-tether-release.apk"
fi

echo "==> Running Gradle tasks in Docker: ${GRADLE_TASK}"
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
    -v "${HOME}/.cache/bt-auto-tether-gradle:/tmp/gradle-cache" \
    "${IMAGE_NAME}" \
    bash -c "mkdir -p /tmp/gradle-home /tmp/android-home && ./gradlew --no-daemon ${GRADLE_TASK}"

if [[ -f "${PROJECT_DIR}/${APK_SOURCE}" ]]; then
    cp "${PROJECT_DIR}/${APK_SOURCE}" "${PROJECT_DIR}/${APK_DEST}"
    sha256sum "${PROJECT_DIR}/${APK_DEST}" > "${PROJECT_DIR}/${APK_DEST}.sha256"
    echo "==> Build succeeded: ${APK_DEST}"
    cat "${PROJECT_DIR}/${APK_DEST}.sha256"
else
    echo "ERROR: Expected APK not found at ${APK_SOURCE}" >&2
    exit 1
fi
