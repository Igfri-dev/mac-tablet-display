#!/bin/bash
set -euo pipefail

project="$(cd "$(dirname "$0")/.." && pwd)"
output="${1:-"$project/dist"}"
if [[ "$(uname -s)" != Darwin ]]; then
    echo "Este proyecto macOS requiere macOS y Xcode." >&2
    exit 1
fi
mkdir -p "$output"
output="$(cd "$output" && pwd)"
architecture="${MAC_ARCH:-arm64}"
case "$architecture" in
    arm64) go_arch=arm64 ;;
    x86_64) go_arch=amd64 ;;
    *) echo "Arquitectura inválida: $architecture" >&2; exit 1 ;;
esac
scratch="$(mktemp -d)"
trap 'rm -rf "$scratch"' EXIT
app="$scratch/Mac Tablet Display Audio.app"
mkdir -p "$app/Contents/MacOS"
cp "$project/mac/Info.plist" "$app/Contents/Info.plist"
(
    cd "$project/bridge"
    GOOS=darwin GOARCH="$go_arch" CGO_ENABLED=0 go build -trimpath -o "$app/Contents/MacOS/display-bridge" .
)
swift_options=(-O)
if [[ "${MAC_DEBUG:-0}" == 1 ]]; then
    swift_options=(-g -Onone)
fi
xcrun --sdk macosx swiftc "${swift_options[@]}" -parse-as-library -swift-version 5 \
    -sdk "$(xcrun --sdk macosx --show-sdk-path)" -target "$architecture-apple-macos14.2" \
    "$project/mac/"*.swift -o "$app/Contents/MacOS/MacTabletDisplay"
xcrun --sdk macosx clang -O2 -fobjc-arc -target "$architecture-apple-macos14.2" \
    -framework Foundation -framework CoreGraphics "$project/mac/VirtualDisplay.m" \
    -o "$app/Contents/MacOS/virtual-display"
codesign --force --sign "${MAC_SIGN_IDENTITY:--}" "$app/Contents/MacOS/virtual-display"
codesign --force --sign "${MAC_SIGN_IDENTITY:--}" "$app/Contents/MacOS/display-bridge"
codesign --force --sign "${MAC_SIGN_IDENTITY:--}" "$app"
codesign --verify --deep --strict "$app"
ditto -c -k --sequesterRsrc --keepParent "$app" "$scratch/MacTabletDisplay-Audio-macOS-$architecture.zip"
mv "$scratch/MacTabletDisplay-Audio-macOS-$architecture.zip" "$output/"
echo "$output/MacTabletDisplay-Audio-macOS-$architecture.zip"
