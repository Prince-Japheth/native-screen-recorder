#!/bin/zsh
# Renders the Play icon, feature graphic and in-app icon layer from art.html.
# Needs Playwright's headless Chromium and ImageMagick.
set -e
cd "${0:A:h}"
CHROME=$(ls -d ~/Library/Caches/ms-playwright/chromium_headless_shell-*/chrome-headless-shell-mac-arm64/chrome-headless-shell | tail -1)
shot() { # frame width height output extra-magick-args
  local f=$1 w=$2 h=$3 out=$4; shift 4
  "$CHROME" --headless --hide-scrollbars --allow-file-access-from-files --default-background-color=00000000 \
    --force-device-scale-factor=2 --window-size=$w,$h --virtual-time-budget=4000 \
    --screenshot="$out.tmp.png" "file://$PWD/art.html?f=$f" 2>/dev/null
  magick "$out.tmp.png" -crop $((w*2))x$((h*2))+0+0 +repage -resize ${w}x${h}! "$@" -strip "$out"; rm "$out.tmp.png"
}
shot feature 1024 500 ../graphics/feature.png -alpha off
shot icon 512 512 ../graphics/icon.png -alpha off
shot fg 512 512 ../graphics/icon-layer.png
# Adaptive icon: the visible area is the middle two thirds of the layer
RES=../../app/src/main/res/drawable-xxxhdpi; mkdir -p "$RES"
magick ../graphics/icon-layer.png -resize 312x312 -background none -gravity center -extent 432x432 -define webp:lossless=true "$RES/ic_launcher_tile.webp"
rm ../graphics/icon-layer.png
for i in 1 2 3 4 5; do shot s$i 1080 1920 ../graphics/screens/$i.png -alpha off; done
