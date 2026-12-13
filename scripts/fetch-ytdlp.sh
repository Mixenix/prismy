#!/usr/bin/env bash
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
destination="${root}/tools/yt-dlp"
binary="${destination}/yt-dlp"

mkdir -p "${destination}"
echo "Downloading latest yt-dlp..."
curl -fL --retry 3 --max-time 300 -o "${binary}" \
  "https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp"
chmod +x "${binary}"
"${binary}" --version
echo "yt-dlp installed to ${binary}"
