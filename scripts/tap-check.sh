# shellcheck disable=SC2154 # sourced by emulator-check.sh, which sets the names listed below
# tap-check.sh   Sourced by emulator-check.sh (TAP=off skips it): a tapped "your move" notification, from the tap until the item is on the screen, and where
# Back goes. The tap is the intent the notification sends (SalaNotifications: NEW_TASK and the OPEN extra). The pages are scripts/tap-test-server.py on this
# host (http://10.0.2.2:PORT, the debug build's TEST_URL seam): the chat answers after 1 s, an item after 3 s. The screen is read from screenshots taken on
# the emulator one after another; a time is from the tap to the start of the screenshot that showed it. Samples are saved as SHOTS/tap-*.txt.
# TAP_BASE_APK=old.apk also times the old and the new APK in turn, TAP_REPEATS (default 5) times each state: SHOTS/tap-times.txt.
# Uses emulator-check.sh's a, focus, dump, shot, pass, fail, $work, $here, $shots, $pkg, $apk.

tap_pixel=$((4 + 1800 * 1080 + 100)) # the raw screenshot's word for x=100 y=1800 (4 header words), inside the WebView, away from any text
tap_log=$work/tap-requests.txt
tap_base=
tap_states=${TAP_STATES:-open background stopped closed} # TAP_STATES="open background" times only those, when a run is short of time

tap_label() {
    case $1 in open) echo "open" ;; background) echo "in the background" ;; stopped) echo "stopped by the system, in recents" ;; closed) echo "closed" ;; esac
}

tap_named() { # "<ms> <rrggbbaa>" lines to "<ms> <what is on the screen>"
    python3 -I -c '
import sys
colours = {"chat": (0, 192, 0), "item1": (0, 0, 255), "item2": (255, 0, 255), "item3": (0, 255, 255), "panel": (255, 255, 0), "dark": (30, 30, 30)}
for line in sys.stdin:
    part = line.split()
    if len(part) != 2 or len(part[1]) < 6:
        continue
    rgb = [int(part[1][i:i + 2], 16) for i in (0, 2, 4)]
    print(part[0], next((n for n, c in colours.items() if max(abs(x - y) for x, y in zip(rgb, c)) <= 12), "other-" + part[1][:6]))'
}

tap_now() { # what is on the screen now
    local hex
    hex=$(a shell "screencap /data/local/tmp/now.raw; dd if=/data/local/tmp/now.raw bs=4 skip=$tap_pixel count=1 2>/dev/null | od -An -tx1; rm -f /data/local/tmp/now.raw" | tr -d ' \r\n')
    echo "0 $hex" | tap_named | awk '{print $2}'
}

tap_wait() { # tap_wait WHAT SECONDS
    local end=$(($(date +%s) + $2))
    while [ "$(date +%s)" -le "$end" ]; do [ "$(tap_now)" = "$1" ] && return 0; sleep 0.3; done
    return 1
}

tap_url() { # tap_url N: the item's ?item= address; pN: its own path address
    case $1 in p*) echo "$tap_base/alpha/items/${1#p}" ;; *) echo "$tap_base/?item=alpha/$1" ;; esac
}

tap_intent() { # the intent of a tapped notification; a closed app also learns the test server from it
    printf '%s\n' -n "$pkg/.sala.SalaActivity" -f 0x10000000 --es hp.ops.calltest.sala.OPEN "'$1'" --es hp.ops.calltest.sala.TEST_URL "'$tap_base/chat'"
}

tap_send() { # tap_send ITEM: a tap, not timed
    local args
    mapfile -t args < <(tap_intent "$(tap_url "$1")")
    a shell am start "${args[@]}" >/dev/null 2>&1
}

tap_take() { # tap_take NAME SECONDS ITEM [stop]: a tap, then screenshots for SECONDS, with "stop" only until ITEM has shown twice; SHOTS/tap-NAME.txt
    local args until=-
    mapfile -t args < <(tap_intent "$(tap_url "$3")")
    if [ "${4:-}" = stop ]; then
        case $3 in *1) until="'0000f*'" ;; *) until="'f?00f*'" ;; esac # the item's blue or magenta
    fi
    echo "MARK $1" >>"$tap_log"
    a shell sh /data/local/tmp/tap-sample.sh "$2" "$tap_pixel" "$until" "${args[@]}" | tr -d '\r' | tap_named >"$shots/tap-$1.txt"
}

tap_asked() { # tap_asked NAME: what the server was asked for after that tap
    awk -v mark="MARK $1" '$0 == mark { asked = ""; on = 1; next } /^MARK / { on = 0 } on { asked = asked $0 " " } END { printf "%s", asked }' "$tap_log" # of the last take
}

