#!/usr/bin/env bash
# Runs inside an Android emulator in CI against LIVE VPN Gate volunteers. Exit status says what the run actually proved:
#   0  PASS          every assertion held, and Quick Connect really connected inside the chosen country
#   1  FAIL          the APP misbehaved (crash, hung UI, picker broken, scope not applied or not persisted, connected in the
#                    wrong country, disconnect undone, unhandled-exception banner). Never caused by volunteer servers.
#   3  INCONCLUSIVE  the live infrastructure did not allow a verdict (server list unreachable, no volunteer accepted a
#                    connection). The app told the user so honestly; nothing in the app is shown to be wrong.
# A green job therefore means PASS; INCONCLUSIVE is reported as a warning and is never presented as success.
set -u
APK="$1"; PKG=io.github.geniusdevam.vpnapp
OUT="${OUT:-emu-out}"; mkdir -p "$OUT"
log() { echo "[emu] $*"; }
shot() { adb exec-out screencap -p > "$OUT/$1.png" 2>/dev/null; }
dump_raw() { adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1; adb pull /sdcard/ui.xml "$OUT/ui.xml" >/dev/null 2>&1; }
# Reads the screen. A slow-booting emulator can put a system "isn't responding" dialog (Pixel Launcher, System UI) over the app at
# any moment (the Android 13 tablet in runs 58, 61 and 64). That is not the app's doing, so it is dismissed with "Wait" and the
# screen read again. The same dialog about VPN App itself is the app's fault: it is recorded in app-anr.txt, which finish() turns
# into a FAIL, and then dismissed so the test can go on. Logs go to stderr because dump runs inside command substitutions.
dump() {
  dump_raw
  local what xy
  for _ in 1 2 3; do
    has_text "isn't responding|is not responding|keeps stopping" || return 0
    what=$(text_nth "isn't responding|is not responding|keeps stopping" 1 | cut -c1-80)
    case "$what" in
      *"VPN App"*) echo "$what" >> "$OUT/app-anr.txt"; log "app dialog: $what" >&2 ;;
      *) log "system dialog in front: $what; tapping Wait" >&2 ;;
    esac
    xy=$(find_xy "Wait"); [ -n "$xy" ] || xy=$(find_xy "Close app|Close")
    [ -n "$xy" ] && adb shell input tap $xy
    sleep 2; dump_raw
  done
}

