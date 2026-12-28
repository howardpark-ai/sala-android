#!/bin/bash
# emulator-check.sh [APK] [SHOTS_DIR]   Boots an Android emulator, installs the app's check APK, opens the sala screen on its local test page (two
# file inputs, as in sala's paperclip menu), taps each input and records which Android screen opens:
#   "photos and videos" (accept="image/*,video/*" multiple)  must open the Photo Picker (the media provider's PhotoPickerActivity);
#   "files and camera"  (no accept, multiple)                must open the documents chooser (system chooser listing the camera, then DocumentsUI).
# A second check (BAR=off skips it) loads a throwaway sala-web test page and checks the top bar at 360 and 320 dp (see docs/emulator-check.md, "Bar check").
# A third check (BOARD=off skips it) taps two plain links of the test page: the board (https://stackshot.example.test/) must stay in the app (no browser in
# front, no browser task), the control (https://example.org/) must leave it for a browser. The board tap is the board item's regression test.
# A fourth check (RETRY=off skips it) launches with a first page that cannot load and taps the failed-start screen's retry button (see docs/emulator-check.md, "Failed start check").
# A fifth check (TAP=off skips it, scripts/tap-check.sh) taps a notification with the app open, in the background, stopped by the system and closed: the item
# must show with no chat screen in between, and Back must land on the chat (see docs/emulator-check.md, "Tap check").
# A sixth check (FRAME=off skips it, run after the second) opens the board's answer frame from a throwaway stub server of a stackshot checkout (STACKSHOT_DIR),
# presses its two sample items and reads the recorded answers back (see docs/emulator-check.md, "Answer frame check").
# Prints PASS/FAIL lines; exit 0 only when every check passed. Screenshots, uiautomator dumps and the emulator log go to SHOTS_DIR.
# Every FAIL line also saves, as SHOTS_DIR/fail-N-*: the line, the screen, the emulator's logcat and the check servers' logs, with secret values masked.
#
# APK: default out/sala-android-check.apk, the debug build from scripts/build-check-apk.sh (the release APK has no test page, so the check says so and fails).
# Runs on a Linux build machine (the Android SDK, /dev/kvm and its system images are there); from a checkout of this repository:
#   bash scripts/build-check-apk.sh
#   bash scripts/emulator-check.sh
# Never touches a physical phone: the emulator gets its own port and its own adb server, and every adb call names its serial. Everything the run makes
# (AVD, emulator state, adb server, the emulator process itself) is removed on every exit.
# Runs side by side on one box each lock their console and adb server ports in ~/.cache/sala-android-emu-ports for as long as they live
# (test: scripts/emulator-check-test.sh).
set -uo pipefail
here=$(cd "$(dirname "$(readlink -f "$0")")/.." && pwd)
apk=${1:-$here/out/sala-android-check.apk}
shots=${2:-$here/out/shots}
export ANDROID_HOME=${ANDROID_HOME:-$HOME/Android/Sdk}
export ANDROID_SDK_ROOT=$ANDROID_HOME
image=system-images/android-37.0/google_apis_playstore/x86_64/
adb=$ANDROID_HOME/platform-tools/adb
emu=$ANDROID_HOME/emulator/emulator
pkg=hp.ops.calltest # the applicationId; "$pkg/.sala.SalaActivity" below is the manifest's activity-alias, the launcher's component name
domain=example.test # the debug build's example server (app/build.gradle.kts)
str() { sed -n "s/.*<string name=\"$1\">\(.*\)<\/string>.*/\1/p" "$here/app/src/main/res/values/strings.xml"; } # the app's word for a resource name
fails=0
started=$(date +%s)

# a copy sent to the test machine leaves out ignored files (out/, *.apk), so a run with no APK argument builds the check APK first
if [ ! -f "$apk" ] && [ -z "${1:-}" ]; then bash "$here/scripts/build-check-apk.sh" >"${TMPDIR:-/tmp}/check-apk-build.log" 2>&1 || tail -20 "${TMPDIR:-/tmp}/check-apk-build.log"; fi
[ -f "$apk" ] || { echo "FAIL no APK at $apk (build it: scripts/build-check-apk.sh)"; exit 1; }
[ -x "$emu" ] && [ -x "$adb" ] && [ -d "$ANDROID_HOME/$image" ] || { echo "FAIL the emulator, adb or the system image $image is missing in $ANDROID_HOME"; exit 1; }
[ -r /dev/kvm ] && [ -w /dev/kvm ] || { echo "FAIL /dev/kvm is not usable: the emulator would be far too slow"; exit 1; }
mkdir -p "$shots"

work=$(mktemp -d "${TMPDIR:-/tmp}/sala-android-emu.XXXXXX")
exec 8<"$work"
flock -n 8
emu_pid=
web_pid=
retry_pid=
tap_pid=
frame_pid=
frame_port=8765
adb_port=
serial=
a() { "$adb" -s "$serial" "$@"; }

