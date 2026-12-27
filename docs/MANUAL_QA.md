# Manual QA on physical devices

Test plan for real Android devices, for release **v1.0.4** (commit `f5a614d`, build 1083). **So far only parts (a) and (b) of
U7 have been run: the in-app updates from v1.0.2 to v1.0.3 and from v1.0.3 to v1.0.4, reported by the maintainer on 21 and 27 December
2026, and the "latest version" message on v1.0.4. Every other result is NOT RUN.** Mark a
test PASS only after you have performed it and kept the evidence. Report results incrementally; one device at a time is fine. If you
test a later release, write its version in the notes.

Everything automated so far ran in emulators on CI machines (see `docs/STATUS.md`, `docs/PERFORMANCE.md`). These tests cover what
emulators cannot: real radios and network switches, Doze and battery, vendor Android variants, real leak behaviour.

## How to use this document
* Work top to bottom: **P0** (security and release integrity) first, then **P1** (core features), **P2** (robustness and resources),
  **P3** (UX, accessibility, long-running).
* For each test record: device, Android version, network (Wi-Fi / mobile data, operator), date and time, result
  (**PASS / FAIL / BLOCKED / NOT RUN**), and notes. A results table is at the end.
* A test whose feature is **Partial** checks the part that exists and records the gap; tests for **Not implemented** features are not
  listed (see the table below).

### Device record (fill once per device)
| Field | Value |
|---|---|
| Model, manufacturer | |
| Android version, security patch | |
| Processor type (Settings > About; or `adb shell getprop ro.product.cpu.abi`) | |
| APK installed (universal or which split) and its SHA-256 | |
| Battery health / charge at start | |

### Evidence
* **Screenshots** (power + volume down) and **screen recordings** (Android quick settings > Screen record) for anything visual or timed.
* **Leak-test pages:** save a screenshot of the full result.
* **Timings:** the app's own banner ("Connected to ... in N s") is the reference. A stopwatch is only a cross-check.
* **Detailed logs (optional, needs a computer with `adb` and USB debugging):**
  `adb shell setprop log.tag.VPNAPP DEBUG` once, reproduce, then `adb logcat -d -v threadtime > vpnapp-log.txt`.
  These lines contain server names and masked addresses. Run them through `python3 tools/redact-results.py` (it expects the
  emulator-test layout; at minimum remove anything that looks like a key or password) before sharing logs publicly.
* **Crashes:** `adb logcat -d -b crash > crash.txt`, plus the time it happened.