# The focused window as the window manager reports it (one or two lines).
front_window() { adb shell dumpsys window 2>/dev/null | tr -d '\r' | grep -E 'mCurrentFocus|mFocusedApp' | sed -E 's/^ +//' | head -2; }
# Every visible text in the last dump, joined with " | ", for the (public) job log. Addresses and key-like strings are masked the
# way tools/redact-results.py masks published files.
screen_texts() {
  python3 - "$OUT/ui.xml" <<'PY'
import re,sys,xml.etree.ElementTree as ET
try: root=ET.parse(sys.argv[1]).getroot()
except Exception: print("(no readable screen dump)"); sys.exit(0)
t=" | ".join(t for t in ((n.get('text') or n.get('content-desc') or '').strip() for n in root.iter('node')) if t)[:2000]
t=re.sub(r"\b(\d{1,3})\.(\d{1,3})\.\d{1,3}\.\d{1,3}\b", r"\1.\2.x.x", t)
H=r"[0-9A-Fa-f]{1,4}"  # the same IPv6 pattern as tools/redact-results.py (plain hh:mm:ss times contain no "::" and do not match)
t=re.sub(rf"(?<![\w:])(?:(?:{H}:){{7}}{H}|(?:{H}:){{1,7}}:(?:{H}(?::{H}){{0,6}})?|::{H}(?::{H}){{0,6}})(?![\w:])", "[ipv6]", t)
t=re.sub(r"\b[0-9A-Fa-f]{16,}\b|[A-Za-z0-9+/=_-]{40,}", "[data]", t)
print(t)
PY
}
# Prints "x y" of the first node whose text matches regex $1 (fullmatch), or nothing.
find_xy() {
  python3 - "$1" "$OUT/ui.xml" <<'PY'
import sys,re,xml.etree.ElementTree as ET
pat=re.compile(sys.argv[1])
try: root=ET.parse(sys.argv[2]).getroot()
except Exception: sys.exit(0)
for n in root.iter('node'):
    t=(n.get('text') or n.get('content-desc') or '').strip()
    if t and pat.fullmatch(t):
        m=re.findall(r'\d+',n.get('bounds') or '')
        if len(m)==4:
            print((int(m[0])+int(m[2]))//2,(int(m[1])+int(m[3]))//2); break
PY
}
# Is any text matching regex $1 (search) on screen?
has_text() {
  python3 - "$1" "$OUT/ui.xml" <<'PY'
import sys,re,xml.etree.ElementTree as ET
pat=re.compile(sys.argv[1])
try: root=ET.parse(sys.argv[2]).getroot()
except Exception: sys.exit(1)
sys.exit(0 if any(pat.search((n.get('text') or '')) for n in root.iter('node')) else 1)
PY
}
tap_text() {
  for _ in $(seq 1 25); do
    dump; xy=$(find_xy "$1")
    if [ -n "$xy" ]; then log "tap '$1' at $xy"; adb shell input tap $xy; return 0; fi
    sleep 2
  done
  log "could not find '$1'"; return 1
}


HARD=""; INFRA=""; PASSED=""
hard()  { log "FAIL: $*";           HARD="$HARD
$*"; }
infra() { log "INCONCLUSIVE: $*";   INFRA="$INFRA
$*"; }

# The app logs "connecting #N" before each attempt and "connect <server> <transport>" once a profile has been built. If the latest
# run's attempts all came within 1.5 s of each other and no profile was ever built, the app refused every profile itself before
# any network round trip: an app regression, never a volunteer problem (it once rejected every relay after a profile-check change).
instant_rejects() {
  adb logcat -d -v epoch -s VPNAPP:D 2>/dev/null | tr -d '\r' | python3 -I -c '
import sys, re
lines = sys.stdin.read().splitlines()
start = max([i for i, l in enumerate(lines) if "phase CONNECTING" in l] or [0])
group = lines[start:]
t = [float(m.group(1)) for l in group for m in [re.match(r"\s*(\d+\.\d+).*connecting #\d+", l)] if m]
built = any(re.search(r"VPNAPP\s*:\s*connect \S+ (TCP|UDP)", l) for l in group)
print("yes" if len(t) >= 2 and t[-1] - t[0] < 1.5 and not built else "no")'
}
ok()    { log "PASS: $*";           PASSED="$PASSED
$*"; }

# nth (1-based) node whose text/desc matches regex $1 (search, not fullmatch): prints "x y"
find_nth() {
  python3 - "$1" "${2:-1}" "$OUT/ui.xml" <<'PY'
import sys,re,xml.etree.ElementTree as ET
pat=re.compile(sys.argv[1]); want=int(sys.argv[2])
try: root=ET.parse(sys.argv[3]).getroot()
except Exception: sys.exit(0)
k=0
for n in root.iter('node'):
    t=(n.get('text') or n.get('content-desc') or '').strip()
    if t and pat.search(t):
        k+=1
        if k==want:
            m=re.findall(r'\d+',n.get('bounds') or '')
            if len(m)==4: print((int(m[0])+int(m[2]))//2,(int(m[1])+int(m[3]))//2)
            break
PY
}
# full text of the nth node matching regex $1
text_nth() {
  python3 - "$1" "${2:-1}" "$OUT/ui.xml" <<'PY'
import sys,re,xml.etree.ElementTree as ET
pat=re.compile(sys.argv[1]); want=int(sys.argv[2])
try: root=ET.parse(sys.argv[3]).getroot()
except Exception: sys.exit(0)
k=0
for n in root.iter('node'):
    t=(n.get('text') or n.get('content-desc') or '').strip()
    if t and pat.search(t):
        k+=1
        if k==want: print(t); break
PY
}
# "x y" of the visible country row with the MOST servers. Live volunteers are flaky, so test with the country that has the best
# chance of a working relay. The 'Any country' row also shows a count; it is recognised by its title on the same line, not by
# position, because after scrolling the sheet it may be off-screen.
find_biggest_country() {
  python3 - "$OUT/ui.xml" <<'PY2'
import sys,re,xml.etree.ElementTree as ET
try: root=ET.parse(sys.argv[1]).getroot()
except Exception: sys.exit(0)
def box(n):
    b=[int(v) for v in re.findall(r'\d+',n.get('bounds') or '')]
    return b if len(b)==4 else None
nodes=[(((n.get('text') or n.get('content-desc') or '').strip()),box(n)) for n in root.iter('node')]
anys=[b for t,b in nodes if b and 'Any country' in t]
rows=[]
for t,b in nodes:
    m=re.fullmatch(r'(\d+) servers?',t)
    if not (m and b): continue
    cy=(b[1]+b[3])//2
    if any(a[1]<=cy<=a[3] for a in anys): continue
    rows.append((int(m.group(1)),(b[0]+b[2])//2,cy))
for cnt,x,y in sorted(rows,key=lambda r:-r[0])[:1]: print(x,y)
PY2
}
count_text() {
  python3 - "$1" "$OUT/ui.xml" <<'PY'
import sys,re,xml.etree.ElementTree as ET
pat=re.compile(sys.argv[1])
try: root=ET.parse(sys.argv[2]).getroot()
except Exception: print(0); sys.exit(0)
print(sum(1 for n in root.iter('node') if pat.search((n.get('text') or n.get('content-desc') or '').strip())))
PY
}
tap_nth() { # regex n
  for _ in $(seq 1 15); do dump; xy=$(find_nth "$1" "${2:-1}"); if [ -n "$xy" ]; then log "tap #${2:-1} of /$1/ at $xy"; adb shell input tap $xy; return 0; fi; sleep 2; done
  return 1
}
CHIP='▾\s*$'   # the two country chips (Quick first, Best second) are the only nodes ending in a down-arrow

finish() {
  adb logcat -d > "$OUT/logcat.txt" 2>/dev/null; adb logcat -d -s AndroidRuntime:E > "$OUT/crashes.txt" 2>/dev/null
  # Only the app's own processes count (old emulator images also log crashes of their own uiautomator/input tools).
  if grep -A3 "FATAL EXCEPTION" "$OUT/logcat.txt" 2>/dev/null | grep -q "Process: $PKG"; then hard "the app crashed (FATAL EXCEPTION in an app process)"; fi
  if [ -s "$OUT/app-anr.txt" ]; then hard "Android reported the app as not responding: $(head -1 "$OUT/app-anr.txt")"; fi
  status=PASS; code=0
  [ -n "$INFRA" ] && { status=INCONCLUSIVE; code=3; }
  [ -n "$HARD" ] && { status=FAIL; code=1; }
  {
    echo "status=$status"
    echo "passed:$PASSED"; echo "inconclusive:$INFRA"; echo "failed:$HARD"
  } >> "$OUT/result.txt"
  report_ui
  echo "================ emulator verdict: $status"; sed -n '/^status=/,$p' "$OUT/result.txt"
  exit $code
}
report_ui() {
  for f in ui-quick-result.xml ui-best-result.xml; do
    [ -f "$OUT/$f" ] || continue
    echo "================ screen text ($f)"
    python3 - "$OUT/$f" <<'PY'
import sys,xml.etree.ElementTree as ET
try:
    for n in ET.parse(sys.argv[1]).getroot().iter('node'):
        t=(n.get('text') or '').strip()
        if t: print('  |',t.replace('\n',' ')[:200])
except Exception as e: print('  (no dump)',e)
PY
  done
  echo "================ VPNAPP debug log"; grep -E " VPNAPP *:" "$OUT/logcat.txt" 2>/dev/null | sed -E 's/^[0-9-]+ //' | cut -c1-300 | head -300
  echo "================ crashes"; grep -E "FATAL EXCEPTION|AndroidRuntime: *(at|Caused|java|kotlin)" "$OUT/logcat.txt" 2>/dev/null | head -40
}
# ---- screen-size aware helpers (phones from 320 dp, tablets, foldables, TVs; any font scale) -------------------------------
W=1080; H=2400
swipe_up()   { adb shell input swipe $((W/2)) $((H*7/10)) $((W/2)) $((H*3/10)) 250; sleep 1; }   # reveals content further down
# Flings back up until the screen stops changing (at most 15): at 200% font on a small phone, a long screen needs far more than a few.
# scroll_top [max flings]: fling back to the top until the screen stops changing (at most 15 flings by default). A screen that
# keeps changing on its own (a connection in progress) never settles, so time-critical callers pass a small maximum.
scroll_top() {
  local prev="" cur
  for _ in $(seq 1 "${1:-15}"); do
    adb shell input swipe $((W/2)) $((H*3/10)) $((W/2)) $((H*8/10)) 120
    sleep 0.5; dump
    cur=$(md5sum < "$OUT/ui.xml" 2>/dev/null | cut -c1-32)
    [ -n "$cur" ] && [ "$cur" = "$prev" ] && break
    prev=$cur
  done
  sleep 1
}
# "x y" of the node whose resource-id is $1 (Compose test tags are exposed as resource ids)
find_id() {
  python3 - "$1" "$OUT/ui.xml" <<'PY'
import sys,re,xml.etree.ElementTree as ET
want=sys.argv[1]
try: root=ET.parse(sys.argv[2]).getroot()
except Exception: sys.exit(0)
for n in root.iter('node'):
    rid=n.get('resource-id') or ''
    if rid==want or rid.endswith('/'+want) or rid.endswith(':id/'+want):
        m=re.findall(r'\d+',n.get('bounds') or '')
        if len(m)==4: print((int(m[0])+int(m[2]))//2,(int(m[1])+int(m[3]))//2)
        break
PY
}
# all text under the node whose resource-id is $1
text_id() {
  python3 - "$1" "$OUT/ui.xml" <<'PY'
import sys,xml.etree.ElementTree as ET
want=sys.argv[1]
try: root=ET.parse(sys.argv[2]).getroot()
except Exception: sys.exit(0)
for n in root.iter('node'):
    rid=n.get('resource-id') or ''
    if rid==want or rid.endswith('/'+want):
        t=' '.join(x for x in ((c.get('text') or c.get('content-desc') or '').strip() for c in n.iter('node')) if x)
        print(t); break
PY
}
# tap_scrolling id <tag> | tap_scrolling re <regex>: from the top, scroll down until visible, then tap
tap_scrolling() {
  scroll_top
  for _ in $(seq 1 8); do
    dump
    if [ "$1" = id ]; then xy=$(find_id "$2"); else xy=$(find_nth "$2" 1); fi
    if [ -n "$xy" ]; then log "tap $1 '$2' at $xy"; adb shell input tap $xy; return 0; fi
    swipe_up
  done
  log "could not find $1 '$2' even after scrolling"; return 1
}
# text_scrolling id <tag>: from the top, scroll down until visible, print its text
text_scrolling() {
  scroll_top
  for _ in $(seq 1 8); do dump; t=$(text_id "$1"); [ -n "$t" ] && { echo "$t"; return 0; }; swipe_up; done
  return 1
}
seen_scrolling() { scroll_top; for _ in $(seq 1 8); do dump; has_text "$1" && return 0; swipe_up; done; return 1; }
strip_chip() { sed -E 's/\s*▾\s*$//'; }

# Waits (<= $1 s) for the Quick Connect outcome. Prints connected | connected-dropped | failed-infra | failed-app | hung
# (logs go to stderr).
quick_outcome() {
  local limit=$1 t0; t0=$(date +%s)
  while [ $(( $(date +%s) - t0 )) -lt "$limit" ]; do
    sleep 3; dump
    # Slow (old) emulators can show the one-time VPN consent dialog late: accept it whenever it appears.
    if has_text "Connection request|wants to set up a VPN"; then log "VPN consent dialog" >&2; shot 03b-consent; tap_text "OK" >&2; continue; fi
    # Look at the screen as it is first; scroll to the status card only if nothing decisive is visible. While connecting the
    # screen changes every second, so a full scroll_top would spend up to 15 flings (tens of seconds) and inflate the timing.
    r=$(quick_seen); [ -n "$r" ] && { echo "$r"; return; }
    scroll_top 3; dump
    r=$(quick_seen top); [ -n "$r" ] && { echo "$r"; return; }
  done
  echo hung
}
# quick_seen [top]: the Quick Connect outcome visible in the current dump, or nothing. Pass "top" once scrolled to the top.
quick_seen() {
  if has_text "^.{0,2}\s?Connected$"; then echo connected; return; fi
  # The banner is set the moment Quick Connect succeeds and stays. With it but no "Connected" headline, the tunnel came up and
  # was then lost (the volunteer closed it or the network dropped) and OpenVPN is reconnecting. The headline sits above the
  # banner and may be scrolled out of view, so this is only decided at the top of the screen.
  if [ "${1:-}" = top ] && has_text "^Connected to .* in [0-9]+ s"; then echo connected-dropped; return; fi
  if has_text "went wrong"; then echo failed-app; return; fi
  if has_text "could not be loaded|no usable servers|No server in|Could not connect|none fit your settings|Could not connect within"; then echo failed-infra; return; fi
}
# The app's own connect time (seconds from the tap to the tunnel being up) from its "Connected to ... in N s" banner, or empty.
app_secs() { text_nth '^Connected to .* in [0-9]+ s' 1 | sed -nE 's/.* in ([0-9]+) s.*/\1/p'; }
# Total PSS of a process in KB (first TOTAL figure of dumpsys meminfo), or empty.
pss_kb() { adb shell dumpsys meminfo "$1" 2>/dev/null | tr -d '\r' | python3 -c 'import sys,re; m=re.search(r"TOTAL(?: PSS)?:?\s+(\d+)", sys.stdin.read()); print(m.group(1) if m else "")'; }

# tools/speedrun.sh reuses the helpers above without running the test itself.
if [ "${EMU_LIB_ONLY:-}" = 1 ]; then return 0 2>/dev/null || exit 0; fi

# Old emulator images report "booted" before their UI services are up; uiautomator and input then crash. Wait until they work.
for i in $(seq 1 60); do
  adb shell uiautomator dump /sdcard/ready.xml 2>&1 | grep -q "dumped" && break
  sleep 3
done
log "install"; adb install -r "$APK" || { hard "APK did not install"; finish; }
adb shell pm grant $PKG android.permission.POST_NOTIFICATIONS 2>/dev/null || true
adb shell dumpsys package $PKG | grep -E "versionName|versionCode|targetSdk|minSdk" | head -4 | tee "$OUT/package.txt"
read -r W H <<< "$(adb shell wm size | tr -d '\r' | awk -F'[: x]+' '/size/{w=$(NF-1); h=$NF} END{print w, h}')"
case "${W:-}${H:-}" in ''|*[!0-9]*) W=1080; H=2400 ;; esac
if [ "${FONT_SCALE:-1.0}" != "1.0" ]; then adb shell settings put system font_scale "$FONT_SCALE"; fi
DENS=$(adb shell wm density | tr -d '\r' | awk '{v=$NF} END{print v+0}'); [ "${DENS:-0}" -gt 0 ] 2>/dev/null || DENS=160
SDK=$(adb shell getprop ro.build.version.sdk | tr -d '\r'); REL=$(adb shell getprop ro.build.version.release | tr -d '\r'); ABI=$(adb shell getprop ro.product.cpu.abi | tr -d '\r')
adb shell setprop log.tag.VPNAPP DEBUG
adb logcat -c
adb shell am start -n $PKG/.MainActivity >/dev/null; sleep 8
shot 01-onboarding
echo "started=$(date -u +%FT%TZ)" > "$OUT/result.txt"
echo "device=Android $REL (API $SDK), $ABI, ${W}x${H} px = $((W*160/DENS))x$((H*160/DENS)) dp, font scale ${FONT_SCALE:-1.0}" | tee -a "$OUT/result.txt"

# The privacy copy is longer than one screen: scroll until the button is on screen, like a real user.
onboard_done=""
# At 200% font on a 320 dp phone the text is more than ten screens long, so allow many swipes and look again after the last one.
for i in $(seq 1 30); do
  dump; xy=$(find_id onboarding_continue); [ -n "$xy" ] || xy=$(find_xy "I understand, continue")
  # Only its upper edge may be on screen yet, with the middle behind Android's navigation bar: a tap there never reaches the app
  # (run 79). Scroll on until it is clear of the bar; fully scrolled it always is.
  if [ -n "$xy" ] && [ "${xy#* }" -gt $((H*95/100)) ] && [ "$i" -lt 25 ]; then swipe_up; continue; fi
  if [ -n "$xy" ]; then log "tap 'I understand, continue' at $xy (after $((i-1)) swipes)"; adb shell input tap $xy; onboard_done=yes; break; fi
  # (dump clears system "isn't responding" dialogs.) A slow-booting emulator can also leave another window in front: bring the
  # app back and carry on.
  if [ $((i % 5)) = 0 ] && ! front_window | grep -q "$PKG"; then
    log "the app is not in front ($(front_window | head -1 | cut -c1-100)); starting it again"
    adb shell am start -n $PKG/.MainActivity >/dev/null; sleep 5; continue
  fi
  swipe_up
done
if [ -z "$onboard_done" ]; then
  shot 02-fail
  # Say what was on screen instead, so a failure explains itself from the job log alone.
  log "window in front: $(front_window | head -1)"
  log "uiautomator: $(adb shell uiautomator dump /sdcard/ui.xml 2>&1 | tr -d '\r' | tail -1)"
  log "on screen: $(screen_texts | cut -c1-300)"
  hard "onboarding screen never offered 'I understand, continue', even after scrolling"; finish
fi
sleep 4; shot 02-home; dump
if has_text "Quick Connect" && seen_scrolling "^Best Connect$"; then ok "home screen shows both modes"; else hard "home screen missing Quick/Best Connect"; finish; fi

# ---- split-tunnel app picker without QUERY_ALL_PACKAGES (manifest audit, finding B10) -------------------------------------
# The permission was removed and replaced by a narrow launcher <queries> entry. Prove the picker still lists apps.
log "split-tunnel app picker"
tap_text "Settings" || true; sleep 2
found=""
for i in $(seq 1 12); do        # the button is below the fold on the long Settings screen: scroll like a user
  dump; xy=$(find_nth "^Apps that skip the VPN \\(" 1)
  if [ -n "$xy" ]; then log "tap app-picker button at $xy"; adb shell input tap $xy; found=yes; break; fi
  swipe_up
done
if [ -n "$found" ]; then
  n=""
  for i in $(seq 1 10); do sleep 2; dump; n=$(text_nth "[0-9]+ apps can be excluded" 1 | grep -o '^[0-9]*'); [ -n "$n" ] && break; done
  shot 02a-app-picker
  if [ -n "$n" ] && [ "$n" -ge 3 ]; then ok "app picker lists $n apps without QUERY_ALL_PACKAGES"
  else hard "app picker lists no apps (package visibility broken by the manifest change?) [count='${n:-none}']"; fi
  tap_text "Cancel" || adb shell input keyevent KEYCODE_BACK
  sleep 1
else
  shot 02a-app-picker-missing; hard "could not find the app-picker button on the Settings screen"
fi
# ---- in-app update check (Settings > App > Check for updates) -----------------------------------------------------------------
# A CI build has a higher build number than any published release and is signed with a throw-away key, so the only correct answer
# is "newer than the latest release". This exercises the GitHub request, the parsing and the screen on every Android version tested.
log "check for updates"
if tap_scrolling id check_updates; then
  upd=""
  for i in $(seq 1 25); do sleep 2; dump; upd=$(text_id update_status); case "$upd" in *Checking*|"") ;; *) break ;; esac; done
  shot 02d-update-check
  echo "update_check=$upd" >> "$OUT/result.txt"
  case "$upd" in
    *"newer than the latest release"*) ok "Check for updates: ${upd:0:100}" ;;
    *"Could not reach GitHub"*|*"limiting"*) infra "Check for updates could not reach GitHub: ${upd:0:120}" ;;
    *) hard "Check for updates gave an unexpected answer: '${upd:0:160}'" ;;
  esac
else
  shot 02d-update-missing; hard "could not find the Check for updates button in Settings"
fi
# Whatever happened above, go back to Home so one failed check cannot make every later check fail too.
tap_text "Home" || true; sleep 2; dump
has_text "Quick Connect" || { adb shell am start -n $PKG/.MainActivity >/dev/null; sleep 5; }

# ---- worldwide search: its consent dialog can be used on this screen ---------------------------------------------------
# The box that must be ticked is the last line of a long text. The dialog did not scroll, so with large text (or in landscape) the box
# was cut off and the search could not be started at all. Nothing is started here: the dialog is cancelled.
log "worldwide search dialog"
if tap_scrolling re '^Start…$'; then
  sleep 2; box=""
  for i in $(seq 1 12); do
    dump; has_text "I understand and want to run" && { box=yes; break; }
    # Small swipes around the middle of the screen, inside the dialog on every device; at 200% font the text is several screens long.
    for _ in 1 2 3; do adb shell input swipe $((W/2)) $((H*58/100)) $((W/2)) $((H*42/100)) 250; done; sleep 1
  done
  shot 02e-worldwide-dialog
  if [ -n "$box" ]; then ok "the worldwide search dialog can be scrolled to its confirmation box"
  else hard "the confirmation box of the worldwide search dialog cannot be reached"; fi
  tap_text "Cancel" || adb shell input keyevent KEYCODE_BACK
  sleep 1
else
  shot 02e-worldwide-missing; hard "could not find the worldwide search Start button"
fi

# ---- A2/D3: the real country picker, in the real UI ----------------------------------------------------------------
log "country picker"
CHOSEN=""; LIST_LOADED=""
if tap_scrolling id quick_chip; then
  sleep 2; dump
  if has_text "Choose a country"; then ok "Quick country picker opens"; else hard "tapping the Quick country chip did not open the picker"; fi
  state=""
  for i in $(seq 1 24); do
    dump
    if has_text "Only countries with servers in the current list|Showing saved servers"; then state=loaded; break; fi
    if has_text "could not be loaded"; then state=unavailable; break; fi
    sleep 5
  done
  shot 02b-picker
  case "$state" in
    loaded)
      LIST_LOADED=yes
      ok "picker reports a loaded server list"
      # A system permission prompt (e.g. an emulator keyboard asking for contacts) would swallow the tap: dismiss it and say so.
      dump; if has_text "^Allow .* to access"; then log "system permission prompt over the picker: deny it"; tap_text "DENY|Deny" || true; sleep 1; fi
      dump; big=$(find_biggest_country)
      for _ in 1 2 3 4; do   # large fonts on short screens leave only the header and 'Any country' visible: scroll the list
        [ -n "$big" ] && break
        log "no country row on screen yet: scroll the picker"
        adb shell input swipe $((W/2)) $((H*8/10)) $((W/2)) $((H*5/10)) 400; sleep 1; dump; big=$(find_biggest_country)
      done
      if [ -n "$big" ] && { adb shell input tap $big; true; }; then
        sleep 2; dump; shot 02c-picked
        if has_text "Choose a country"; then hard "picker did not close after choosing a country"; fi
        q=$(text_scrolling quick_chip | strip_chip); b=$(text_scrolling best_chip | strip_chip)
        log "Quick chip: '$q'  Best chip: '$b'"
        if [ -n "$q" ] && ! echo "$q" | grep -q "Any country" && echo "$b" | grep -q "Any country"; then
          ok "choosing a country changed Quick only; Best stayed on its own choice"
        else hard "country choice leaked between modes or was not applied (Quick '$q', Best '$b')"; fi
        CHOSEN="$q"; log "Quick country now: $CHOSEN"
      else hard "no selectable country rows in the picker although the list is loaded"; fi ;;
    unavailable) infra "server list could not be loaded, so the picker has no countries to test"; adb shell input keyevent KEYCODE_BACK ;;
    *) infra "server list still loading after 2 minutes"; adb shell input keyevent KEYCODE_BACK ;;
  esac