cleanup() {
    trap - EXIT
    if own_emulator; then "$adb" -s "$serial" emu kill >/dev/null 2>&1 || true; fi
    if [ -n "$emu_pid" ]; then
        for _ in $(seq 1 20); do kill -0 "$emu_pid" 2>/dev/null || break; sleep 1; done
        # only a process whose executable is the SDK's own emulator is signalled, by PID
        if kill -0 "$emu_pid" 2>/dev/null && [[ "$(readlink "/proc/$emu_pid/exe" 2>/dev/null)" == "$ANDROID_HOME"/emulator/* ]]; then
            kill "$emu_pid" 2>/dev/null; sleep 3; kill -9 "$emu_pid" 2>/dev/null
        fi
    fi
    if [ -n "$adb_port" ]; then "$adb" -P "$adb_port" kill-server >/dev/null 2>&1 || true; fi
    if [ -n "$web_pid" ] && [[ "$(readlink "/proc/$web_pid/exe" 2>/dev/null)" == */python* ]] && grep -qa sala-test-server "/proc/$web_pid/cmdline" 2>/dev/null; then kill "$web_pid" 2>/dev/null; fi
    if [ -n "$retry_pid" ] && [[ "$(readlink "/proc/$retry_pid/exe" 2>/dev/null)" == */python* ]] && grep -qa retry-test-server "/proc/$retry_pid/cmdline" 2>/dev/null; then kill "$retry_pid" 2>/dev/null; fi
    if [ -n "$tap_pid" ] && [[ "$(readlink "/proc/$tap_pid/exe" 2>/dev/null)" == */python* ]] && grep -qa tap-test-server "/proc/$tap_pid/cmdline" 2>/dev/null; then kill "$tap_pid" 2>/dev/null; fi
    frame_stop
    rm -rf -- "${work:?}"
}
# the answer frame's stub: SIGTERM to its uv, which passes it on to the python; waits until the port is closed
frame_stop() {
    if [ -n "$frame_pid" ] && [[ "$(readlink "/proc/$frame_pid/exe" 2>/dev/null)" == */uv ]] && grep -qa answer_frame_stub "/proc/$frame_pid/cmdline" 2>/dev/null; then
        kill "$frame_pid" 2>/dev/null
        for _ in $(seq 1 20); do port_free "$frame_port" && break; sleep 0.5; done
    fi
    frame_pid=
}
trap cleanup EXIT
trap 'exit 130' INT TERM HUP

pass() { echo "PASS $*"; }
fail() { echo "FAIL $*"; fails=$((fails + 1)); evidence "$*"; }
# token, code, state, nonce, cookie and session values out of anything saved for a failure; it masks more than needed rather than less
mask() {
    sed -E \
        -e '/session cookie: (yes|no)$/!s/((set-)?cookie2?|authorization)("?[[:space:]]*[:=]).*/\1\3 ***/Ig' \
        -e 's/eyJ[A-Za-z0-9_-]+\.[A-Za-z0-9._-]+/***/g' \
        -e 's/((token|code|state|nonce|cookie|session|session_?id|code_verifier|code_challenge|secret)(=|%3D))[^&;[:space:]"'"'"',}]+/\1***/Ig' \
        -e 's/((token|code|state|nonce|cookie|session|session_?id|secret)"[[:space:]]*:[[:space:]]*)("[^"]*"|[0-9A-Za-z._-]+)/\1"***"/Ig' \
        -e 's/(token[[:space:]]*:[[:space:]]*)[^[:space:],}]+/\1***/Ig'
}
evidence() { # evidence MESSAGE: what there was at a failure, before the next step changes it (the request logs go with $work, the logcat with the emulator)
    local p=$shots/fail-$fails f
    echo "$1" | mask >"$p-what.txt"
    for f in "$work"/{tap,retry}-requests.txt "$work"/{web,tap-server,retry-server,frame-stub}.log; do
        if [ -f "$f" ]; then mask <"$f" >"$p-${f##*/}"; fi
    done
    own_emulator || return 0 # no emulator of this run to ask
    timeout 20 "$adb" -s "$serial" exec-out screencap -p </dev/null >"$p-screen.png" 2>/dev/null
    timeout 60 "$adb" -s "$serial" logcat -d -v threadtime </dev/null 2>&1 | mask >"$p-logcat.txt"
    return 0
}
# grep -c, not -q: -q stops reading early, and with pipefail the broken pipe would turn a match into "no match"
port_free() { [ "$(ss -ltnH 2>/dev/null | awk '{print $4}' | grep -cE ":($1|$(($1 + 1)))\$")" = 0 ]; } # $4 is the local address
own_emulator() { [ -n "$emu_pid" ] && [ "$(ss -ltnpH 2>/dev/null | awk '{print $4, $6}' | grep -cE ":$port .*pid=$emu_pid,")" != 0 ]; } # this run's emulator listens on its console port

# ---- the emulator: an AVD made by hand in a temporary folder, its own console port, its own adb server
export ANDROID_USER_HOME=$work/user ANDROID_AVD_HOME=$work/avd ANDROID_EMULATOR_HOME=$work/user
mkdir -p "$ANDROID_USER_HOME" "$ANDROID_AVD_HOME/check.avd"
cat > "$ANDROID_AVD_HOME/check.ini" <<EOF
avd.ini.encoding=UTF-8
path=$ANDROID_AVD_HOME/check.avd
path.rel=avd/check.avd
target=android-37.0
EOF
cat > "$ANDROID_AVD_HOME/check.avd/config.ini" <<EOF
AvdId=check
PlayStore.enabled=true
abi.type=x86_64
avd.ini.displayname=check
avd.ini.encoding=UTF-8
disk.dataPartition.size=4G
fastboot.forceColdBoot=yes
hw.accelerometer=yes
hw.audioInput=no
hw.audioOutput=no
hw.battery=yes
hw.camera.back=emulated
hw.camera.front=none
hw.cpu.arch=x86_64
hw.cpu.ncore=4
hw.device.manufacturer=Google
hw.device.name=pixel_6
hw.gps=no
hw.gpu.enabled=yes
hw.gpu.mode=swiftshader_indirect
hw.initialOrientation=portrait
hw.keyboard=yes
hw.lcd.density=420
hw.lcd.height=2400
hw.lcd.width=1080
hw.mainKeys=no
hw.ramSize=3072
hw.sdCard=no
hw.sensors.orientation=yes
hw.trackBall=no
image.sysdir.1=$image
tag.display=Google Play
tag.id=google_apis_playstore
EOF

