#!/bin/bash
# emulator-check-test.sh   Tests emulator-check.sh's port claim and cleanup with no emulator: a fake SDK (adb and emulator are small scripts) and a
# temporary HOME, so nothing listens on an emulator port and no real adb server or emulator is touched. Needs /dev/kvm, as the script does.
set -uo pipefail
here=$(cd "$(dirname "$(readlink -f "$0")")" && pwd)
script=$here/emulator-check.sh
tmp=$(mktemp -d "${TMPDIR:-/tmp}/emulator-check-test.XXXXXX")
exec 9<"$tmp"
flock -n 9
listener=
cleanup() {
    if [ -n "$listener" ] && [[ "$(readlink "/proc/$listener/exe" 2>/dev/null)" == */python* ]]; then kill "$listener" 2>/dev/null; fi
    wait # the runs end by themselves once their fake emulator exits
    rm -rf -- "${tmp:?}"
}
trap cleanup EXIT
fails=0
check() { if "${@:2}"; then echo "ok   $1"; else echo "FAIL $1"; fails=$((fails + 1)); fi; }

mkdir -p "$tmp/sdk/platform-tools" "$tmp/sdk/emulator" "$tmp/sdk/system-images/android-37.0/google_apis_playstore/x86_64" "$tmp/home"
# the fake adb says "booted" for any serial, as a real one does when another run's emulator already holds that port
cat >"$tmp/sdk/platform-tools/adb" <<'EOF'
#!/bin/bash
echo "$*" >>"$ADB_LOG"
case $* in *sys.boot_completed*) echo 1 ;; *" install "*) exit 1 ;; esac
EOF
# the fake emulator binds nothing and ends by itself
printf '#!/bin/bash\nexec sleep 8\n' >"$tmp/sdk/emulator/emulator"
chmod +x "$tmp/sdk/platform-tools/adb" "$tmp/sdk/emulator/emulator"
: >"$tmp/app.apk"

run() { # run NAME: one whole check against the fake SDK
    HOME=$tmp/home ANDROID_HOME=$tmp/sdk ADB_LOG=$tmp/$1.adb TMPDIR=$tmp bash "$script" "$tmp/app.apk" "$tmp/$1-shots" >"$tmp/$1.out" 2>&1
}
ports() { sed -n 's/.*(console port \([0-9]*\), adb server port \([0-9]*\)).*/\1 \2/p' "$tmp/$1.out"; }

# ---- a port something listens on is busy (an ephemeral port, not an emulator's)
python3 -c 'import socket, time; s = socket.socket(); s.bind(("127.0.0.1", 0)); s.listen(); print(s.getsockname()[1], flush=True); time.sleep(60)' >"$tmp/port" &
listener=$!
for _ in $(seq 1 50); do [ -s "$tmp/port" ] && break; sleep 0.1; done
p=$(cat "$tmp/port")
eval "$(grep '^port_free()' "$script")"
busy() { ! port_free "$1"; }
check "port_free says a listening port is busy" busy "$p"
check "port_free says the port below a listening one is busy (the emulator takes two)" busy $((p - 1))

# ---- the emulator on a port counts as this run's only when this run's own emulator process listens there
eval "$(grep '^own_emulator()' "$script")"
owns() { emu_pid=$1 port=$2; declare -F own_emulator >/dev/null && own_emulator; }
not_owns() { declare -F own_emulator >/dev/null && ! owns "$@"; }
check "own_emulator accepts the port its process listens on" owns "$listener" "$p"
check "own_emulator refuses a port another process listens on" not_owns $$ "$p"

# ---- a setup command sent while the emulator's adbd restarts is sent again
eval "$(grep '^dev()' "$script")"
offline_twice() { (n=0; a() { n=$((n + 1)); [ "$n" -gt 2 ]; }; sleep() { :; }; dev pm disable-user x); }
never_back() { (a() { false; }; sleep() { :; }; ! dev pm disable-user x); }
check "a device setup command that meets 'offline' twice still goes through" offline_twice
check "a device setup command that never goes through is reported" never_back

# ---- what a failure saves holds no secret value
eval "$(sed -n '/^mask() {/,/^}/p' "$script")"
secret='GET /cb?code=S1&state=S2 id_token=S3 next=%2F%3Fcode%3DS4 {"access_token":"S5"} Set-Cookie: a=S6; b=S7
Authorization: Bearer S8
jwt eyJhbGciOiJ9.S9.S10 token: S11'
leaks() { printf '%s\n' "$secret" | mask | grep -cE 'S[0-9]'; }
check "a failure's saved text holds no token, code, state or cookie value" [ "$(leaks)" = 0 ]
kept='I SalaApp : page finished https://example.com/chat (Error code: 500)'
check "an ordinary log line is kept as it is" [ "$(echo "$kept" | mask)" = "$kept" ]
kept='I SalaApp : created (fresh), session cookie: no'
check "whether the app had a session cookie (yes or no) is kept" [ "$(echo "$kept" | mask)" = "$kept" ]
eval "$(sed -n '/^evidence() {/,/^}/p' "$script")"
echo 'GET /cb?code=S1' >"$tmp/tap-requests.txt"
(work=$tmp shots=$tmp fails=9; own_emulator() { false; }; evidence forced)
check "a failure keeps the check server's request log, masked" grep -qx 'GET /cb?code=\*\*\*' "$tmp/fail-9-tap-requests.txt"

# ---- two runs side by side, before either emulator binds anything
run first &
first=$!
for _ in $(seq 1 100); do [ -n "$(ports first)" ] && break; sleep 0.1; done
run second &
second=$!
wait "$first" "$second"
read -r c1 a1 < <(ports first)
read -r c2 a2 < <(ports second)
echo "     first run: console $c1, adb $a1; second run: console $c2, adb $a2"
differ() { [ -n "$1" ] && [ -n "$2" ] && [ "$1" != "$2" ]; }
check "two runs take different console ports" differ "$c1" "$c2"
check "two runs take different adb server ports" differ "$a1" "$a2"
# an emulator takes its console port and the one above; an adb server scans 5555-5585 and would connect to it with its own key
unscanned() { [ -n "$1" ] && [ "$1" -gt 5585 ] && [ "$1" -le 5682 ]; }
check "the first run's emulator is out of other adb servers' scan" unscanned "$c1"
check "the second run's emulator is out of other adb servers' scan" unscanned "$c2"

# ---- a run whose own emulator never holds its port: "booted" there is another emulator's, and it is not this run's to kill
not_in() { ! grep -q -- "$1" "$2"; }
check "a booted emulator that is not this run's is not taken as its own" not_in "PASS emulator booted" "$tmp/first.out"
check "cleanup sends no 'emu kill' to an emulator this run does not own" not_in "emu kill" "$tmp/first.adb"

[ "$fails" -eq 0 ] && echo "RESULT PASS" || { echo "RESULT FAIL ($fails)"; exit 1; }
