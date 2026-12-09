#!/usr/bin/env bash
# Fetch the pinned engine sources into native/src.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
source "$HERE/versions.env"
mkdir -p "$HERE/src"
fetch() { # dir repo commit
  local dir="$HERE/src/$1"
  if [ ! -d "$dir/.git" ]; then git init -q "$dir"; git -C "$dir" remote add origin "$2"; fi
  git -C "$dir" fetch -q --depth 1 origin "$3"
  git -C "$dir" checkout -q FETCH_HEAD
  git -C "$dir" submodule update -q --init --recursive --depth 1 -- $4
}
fetch sd "$SD_REPO" "$SD_COMMIT" "ggml thirdparty/libwebp"
# Only the Android Snapdragon build uses the fork; skip it elsewhere with ARTISTA_SKIP_QCOM=1.
[ "${ARTISTA_SKIP_QCOM:-0}" = 1 ] || fetch sd-qcom "$SD_QCOM_REPO" "$SD_QCOM_COMMIT" "ggml thirdparty/libwebp"
fetch llama "$LLAMA_REPO" "$LLAMA_COMMIT" ""
echo "sources ready in $HERE/src"
