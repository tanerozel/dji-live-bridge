#!/usr/bin/env bash
# Renders the Product Hunt gallery (2540x1520 JPEG = 1270x760 @2x) and the 480x480 logo.
# Needs marketing/promo-video/out/yatay/thumb-bg-astra-a.png (not in git) for slide 1.
set -euo pipefail
cd "$(dirname "$0")"
CHROME="${CHROME:-/Applications/Google Chrome.app/Contents/MacOS/Google Chrome}"
NAMES=(hero three-steps multistream mic-preview direct desktop)
tmp="$(mktemp -d)"; trap 'rm -rf "$tmp"' EXIT
mkdir -p gallery
for i in "${!NAMES[@]}"; do
  n=$((i + 1))
  (
    "$CHROME" --headless=new --disable-gpu --hide-scrollbars --force-device-scale-factor=2 --allow-file-access-from-files \
      --user-data-dir="$tmp/p$n" --virtual-time-budget=4000 --window-size=1270,760 --screenshot="$tmp/$n.png" "file://$PWD/gallery.html?i=$n" >/dev/null 2>&1
    sips -s format jpeg -s formatOptions 90 "$tmp/$n.png" --out "gallery/0$n-${NAMES[$i]}.jpg" >/dev/null
  ) &
done
wait
sips -Z 480 ../../branding/streammydrone-play-store-512.png --out gallery/logo-480.png >/dev/null
ls -la gallery