## What is implemented in v1.0.4
| Feature | Status | Notes |
|---|---|---|
| Quick Connect (any country, or one country) | Implemented | Promise: connected or an honest failure within 35 s |
| Best Connect (any country, or one country) | Implemented | Speed tests through real tunnels; data caps: about 300 MB per run on Wi-Fi, 60 MB on mobile data / metered Wi-Fi |
| Worldwide search ("global fastest") | Implemented | Explicit consent; 10-45 min; pauses on low battery or lost network; off on metered networks unless allowed |
| Country selection per mode | Implemented | Each mode remembers its own country |
| Server list (VPN Gate), 72-hour pool of recent lists, stale-cache fallback | Implemented | Only VPN Gate's official HTTPS API; no mirrors |
| Manual connection to a chosen server | Implemented | Servers tab: search, favourites, "Report & avoid", per-server history |
| Encryption modes: Compatible / Strong only | Implemented | All current VPN Gate servers use AES-128-CBC, so "Strong only" is expected to find none |
| DNS choice: Quad9 or Cloudflare | Implemented | Forced inside the tunnel |
| IPv6 handling | Partial | IPv6 is blocked when the server has none (current VPN Gate servers); no IPv6 through the tunnel |
| Split tunnelling (apps that skip the VPN) | Implemented | |
| Server history, encrypted at rest; 7-day absence rule | Implemented | Unit-tested; real-time device check is long-running |
| Notification during runs, with Cancel | Implemented | Foreground service while Quick / Best / worldwide runs |
| Quick Settings tile | Implemented (Android 7.0+) | Opens the app and starts Quick Connect |
| Kill switch | **Not provided by the app** | Relies on Android's Always-on VPN + "Block connections without VPN"; the app says so |
| Reconnect after a drop | Implemented | OpenVPN reconnects to the same server within seconds (retry every 1-5 s, 10 s connect limit) |
| Automatic switch to another server (failover) | Implemented (since v1.0.1; emulator/lab-tested only) | When the server does not come back within 20 s, or drops 3 times in 10 min; same country (or any, if that was the choice); Settings > Stability; works while the app's process is alive |
| Connection details on screen while connected | Implemented (not device-tested) | The VPN and the screen share one process (since v1.0.1); since v1.0.4 also when Android itself starts the VPN (Always-on after a reboot, or a restart after the app's process ended) (former issue C8) |
| Notification when the VPN ends by itself | Implemented (since v1.0.4; not device-tested) | "The VPN is off", when the app is not on screen and notifications are allowed |
| Check for updates in the app | Implemented (since v1.0.2; Cancel button since v1.0.3) | Settings > App; only when you tap it; verified before Android's installer opens |
| Open-source licences screen | Implemented (since v1.0.2) | Settings > About |
| Home-screen widget, app shortcuts, Always-on shortcut action, Tor, VPN Gate mirrors | **Not implemented** | Not tested here |

---

## P0: security and release integrity

### S1. Install a verified APK (Implemented)
* **Procedure:** On a computer, download `VPN-App.apk` from the v1.0.4 release; check its SHA-256 and signing certificate as in README
  "Verify the download". Install on the phone (fresh, no earlier build).
* **Expected:** SHA-256 `f8206c98...ca38`; certificate SHA-256 `0838262d...998a`; install succeeds; app icon "VPN App".
* **Pass if:** both values match exactly and the install completes.
* **Evidence:** terminal output of both checks; screenshot of the installed app's App info page (version 1.0.4-o2).

### S2. An old leaked-key build cannot be upgraded (Implemented)
* **Procedure:** Only if you still have a pre-v1.0.0 APK: install it, then try to install v1.0.4 over it. Then uninstall it and install v1.0.4.
* **Expected:** the update is refused ("App not installed" / conflict); after uninstalling, v1.0.4 installs.
* **Pass if:** Android refuses the update and the clean install works.
* **Evidence:** screenshots of the refusal and the successful install. Mark BLOCKED if no old APK is available.

### S3. VPN permission (Implemented)
* **Procedure:** Fresh install, finish onboarding, tap Quick Connect. (a) Tap **Cancel** on Android's "Connection request". (b) Tap
  Quick Connect again and tap **OK**.
* **Expected:** (a) no connection and a clear message, no crash; (b) the connection proceeds; Android shows the key icon in the status bar.
* **Pass if:** both outcomes as described; the dialog appears only until it is accepted once.
* **Evidence:** screen recording.

### S4. DNS leak (Implemented)
* **Procedure:** Connect (Quick Connect, any country). In a browser open a DNS leak test (for example dnsleaktest.com, "Extended test").
  Repeat with the DNS setting switched between Quad9 and Cloudflare (Settings > Privacy), reconnecting after each change. Repeat once on
  mobile data.
* **Expected:** only resolvers of the chosen provider appear; none of your ISP or mobile operator.
* **Pass if:** no ISP/operator resolver in any run.
* **Evidence:** screenshot of each result with the connected server visible (or noted).

### S5. IPv4 address leak (Implemented)
* **Procedure:** Note your IP without the VPN (for example on ipleak.net). Connect, reload.
* **Expected:** the shown IPv4 address is the VPN server's (its country matches the app), never your own.
* **Pass if:** your own IPv4 never appears while connected.
* **Evidence:** screenshots before and after.

### S6. IPv6 leak (Partial: IPv6 is blocked, not tunnelled)
* **Procedure:** On a network with IPv6 (many mobile networks; check test-ipv6.com without the VPN first), connect and open test-ipv6.com
  and ipleak.net.
* **Expected:** no IPv6 address shown, or only one that is not yours. Some sites will report "no IPv6", which is expected.
* **Pass if:** your own IPv6 address never appears while connected.
* **Evidence:** screenshots before and after. If your networks have no IPv6, mark BLOCKED and say so.

### S7. WebRTC leak in a browser (Implemented, browser-dependent)
* **Procedure:** Connected, open browserleaks.com/webrtc in Chrome (and Firefox if installed).
* **Expected:** no public IP address of yours (local private addresses like 192.168.x.x may appear and are not a leak).
* **Pass if:** no own public IPv4/IPv6.
* **Evidence:** screenshot.

### S8. Always-on VPN with "Block connections without VPN" (Android feature; app integration)
* **Procedure:** Settings > Open Android VPN settings > gear next to VPN App > turn on Always-on VPN and Block connections without VPN.
  Then: (a) tap Disconnect in the app; (b) start Best Connect and watch while it switches servers; (c) reboot the phone.
* **Expected:** (a) no internet while disconnected; (b) no traffic outside the VPN during switching (pages may stall); (c) after reboot
  Android starts the VPN or blocks traffic until it is up. Since v1.0.4 the app shows the server by name after the
  reboot, and if that server is gone it switches to another within about a minute without being opened (v1.0.3 and earlier keep trying
  the same server). After (a) the VPN also stays off for the next 20 minutes. Record exactly what happens.
* **Pass if:** no traffic leaves outside the VPN in any of the three; any app misbehaviour (crash, stuck state) is a FAIL.
* **Evidence:** screen recordings; a leak-test page loaded during (b) if possible. Turn the settings off afterwards if you do not want them.

### S9. Leaks while reconnecting, without Always-on (documented limitation)
* **Procedure:** Always-on off. While connected, toggle airplane mode on for 10 s and off; and separately switch Wi-Fi off so the phone
  moves to mobile data. Immediately reload ipleak.net several times.
* **Expected:** the app keeps the VPN interface up while OpenVPN reconnects, so pages should stall rather than show your own IP. Android
  can still let traffic through at some moments; the app documents that it cannot guarantee this.
* **Pass if:** your own IP is never shown; if it is, record it as a **documented limitation observed** (not a crash) with timestamps.
* **Evidence:** screen recording including the leak page.

### S10. Explicit disconnect stays disconnected (Implemented)
* **Procedure:** Connect, tap Disconnect, wait 5 minutes with the app open, then 5 minutes with the screen off.
* **Expected:** "Not connected" throughout; the key icon disappears; nothing reconnects by itself.
* **Pass if:** no automatic reconnection in 10 minutes.
* **Evidence:** screenshots at start and end.

### S11. Split tunnelling (Implemented)
* **Procedure:** Settings > Apps that skip the VPN: select one browser (for example Firefox) and leave another (Chrome) unselected.
  Connect. Open ipleak.net in both.
* **Expected:** the excluded browser shows your own IP; the other shows the VPN server's.
* **Pass if:** exactly that. Then remove the exclusion, reconnect, and both show the VPN's IP.
* **Evidence:** screenshots of both browsers.

### S12. Encryption reporting and "Strong only" (Implemented)
* **Procedure:** Compatible mode: connect and read the status card. Then Settings > Strong only, run Quick Connect.
* **Expected:** Compatible: "Encryption: AES-128-CBC (verified)" (or "not verified" if the engine did not report it). Strong only: an
  honest message that no server fits the settings, within 35 s; no connection to a weaker server.
* **Pass if:** both as described. Switch back to Compatible afterwards.
* **Evidence:** screenshots.

### S13. Backups do not export app data (Implemented: backups disabled)
* **Procedure (optional, needs adb):** `adb backup -f vpnapp.ab io.github.geniusdevam.vpnapp` (older Android versions) or check that
  Google One / device backup lists no data for VPN App.
* **Expected:** no app data is included.
* **Pass if:** empty or refused backup. Mark BLOCKED if your Android no longer supports `adb backup`.
* **Evidence:** command output or screenshot.

---

## P1: core features

### C1. Onboarding and first launch (Implemented)
* **Procedure:** Fresh install, open the app. Read and scroll the privacy notice; tap "I understand, continue". On Android 13+, answer the
  notification permission prompt (try "Allow" on one device and "Don't allow" on another, or reinstall to repeat).
* **Expected:** the notice is readable and scrollable; the home screen appears with Quick Connect and Best Connect; with notifications
  denied the app still works (no progress notification).
* **Pass if:** no crash, nothing cut off, both choices handled.
* **Evidence:** screenshots; first-launch time (tap to home screen) by stopwatch.

### C2. Server list (Implemented)
* **Procedure:** Home > Server list card. Note usable servers and countries. Tap "Refresh list". Then airplane mode on, kill and reopen
  the app, open the country picker.
* **Expected:** about 90-100 usable servers in several countries (it varies); after refresh a timestamp updates; offline, the app keeps
  the saved list and says it could not refresh (it must not claim there are no servers anywhere).
* **Pass if:** counts shown, refresh works, offline state is explained honestly.
* **Evidence:** screenshots of the card online and offline.

### C3. Quick Connect, any country: time and success (Implemented)
* **Procedure:** Quick Connect with "Any country". Note the banner time ("Connected to ... in N s"). Disconnect, wait 10 s, repeat: 5 runs
  on Wi-Fi, 5 on mobile data.
* **Expected:** each run ends within 35 s with "Connected" or an honest failure message. Emulators measured 3.5-5.2 s from tap to tunnel.
* **Pass if:** no run exceeds 35 s without a result; at least 8 of 10 connect (volunteer servers fail sometimes; more than 2 failures is a
  finding to report, not automatically an app bug).
* **Evidence:** a table of the 10 banner times and servers; one screen recording.

### C4. Quick Connect in a chosen country (Implemented)
* **Procedure:** Quick Connect chip > choose Japan (many servers); connect. Then choose a country with 1 server (the picker shows counts);
  connect.
* **Expected:** Japan: connects to a Japanese server (status card shows the flag and country). One-server country: connects there or
  fails within 35 s with a message naming that country; it never silently connects elsewhere.
* **Pass if:** country always respected; failure messages name the country.
* **Evidence:** screenshots of the status card or message.

### C5. Best Connect (Implemented)
* **Procedure:** Best Connect with "Any country" on Wi-Fi; let it finish. Open "View last Best Connect results". Repeat once on mobile data.
  In a third run tap "Connect to leader now" after two servers are tested; in a fourth tap "Cancel" mid-run.
* **Expected:** finishes in a few minutes (emulators: 2.5-8 min) and connects to the winner; the results dialog shows speeds, data used and
  margin; data used at most about 300 MB on Wi-Fi and about 60 MB on mobile data; "Connect to leader now" connects promptly; "Cancel"
  stops and restores the previous state.
* **Pass if:** all four behave as described; data used stays within the caps.
* **Evidence:** screenshots of results dialogs; Android's per-app data usage before and after (Settings > Network > Data usage); screen
  recordings of runs 3 and 4 with times.

### C6. Best Connect in a chosen country (Implemented)
* **Procedure:** Best Connect chip > Japan; run. Then a 1-server country.
* **Expected:** only servers of that country are tested and the winner is there; with one server, it says so honestly.
* **Pass if:** no other country appears in the results.
* **Evidence:** results dialog screenshot.

### C7. Best Connect does not stall on one server (fixed in v1.0.3, needs device confirmation; see `docs/CI.md` section 3)
* **Procedure:** During C5 and C6 runs, watch the progress: note the time each server's test starts (leaderboard count increases).
  Once per run, tap "Connect to leader now" in the middle of a server's speed test and time how long until it connects.
* **Expected:** no single server's test takes more than about 45 seconds plus its connection time (each test now has a hard 45 s limit,
  and a stuck transfer is cut); "Connect to leader now" takes effect within about a second, even mid-test.