# each port is claimed with a lock held until this script exits (descriptor 6 the console port, 7 the adb server's), in a folder every run of this user
# shares (not TMPDIR: the test machine gives each run its own). port_free covers what takes no lock, such as an emulator started by hand, once it listens.
locks=$HOME/.cache/sala-android-emu-ports
mkdir -p "$locks" || { echo "FAIL cannot make $locks"; exit 1; }
# above 5585: every adb server on the box, another user's too, scans 5555-5585 when it starts and connects to what it finds there, and Android then asks
# "Allow USB debugging?" for that server's key over the app under test
port=5586
until exec 6>"$locks/$port" && flock -n 6 && port_free "$port"; do port=$((port + 2)); [ "$port" -le 5682 ] || { echo "FAIL no free emulator port in 5586-5682"; exit 1; }; done
p=$((port + 100))
until exec 7>"$locks/$p" && flock -n 7 && port_free "$p"; do p=$((p + 1)); [ "$p" -lt 5800 ] || { echo "FAIL no free adb server port below 5800"; exit 1; }; done
adb_port=$p # set only once claimed: cleanup stops the adb server on this port
export ANDROID_ADB_SERVER_PORT=$adb_port
serial=emulator-$port
"$adb" start-server >/dev/null 2>&1 6>&- 7>&-
echo "emulator $serial (console port $port, adb server port $adb_port)"

"$emu" -avd check -port "$port" -no-window -no-audio -no-boot-anim -no-snapshot -no-metrics -gpu swiftshader_indirect -memory 3072 >"$shots/emulator.log" 2>&1 6>&- 7>&- &
emu_pid=$!

booted=
for _ in $(seq 1 120); do
    kill -0 "$emu_pid" 2>/dev/null || break
    # own_emulator first: another emulator on this port would answer "booted" too
    if own_emulator && [ "$(a shell getprop sys.boot_completed 2>/dev/null | tr -d '\r')" = 1 ]; then booted=1; break; fi
    sleep 3
done
if [ -z "$booted" ]; then fail "the emulator did not finish booting in 6 minutes (log: $shots/emulator.log)"; exit 1; fi
sleep 5
pass "emulator booted ($(a shell getprop ro.build.version.release | tr -d '\r'), API $(a shell getprop ro.build.version.sdk | tr -d '\r'), $(( $(date +%s) - started )) s)"
# Android restarts adbd once around the end of a first boot, after boot_completed: a command sent in those seconds fails with "device offline"
dev() { local _; for _ in $(seq 1 30); do a shell "$@" >/dev/null 2>&1 && return 0; sleep 1; done; return 1; }
dev settings put global window_animation_scale 0
dev settings put global transition_animation_scale 0
dev settings put global animator_duration_scale 0
dev settings put secure user_setup_complete 1
dev settings put global device_provisioned 1
dev settings put global hide_error_dialogs 1 # on a loaded host the launcher stops answering and its dialog covers the app under test
dev input keyevent 82
# the Play Store updates Google Play services in mid-run; the system then restarts the app with no extras, signed out, on the real server
dev pm disable-user --user 0 com.android.vending || fail "could not disable the emulator's Play Store"
a logcat -G 8M >/dev/null 2>&1 # a failure's logcat must still hold the app's own lines

# ---- helpers on the screen
focus() { a shell dumpsys window 2>/dev/null | tr -d '\r' | grep -m1 mCurrentFocus | sed 's/.*{[^ ]* [^ ]* //; s/}.*//'; }
dump() { # dump NAME: the screen's uiautomator tree to SHOTS/NAME.xml
    for _ in 1 2 3; do
        # "uiautomator dump" can fail and still exit 0: without the removal the last screen's file would be read again
        a shell rm -f /sdcard/ui.xml >/dev/null 2>&1
        a shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1 && a exec-out cat /sdcard/ui.xml | tr -d '\r' >"$shots/$1.xml" && grep -q '<hierarchy' "$shots/$1.xml" && return 0
        sleep 1
    done
    : >"$shots/$1.xml"
    return 1
}
shot() { a exec-out screencap -p >"$shots/$1.png"; }
nodes() { grep -o '<node [^>]*>' "$1"; }
center() { # center REGEX FILE [N]: the centre "x y" of the Nth (default 1st) node whose attributes match REGEX
    nodes "$2" | grep -E "$1" | sed -n "${3:-1}p" | sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/p' |
        awk '{printf "%d %d", ($1+$3)/2, ($2+$4)/2}'
}
wait_focus() { # wait_focus REGEX SECONDS: the focused window matches REGEX
    local f
    for _ in $(seq 1 "$2"); do f=$(focus); [[ "$f" =~ $1 ]] && return 0; sleep 1; done
    return 1
}

