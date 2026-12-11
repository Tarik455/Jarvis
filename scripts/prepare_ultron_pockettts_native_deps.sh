#!/usr/bin/env bash
set -euo pipefail
ROOT=$(cd "$(dirname "$0")/.." && pwd)
MODULE="$ROOT/modules/ultron-voice/android/src/main"
VERSION=1.20.0
AAR_SHA256=07a8f71ef890afed8c6087a56220e6d558a492804276ee2dd7cb7f6262242027
TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT
DOWNLOAD_OPTIONS=(--fail --location --retry 4 --retry-all-errors --retry-delay 3 --retry-max-time 180 --connect-timeout 15 --max-time 180)
mkdir -p "$MODULE/jniLibs/arm64-v8a" "$MODULE/third_party"
curl "\${DOWNLOAD_OPTIONS[@]}" "https://repo1.maven.org/maven2/com/microsoft/onnxruntime/onnxruntime-android/\${VERSION}/onnxruntime-android-\${VERSION}.aar" -o "$TMP/ort.aar"
echo "$AAR_SHA256  $TMP/ort.aar" | sha256sum --check --status
unzip -p "$TMP/ort.aar" jni/arm64-v8a/libonnxruntime.so > "$MODULE/jniLibs/arm64-v8a/libonnxruntime.so"
unzip -q "$TMP/ort.aar" 'headers/*.h' -d "$TMP"
HEADER_DIR="$MODULE/third_party/onnxruntime/include/onnxruntime/core/session"
rm -rf "$MODULE/third_party/onnxruntime"
mkdir -p "$HEADER_DIR"
cp "$TMP"/headers/*.h "$HEADER_DIR/"
echo "ONNX Runtime Android \${VERSION} (arm64-v8a) is ready."
