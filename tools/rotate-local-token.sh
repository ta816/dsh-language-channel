#!/usr/bin/env bash
# Generate one local channel token and write matching copies for the DSH
# plugins (~/.dsh/voice/channel-token) and the Android build assets.
# Usage: tools/rotate-local-token.sh [token] [android-asset-path]
set -euo pipefail
ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
TOKEN="${1:-}"
if [ -z "$TOKEN" ]; then
  if command -v openssl >/dev/null 2>&1; then
    TOKEN="$(openssl rand -hex 32)"
  else
    TOKEN="$(od -An -N32 -tx1 /dev/urandom | tr -d ' \n')"
  fi
fi
if [ "${#TOKEN}" -lt 16 ]; then
  echo "token 至少 16 个字符" >&2
  exit 2
fi
DSH_TOKEN="${DSH_HOME:-$HOME/.dsh}/voice/channel-token"
ASSET="${2:-$ROOT/android/assets/channel-token}"
umask 077
mkdir -p "$(dirname "$DSH_TOKEN")" "$(dirname "$ASSET")"
printf '%s' "$TOKEN" > "$DSH_TOKEN"
printf '%s' "$TOKEN" > "$ASSET"
chmod 600 "$DSH_TOKEN" "$ASSET"
echo "DSH token:     $DSH_TOKEN"
echo "Android asset: $ASSET"
echo "下一步：重新构建并安装 VoiceKey APK，然后重启 DSH 引擎。"