# ---- install and open the test page
if a install -r "$apk" >"$work/install.txt" 2>&1; then pass "installed $(basename "$apk")"; else fail "install: $(tail -1 "$work/install.txt")"; exit 1; fi
a shell am start -W -n "$pkg/.sala.SalaActivity" --ez hp.ops.calltest.sala.TEST_PAGE true >/dev/null 2>&1
for _ in $(seq 1 60); do dump page; grep -q "TESTPAGE" "$shots/page.xml" && break; sleep 2; done
shot page
if grep -q "TESTPAGE" "$shots/page.xml"; then pass "the sala screen shows the local test page (two file inputs)"
else fail "no test page on the sala screen: is this a release APK (it has none), or did the page not load? focus: $(focus)"; exit 1; fi

# the two inputs are found by their ids in the page: the screen can hold the app's own buttons too ("sign in" and the update button, above the WebView)
for id in photos files; do
    [ -n "$(center "resource-id=\"$id\"" "$shots/page.xml")" ] || { fail "no '$id' file input in the test page's tree"; exit 1; }
done

tap_input() { # tap_input ID: tap the file input with that id
    read -r x y < <(center "resource-id=\"$1\"" "$shots/page.xml")
    a shell input tap "$x" "$y"
}
back_to_page() {
    a shell input keyevent KEYCODE_BACK >/dev/null
    wait_focus "$pkg/" 10 || a shell am start -n "$pkg/.sala.SalaActivity" >/dev/null 2>&1
    sleep 1
}

# ---- 1: photos and videos
tap_input photos
if wait_focus "providers.media.module|photopicker" 25; then
    sleep 3 # the grid fills in
    f=$(focus); dump photo-picker; shot photo-picker
    pass "photos and videos opened the Photo Picker: $f"
    grep -oE 'package="[^"]*"' "$shots/photo-picker.xml" | sort -u | tr '\n' ' ' | sed 's/^/     dump packages: /; s/$/\n/'
else
    f=$(focus); dump photo-picker; shot photo-picker
    fail "photos and videos did not open the Photo Picker; focus: $f"
fi
back_to_page

# ---- 2: files and camera
tap_input files
if wait_focus "intentresolver|chooser|ChooserActivity|documentsui" 25; then
    sleep 2
    f=$(focus); dump file-chooser; shot file-chooser
    if echo "$f" | grep -qE "providers.media.module|photopicker"; then fail "files and camera opened the Photo Picker: $f"
    else
        pass "files and camera opened the documents chooser: $f"
        grep -oE 'package="[^"]*"' "$shots/file-chooser.xml" | sort -u | tr '\n' ' ' | sed 's/^/     dump packages: /; s/$/\n/'
    fi
    # the system chooser lists the documents UI and the camera app; open the documents UI entry to see the old chooser itself
    if echo "$f" | grep -q documentsui; then
        pass "the documents UI is the chooser's screen"
    else
        if grep -qiE 'text="[^"]*camera' "$shots/file-chooser.xml"; then pass "the chooser offers a camera app"; else fail "the chooser does not list a camera app"; fi
        read -r x y < <(center 'text="[^"]*(Files|Documents|Browse)[^"]*"' "$shots/file-chooser.xml")
        if [ -n "${x:-}" ]; then
            a shell input tap "$x" "$y"
            if wait_focus "documentsui" 40; then sleep 2; dump documents-ui; shot documents-ui; pass "the chooser's documents entry opened the documents UI: $(focus)"
            else fail "the chooser's documents entry did not open the documents UI; focus: $(focus)"; fi
        else fail "no documents entry in the chooser (see $shots/file-chooser.xml)"; fi
    fi
else
    f=$(focus); dump file-chooser; shot file-chooser
    fail "files and camera opened no chooser; focus: $f"
fi
back_to_page

# ---- the test page after the system recreates the screen (a font size change does it; a fresh boot's own configuration changes do too, at any moment)
recreations() { a logcat -d -s SalaApp:V 2>/dev/null | grep -c 'created (restored)'; }
before=$(recreations)
a shell settings put system font_scale 1.05 >/dev/null
sleep 5
# the page's own tree can take a while to show in a dump
for _ in $(seq 1 20); do dump recreated; grep -q "TESTPAGE" "$shots/recreated.xml" && break; sleep 2; done
shot recreated
if [ "$(recreations)" -le "$before" ]; then fail "the font size change did not recreate the screen, so the recreated page was not checked"
elif grep -q "TESTPAGE" "$shots/recreated.xml" && ! grep -q 'text="sign in"' "$shots/recreated.xml"; then pass "a recreated screen shows the local test page again, with no sign-in"
else fail "a recreated screen lost the local test page or started a sign-in (see $shots/recreated.xml)"; fi
a shell settings put system font_scale 1.0 >/dev/null
sleep 3

