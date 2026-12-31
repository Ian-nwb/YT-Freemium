#!/usr/bin/env bash
# Puts the newest yt-dlp into the app, so a fresh install never starts with an outdated one.
# Run it before building; without it the build falls back to the old copy inside the library.
set -euo pipefail
cd "$(dirname "$0")/.."

repo="https://github.com/yt-dlp/yt-dlp-nightly-builds/releases"
latest="$(curl -fsSL --retry 3 -o /dev/null -w '%{url_effective}' "$repo/latest")"
tag="${latest##*/}"
tmp="$(mktemp -d)"
curl -fsSL --retry 3 -o "$tmp/yt-dlp" "$repo/download/$tag/yt-dlp"
curl -fsSL --retry 3 -o "$tmp/sums" "$repo/download/$tag/SHA2-256SUMS"
(cd "$tmp" && grep -E ' \*?yt-dlp$' sums | sha256sum -c -)

mkdir -p app/src/main/res/raw app/src/main/assets
# The app's Python is 3.12. Compiling the parts it loads here saves the phone doing that on first use.
if python3 -c 'import sys; sys.exit(sys.version_info[:2] != (3, 12))'; then
  mkdir "$tmp/engine"
  python3 -I -m zipfile -e "$tmp/yt-dlp" "$tmp/engine"
  python3 -I -m compileall -q -s "$tmp/engine" --invalidation-mode unchecked-hash \
    -x '/yt_dlp/extractor/(?!youtube/|(__init__|common|commonmistakes|extractors|generic|lazy_extractors|openload|unsupported)\.py$)' "$tmp/engine"
  (cd "$tmp/engine" && python3 -I -m zipfile -c "$tmp/compiled" *)
  mv "$tmp/compiled" "$tmp/yt-dlp"
else
  echo "::warning::Python 3.12 not found, so the engine is bundled without compiled files."
fi
cp "$tmp/yt-dlp" app/src/main/res/raw/ytdlp
printf '%s' "$tag" > app/src/main/assets/engine_version.txt
echo "Bundled yt-dlp $tag"