tap_facts() { # tap_facts FILE WHAT: "<ms of the first WHAT or -> <ms of the last chat or -> <the screens in order>"
    python3 -I - "$1" "$2" <<'PY'
import sys
rows = [line.split() for line in open(sys.argv[1]) if line.strip()]
first = next((t for t, c in rows if c == sys.argv[2]), "-")
chat = [t for t, c in rows if c == "chat"]
runs = []
for t, c in rows:
    if runs and runs[-1][0] == c:
        runs[-1][2], runs[-1][3] = t, runs[-1][3] + 1
    else:
        runs.append([c, t, t, 1])
print(first, chat[-1] if chat else "-", "; ".join(f"{c} {a}-{b} ms ({n})" for c, a, b, n in runs) or "no screenshot")
PY
}

tap_limits() { a logcat -d -s SalaApp:V 2>/dev/null | grep -c 'loading screen comes down'; } # how often the app's loading screen has reached its time limit

# tap_measure NAME ITEM PREPARE...: PREPARE, then tap_take of ITEM. On a stalled box the item can take longer than the loading screen's time limit, which
# then uncovers the chat as designed: that take says nothing about the chat showing before the item, so it is prepared and taken again, three takes at most.
tap_measure() {
    local name=$1 item=$2 try before first chat runs
    shift 2
    for try in 1 2 3; do
        "$@" || return 1
        before=$(tap_limits)
        tap_take "$name" 40 "$item" stop
        read -r first chat runs < <(tap_facts "$shots/tap-$name.txt" item1)
        { [ "$chat" != - ] && [ "$chat" -ge 1000 ] && [ "$(tap_limits)" -gt "$before" ]; } || return 0
        echo "     $name, take $try: the loading screen reached its time limit (screens: $runs)"
    done
}

tap_chat() { # a fresh start of the app on the test chat
    a shell am force-stop "$pkg" >/dev/null
    a shell am start -W -n "$pkg/.sala.SalaActivity" --es hp.ops.calltest.sala.TEST_URL "'$tap_base/chat'" >/dev/null 2>&1
    tap_wait chat 30
}

tap_prepare() { # tap_prepare STATE: the app as it is when the notification is tapped
    if [ "$1" = closed ]; then a shell am force-stop "$pkg" >/dev/null; sleep 2; return 0; fi
    tap_chat || { fail "tap, app $(tap_label "$1"): the test chat did not show before the tap (screen: $(tap_now), focus: $(focus))"; return 1; }
    [ "$1" = open ] && return 0
    a shell input keyevent KEYCODE_HOME >/dev/null
    sleep 3
    [ "$1" = background ] && return 0
    # what the system does to a background app when it needs memory: the screen stays in recents with its saved state. "am kill" passes over an app
    # that the system does not count as cached yet (a loaded emulator takes a while), so ask again.
    local i
    for ((i = 0; i < 20; i++)); do
        a shell am kill "$pkg" >/dev/null
        sleep 3
        [ -z "$(a shell pidof "$pkg" | tr -d '\r')" ] && return 0
    done
    fail "tap, app $(tap_label "$1"): the process is still alive after am kill"
    return 1
}

tap_back_to_chat() { # tap_back_to_chat LABEL: Back lands on the chat, and a second Back leaves the app
    a shell input keyevent KEYCODE_BACK >/dev/null
    if tap_wait chat 8 && [[ "$(focus)" == "$pkg/"* ]]; then pass "$1: Back lands on the chat"
    else fail "$1: Back did not land on the chat (screen: $(tap_now), focus: $(focus))"; return; fi
    a shell input keyevent KEYCODE_BACK >/dev/null
    sleep 2
    if [[ "$(focus)" != "$pkg/"* ]]; then pass "$1: a second Back, on the chat, leaves the app"; else fail "$1: a second Back stayed in the app (screen: $(tap_now))"; fi
}

tap_screens() { # tap_screens NAME LABEL WHAT: the item shows, and no chat screen after the tap's first second (the system's own transition)
    local first chat runs
    read -r first chat runs < <(tap_facts "$shots/tap-$1.txt" "$3")
    echo "     $1: screens after the tap: $runs"
    echo "     $1: the server was asked: $(tap_asked "$1")"
    if [ "$first" != - ]; then pass "$2: the item was on the screen $first ms after the tap"; else fail "$2: the item did not show"; fi
    if [ "$chat" = - ] || [ "$chat" -lt 1000 ]; then pass "$2: no chat screen between the tap and the item"
    else fail "$2: the chat was still on the screen $chat ms after the tap"; fi
}

