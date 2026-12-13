#!/usr/bin/env bash
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
version="${XRAY_VERSION:-26.11.9}"
destination="${root}/tools/xray"
archive="$(mktemp --suffix=.zip /tmp/xray-XXXXXX)"
trap 'rm -f "${archive}"' EXIT

mkdir -p "${destination}"
url="https://github.com/XTLS/Xray-core/releases/download/v${version}/Xray-linux-64.zip"
echo "Downloading Xray-core ${version}..."
curl -fL --retry 3 --max-time 300 -o "${archive}" "${url}"
unzip -o -q "${archive}" -d "${destination}"
chmod +x "${destination}/xray"
"${destination}/xray" version | head -1
echo "xray installed to ${destination}"
