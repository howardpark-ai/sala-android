#!/bin/bash
# ensure-keystore.sh   (runs on the build machine)
#
# Makes the APK signing key ONCE and leaves it alone ever after: an update of an installed app must carry the same key. It lives outside any
# repository, in ~/.android-signing/call-test (mode 700; CALLTEST_SIGNING_DIR overrides): call-test.p12 and, beside it, the file `password`
# (both mode 600). The password is made here from /dev/urandom, reaches keytool as a file name, and is never printed.
set -euo pipefail
umask 077
dir=${CALLTEST_SIGNING_DIR:-$HOME/.android-signing/call-test}
keystore=$dir/call-test.p12
password=$dir/password

mkdir -p "$dir"
chmod 700 "$dir"
if git -C "$dir" rev-parse --is-inside-work-tree >/dev/null 2>&1; then
    echo "signing key: refusing $dir, it is inside a git work tree" >&2
    exit 1
fi
exec 9<"$dir"
flock -w 60 9 || { echo "signing key: $dir is locked" >&2; exit 1; }

if [ -s "$keystore" ] && [ -s "$password" ]; then
    echo "signing key: present in $dir"
    exit 0
fi
if [ -e "$keystore" ] || [ -e "$password" ]; then
    echo "signing key: only one of $keystore and $password is there; nothing is overwritten" >&2
    exit 1
fi

trap 'rm -f -- "$keystore.new" "$password.new"' EXIT
head -c 48 /dev/urandom | base64 | tr -dc 'A-Za-z0-9' >"$password.new"
[ "$(wc -c <"$password.new")" -ge 32 ] || { echo "signing key: could not make a password" >&2; exit 1; }
keytool -genkeypair -keystore "$keystore.new" -storetype PKCS12 -storepass:file "$password.new" -keypass:file "$password.new" \
    -alias calltest -keyalg RSA -keysize 3072 -validity 10000 -dname "CN=call-test"
mv "$password.new" "$password"
mv "$keystore.new" "$keystore"
chmod 600 "$keystore" "$password"
echo "signing key: made in $dir"
