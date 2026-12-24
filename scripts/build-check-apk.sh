#!/bin/bash
# build-check-apk.sh   The debug APK that scripts/emulator-check.sh installs: the same app with the debug build's test page (src/debug/.../TestPage.kt).
# It is signed with Android's debug key and is never handed out; the release APK (scripts/build.sh) has no test page. Run:
#   bash scripts/build-check-apk.sh
# Output: out/sala-android-check.apk (ignored by git). Gradle's output goes to a temporary folder that is removed on every exit.
set -euo pipefail
here=$(cd "$(dirname "$(readlink -f "$0")")/.." && pwd)
export ANDROID_HOME=${ANDROID_HOME:-$HOME/Android/Sdk}
[ -x "$ANDROID_HOME/build-tools/36.0.0/aapt2" ] || { echo "no Android build tools in $ANDROID_HOME" >&2; exit 1; }

work=$(mktemp -d "${TMPDIR:-/tmp}/sala-android-check-build.XXXXXX")
exec 8<"$work"
flock -n 8
trap 'rm -rf -- "$work"' EXIT
trap 'exit 130' INT TERM HUP

"$here/gradlew" -p "$here" --no-daemon --console=plain --warning-mode=summary --project-cache-dir "$work/gradle-cache" \
    -PbuildRoot="$work/build" -Pkotlin.project.persistent.dir="$work/kotlin" :app:assembleDebug

apk=$work/build/app/outputs/apk/debug/app-debug.apk
[ -f "$apk" ] || { echo "no debug APK at $apk" >&2; exit 1; }
mkdir -p "$here/out"
cp "$apk" "$here/out/sala-android-check.apk"
echo "size $(stat -c %s "$here/out/sala-android-check.apk") bytes"
echo "sha256 $(sha256sum "$here/out/sala-android-check.apk" | cut -d' ' -f1)"
