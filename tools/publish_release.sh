#!/usr/bin/env bash
# Publish the two stable packages produced by Release All after verification.
set -euo pipefail
: "${GITHUB_REPOSITORY:?}" "${GITHUB_SHA:?}" "${TAG:?}"
apk="${1:?Android APK required}"
zip="${2:?Windows ZIP required}"
version="${TAG#release-v}"
RELEASE_VERSION="$TAG" python3 tools/version.py --platform android --release --json
RELEASE_VERSION="$TAG" python3 tools/version.py --platform windows --release --json
test "$(basename "$apk")" = "WPToolkit-$version-android.apk"
test "$(basename "$zip")" = "WPToolkit-$version-windows-x64.zip"
test -s "$apk"
test -s "$zip"

main="$(git ls-remote --exit-code origin refs/heads/main | cut -f1)"
test "$main" = "$GITHUB_SHA"
existing="$(git ls-remote --tags origin "refs/tags/$TAG" "refs/tags/android-v$version" "refs/tags/windows-v$version")"
if [[ -n "$existing" ]] || gh release view "$TAG" --repo "$GITHUB_REPOSITORY" >/dev/null 2>&1; then
  echo "Release or tag already exists" >&2
  exit 1
fi

scratch="$(mktemp -d)"
trap 'rm -rf "$scratch"' EXIT
sums="$scratch/SHA256SUMS.txt"
for file in "$apk" "$zip"; do
  printf '%s  %s\n' "$(sha256sum "$file" | cut -d ' ' -f1)" "$(basename "$file")"
done > "$sums"

notes=(--generate-notes)
if [[ -f "docs/release-$version.md" ]]; then
  notes=(--notes-file "docs/release-$version.md")
fi
gh release create "$TAG" "$apk" "$zip" "$sums" --repo "$GITHUB_REPOSITORY" \
  --target "$GITHUB_SHA" --title "WP Toolkit $version" --draft "${notes[@]}"
record="$(gh api --paginate "repos/$GITHUB_REPOSITORY/releases?per_page=100" |
  jq -s -ce --arg tag "$TAG" '[.[][] | select(.tag_name == $tag)] |
    if length == 1 then .[0] else error("Expected one draft release") end')"
jq -e '.draft and (.assets | length == 3)' <<< "$record" >/dev/null
for file in "$apk" "$zip" "$sums"; do
  name="$(basename "$file")"
  size="$(wc -c < "$file" | tr -d ' ')"
  digest="sha256:$(sha256sum "$file" | cut -d ' ' -f1)"
  jq -e --arg name "$name" --argjson size "$size" --arg digest "$digest" \
    'any(.assets[]; .name == $name and .size == $size and .state == "uploaded" and
      (.digest == null or .digest == $digest))' <<< "$record" >/dev/null
done
gh release edit "$TAG" --repo "$GITHUB_REPOSITORY" --draft=false --latest
