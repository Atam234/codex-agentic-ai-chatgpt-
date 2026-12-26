#!/usr/bin/env bash
# Builds the signed release APKs, one per ABI present in native/out.
# The signing key is created on first use. Keep it: Android only installs an
# update over the app when it is signed with the same key.
set -euo pipefail
cd "$(dirname "$0")/.."
export CODEXMOBILE_KEYSTORE=${CODEXMOBILE_KEYSTORE:-$HOME/.codexmobile/release.jks}
pass=${CODEXMOBILE_KEYSTORE}.pass
if [ ! -f "$CODEXMOBILE_KEYSTORE" ]; then
  mkdir -p "$(dirname "$CODEXMOBILE_KEYSTORE")"
  (umask 077; head -c 24 /dev/urandom | base64 | tr -d '/+=' > "$pass")
  keytool -genkeypair -keystore "$CODEXMOBILE_KEYSTORE" -alias codexmobile -keyalg RSA -keysize 3072 \
    -validity 10000 -dname "CN=Codex Mobile" -storepass:file "$pass" -keypass:file "$pass"
fi
export CODEXMOBILE_KEYSTORE_PASSWORD=${CODEXMOBILE_KEYSTORE_PASSWORD:-$(cat "$pass")}
gradle "$@" :app:assembleRelease
ls -l app/build/outputs/apk/release/*.apk