* **Pass if:** no test exceeds about 1 minute and the button reacts within a few seconds. Anything longer is a FAIL: record how long.
* **Evidence:** screen recording with the clock visible; adb log if available.

### C8. Worldwide search (Implemented)
* **Procedure:** On unmetered Wi-Fi, charger connected: Home > Worldwide search > Start, read and accept the dialog. Let it run with the
  screen off for most of the time. Separately: (a) on mobile data, try to start it with "Allow on mobile data" off; (b) on battery below 20%
  and not charging, try to start it.
* **Expected:** completes within 10-45 min and reports a winner and how much of the network it covered; it keeps running with the screen
  off (notification visible); (a) refuses with an explanation; (b) refuses because of the battery; while running it pauses on low battery or
  lost network and resumes.
* **Pass if:** completes or reports honestly why not; (a) and (b) refuse as described; no crash.
* **Evidence:** screenshots of the consent dialog, progress, result; duration; battery before and after.

### C9. Manual connection from the Servers tab (Implemented)
* **Procedure:** Servers tab: search for a country and a server name; star a favourite and use "★ Favorites"; tap a server to connect;
  use "⋮ > Report & avoid" on one, then "Stop avoiding this server".
* **Expected:** search filters; favourites persist after restarting the app; tapping connects to exactly that server; an avoided server is
  marked "(avoided)", cannot be tapped and is not chosen by Quick or Best Connect until un-avoided.
