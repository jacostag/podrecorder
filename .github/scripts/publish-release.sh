#!/usr/bin/env bash
set -euo pipefail

: "${VERSION:?VERSION must be set}"
TAG="v${VERSION}"
REBUILD_EXISTING="${REBUILD_EXISTING:-false}"

awk -v ver="${TAG}" '
  $0 ~ "^## \\[" ver "\\]" { found=1; next }
  found && /^## \[/ { exit }
  found { print }
' CHANGELOG.md > /tmp/release-notes.md

if [ ! -s /tmp/release-notes.md ]; then
  echo "Missing CHANGELOG.md section for [${TAG}]" >&2
  exit 1
fi

rm -rf release-packages
mkdir -p release-packages
cp app/build/outputs/apk/release/podrecorder.apk release-packages/podrecorder.apk
cp wear/build/outputs/apk/release/podrecorder-wear.apk release-packages/podrecorder-wear.apk

(
  cd release-packages
  sha256sum -- * > /tmp/SHA256SUMS.txt
  mv /tmp/SHA256SUMS.txt SHA256SUMS.txt
)

if IS_DRAFT="$(gh release view "${TAG}" --json isDraft --jq '.isDraft' 2>/dev/null)"; then
  if [ "${IS_DRAFT}" != "true" ] && [ "${REBUILD_EXISTING}" != "true" ]; then
    echo "Release ${TAG} is already published; skipping."
    exit 0
  fi

  mapfile -t existing_assets < <(gh release view "${TAG}" --json assets --jq '.assets[].name')
  for asset in "${existing_assets[@]}"; do
    if [ -n "${asset}" ] && [ ! -f "release-packages/${asset}" ]; then
      gh release delete-asset "${TAG}" "${asset}" --yes
    fi
  done

  gh release upload "${TAG}" release-packages/* --clobber
  gh release edit "${TAG}" \
    --draft=false \
    --prerelease=false \
    --latest \
    --title "PodRecorder ${TAG}" \
    --notes-file /tmp/release-notes.md
else
  gh release create "${TAG}" release-packages/* \
    --target "${GITHUB_SHA}" \
    --title "PodRecorder ${TAG}" \
    --latest \
    --notes-file /tmp/release-notes.md
fi