else hard "no country chip on the home screen"; fi

if [ -n "$CHOSEN" ]; then
  log "restart the app process; the choice must survive"
  adb shell am force-stop $PKG; sleep 2
  cold=$(adb shell am start -W -n $PKG/.MainActivity | tr -d '\r' | sed -n 's/^TotalTime: *//p'); echo "cold_start_ms=${cold:-?}" >> "$OUT/result.txt"
  sleep 8
  after=$(text_scrolling quick_chip | strip_chip)
  if [ "$after" = "$CHOSEN" ]; then ok "country choice persisted across process death (encrypted settings readable)"; else hard "country choice lost across restart (was '$CHOSEN', now '$after')"; fi
fi

# ---- Quick Connect (country-bound when a country was chosen) --------------------------------------------------------
log "Quick Connect (${CHOSEN:-Any country})"
tap_scrolling id quick_connect || hard "no Quick Connect button"
t0=$(date +%s)  # time from the tap, not from scrolling to the button
result=$(quick_outcome 150); secs=$(( $(date +%s) - t0 ))
scroll_top 3  # the checks below read the status card at the top (the timing is already taken)
log "Quick Connect: $result after ${secs}s"; shot 05-quick-result; dump; cp "$OUT/ui.xml" "$OUT/ui-quick-result.xml"
echo "quick_scope=${CHOSEN:-Any country}" >> "$OUT/result.txt"; echo "quick=$result" >> "$OUT/result.txt"; echo "quick_seconds=$secs" >> "$OUT/result.txt"
case "$result" in
  connected)
    a=$(app_secs)
    # With large fonts the banner can sit below the first screen: look further down, then return to the status card.
    if [ -z "$a" ] && seen_scrolling '^Connected to .* in [0-9]+ s'; then a=$(app_secs); scroll_top; dump; fi
    echo "quick_app_seconds=${a:-?}" >> "$OUT/result.txt"
    ok "Quick Connect connected in ${a:-?}s by the app's clock (the test saw it ${secs}s after the tap)"
    if [ -n "$CHOSEN" ]; then
      name=$(echo "$CHOSEN" | sed -E 's/^[^ ]+ //')
      if has_text "· $name"; then ok "connected server is in the chosen country ($name)"; else hard "connected, but the status card does not show the chosen country '$name' (scope not enforced?)"; fi
    fi ;;
  connected-dropped)
    ok "Quick Connect connected (the app reported success: $(text_nth '^Connected to .* in [0-9]+ s' 1 | cut -c1-60))"
    infra "the tunnel dropped after connecting and OpenVPN is reconnecting ($(text_id status_headline)); see app-log.txt for the server's reason" ;;
  failed-app) hard "Quick Connect ended in an unhandled-exception banner" ;;
  hung)       hard "Quick Connect never reached a connected or failed state within 150 s: the bounded-attempt promise is broken" ;;
  failed-infra)
    text_nth "could not be loaded|no usable servers|No server in|Could not connect|none fit your settings" 1 > "$OUT/quick-failure-text.txt"
    if [ "$(instant_rejects)" = yes ]; then
      hard "every connection attempt failed instantly, before any network round trip: the app rejected the profiles itself"
    elif [ -n "$LIST_LOADED" ] && grep -q "server list could not be loaded" "$OUT/quick-failure-text.txt"; then
      # The app was restarted between the picker and this attempt. The list it had must have been saved, whatever VPN Gate does now.
      # (Counted as INCONCLUSIVE in runs 79 and 80, this was a real loss of the saved list on Android 6 to 8.)
      hard "the server list was loaded before the app was restarted and is gone after it"
    else
      infra "Quick Connect failed honestly: $(cat "$OUT/quick-failure-text.txt" | cut -c1-120)"
    fi
    # an honest country failure must name the chosen country, never silently use another one
    if [ -n "$CHOSEN" ] && has_text "No server in|no usable servers"; then
      name=$(echo "$CHOSEN" | sed -E 's/^[^ ]+ //'); has_text "$name" && ok "failure message names the chosen country" || hard "failure message does not name the chosen country '$name'"
    fi ;;
