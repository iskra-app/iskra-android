#!/bin/bash
# Подпись после сборки на отдельном runner. Ни Gradle, ни сборочные плагины здесь не запускаются.
set -euo pipefail
umask 077

tools=${1:?Нужен путь к Android Build Tools}
version=${2:?Нужна версия}
[[ $version =~ ^[0-9]+([.][0-9]+)*$ ]] || { echo 'Неверная версия' >&2; exit 1; }
: "${ISKRA_KEYSTORE_BASE64:?}" "${ISKRA_KEY_ALIAS:?}" "${ISKRA_KEYSTORE_PASSWORD:?}" "${ISKRA_KEY_PASSWORD:?}"
mkdir dist
store=$(mktemp "${RUNNER_TEMP:?}/iskra.XXXXXXXX")
trap 'rm -f -- "$store"' EXIT
printf '%s' "$ISKRA_KEYSTORE_BASE64" | base64 -d > "$store"
unset ISKRA_KEYSTORE_BASE64

for flavor in foss gms; do
  for abi in arm64-v8a x86_64; do
    input="unsigned/app-$flavor-$abi-release-unsigned.apk"
    [[ -f $input && ! -L $input ]] || { echo "Не найден $input" >&2; exit 1; }
    "$tools/apksigner" sign --ks "$store" --ks-key-alias "$ISKRA_KEY_ALIAS" \
      --ks-pass env:ISKRA_KEYSTORE_PASSWORD --key-pass env:ISKRA_KEY_PASSWORD \
      --v1-signing-enabled false --v2-signing-enabled true \
      --v3-signing-enabled true --v4-signing-enabled false \
      --out "dist/iskra-$version-$flavor-$abi.apk" "$input"
  done
done
