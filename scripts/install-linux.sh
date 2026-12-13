#!/usr/bin/env bash
# Installs the locally built Prismy distribution for the current user (no root required).
set -euo pipefail

root="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
dist_bundle="${PRISMY_BUNDLE:-$root/app-desktop/build/compose/binaries/main/app/Prismy}"
install_dir="${PRISMY_INSTALL_DIR:-$HOME/.local/opt/prismy}"
data_home="${XDG_DATA_HOME:-$HOME/.local/share}"
app_dir="$data_home/applications"
icon_dir="$data_home/icons/hicolor/512x512/apps"
runtime_bin="$data_home/prismy/bin"

if [[ ! -x "$dist_bundle/bin/Prismy" ]]; then
    echo "Prismy bundle not found: $dist_bundle. Run ./gradlew :app-desktop:createDistributable first." >&2
    exit 1
fi

mkdir -p "$app_dir" "$icon_dir" "$runtime_bin"
if [[ -d "$install_dir" ]]; then
    chmod -R u+w "$install_dir" 2>/dev/null || true
    rm -rf "$install_dir"
fi
mkdir -p "$install_dir"
cp -a "$dist_bundle/." "$install_dir/"
chmod +x "$install_dir/bin/Prismy"

# Copy the runtime dependencies out of the source tree so the installed app is autonomous.
for asset in xray geoip.dat geosite.dat; do
    if [[ -f "$root/tools/xray/$asset" ]]; then
        cp -f "$root/tools/xray/$asset" "$runtime_bin/$asset"
    fi
done
if [[ -f "$root/tools/yt-dlp/yt-dlp" ]]; then
    cp -f "$root/tools/yt-dlp/yt-dlp" "$runtime_bin/yt-dlp"
    chmod +x "$runtime_bin/yt-dlp"
fi
chmod +x "$runtime_bin/xray" 2>/dev/null || true
chmod 600 "$runtime_bin"/geoip.dat "$runtime_bin"/geosite.dat 2>/dev/null || true

icon="$root/app-desktop/src/main/resources/icons/prismy.png"
if [[ -f "$icon" ]]; then
    cp -f "$icon" "$icon_dir/prismy.png"
fi

cat > "$app_dir/prismy.desktop" <<DESKTOP
[Desktop Entry]
Type=Application
Name=Prismy
Comment=YouTube Music and Happ VPN
Exec=$install_dir/bin/Prismy
Icon=prismy
Terminal=false
Categories=AudioVideo;Audio;Player;
StartupWMClass=Prismy
DESKTOP
chmod 644 "$app_dir/prismy.desktop"

if command -v update-desktop-database >/dev/null 2>&1; then
    update-desktop-database "$app_dir" >/dev/null 2>&1 || true
fi
if command -v gtk-update-icon-cache >/dev/null 2>&1; then
    gtk-update-icon-cache -f -t "$data_home/icons/hicolor" >/dev/null 2>&1 || true
fi

echo "Prismy installed to $install_dir"
echo "Desktop entry: $app_dir/prismy.desktop"
echo "Runtime binaries: $runtime_bin"