esac

# A flaky country says nothing about the app. Try once with Any country so a live connection can still be demonstrated.
if [ "$result" = "failed-infra" ] && [ -n "$CHOSEN" ]; then
  log "retry Quick Connect with Any country"
  tap_text "OK" || true; sleep 1
  if tap_scrolling id quick_chip; then
    sleep 2; dump
    xy=$(find_nth "Any country \(sample" 1); [ -n "$xy" ] && adb shell input tap $xy; sleep 2
    tap_scrolling id quick_connect; t0=$(date +%s)  # time from the tap, not from scrolling to the button
    result=$(quick_outcome 150); secs=$(( $(date +%s) - t0 ))
    scroll_top 3
    log "Quick Connect (Any country): $result after ${secs}s"; shot 05b-quick-any-result; dump; cp "$OUT/ui.xml" "$OUT/ui-quick-result.xml"
    echo "quick_any=$result" >> "$OUT/result.txt"; echo "quick_any_seconds=$secs" >> "$OUT/result.txt"
    case "$result" in
      connected)
        a=$(app_secs)
        if [ -z "$a" ] && seen_scrolling '^Connected to .* in [0-9]+ s'; then a=$(app_secs); scroll_top; dump; fi
        ok "Quick Connect connected with Any country in ${a:-?}s by the app's clock, ${secs}s by the test's (the chosen country had no working relay)" ;;
      connected-dropped) ok "Quick Connect (Any) connected"; infra "the tunnel dropped after connecting and OpenVPN is reconnecting" ;;
      failed-app) hard "Quick Connect (Any) ended in an unhandled-exception banner" ;;
      hung) hard "Quick Connect (Any) never reached a terminal state within 150 s" ;;
    esac
  fi
