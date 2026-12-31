#!/usr/bin/env bash
set -euo pipefail
cd "$RUNNER_TEMP"

fingerprint=e4f3cb9f7142f5deeb25fa76cff14ba35d97fec02216c5753f5eeebff3d98a41
"$BUILD_TOOLS/apksigner" verify --verbose --print-certs "$APK_NAME" > cert.txt
grep -Fx 'Number of signers: 1' cert.txt
grep -E "^(Signer #1|V2 Signer:) certificate SHA-256 digest: $fingerprint$" cert.txt
"$BUILD_TOOLS/zipalign" -c -P 16 4 "$APK_NAME"
python3 - <<'PY'
import os, zipfile
with zipfile.ZipFile('unsigned.apk') as src, zipfile.ZipFile(os.environ['APK_NAME']) as dst:
    if src.namelist() != dst.namelist() or len(set(src.namelist())) != len(src.namelist()):
        raise SystemExit('Unexpected ZIP entries')
    if any(src.read(key) != dst.read(key) for key in src.namelist()):
        raise SystemExit('APK payload changed during signing')
PY
sha256sum "$APK_NAME" | tee "$APK_NAME.sha256"
repo=$GITHUB_REPOSITORY
url="$GITHUB_SERVER_URL/$repo"
api="repos/$repo/releases"
assets=("$APK_NAME" "$APK_NAME.sha256")
source_url="$url/actions/runs/$SOURCE_RUN/attempts/$SOURCE_ATTEMPT"
cat > notes.md <<EOF
**$APK_NAME** 是通用安装包，支持 arm64-v8a、armeabi-v7a、x86 和 x86_64。可直接覆盖安装。

- [GitHub Actions]($source_url) · [对应提交]($url/commit/$COMMIT)
- SHA-256 \`$(cut -d' ' -f1 "$APK_NAME.sha256")\`
EOF

# A manual replay can finish a draft but must never replace an existing asset or tag.
releases=$(gh api --paginate --slurp "$api?per_page=100" | jq 'add // []')
TAG=$VERSION
# Keep every successful Android run without changing the visible title or APK name.
# Only a second run of the same version needs a distinct Git tag.
if jq -e --arg v "$VERSION" --arg source "($source_url)" \
  '.[] | select(.tag_name == $v and ((.body // "") | contains($source) | not))' <<< "$releases" >/dev/null; then
  TAG="$VERSION+$SOURCE_NUMBER.$SOURCE_ATTEMPT"
fi
existing=$(jq -c --arg tag "$TAG" '.[] | select(.tag_name == $tag)' <<< "$releases")
if [[ -z "$existing" ]]; then
  existing=$(gh api --method POST "$api" -f tag_name="$TAG" -f target_commitish="$COMMIT" \
    -f name="$VERSION" -F body=@notes.md -F draft=true)
fi
id=$(jq -er '.id' <<< "$existing")
jq -e --arg sha "$COMMIT" --arg source "($source_url)" \
  '.target_commitish == $sha and (.body | contains($source))' <<< "$existing" >/dev/null
for file in "${assets[@]}"; do
  if jq -e --arg file "$file" '.assets[] | select(.name == $file)' <<< "$existing" >/dev/null; then
    expected="sha256:$(sha256sum "$file" | cut -d' ' -f1)"
    jq -e --arg file "$file" --arg digest "$expected" \
      '.assets[] | select(.name == $file and .digest == $digest)' <<< "$existing" >/dev/null
  else
    # A published APK may only have its matching checksum restored.
    if [[ "$file" == "$APK_NAME" ]]; then jq -e '.draft' <<< "$existing" >/dev/null; fi
    gh release upload "$TAG" "$file" --repo "$repo"
  fi
done
uploaded=$(gh api "$api/$id")
for file in "${assets[@]}"; do
  digest="sha256:$(sha256sum "$file" | cut -d' ' -f1)"
  jq -e --arg name "$file" --arg digest "$digest" \
    '.assets[] | select(.name == $name and .state == "uploaded" and .digest == $digest)' <<< "$uploaded" >/dev/null
done
if jq -e '.draft' <<< "$uploaded" >/dev/null; then
  # Republishing an older run must not displace a more recent build.
  latest=$(jq -r '.[] | select(.draft == false) | .tag_name | select(test("^[0-9]+\\.[0-9]+\\.[0-9]+(\\+[0-9]+\\.[0-9]+)?$"))' <<< "$releases" | { cat; echo "$TAG"; } | sort -V | tail -1)
  make_latest=false
  if [[ "$latest" == "$TAG" ]]; then make_latest=true; fi
  gh api --method PATCH "$api/$id" -F draft=false -f make_latest="$make_latest" --jq '.html_url'
fi
test "$(gh api "repos/$repo/git/ref/tags/$TAG" --jq '.object.sha')" = "$COMMIT"
echo "[$VERSION]($url/releases/tag/$TAG)" >> "$GITHUB_STEP_SUMMARY"