# ---- the sala web UI's top bar inside the app's WebView (the bar check)
# The sala page needs a sign-in, so the debug build loads a page of a throwaway sala-web test server of this host instead (http://10.0.2.2:PORT/, fake data as in
# the CI browser tests, scripts/sala-test-server.py) and gives it the app's own window.salaApp bridge (TestPage.url), so the page runs in its app mode.
# BAR=off skips it. SALA_REPO: where the salamander repo is cloned from (default: its public GitHub repo, main).
bar_check() {
    local repo=${SALA_REPO:-https://github.com/howardpark-ai/salamander} src=$work/salamander srv_pid='' port_web i
    if ! git clone -q --depth 1 "$repo" "$src" 2>"$work/clone.txt"; then fail "bar check: could not clone the salamander repo: $(tail -1 "$work/clone.txt")"; return; fi
    pass "bar check: salamander at $(git -C "$src" log --format=%h -1) cloned"
    if ! (cd "$src/web" && UV_PROJECT_ENVIRONMENT="$work/venv" uv sync -q --frozen --group dev >"$work/uv.txt" 2>&1); then fail "bar check: uv sync failed: $(tail -2 "$work/uv.txt")"; return; fi
    (cd "$src/web" && exec "$work/venv/bin/python" "$here/scripts/sala-test-server.py" "$work/web-port") >"$work/web.log" 2>&1 &
    srv_pid=$!
    for i in $(seq 1 60); do [ -s "$work/web-port" ] && break; kill -0 "$srv_pid" 2>/dev/null || break; sleep 1; done
    if [ ! -s "$work/web-port" ]; then fail "bar check: the test server did not start: $(tail -3 "$work/web.log")"; return; fi
    port_web=$(cat "$work/web-port")
    pass "bar check: test server listening on 127.0.0.1:$port_web (pid $srv_pid, a throwaway sala-web with fake data)"
    # the server is stopped by its PID, only when /proc says it is the python of this clone
    web_pid=$srv_pid
    local spec width dp n m
    local specs=("1080 480 10 8" "1080 480 99 99" "960 480 10 8" "960 480 99 99")
    [ -z "${BAR_SPEC:-}" ] || specs=("$BAR_SPEC")
    for spec in "${specs[@]}"; do
        read -r width dpi n m <<<"$spec"
        dp=$((width * 160 / dpi))
        a shell wm size "${width}x2400" >/dev/null; a shell wm density "$dpi" >/dev/null
        a shell am force-stop "$pkg" >/dev/null
        a shell am start -W -n "$pkg/.sala.SalaActivity" --es hp.ops.calltest.sala.TEST_URL "http://10.0.2.2:$port_web/chat?counts=$n-$m" >/dev/null 2>&1
        local name=bar-$dp-$n-$m
        for i in $(seq 1 "${BAR_TRIES:-8}"); do dump "$name"; grep -q 'content-desc="[^"]*"' "$shots/$name.xml" && grep -q "· $n" "$shots/$name.xml" && break; sleep 2; done
        sleep 2; dump "$name"; shot "$name"
        bar_facts "$name" "$dp" "$n" "$m" "$width"
    done
    a shell wm size reset >/dev/null; a shell wm density reset >/dev/null
}
bar_box() { # bar_box RESOURCE_ID FILE: "left top right bottom" of the node with that resource id (the page's element id), or nothing
    nodes "$2" | grep "resource-id=\"$1\"" | head -1 | sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/p'
}
bar_facts() { # bar_facts NAME DP N M WIDTH_PX: the bar's boxes from the WebView's accessibility tree (page pixels = device pixels here)
    # Since sala's "cleared top strip" (salamander v3-rail.css) the phone's bar holds the drawer button, the session label and the call button on one row; the Your move
    # and On it tabs, Reload and Shell are not drawn (their counts are rows of the drawer), and the page's own tab bar (Chat, Overview) sits at the bottom.
    local f=$shots/$1.xml dp=$2 n=$3 m=$4 w=$5 id box
    local -A L T R B
    for id in v3-rail-open call-btn v3-tab-chat v3-tab-overview; do
        box=$(bar_box "$id" "$f")
        if [ -z "$box" ]; then fail "bar $dp dp, counts $n/$m: no '$id' in the WebView's tree (see $f)"; return; fi
        read -r L[$id] T[$id] R[$id] B[$id] <<<"$box"
    done
    local scale=$((w / dp)) c1 c2 d
    local rail_l=${L[v3-rail-open]} rail_r=${R[v3-rail-open]} rail_t=${T[v3-rail-open]} rail_b=${B[v3-rail-open]}
    local call_l=${L[call-btn]} call_r=${R[call-btn]} call_t=${T[call-btn]} call_b=${B[call-btn]}
    local chat_l=${L[v3-tab-chat]} chat_r=${R[v3-tab-chat]} over_l=${L[v3-tab-overview]} over_r=${R[v3-tab-overview]}
    c1=$(( (rail_t + rail_b) / 2 )); c2=$(( (call_t + call_b) / 2 )); d=$(( c1 > c2 ? c1 - c2 : c2 - c1 ))
    if [ "$d" -le $((3 * scale)) ]; then pass "bar $dp dp: one row (the drawer button's and the call button's centres are $d px apart, $scale px per dp)"; else fail "bar $dp dp: not one row (centres $c1 and $c2 px)"; fi
    if [ "$rail_l" -ge 0 ] && [ "$rail_r" -lt "$call_l" ]; then pass "bar $dp dp: the drawer button ends $((call_l - rail_r)) px before the call button"; else fail "bar $dp dp: the drawer button and the call button overlap"; fi
    local edge=$((w - call_r))
    if [ "$edge" -ge 0 ]; then pass "bar $dp dp: the call button ends $edge px ($((edge / scale)) dp) from the right edge"; else fail "bar $dp dp: the call button runs past the right edge ($edge px)"; fi
    if ! nodes "$f" | grep -qE 'resource-id="(chat-strip-tab-move|chat-strip-tab-onit|menu-reload|shell-btn)"'; then pass "bar $dp dp: the Your move / On it tabs, Reload and Shell are not drawn (the cleared top strip)"
    else fail "bar $dp dp: a tab, Reload or Shell is drawn in the bar (the cleared top strip changed again?)"; fi
    if [ "$chat_r" -le "$over_l" ] && [ "$over_r" -le "$w" ] && [ "$chat_l" -ge 0 ]; then pass "bar $dp dp: the page's tab bar (Chat, Overview) lies inside the screen, no overlap"
    else fail "bar $dp dp: the tab bar's Chat and Overview run over each other or off the screen"; fi
}
[ "${BAR:-on}" = off ] || bar_check

# ---- the answer frame (FRAME=off skips): one board item's question and buttons as a page of its own, inside the app's WebView
# The server is stackshot's tests/answer_frame_stub.py from the checkout in STACKSHOT_DIR (the workflow pins its commit): a throwaway board with two sample items
# that signs its own made-up person in by a redirect, so the app is given no session. The debug build loads the frame through TestPage.url.
frame_record() { # frame_record N: the answers recorded on item N as "choice/who" words, "none" when there is none; who is "own" for the stub's person
    curl -fsS -m 10 -H "Host: 10.0.2.2:$frame_port" "http://127.0.0.1:$frame_port/stub/record/$1" |
        python3 -I -c 'import json, sys; d = json.load(sys.stdin); print(" ".join(a["choice"] + "/" + ("own" if a["by"] == d["person"]["id"] else "other") for a in d["answers"]) or "none")'
}
frame_recorded() { # frame_recorded N WANT: item N's record becomes WANT within 30 s
    for _ in $(seq 1 30); do [ "$(frame_record "$1")" = "$2" ] && return 0; sleep 1; done
    return 1
}
frame_shows() { # frame_shows NAME TEXT...: the screen's tree comes to hold every TEXT; SHOTS/NAME.xml,png
    local name=$1 text missing
    shift
    for _ in $(seq 1 15); do
        dump "$name"
        missing=
        for text in "$@"; do grep -qF "$text" "$shots/$name.xml" || missing=$text; done
        [ -z "$missing" ] && break
        sleep 2
    done
    shot "$name"
    [ -z "$missing" ]
}
frame_tap() { # frame_tap NAME REGEX: tap the first node matching REGEX that is on the screen, scrolling down to it when needed
    local x y
    for _ in 1 2 3 4; do
        dump "$1"
        read -r x y < <(nodes "$shots/$1.xml" | grep -E "$2" | sed -n 's/.*bounds="\[\([0-9]*\),\([0-9]*\)\]\[\([0-9]*\),\([0-9]*\)\]".*/\1 \2 \3 \4/p' |
            awk '$3 > $1 && $4 > $2 && $4 <= 2300 {printf "%d %d\n", ($1 + $3) / 2, ($2 + $4) / 2; exit}')
        if [ -n "${x:-}" ]; then a shell input tap "$x" "$y"; return 0; fi
        a shell input swipe 540 1700 540 1100 300 >/dev/null
        sleep 2
    done
    return 1
}
frame_open() { # frame_open N: a fresh start of the app on item N's frame, which must show its three options with nothing recorded yet
    a shell am force-stop "$pkg" >/dev/null
    a shell am start -W -n "$pkg/.sala.SalaActivity" --es hp.ops.calltest.sala.TEST_URL "'http://10.0.2.2:$frame_port/items/$1/answer-frame?lang=en'" >/dev/null 2>&1
    if frame_shows "frame-$1" "Wait for the next release" "Ship it now" "Drop the feature" && [ "$(frame_record "$1")" = none ]; then
        pass "answer frame: item $1 renders in the app with its three options, nothing recorded yet"
    else fail "answer frame: item $1 did not render its options, or already holds an answer (see $shots/frame-$1.xml)"; return 1; fi
    sleep 2 # the frame's buttons stay off for half a second after they are drawn
}
frame_answered() { # frame_answered N CHOICE: the record holds CHOICE by the stub's person, once, and the frame shows the recorded answer
    if frame_recorded "$1" "$2/own"; then pass "answer frame: item $1 recorded $2 under the signed-in person"
    else fail "answer frame: item $1 should have recorded $2 under the signed-in person; record: $(frame_record "$1")"; return; fi
    if frame_shows "frame-$1-answered" "Answered by"; then pass "answer frame: item $1 shows the recorded answer"
    else fail "answer frame: item $1 does not show the recorded answer (see $shots/frame-$1-answered.xml)"; fi
}
frame_items() {
    # item 1: one press answers
    if frame_open 1; then
        if frame_tap frame-1-press '(text|content-desc)="[^"]*Ship it now'; then frame_answered 1 Ship
        else fail "answer frame: item 1 has no Ship button on the screen"; fi
    fi
    # item 2 sends a draft, folded under "Message to paste": open and read it, then a pick records nothing and turns Confirm on, and Confirm answers.
    # The pick taps the card's visible description: its radio button is a few pixels on the card's corner, and a tap there misses.
    frame_open 2 || return
    if ! { frame_tap frame-2-open 'text="Message to paste"' && frame_shows frame-2-draft "the text this answer sends"; }; then
        fail "answer frame: item 2's draft does not open (see $shots/frame-2-draft.xml)"; return
    fi
    if ! frame_tap frame-2-pick 'text="Drop the feature"'; then fail "answer frame: item 2 has no Drop card on the screen"; return; fi
    sleep 3
    dump frame-2-picked
    shot frame-2-picked
    if nodes "$shots/frame-2-picked.xml" | grep -E 'text="Confirm"' | grep -qF 'enabled="true"' && [ "$(frame_record 2)" = none ]; then
        pass "answer frame: item 2's pick turns Confirm on and records nothing"
    else fail "answer frame: after the pick item 2's Confirm is not on, or an answer is already recorded (see $shots/frame-2-picked.xml)"; return; fi
    if frame_tap frame-2-confirm '(text|content-desc)="Confirm"'; then frame_answered 2 Drop
    else fail "answer frame: item 2 has no Confirm button on the screen"; fi
}
frame_check() {
    local dir=${STACKSHOT_DIR:-} log=$work/frame-stub.log ready="ready http://10.0.2.2:$frame_port/items/1/answer-frame?lang=en"
    if [ -z "$dir" ]; then
        if [ -n "${CI:-}" ]; then fail "answer frame: STACKSHOT_DIR is not set"
        else echo "SKIP answer frame check: set STACKSHOT_DIR to a stackshot checkout"; fi
        return
    fi
    # the stub's port is fixed, so runs side by side take turns
    if ! { exec 5>"$locks/frame-$frame_port" && flock -w 600 5; }; then fail "answer frame: port $frame_port stayed claimed by another run"; return; fi
    (cd "$dir" && UV_PROJECT_ENVIRONMENT="$work/venv-stub" exec uv run --locked --project . --only-group tests python tests/answer_frame_stub.py --port "$frame_port" --host 10.0.2.2) >"$log" 2>&1 5>&- &
    frame_pid=$!
    for _ in $(seq 1 180); do grep -qxF "$ready" "$log" && break; kill -0 "$frame_pid" 2>/dev/null || break; sleep 1; done
    if grep -qxF "$ready" "$log"; then
        pass "answer frame: stub server ready (stackshot at $(git -C "$dir" log --format=%h -1))"
        frame_items
    else fail "answer frame: the stub server did not start: $(tail -3 "$log")"; fi
    frame_stop
    port_free "$frame_port" || fail "answer frame: the stub server still listens on port $frame_port after it was stopped"
    exec 5>&-
}
[ "${FRAME:-on}" = off ] || frame_check

# ---- the failed-start screen (RETRY=off skips): a launch whose first page cannot load shows the retry screen, and its button asks for the page again
# The debug build loads http://10.0.2.2:PORT/chat (TEST_URL) with PORT closed on this host: the load is refused, so the app must show its own failed-start title
# screen with the retry button. Then a page server (scripts/retry-test-server.py) starts on that port, the button is tapped, and the server must log the request
# and the screen must give way to the page.
retry_check() {
    local p i x y name=retry log=$work/retry-requests.txt
    p=$(python3 -c 'import socket; s = socket.socket(); s.bind(("127.0.0.1", 0)); print(s.getsockname()[1])')
    a shell am force-stop "$pkg" >/dev/null
    a shell am start -W -n "$pkg/.sala.SalaActivity" --es hp.ops.calltest.sala.TEST_URL "http://10.0.2.2:$p/chat" >/dev/null 2>&1
    for i in $(seq 1 15); do dump "$name-failed"; grep -q "text=\"$(str load_failed_retry)\"" "$shots/$name-failed.xml" && break; sleep 2; done
    shot "$name-failed"
    if grep -q "text=\"$(str load_failed_retry)\"" "$shots/$name-failed.xml" && grep -q "text=\"$(str load_failed_title)\"" "$shots/$name-failed.xml"; then
        pass "retry: a launch whose first page is refused (closed port $p) shows the failed-start screen with its retry button"
    else
        fail "retry: no failed-start screen after a refused first page (see $shots/$name-failed.xml)"; return
    fi
    if [ -s "$log" ]; then fail "retry: the page server answered before it was started"; return; fi
    : >"$log"
    python3 "$here/scripts/retry-test-server.py" "$p" "$log" >"$work/retry-server.log" 2>&1 &
    retry_pid=$!
    for i in $(seq 1 20); do (exec 3<>"/dev/tcp/127.0.0.1/$p") 2>/dev/null && break; kill -0 "$retry_pid" 2>/dev/null || break; sleep 0.5; done
    : >"$log" # the probe connection above is not a request, but the server logs only GETs: nothing to drop
    read -r x y < <(center "text=\"$(str load_failed_retry)\"" "$shots/$name-failed.xml")
    if [ -z "${x:-}" ]; then fail "retry: the retry button has no box in the dump"; return; fi
    a shell input tap "$x" "$y"
    for i in $(seq 1 20); do grep -q '^GET /chat' "$log" && break; sleep 1; done
    if grep -q '^GET /chat' "$log"; then pass "retry: the tap on the retry button made the app ask for the page again (server saw: $(head -1 "$log"))"
    else fail "retry: the app did not ask for the page again after the tap on retry (server log: $(tr '\n' ' ' <"$log"))"; fi
    for i in $(seq 1 15); do dump "$name-after"; grep -q 'RETRYOK' "$shots/$name-after.xml" && break; sleep 2; done
    shot "$name-after"
    if grep -q 'RETRYOK' "$shots/$name-after.xml" && ! grep -q "text=\"$(str load_failed_retry)\"" "$shots/$name-after.xml"; then pass "retry: the page loaded and the failed-start screen is gone"
    else fail "retry: after the retry the page is not shown, or the failed-start screen is still up (see $shots/$name-after.xml)"; fi
}
[ "${RETRY:-on}" = off ] || retry_check

# ---- the board link and a control link (BOARD=off skips): does a tap stay in the app, or does a browser come to the front?
# After each tap the foreground window is watched for 15 s. LEFT = a browser (or the system's app chooser for a VIEW) is the focused window, or a Chrome task exists, or a VIEW intent to an https
# address was started. The app's own windows and the sign-in it starts itself (Google's account screens) count as staying: the board must not be handed to a browser.
link_tap() { # link_tap NAME TEXT_REGEX: reopen the test page, tap the link, print "stay" or "left"; shots/NAME-*.xml,png
    local name=$1 re=$2 x y f i left=''
    a shell am force-stop com.android.chrome >/dev/null 2>&1
    a shell am force-stop "$pkg" >/dev/null
    a shell am start -W -n "$pkg/.sala.SalaActivity" --ez hp.ops.calltest.sala.TEST_PAGE true >/dev/null 2>&1
    for i in $(seq 1 15); do dump "$name-before"; grep -q "$re" "$shots/$name-before.xml" && break; sleep 2; done
    read -r x y < <(center "text=\"$re" "$shots/$name-before.xml")
    if [ -z "${x:-}" ]; then echo "nolink"; return; fi
    a logcat -c >/dev/null 2>&1
    a shell input tap "$x" "$y"
    for i in $(seq 1 15); do
        sleep 1
        f=$(focus)
        [[ "$f" =~ com\.android\.chrome|org\.chromium|[Bb]rowser|firefox|intentresolver|ResolverActivity ]] && { left=focus; break; }
        a shell dumpsys activity activities 2>/dev/null | grep -qE 'TaskRecord.*com\.android\.chrome|Task\{.*A=[0-9]+:com\.android\.chrome' && { left=task; break; }
        a logcat -d 2>/dev/null | grep -qE 'START u0 \{.*act=android\.intent\.action\.VIEW.*dat=https://' && { left=intent; break; }
    done
    sleep 2
    f=$(focus); echo "$f" >"$work/$name-focus"
    dump "$name-after"; shot "$name-after"
    a logcat -d 2>/dev/null | grep -E 'START u0 .*dat=https://|am_create_task|am_focused' | sed -E 's/[?#][^ ]*//' | tail -8 >"$shots/$name-intents.txt"
    echo "${left:+left}${left:-stay}" | sed 's/^leftleft$/left/; s/^left.*$/left/'
}
board_check() {
    local r f
    r=$(link_tap board 'BOARDLINK'); f=$(cat "$work/board-focus" 2>/dev/null)
    case $r in
        stay) pass "board link: the tap on https://stackshot.$domain/ stayed in the app, no browser (focus: $f)" ;;
        left) fail "board link: the tap on https://stackshot.$domain/ was handed to a browser (focus: $f; intents: $shots/board-intents.txt)" ;;
        *) fail "board link: the test page has no BOARDLINK link (is this an older check APK?)" ;;
    esac
    # what the app shows after the board tap: classes and short texts of the screen's tree (no field is filled)
    local nn tv
    nn=$(nodes "$shots/board-after.xml" | wc -l); tv=$(nodes "$shots/board-after.xml" | grep -c 'text="[^"]\+"')
    echo "     board after-tap screen: $nn nodes, $tv with text; packages: $(grep -oE 'package="[^"]*"' "$shots/board-after.xml" | sort -u | tr '\n' ' ')"
    echo "     classes: $(grep -oE 'class="[^"]*"' "$shots/board-after.xml" | sort | uniq -c | sort -rn | head -8 | awk '{printf "%s×%s ", $2, $1}' | sed 's/class=//g; s/"//g')"
    echo "     texts: $(grep -oE ' text="[^"]+"' "$shots/board-after.xml" | cut -c1-60 | head -12 | tr '\n' '|')"
    # the app-only board address (the app's own address since 0.5.9) must stay in the app as well
    r=$(link_tap boardapp 'BOARDAPPLINK'); f=$(cat "$work/boardapp-focus" 2>/dev/null)
    case $r in
        stay) pass "board-app link: the tap on https://board-app.$domain/ stayed in the app, no browser (focus: $f)" ;;
        left) fail "board-app link: the tap on https://board-app.$domain/ was handed to a browser (focus: $f; intents: $shots/boardapp-intents.txt)" ;;
        *) fail "board-app link: the test page has no BOARDAPPLINK link (is this an older check APK?)" ;;
    esac
    r=$(link_tap control 'CONTROLLINK'); f=$(cat "$work/control-focus" 2>/dev/null)
    case $r in
        left) pass "control link: the tap on https://example.org/ left the app, as it must (focus: $f)" ;;
        stay) fail "control link: the tap on https://example.org/ did not leave the app (focus: $f), so the board result proves nothing" ;;
        *) fail "control link: the test page has no CONTROLLINK link (is this an older check APK?)" ;;
    esac
}
[ "${BOARD:-on}" = off ] || board_check

# ---- a tapped notification (TAP=off skips): no chat screen between the tap and the item, and Back lands on the chat
if [ "${TAP:-on}" != off ]; then . "$here/scripts/tap-check.sh"; tap_check; fi

echo "done in $(( $(date +%s) - started )) s; screenshots and dumps in $shots"
if [ "$fails" -eq 0 ]; then echo "RESULT PASS"; else echo "RESULT FAIL ($fails)"; exit 1; fi