fi

if [ "$result" = "connected" ]; then
  sleep 5
  echo "mem_app_pss_kb=$(pss_kb $PKG)" >> "$OUT/result.txt"
  echo "mem_vpn_pss_kb=$(pss_kb $PKG:openvpn)" >> "$OUT/result.txt"
fi

# ---- what the app has stored after a connection is unreadable ----------------------------------------------------------
# Upstream's engine used to leave the last server's profile (with the list of apps that skip the VPN) and its log as plain files.
# Looking needs root, which the emulator images give through "su 0"; without it the check is skipped.
if [ "$result" = "connected" ]; then
  if [ "$(adb shell su 0 id -u 2>/dev/null | tr -d '\r')" = 0 ]; then
    n=$(adb shell su 0 "find /data/data/$PKG/files -type f | wc -l" 2>/dev/null | tr -d '\r ')
    plain=$(adb shell su 0 "grep -rlE 'BEGIN CERTIFICATE|opengw|mAllowedAppsVpn|AF_INET' /data/data/$PKG/files /data/data/$PKG/cache /data/data/$PKG/shared_prefs 2>/dev/null" 2>/dev/null | tr -d '\r' | sed 's#.*/##' | tr '\n' ' ')
    if [ -n "$plain" ]; then hard "server data is stored unencrypted in: $plain"
    elif [ "${n:-0}" -ge 3 ] 2>/dev/null; then
      ok "none of the app's stored files contains readable server data"
      # VPN Gate's list (90 servers and more, about 10 KB each) takes far more than two 64 KB blocks. That is all older Keystore
      # versions return of a content encrypted in one go, so a file this small was cut short and cannot be read again.
      # (No "<" here: the phone's own shell would open the file, without root.)
      sz=$(adb shell su 0 wc -c "/data/data/$PKG/files/vault/servers.bin" 2>/dev/null | awk '{print $1}' | tr -cd '0-9')
      if [ -z "$sz" ]; then log "size check skipped: could not read the saved server list"
      elif [ "$sz" -gt 200000 ]; then ok "the saved server list is complete ($((sz / 1024)) KB)"
      else hard "the saved server list is cut short ($sz bytes)"; fi
    else log "storage check skipped: could not list the app's files (n='${n:-}')"; fi
  else log "storage check skipped: no root on this image"; fi
