#!/bin/bash
set -euo pipefail

case "$(uname -m)" in
    arm64|aarch64) architecture=arm64-v8a ;;
    x86_64) architecture=x86_64 ;;
    *) echo "Arquitectura sin imagen Android configurada." >&2; exit 1 ;;
esac
sdk="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-}}"
if [[ -z "$sdk" ]]; then
    echo "Configura ANDROID_HOME con el SDK de Android Studio." >&2
    exit 1
fi
manager="$sdk/cmdline-tools/latest/bin"
image="system-images;android-35;default;$architecture"
name=mac-tablet-display-test
"$manager/sdkmanager" 'platform-tools' 'platforms;android-35' 'build-tools;35.0.0' emulator "$image"
if ! "$sdk/emulator/emulator" -list-avds | grep -Fxq "$name"; then
    printf 'no\n' | "$manager/avdmanager" create avd -n "$name" -k "$image" -d pixel_tablet
fi
exec "$sdk/emulator/emulator" "@$name" -no-snapshot -no-metrics "$@"
