#!/usr/bin/env bash
set -euo pipefail

# BTAutoTether Release Keystore Generator
# Generates a JKS keystore and prints the Base64 value for GitHub Actions Secrets.

OUTPUT_DIR="${1:-./signing}"
KEYSTORE_FILE="${OUTPUT_DIR}/bt-auto-tether-release.jks"
KEY_ALIAS="${KEY_ALIAS:-btautotether}"

mkdir -p "${OUTPUT_DIR}"

if [[ -f "${KEYSTORE_FILE}" ]]; then
    echo "Keystore already exists at: ${KEYSTORE_FILE}" >&2
    exit 1
fi

while true; do
    read -rsp "Enter Keystore password (min 6 chars): " STORE_PASS
    echo
    if (( ${#STORE_PASS} < 6 )); then
        echo "Error: Keystore password must be at least 6 characters. Please try again." >&2
        continue
    fi
    break
done

while true; do
    read -rsp "Enter Key password (min 6 chars, leave empty to reuse Keystore password): " KEY_PASS
    echo
    if [[ -z "${KEY_PASS}" ]]; then
        KEY_PASS="${STORE_PASS}"
        echo "-> Reusing Keystore password for Key password."
        break
    fi
    if (( ${#KEY_PASS} < 6 )); then
        echo "Error: Key password must be at least 6 characters. Please try again." >&2
        continue
    fi
    break
done

if command -v keytool >/dev/null 2>&1; then
    keytool -genkeypair -v \
        -keystore "${KEYSTORE_FILE}" \
        -alias "${KEY_ALIAS}" \
        -keyalg RSA \
        -keysize 2048 \
        -validity 10000 \
        -storepass "${STORE_PASS}" \
        -keypass "${KEY_PASS}" \
        -dname "CN=BTAutoTether, OU=Release, O=BTAutoTether, L=Tokyo, S=Tokyo, C=JP"
else
    echo "Local keytool not found; using eclipse-temurin:17-jdk-jammy via Docker..."
    docker run --rm \
        -u "$(id -u):$(id -g)" \
        -v "$(cd "${OUTPUT_DIR}" && pwd):/out" \
        eclipse-temurin:17-jdk-jammy \
        keytool -genkeypair -v \
            -keystore "/out/$(basename "${KEYSTORE_FILE}")" \
            -alias "${KEY_ALIAS}" \
            -keyalg RSA \
            -keysize 2048 \
            -validity 10000 \
            -storepass "${STORE_PASS}" \
            -keypass "${KEY_PASS}" \
            -dname "CN=BTAutoTether, OU=Release, O=BTAutoTether, L=Tokyo, S=Tokyo, C=JP"
fi

echo
echo "=== Keystore generated: ${KEYSTORE_FILE} ==="
echo "NEVER commit this file to Git."
echo
echo "Register the following 4 GitHub Repository Secrets (Settings -> Secrets and variables -> Actions):"
echo "  1. ANDROID_KEYSTORE_PASSWORD = <your keystore password>"
echo "  2. ANDROID_KEY_ALIAS         = ${KEY_ALIAS}"
echo "  3. ANDROID_KEY_PASSWORD      = <your key password>"
echo "  4. ANDROID_KEYSTORE_BASE64   = (output below)"
echo
base64 -w 0 "${KEYSTORE_FILE}" 2>/dev/null || base64 "${KEYSTORE_FILE}" | tr -d '\n'
echo