fi

# ---- explicit disconnect must stay disconnected (B5, live) ----------------------------------------------------------
if [ "$result" = "connected" ]; then
  log "explicit disconnect"
  # A live relay can drop the tunnel at any moment. The app then reconnects ("Connecting…", with a Stop button), or after 20 s
  # switches to another server ("Working…", with Cancel switch); neither shows Disconnect. Run 67 failed here although the app
  # switched to another relay in 6 s. So wait (up to 90 s) until it is connected again; a relay that never comes back is the
  # volunteers', not the app's (INCONCLUSIVE). A missing Disconnect button while the screen says Connected is still a FAIL.
  up=""
  for _ in $(seq 1 9); do
    scroll_top 3; dump
    if has_text "^.{0,2}\s?Connected$"; then up=yes; break; fi
    log "not connected right now ($(text_id status_headline)); waiting for the app to reconnect or switch"
    sleep 10
  done
  if [ -z "$up" ]; then
    infra "the tunnel dropped before the disconnect test and was not back within 90 s ($(text_id status_headline))"
  elif tap_scrolling id disconnect; then
    sleep 3; scroll_top; dump
    if has_text "Not connected"; then
      sleep 20; scroll_top; dump
      if has_text "Not connected"; then ok "explicit disconnect stayed disconnected for 20 s"; else hard "VPN came back after an explicit disconnect"; fi
    else hard "UI did not show 'Not connected' after Disconnect"; fi
  else
    scroll_top; dump # it may have dropped again between the look and the tap
    if has_text "^.{0,2}\s?Connected$"; then hard "no Disconnect button while connected"
    else infra "the tunnel dropped again during the disconnect test ($(text_id status_headline))"; fi
  fi