tap_state() {
    local label
    label="tap, app $(tap_label "$1")"
    tap_measure "$1" 1 tap_prepare "$1" || return
    shot "tap-$1"
    tap_screens "$1" "$label" item1
    if [ "$1" = stopped ]; then
        if [[ "$(tap_asked "$1")" != *"/chat"* ]]; then pass "$label: the chat page was not loaded again first"; else fail "$label: the app loaded the chat page again before the item"; fi
    fi
    tap_back_to_chat "$label"
}

tap_no_cover() { # tap_no_cover NAME TEXT_REGEX LABEL SECONDS [LOG]: within SECONDS the app's screen holds TEXT_REGEX and not the loading cover.
    # With LOG (any word), a cover that stayed until its own time limit took it away, which the app logs, fails too: the caller clears the log first.
    local i via=
    for i in $(seq 1 "$4"); do
        # a build with a web client id (CI's, the published one) opens Google's sign-in screen over the app: Back closes it, and what the app left under it is checked
        if [[ "$(focus)" == com.google.android.gms/* ]]; then
            via=" (under Google's sign-in screen, closed with Back)"
            a shell input keyevent KEYCODE_BACK >/dev/null
            wait_focus "^$pkg/" 10
        fi
        dump "tap-$1"
        if grep -qE "$2" "$shots/tap-$1.xml" && ! grep -q "$(str tap_opening)" "$shots/tap-$1.xml"; then
            if [ -n "${5:-}" ]; then
                a logcat -d -s SalaApp:V >"$shots/tap-$1-log.txt" 2>&1
                grep -q 'loading screen comes down' "$shots/tap-$1-log.txt" && break
            fi
            pass "$3$via"; return
        fi
        sleep 1
    done
    shot "tap-$1"
    fail "$3: not so (see $shots/tap-$1.xml)"
}

tap_chat_loading() { tap_chat && tap_send 1 && sleep 1; } # item 1's notice tapped, its page still loading
tap_chat_item() { tap_chat && tap_send 1 && tap_wait item1 12; }   # item 1 on the screen

tap_more() {
    local first chat runs label
    # a second tap while the first item is still loading
    label="tap, a second notice while the first item loads"
    if tap_measure second 2 tap_chat_loading; then
        tap_screens second "$label" item2
        if ! grep -q ' item1$' "$shots/tap-second.txt"; then pass "$label: the first item never came up in its place"; else fail "$label: the first item showed after the second tap"; fi
        tap_back_to_chat "$label"
    else fail "$label: no test chat"; fi
    # a tap while another item is on the screen
    label="tap, a second notice over an item"
    if tap_measure over 2 tap_chat_item; then
        tap_screens over "$label" item2
        tap_back_to_chat "$label"
    else fail "$label: the first item did not show"; fi
    # the item's own path address (item 1 above is its ?item= address; item 2's ?item= address is redirected to its path one)
    label="tap, a notice with the item's path address"
    if tap_measure path p1 tap_chat; then
        tap_screens path "$label" item1
        tap_back_to_chat "$label"
    else fail "$label: no test chat"; fi
    # the item already on the screen is tapped again: it is loaded again and shows, the loading screen does not stay
    label="tap, the notice of the item on the screen"
    if tap_chat && tap_send 2 && tap_wait item2 12; then
        sleep 1
        tap_take same 8 2
        if [[ "$(tap_asked same)" == *"/alpha/items/2"* ]] && [ "$(awk 'END {print $2}' "$shots/tap-same.txt")" = item2 ]; then pass "$label: loaded again, and the item is on the screen"
        else fail "$label: asked '$(tap_asked same)', screens: $(tap_facts "$shots/tap-same.txt" item2)"; fi
        tap_back_to_chat "$label"
    else fail "$label: the item did not show"; fi
    # a panel opened on the page a notice opened adds a history entry with the same address: Back closes it first
    label="tap, Back with a panel open on the item"
    if tap_chat && tap_send 3 && tap_wait item3 12; then
        sleep 1
        a shell input tap 540 1800 >/dev/null
        if tap_wait panel 8; then
            a shell input keyevent KEYCODE_BACK >/dev/null
            if tap_wait item3 8; then pass "$label: Back closes the panel"; tap_back_to_chat "$label"
            else fail "$label: Back did not close the panel (screen: $(tap_now))"; fi
        else fail "$label: the panel did not open (screen: $(tap_now))"; fi
    else fail "$label: the item did not show"; fi
    # Back while the item is still loading
    label="tap, Back while the item loads"
    if tap_chat; then
        tap_send 1; sleep 1.5
        a shell input keyevent KEYCODE_BACK >/dev/null
        sleep 4
        if [ "$(tap_now)" = chat ] && [[ "$(focus)" == "$pkg/"* ]]; then pass "$label: the chat is on the screen and the item does not come back"
        else fail "$label: screen: $(tap_now), focus: $(focus)"; fi
    else fail "$label: no test chat"; fi
    # whatever ends the load must take the cover away: an error answer, no answer, a sign-in
    if tap_chat; then
        tap_send 500
        tap_no_cover error "text=\"$(str load_failed_retry)\"|text=\"Error code: 500\"" "tap, the server answers 500: the answer or the retry screen, not the loading screen" 12
        a logcat -d -v time -s SalaApp:V 2>/dev/null | tail -8 >"$shots/tap-error-log.txt"
    else fail "tap, 500: no test chat"; fi
    if tap_chat; then
        tap_send 999; sleep 20
        tap_no_cover hang "text=\"$(str load_failed_retry)\"" "tap, the server does not answer: the retry screen after the 20 s limit, not the loading screen" 8
    else fail "tap, no answer: no test chat"; fi
    # a real app link of the board, on an app with no session: it is rewritten to the app's address and goes to the sign-in, as a notification's page would
    if tap_chat; then
        a logcat -c >/dev/null 2>&1
        a shell am start -a android.intent.action.VIEW -n "$pkg/.sala.SalaActivity" -d "'https://stackshot.$domain/?item=alpha/1'" >/dev/null 2>&1
        tap_no_cover applink 'text="sign in"' "app link with no session: the sign-in button, not the loading screen" 25 log
    else fail "app link: no test chat"; fi
}

tap_message() { # tap_message NAME ADDRESS ID LABEL: a tapped chat notice; the chat names message ID, and no loading screen stayed until its time limit
    local args
    mapfile -t args < <(tap_intent "$2")
    a logcat -c >/dev/null 2>&1
    # -W: until the app is drawn, a Google sign-in screen left from before can still hold the focus, and tap_no_cover's Back would reach the app
    a shell am start -W "${args[@]}" >/dev/null 2>&1
    tap_no_cover "$1" "CALLTEST-MESSAGE $3" "$4" 8 log
}

tap_chat_notices() {
    local s label
    for s in $tap_states; do
        label="chat notice, app $(tap_label "$s")"
        tap_prepare "$s" || continue
        tap_message "chat-$s" "$tap_base/chat#m=$s" "$s" "$label: the chat shows the message"
        a shell input keyevent KEYCODE_BACK >/dev/null
        sleep 2
        if [[ "$(focus)" != "$pkg/"* ]]; then pass "$label: one Back, on the chat, leaves the app"; else fail "$label: Back stayed in the app (screen: $(tap_now))"; fi
    done
    label="both kinds, the item's notice then the chat's"
    if tap_chat && tap_send 1 && tap_wait item1 12; then
        tap_message item-chat "$tap_base/chat#m=after-item" after-item "$label: the chat shows the message"
    else fail "$label: the item did not show"; fi
    label="both kinds, the chat's notice then the item's"
    if tap_chat; then
        tap_message chat-first "$tap_base/chat#m=before-item" before-item "$label: the chat shows the message"
        tap_send 1
        if tap_wait item1 12; then pass "$label: then the item shows"; tap_back_to_chat "$label"
        else fail "$label: the item did not show (screen: $(tap_now))"; fi
    else fail "$label: no test chat"; fi
    label="chat notice whose address the server redirects"
    if tap_chat; then tap_message redirect "$tap_base/s/one#m=moved" moved "$label: the message shows"
    else fail "$label: no test chat"; fi
    label="tap, the server is slow to answer"
    if tap_chat; then
        a logcat -c >/dev/null 2>&1
        tap_send 999
        sleep 11
        if [ "$(tap_now)" != dark ]; then pass "$label: the loading screen is gone after a few seconds"; else fail "$label: the loading screen is still up after 11 s"; fi
        a logcat -d -s SalaApp:V >"$shots/tap-slow-log.txt" 2>&1
        if grep -q 'loading screen comes down' "$shots/tap-slow-log.txt"; then pass "$label: the app logs why"; else fail "$label: nothing logged"; fi
    else fail "$label: no test chat"; fi
}

tap_times() { # the old and the new APK in turn, on this emulator and this server
    local r which file s first chat runs order
    cp "$TAP_BASE_APK" "$work/base.apk" || { fail "tap times: no base APK at $TAP_BASE_APK"; return; }
    : >"$shots/tap-times.txt"
    for r in $(seq 1 "${TAP_REPEATS:-5}"); do
        if [ $((r % 2)) = 1 ]; then order="old new"; else order="new old"; fi
        for which in $order; do
            if [ "$which" = old ]; then file=$work/base.apk; else file=$apk; fi
            a install -r -d "$file" >"$work/install.txt" 2>&1 || { fail "tap times: install of the $which APK: $(tail -1 "$work/install.txt")"; return; }
            tap_chat || true # the first start after an install can take longer than any timed tap's preparation waits
            for s in $tap_states; do
                tap_prepare "$s" || continue
                tap_take "time-$which-$s-$r" 40 1 stop
                read -r first chat runs < <(tap_facts "$shots/tap-time-$which-$s-$r.txt" item1)
                echo "$which $s $r $first $chat" >>"$shots/tap-times.txt"
            done
        done
    done
    a install -r -d "$apk" >/dev/null 2>&1
    echo "     tap times (ms from the tap; columns: state, APK, runs, item on screen median [min-max], chat last on screen median)"
    python3 -I - "$shots/tap-times.txt" <<'PY'
import statistics
import sys
rows = [line.split() for line in open(sys.argv[1])]
for state in ["open", "background", "stopped", "closed"]:
    for which in ["old", "new"]:
        item = [int(r[3]) for r in rows if r[0] == which and r[1] == state and r[3] != "-"]
        chat = [int(r[4]) for r in rows if r[0] == which and r[1] == state and r[4] != "-"]
        runs = sum(1 for r in rows if r[0] == which and r[1] == state)
        shown = f"{statistics.median(item):.0f} [{min(item)}-{max(item)}]" if item else "never"
        seen = f"{statistics.median(chat):.0f} (in {len(chat)} of {runs})" if chat else f"never (in 0 of {runs})"
        print(f"     {state:10} {which}  n={len(item)}/{runs}  item {shown}  chat {seen}")
PY
    echo "     taps timed: $(wc -l <"$shots/tap-times.txt")"
    echo "     screenshot interval (ms), median: $(cat "$shots"/tap-time-*.txt | awk '{ if ($1 > p) print $1 - p; p = $1 }' | sort -n | awk '{v[NR]=$1} END {print v[int((NR+1)/2)]}')"
}

tap_check() {
    local p i s
    p=$(python3 -c 'import socket; s = socket.socket(); s.bind(("127.0.0.1", 0)); print(s.getsockname()[1])')
    : >"$tap_log"
    python3 "$here/scripts/tap-test-server.py" "$p" "$tap_log" >"$work/tap-server.log" 2>&1 &
    tap_pid=$!
    for i in $(seq 1 20); do (exec 3<>"/dev/tcp/127.0.0.1/$p") 2>/dev/null && break; kill -0 "$tap_pid" 2>/dev/null || break; sleep 0.5; done
    tap_base=http://10.0.2.2:$p
    cat >"$work/tap-sample.sh" <<'SH'
# tap-sample.sh SECONDS PIXEL_WORD UNTIL am-start-arguments...: send the intent, then print "<ms since the send> <rrggbbaa>" for one screenshot after another,
# for SECONDS, or until the pixel has matched the pattern UNTIL twice
secs=$1 px=$2 until=$3 seen=0
shift 3
read up rest </proc/uptime
t0=${up%.*}${up#*.}
am start "$@" >/dev/null 2>&1
while :; do
    read up rest </proc/uptime
    t=$((${up%.*}${up#*.} - t0))
    screencap /data/local/tmp/tap.raw
    hex=$(dd if=/data/local/tmp/tap.raw bs=4 skip=$px count=1 2>/dev/null | od -An -tx1 | tr -d ' \n')
    echo "$((t * 10)) $hex"
    case $hex in $until) seen=$((seen + 1)) ;; esac
    [ "$seen" -ge 2 ] && break
    [ "$t" -ge $((secs * 100)) ] && break
done
rm -f /data/local/tmp/tap.raw
SH
    a push "$work/tap-sample.sh" /data/local/tmp/tap-sample.sh >/dev/null 2>&1
    a shell svc power stayon true >/dev/null
    if ! tap_chat; then fail "tap check: the test chat did not show (screen: $(tap_now), focus: $(focus))"; shot tap-chat; return; fi
    shot tap-chat
    if [ -z "${TAP_ONLY_TIMES:-}" ]; then
        for s in $tap_states; do tap_state "$s"; done
        tap_more
        tap_chat_notices
    fi
    [ -z "${TAP_BASE_APK:-}" ] || tap_times
    a shell am force-stop "$pkg" >/dev/null
}