* **Pass if:** all as described.
* **Evidence:** screenshots.

### C10. Stability over an hour (Implemented: fast reconnect, then automatic switch)
* **Procedure:** Connect with Best Connect; stream video or browse for 60 minutes on Wi-Fi, then 60 minutes on mobile data, with the
  screen on for part of the time and off for the rest. Note the time of every interruption, what the status card says ("Connection to the
  server was lost. Reconnecting…", the server name under it), how long until pages load again, and every "Switched to …" banner.
* **Expected:** most hiccups recover to the same server within about 5-15 s of the network coming back. A server that does not come back
  within 20 s, or drops 3 times within 10 minutes, is replaced by another server in the same country (banner "… Switched to …").
  Every reconnect gives the phone a new VPN address (VPN Gate's servers do that), so open video calls and downloads restart; that is
  expected, but how often it happens is the number that matters.
* **Pass if:** no crash, no silent loss of protection (the status always reflects reality), and no single outage longer than about 60 s
  while the phone's own network works. Report the count of interruptions per hour on each network: that is the stability figure.
* **Evidence:** notes with times; screenshots of reconnecting states and banners; if possible `adb logcat -s VPNAPP` with
  `adb shell setprop log.tag.VPNAPP DEBUG` set beforehand (addresses are masked).

### C12. Automatic switch when the server disappears (Implemented, new)
* **Procedure:** Connect to a country with several servers (Japan). Make the server unreachable while your own network keeps working:
  the simplest way is a Wi-Fi router or hotspot firewall rule blocking the server's IP (shown in the Servers tab); if that is not
  possible, wait for a natural drop during C10. Repeat once with Settings > Stability > "Switch servers automatically" turned off.
* **Expected:** on: "Reconnecting…" with "If it is not back within 20 seconds, the app switches to another server", then within about
  20-60 s a banner "<server> stopped responding. Switched to <other server> in N s", in the same country. If no other server answers, a
  banner says so and the VPN keeps trying the old server (traffic blocked, not sent outside the VPN). Off: it keeps reconnecting to the
  same server and never switches. "Disconnect" at any moment stops everything and nothing reconnects afterwards.
* **Pass if:** all as described; the new server is in the chosen country; Disconnect always wins.
* **Evidence:** screen recording with the clock visible; screenshots of the banners.

### C11. Speed and latency (Implemented, measurement only)
* **Procedure:** Without the VPN: run a speed test (for example speed.cloudflare.com or fast.com) 3 times. Connect with Quick Connect
  (Japan, then Any): 3 runs each. Then after Best Connect: 3 runs.
* **Expected:** results vary widely with volunteer servers; Best Connect's winner should usually beat a Quick Connect pick.
* **Pass if:** measurements recorded (no pass/fail threshold); a connection that reports "Connected" but passes no traffic is a FAIL.
* **Evidence:** screenshots of each speed test, with the server ID.

---

## P2: robustness, background and resources

### R1. Wi-Fi to mobile data and back while connected (Implemented)
* **Procedure:** Connected on Wi-Fi, walk out of range or turn Wi-Fi off; wait 60 s; turn Wi-Fi on again. Reload a page after each change.
* **Expected:** traffic continues after a short pause (OpenVPN reconnects on the new network); the status card shows reconnecting, then
  Connected; no crash. A network switch is not counted against the server.
* **Pass if:** recovers within about 15 s of the new network being up, or switches server after 20 s; or shows a clear state.
* **Evidence:** screen recording; times.

### R2. Airplane mode toggle while connected (Partial)
* **Procedure:** Connected; airplane mode on 30 s, off.
* **Expected:** recovers, or shows a clear reconnecting / not connected state.
* **Pass if:** no crash, no stuck "Connected" with no traffic.
* **Evidence:** screenshots.

### R3. Screen off and Doze (Implemented)
* **Procedure:** Connected, screen off for 30 minutes (phone still), then 2 hours overnight if possible. Wake, reload a page, check the IP.
* **Expected:** still connected (or reconnects quickly) and traffic goes through the VPN.
* **Pass if:** connected, traffic via VPN.
* **Evidence:** screenshots after waking; leak page.

### R4. Background operation (Implemented)
* **Procedure:** Connected; switch to other apps for an hour; open many apps to put memory under pressure.
* **Expected:** the VPN stays up (the app and the VPN share one process, which Android keeps alive while the VPN is active); Android's
  VPN key icon stays.
* **Pass if:** VPN stays up.
* **Evidence:** screenshot of the status bar and the app after an hour.

### R5. Battery use (Implemented)
* **Procedure:** Full charge. 1 hour connected, idle, screen off. Then 1 hour connected with continuous browsing. Read Settings > Battery >
  usage for VPN App.
* **Expected:** idle use small; active use dominated by the screen and network. No reference numbers exist yet.
* **Pass if:** recorded; anything that drains noticeably while idle is a finding.
* **Evidence:** battery usage screenshots with percentages and durations.

### R6. Memory and CPU (Implemented)
* **Procedure:** Developer options > Running services (or `adb shell dumpsys meminfo io.github.geniusdevam.vpnapp`)
  idle and while connected; `adb shell top -n 1 | grep vpnapp` during Best Connect.
* **Expected:** one process, no separate `:openvpn` process (since v1.0.1). Roughly like the emulators: 50-70 MB in total just after
  connecting (CI run #75); CPU busy only during probing and speed tests.
* **Pass if:** recorded; growth over an hour of use (possible leak) is a finding.
* **Evidence:** outputs or screenshots.

### R7. Reboot (Partial: no auto-start without Always-on)
* **Procedure:** Connected; reboot (Always-on off). After boot, open the app.
* **Expected:** not connected after reboot (the app does not start itself); settings, country choices and history are kept.
* **Pass if:** as described; no crash on first open.
* **Evidence:** screenshots.

### R8. History and cache persist (Implemented)
* **Procedure:** After a few connections, check Servers tab per-server history lines. Force-stop the app (App info > Force stop) and reopen;
  then reboot and reopen.
* **Expected:** server list, history, favourites and settings are unchanged.
* **Pass if:** nothing lost.
* **Evidence:** before/after screenshots of the same server's history.

### R9. Clear history (Implemented)
* **Procedure:** Settings > Clear saved server history.
* **Expected:** per-server history disappears; the server list itself and settings remain.
* **Pass if:** as described.
* **Evidence:** before/after screenshots.

### R10. Notifications (Implemented)
* **Procedure:** With notifications allowed, run Quick Connect, Best Connect and worldwide search; pull down the shade during each. Tap the
  notification; on another run tap its "Cancel" action.
* **Expected:** a "VPN App" progress notification while a run is active; tapping opens the app; "Cancel" stops the run.
* **Pass if:** all three runs show it; Cancel works.
* **Evidence:** screenshots of the shade.

### R11. Quick Settings tile (Implemented, Android 7.0+)
* **Procedure:** Edit Quick Settings, add the "VPN App" tile; with the app closed, tap it.
* **Expected:** the shade collapses, the app opens and Quick Connect starts.
* **Pass if:** as described, including from the lock screen after unlocking.
* **Evidence:** screen recording.

### R12. Error handling (Implemented)
* **Procedure:** (a) No internet at all (airplane mode), tap Quick Connect. (b) Start another VPN app while VPN App is connected. (c) Deny
  notification permission (Android 13+) and run Best Connect. (d) Choose a country whose only server fails.
* **Expected:** (a) a clear message within 35 s; (b) VPN App shows "Not connected" (Android revoked it) without crashing, and leaves the
  VPN to the other app (v1.0.3 and earlier take it back within seconds); (c) works without a
  notification; (d) an honest failure naming the country.
* **Pass if:** clear messages, no crash, no wrong "Connected".
* **Evidence:** screenshots.

### R13. Crash watch (all tests)
* **Procedure:** Throughout testing, note every "App has stopped" / "keeps stopping" dialog and any freeze over 5 s.
* **Expected:** none.
* **Pass if:** zero crashes over the whole test period.
* **Evidence:** time, what you were doing, `adb logcat -d -b crash` output if possible.

---

## P3: UX, accessibility, updates, long-running

### U1. TalkBack (Implemented, untested)
* **Procedure:** Turn on TalkBack. Complete onboarding, choose a country, run Quick Connect, disconnect, open Settings.
* **Expected:** every control is announced with a meaningful label; country rows are selectable; status changes are readable.
* **Pass if:** the whole flow is possible without sight.
* **Evidence:** notes of any unlabeled or unreachable control.

### U2. Large text and display size (Implemented; emulator-tested)
* **Procedure:** Font size and display size at maximum; repeat C1, C3, C4.
* **Expected:** nothing cut off; Disconnect reachable without hunting; the country picker usable.
* **Pass if:** all reachable and readable.
* **Evidence:** screenshots.

### U3. Rotation, dark mode, tablet/foldable/Chromebook (Implemented; emulator-tested)
* **Procedure:** Rotate during a run and while connected; switch dark mode; on a tablet or foldable, fold/unfold during a run.
* **Expected:** state is kept (tab, open dialog, run continues); side navigation rail on wide screens.
* **Pass if:** no lost state, no crash.
* **Evidence:** screenshots.

### U4. Android TV with a remote (Partial: launcher entry tested in emulators; D-pad not tested)
* **Procedure:** Install on a TV; open from the TV launcher; use only the remote's D-pad for onboarding, country choice, Quick Connect.
* **Expected:** every control can be focused and activated with the D-pad.
* **Pass if:** the whole flow works without touch.
* **Evidence:** photos or recordings of the TV screen.

### U5. Reinstall and future signed updates (Implemented)
* **Procedure:** (a) Install v1.0.4 over itself (same file). (b) Install v1.0.0, v1.0.1 or v1.0.2 on a device without the app, change a
  few settings, then install the downloaded v1.0.4 APK over it without uninstalling. (The update button is tested in U7.)
* **Expected:** (a) succeeds, data kept; (b) succeeds, settings and history kept; certificate unchanged (README check).
* **Pass if:** both succeed without "App not installed".
* **Evidence:** screenshots; certificate check output for the new APK.

### U7. Check for updates (Implemented from v1.0.2; (b) and (e) need a release newer than the installed one)
* **Procedure:** (a) On v1.0.4: Settings > App > Check for updates. (b) On v1.0.2 or v1.0.3: note a setting you changed, tap it,
  follow Android's prompts ("Allow from this source" the first time on Android 8.0+, then Install), and reopen the app. (c) Turn on
  airplane mode and tap it. (d) Settings > About > Open-source licences. (e) On v1.0.3, before (b): tap Cancel during
  the download, then tap Check for updates again.
* **Expected:** (a) "You have the latest version (v1.0.4)." (b) a progress bar while it downloads, "Verifying…", then Android's install
  screen; after installing, Settings shows the new version and your settings and history are kept; the VPN must be reconnected unless
  Always-on VPN is on. On Android 12+, a later update may install without the confirmation. (c) a clear "Could not reach GitHub"
  message, no crash. (d) the licence list. (e) the download stops and nothing is installed; the second check works.
* **Pass if:** all as described; nothing is installed without Android's own screen the first time.
* **Evidence:** screen recording of (b); screenshots of (a), (c), (d).

### U6. Seven-day history eviction (Implemented; unit-tested; long-running on device)
* **Procedure:** Use the app normally for at least 9 days, refreshing the list at least daily. Track 2-3 servers in the Servers tab that
  stop appearing in the list (note the day each disappears).
* **Expected:** a server's saved history is deleted only after it has been missing from successful list downloads for 7 days; history of
  servers that remain listed is never deleted for being old.
* **Pass if:** observations match. This is slow and optional; the rule is covered by engine unit tests (`LedgerAndDirectoryTest`).
* **Evidence:** dated screenshots.

---

## Results

| ID | Test | Device | Network | Date | Result | Notes / evidence link |
|---|---|---|---|---|---|---|
| S1 | Install verified APK | | | | NOT RUN | |
| S2 | Old-key build cannot upgrade | | | | NOT RUN | |
| S3 | VPN permission | | | | NOT RUN | |
| S4 | DNS leak | | | | NOT RUN | |
| S5 | IPv4 leak | | | | NOT RUN | |
| S6 | IPv6 leak | | | | NOT RUN | |
| S7 | WebRTC leak | | | | NOT RUN | |
| S8 | Always-on + block | | | | NOT RUN | |
| S9 | Leaks while reconnecting | | | | NOT RUN | |
| S10 | Disconnect stays down | | | | NOT RUN | |
| S11 | Split tunnelling | | | | NOT RUN | |
| S12 | Encryption, Strong only | | | | NOT RUN | |
| S13 | Backups exclude data | | | | NOT RUN | |
| C1 | Onboarding | | | | NOT RUN | |
| C2 | Server list | | | | NOT RUN | |
| C3 | Quick Connect, any | | | | NOT RUN | |
| C4 | Quick Connect, country | | | | NOT RUN | |
| C5 | Best Connect | | | | NOT RUN | |
| C6 | Best Connect, country | | | | NOT RUN | |
| C7 | Best Connect stall check | | | | NOT RUN | |
| C8 | Worldwide search | | | | NOT RUN | |
| C9 | Manual connection | | | | NOT RUN | |
| C10 | Stability, 1 hour | | | | NOT RUN | |
| C12 | Automatic switch | | | | NOT RUN | |
| C11 | Speed and latency | | | | NOT RUN | |
| R1 | Wi-Fi / mobile switch | | | | NOT RUN | |
| R2 | Airplane toggle | | | | NOT RUN | |
| R3 | Screen off / Doze | | | | NOT RUN | |
| R4 | Background | | | | NOT RUN | |
| R5 | Battery | | | | NOT RUN | |
| R6 | Memory and CPU | | | | NOT RUN | |
| R7 | Reboot | | | | NOT RUN | |
| R8 | History persists | | | | NOT RUN | |
| R9 | Clear history | | | | NOT RUN | |
| R10 | Notifications | | | | NOT RUN | |
| R11 | Quick Settings tile | | | | NOT RUN | |
| R12 | Error handling | | | | NOT RUN | |
| R13 | Crash watch | | | | NOT RUN | |
| U1 | TalkBack | | | | NOT RUN | |
| U2 | Large text | | | | NOT RUN | |
| U3 | Rotation, dark mode, large screens | | | | NOT RUN | |
| U4 | Android TV remote | | | | NOT RUN | |
| U5 | Reinstall and updates | | | | NOT RUN | |
| U6 | 7-day eviction | | | | NOT RUN | |
| U7 | Check for updates | maintainer's phone (model not reported; Android 16 for v1.0.4, version not reported for v1.0.3) | not reported | 2026-12-21 (v1.0.3), 2026-12-27 (v1.0.4); dates of the reports | PARTLY RUN: (a) and (b) PASSED | As reported by the maintainer. (b): the in-app update from v1.0.2 to v1.0.3 completed ("it updated to 1.0.3 on my phone"), and so did the one from v1.0.3 to v1.0.4 ("I tested on my phone & have the latest version"). (a): on v1.0.4, Check for updates says it is the latest version. Not checked: whether settings and history were kept. Not reported: which prompts appeared. (c), (d) and (e) not reported as run. |