fi

# ---- Best Connect: its own country choice (Any) ---------------------------------------------------------------------
if [ "$result" = "connected" ]; then
  log "Best Connect (Any country)"
  tb=$(date +%s)
  tap_scrolling id best_connect || hard "no Best Connect button"
  sleep 3
  # Best Connect normally takes 2.5-8 minutes. The wait is limited by the clock, not by a number of looks: on the slow 32-bit TV
  # image each look (a full scroll to the top of a screen that never stops changing, plus a scroll through the page) could take
  # minutes, so in release run 64 the job reached GitHub's 50-minute limit and was cancelled without a verdict or the app's log.
  # The limit leaves room inside the job for finish() to collect the log and the verdict.
  BEST_LIMIT_MIN=${BEST_LIMIT_MIN:-25}
  bres="timeout"; i=0
  while [ $(( $(date +%s) - tb )) -lt $((BEST_LIMIT_MIN * 60)) ]; do
    i=$((i + 1)); sleep 10; scroll_top 3; dump
    if has_text "Best server:"; then bres="done"; break; fi
    if has_text "went wrong"; then bres="failed-app"; break; fi
    if has_text "could not be loaded|no usable servers|No server in|none fit your settings"; then bres="failed-infra"; break; fi
    if [ $((i % 3)) -eq 0 ]; then
      log "Best Connect still running after $(( $(date +%s) - tb )) s: $(screen_texts | cut -c1-160)"; shot "06-best-progress-$i"
      # The home screen is a lazy list: on a small screen at a large font the result banner is below the fold and not on screen.
      if seen_scrolling "Best server:"; then bres="done"; break; fi
    fi
  done
  log "Best Connect result: $bres"; shot 07-best-result; cp "$OUT/ui.xml" "$OUT/ui-best-result.xml"
  echo "best=$bres" >> "$OUT/result.txt"; echo "best_seconds=$(( $(date +%s) - tb ))" >> "$OUT/result.txt"
  case "$bres" in
    done) ok "Best Connect finished with a named winner" ;;
    failed-app) hard "Best Connect ended in an unhandled-exception banner" ;;
    timeout) infra "Best Connect did not finish within $BEST_LIMIT_MIN minutes (see app-log.txt for what it was doing)" ;;
    *) infra "Best Connect did not complete ($bres)" ;;
  esac
fi
finish
