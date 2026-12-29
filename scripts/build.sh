#!/bin/bash
# build.sh   Unit tests (among them the check that the call classes import nothing that opens a network connection), the signed release APK and the permission check. In a checkout of this repository, on a machine with the Android SDK:
#   bash scripts/build.sh
#   bash scripts/build.sh --unsigned    (CI: no signing key is made or used; a signer signs the file later)
#
# Output: out/sala-android.apk (ignored by git; it is the APK to publish), or with --unsigned out/sala-android-unsigned.apk. Everything else Gradle writes goes into a
# temporary folder that is removed on every exit; Gradle's download cache (~/.gradle) stays on the build machine.
set -euo pipefail
here=$(cd "$(dirname "$(readlink -f "$0")")/.." && pwd)
export ANDROID_HOME=${ANDROID_HOME:-$HOME/Android/Sdk}
tools=$ANDROID_HOME/build-tools/36.0.0
case "$*" in
    "") unsigned= name=sala-android built=app-release.apk ;;
    --unsigned) unsigned=1 name=sala-android-unsigned built=app-release-unsigned.apk ;;
    *) echo "usage: build.sh [--unsigned]" >&2; exit 2 ;;
esac
[ -x "$tools/aapt2" ] || { echo "no Android build tools in $ANDROID_HOME (set ANDROID_HOME)" >&2; exit 1; }

work=$(mktemp -d "${TMPDIR:-/tmp}/sala-android-build.XXXXXX")
exec 8<"$work"
flock -n 8
trap 'rm -rf -- "$work"' EXIT
trap 'exit 130' INT TERM HUP

[ -n "$unsigned" ] || bash "$here/scripts/ensure-keystore.sh"
rm -rf -- "$here/out"

"$here/gradlew" -p "$here" --no-daemon --console=plain --warning-mode=summary --project-cache-dir "$work/gradle-cache" \
    -PbuildRoot="$work/build" -Pkotlin.project.persistent.dir="$work/kotlin" \
    :app:testDebugUnitTest :app:assembleRelease

echo "== unit tests"
results=("$work"/build/app/test-results/testDebugUnitTest/*.xml)
[ -f "${results[0]}" ] || { echo "no test results" >&2; exit 1; }
total() { grep -ho "<testsuite [^>]*>" "${results[@]}" | grep -o " $1=\"[0-9]*\"" | grep -o '[0-9]*' | awk '{s+=$1} END {print s+0}'; }
echo "tests $(total tests), failures $(total failures), errors $(total errors), skipped $(total skipped)"

apk=$work/build/app/outputs/apk/release/$built
[ -f "$apk" ] || { echo "no APK at $apk (signed when it should not be, or the other way round?)" >&2; ls "$work/build/app/outputs/apk/release" >&2; exit 1; }

echo "== permissions (aapt2 dump permissions)"
"$tools/aapt2" dump permissions "$apk" | tee "$work/permissions.txt"
want="android.permission.FOREGROUND_SERVICE
android.permission.FOREGROUND_SERVICE_MICROPHONE
android.permission.FOREGROUND_SERVICE_PHONE_CALL
android.permission.INTERNET
android.permission.MANAGE_OWN_CALLS
android.permission.POST_NOTIFICATIONS
android.permission.RECORD_AUDIO
android.permission.REQUEST_INSTALL_PACKAGES
android.permission.WAKE_LOCK"
have=$(sed -n "s/^uses-permission[^:]*: name='\([^']*\)'.*/\1/p" "$work/permissions.txt" | sort)
[ "$have" = "$want" ] || { echo "the APK's permissions differ from the list in this script" >&2; diff <(echo "$want") <(echo "$have") >&2 || true; exit 1; }
if grep -q "^permission" "$work/permissions.txt"; then echo "the APK declares a permission of its own" >&2; exit 1; fi
echo "permissions: exactly the nine expected (REQUEST_INSTALL_PACKAGES is for the app's own update, INTERNET is for the sala web screen and its notifications, WAKE_LOCK for receiving them; the unit tests check that the call classes open no connection)"

if [ -z "$unsigned" ]; then
    echo "== signature"
    "$tools/apksigner" verify --print-certs "$apk" | grep -E "SHA-256|DN" || { echo "the APK's signature does not verify" >&2; exit 1; }
fi

mkdir -p "$here/out"
cp "$apk" "$here/out/$name.apk"
echo "== APK"
echo "size $(stat -c %s "$here/out/$name.apk") bytes"
echo "sha256 $(sha256sum "$here/out/$name.apk" | cut -d' ' -f1)"
