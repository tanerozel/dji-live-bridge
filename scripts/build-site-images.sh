#!/usr/bin/env bash
# Makes the blog's phone pictures from the localized Google Play store assets.
#
# The store screenshots are 1080×1920 JPEGs of ~300 KB; a blog page shows them
# at most ~300 px wide, so they are resized to 540 px WebP here and committed
# under site/img/app/<site language>/. scripts/build-site.mjs copies that
# folder to docs/img/app/. Run this again after the store screenshots change.
#
# Needs macOS sips and cwebp (brew install webp).
set -euo pipefail

root="$(cd "$(dirname "$0")/.." && pwd)"
shots="$root/mobile/android/store-assets/promo-screenshots"
graphics="$root/mobile/android/store-assets/feature-graphic"
out="$root/site/img/app"
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT

command -v cwebp >/dev/null || { echo "cwebp is missing: brew install webp" >&2; exit 1; }

# site language → store locale
pairs="en:en-US tr:tr-TR es:es-ES zh:zh-CN zh-Hant:zh-TW ar:ar hi:hi-IN pt:pt-BR ru:ru-RU fr:fr-FR de:de-DE ja:ja-JP ko:ko-KR id:id-ID it:it-IT"
# store file → web name
names="01-live-hero:live 02-connect-drone:connect 03-youtube:youtube 04-instagram:instagram 05-phone-mic:mic 06-multistream:multistream 07-preview:preview 08-reconnect:reconnect"

rm -rf "$out"
for pair in $pairs; do
  code="${pair%%:*}"
  store="${pair#*:}"
  mkdir -p "$out/$code"
  for name in $names; do
    source="$shots/$store/${name%%:*}.jpg"
    [ -f "$source" ] || { echo "missing $source" >&2; exit 1; }
    sips -s format png --resampleWidth 540 "$source" --out "$tmp/shot.png" >/dev/null
    cwebp -quiet -q 80 -metadata none "$tmp/shot.png" -o "$out/$code/${name#*:}.webp"
  done
  graphic="$graphics/stream-my-drone-feature-graphic-$store-1024x500.png"
  [ -f "$graphic" ] || { echo "missing $graphic" >&2; exit 1; }
  sips -s format jpeg -s formatOptions 82 "$graphic" --out "$out/$code/share.jpg" >/dev/null
done

# Posters for the setup videos on YouTube (SETUP_VIDEOS in build-site.mjs): the
# frame at 2 s, with the title card, the RC 2 and the phone. The rendered
# videos are not in git (marketing/promo-video/out), so a missing video keeps
# whatever poster is already committed under site/img/video/.
videos="$root/marketing/promo-video/out/ml"
mkdir -p "$root/site/img/video"
for pair in $pairs; do
  code="${pair%%:*}"
  video="$videos/stream-my-drone-setup-$code.mp4"
  [ -f "$video" ] || { echo "no setup video for $code, poster kept" >&2; continue; }
  ffmpeg -loglevel error -y -ss 2 -i "$video" -frames:v 1 -vf scale=540:960 "$tmp/poster.png"
  cwebp -quiet -q 78 -metadata none "$tmp/poster.png" -o "$root/site/img/video/$code.webp"
done

# Posters for the 2027 videos in site/videos.json: the horizontal tutorial uses
# its YouTube thumbnail, the 3-step Short its frame at 2 s (title card over the
# live picture). Like above, a missing source keeps the committed poster.
promo="$root/marketing/promo-video/out"
mkdir -p "$root/site/img/tutorial" "$root/site/img/short"
for pair in $pairs; do
  code="${pair%%:*}"
  source="$code"
  [ "$code" = zh ] && source=zh-Hans
  thumb="$promo/yatay/thumb-$source.jpg"
  [ "$code" = tr ] && thumb="$promo/yatay/tr/thumb-tr-v2.jpg"
  if [ -f "$thumb" ]; then
    sips -s format png --resampleWidth 960 "$thumb" --out "$tmp/thumb.png" >/dev/null
    cwebp -quiet -q 80 -metadata none "$tmp/thumb.png" -o "$root/site/img/tutorial/$code.webp"
  else
    echo "no tutorial thumbnail for $code, poster kept" >&2
  fi
  short="$promo/3-adim/stream-my-drone-3-adim-$source.mp4"
  if [ -f "$short" ]; then
    ffmpeg -loglevel error -y -ss 2 -i "$short" -frames:v 1 -vf scale=540:960 "$tmp/short.png"
    cwebp -quiet -q 78 -metadata none "$tmp/short.png" -o "$root/site/img/short/$code.webp"
  else
    echo "no 3-step short for $code, poster kept" >&2
  fi
done

du -sh "$out" "$root/site/img/video" "$root/site/img/tutorial" "$root/site/img/short"
