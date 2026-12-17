#!/usr/bin/env bash
set -euo pipefail

APK="${1:-}"
if [[ -z "$APK" || ! -f "$APK" ]]; then
  echo "Usage: $0 path/to/HomeDroid.apk" >&2
  exit 2
fi

SDK_ROOT="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Android/Sdk}}"
AAPT="${AAPT:-}"
if [[ -z "$AAPT" ]]; then
  AAPT="$(find "$SDK_ROOT/build-tools" -type f -name aapt -print 2>/dev/null | sort -V | tail -n 1)"
fi
if [[ -z "$AAPT" || ! -x "$AAPT" ]]; then
  echo "ERROR: aapt not found. Set AAPT=/path/to/aapt or ANDROID_HOME." >&2
  exit 2
fi

BADGING="$("$AAPT" dump badging "$APK")"
PACKAGE="$(sed -n "s/^package: name='\\([^']*\\)'.*/\\1/p" <<< "$BADGING" | head -n 1)"
VERSION_CODE="$(sed -n "s/^package:.* versionCode='\\([^']*\\)'.*/\\1/p" <<< "$BADGING" | head -n 1)"
VERSION_NAME="$(sed -n "s/^package:.* versionName='\\([^']*\\)'.*/\\1/p" <<< "$BADGING" | head -n 1)"

if [[ "$PACKAGE" != "dev.homedroid" ]]; then
  echo "ERROR: refusing non-production APK." >&2
  echo "  Expected applicationId: dev.homedroid" >&2
  echo "  Actual applicationId:   ${PACKAGE:-<unreadable>}" >&2
  exit 1
fi

echo "Production APK verified:"
echo "  applicationId: $PACKAGE"
echo "  versionCode:   ${VERSION_CODE:-<unknown>}"
echo "  versionName:   ${VERSION_NAME:-<unknown>}"
