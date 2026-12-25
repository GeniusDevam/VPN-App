# Connection stability: why the tunnel kept dropping, what changed, what is left

Written 3 December 2026 after the report "the connection is unstable, even on Best Connect servers; it keeps disconnecting and
reconnecting". **No physical phone was used in this investigation.** The evidence comes from four sources, named in each section:

| Source | What it shows | How to repeat it |
|---|---|---|
| SoftEther VPN Stable source (every VPN Gate relay runs SoftEther) | What the relay does with an OpenVPN client | `src/Cedar/Interop_OpenVPN.c`, `src/Cedar/Session.c` |
| Pinned upstream engine source (ics-openvpn, `tools/ICS_OPENVPN_REF`) | What the app's engine does when a tunnel stalls | `VpnProfile.java`, `Connection.java`, `OpenVpnManagementThread.java` |
| Stability lab (`tools/stability-lab.sh`) | Real OpenVPN client and server with the relay's exact timings, blackouts and packet loss injected | `sudo tools/stability-lab.sh <tcp\|udp> <defaults\|app\|keepalive30\|ping1> <scenario>` on any Linux machine |
| CI job `stability` (`tools/stability-test.py`) | The same blackout against **live** VPN Gate relays, old and new settings | every branch push; table in the job summary |

## 1. Root causes

1. **Relays tolerate only 10 seconds of silence.** SoftEther pushes `ping 3, ping-restart 10` to every client
   (`Interop_OpenVPN.c`, the `PUSH_REPLY` format string) and deletes a session that has sent it nothing for 10 seconds
   (`OPENVPN_RECV_TIMEOUT 10000`). On a phone, 10-second gaps are ordinary: cell handovers, weak signal, lifts and tunnels, Wi-Fi
   roaming, a congested volunteer line. Most relays (90 of 96 in the last count) use TCP. With TCP, any loss holds up the whole
   stream, and TCP's doubling retransmission timer stretches a few seconds of loss into more than 10 seconds in which nothing reaches the
   relay. The relay then ends the session, whatever the client does.
2. **Every reconnect gives the phone a new VPN address.** SoftEther derives each session's virtual network card from a per-session
   counter (`Session.c`, "Generate a MAC address for IPC"), so its DHCP hands out a different address. Android has to rebuild the VPN
   interface and every app's open connection breaks. That is why each drop felt like a full disconnect rather than a pause.
3. **Recovery was slow.** The engine's defaults wait up to 300 s between attempts (the wait doubles after the fifth failure) and allow
   up to 120 s for one TCP connect. In the lab, a relay that restarted after 30 s cost 40 s of outage, and a 25 s blackout cost 31 s.
4. **No way off a bad relay.** The app reconnected to the same relay forever. It also learnt nothing from drops, so Quick Connect and
   Best Connect could pick the same flaky relay again. Best Connect ranks by a 10-second speed test, which says nothing about whether a
   relay holds a connection.
5. **Best Connect could hang** for many minutes in one speed test (seen in CI run 48 on Android TV; `docs/CI.md` section 3). That made
   Best Connect itself look broken.
6. **Relays sometimes refuse a reconnect, and the engine then gave up for good.** Found against live relays (CI job `stability`, runs
   51-52). After the TLS handshake, the relay answered `AUTH_FAILED` about 7 s later. This happened on reconnects and on fresh
   connections, intermittently, on several relays; the same relay accepted the same public login (`vpn`/`vpn`) 20 s later. With the
   engine's default `auth-retry none`, OpenVPN **exits** on `AUTH_FAILED` (`SIGTERM[soft,auth-failure]`). On top of that, the app
   treated `AUTH_FAILED` as a security failure and set the relay aside for **7 days**, which shrank the usable pool over time. A
   reconnect that ends in a refusal therefore became a full disconnect, and the relay vanished from the lists for a week.

## 2. What changed

| Change | Where | Evidence |
|---|---|---|
| **Faster reconnects:** at most 5 s between attempts (`connect-retry 1 5`) and 10 s per connect (`connect-timeout 10`) | `TunnelManager.buildProfile`; the final profile text is checked for both lines before every connect | Lab, section 3 |
| **A refused reconnect is retried, not fatal:** `auth-retry nointeract`; a refusal during a session counts as a drop (so a relay that keeps refusing is switched away from after 20 s) | `TunnelManager` | Live relays, section 5 |
| **`AUTH_FAILED` is no longer a security verdict:** two in a row set a relay aside for 30 minutes instead of 7 days, and 7-day blocks that 1.0.0 set for this reason are lifted when the history loads (a user's own "Report & avoid" is kept) | `FailureKind.AUTH`, `ServerLedger.restore` | Unit test |
| **Automatic switch to another server** when the tunnel is not back within 20 s while the phone has a network, or on the 3rd drop within 10 minutes. It stays in the same country, or any country if that was the choice. A working tunnel is never interrupted on purpose: it switches only while the tunnel is already down. If no other server answers, the old one keeps being retried in the background, with traffic blocked rather than sent outside the VPN, and the next attempt backs off (1, 2, 4 … 10 min). "Disconnect" always wins. On by default: Settings > Stability. | `engine/…/ConnectionSupervisor.kt` (decision rules, 9 unit tests), `Session.kt` (switch run through the same command coordinator as every other run) | Unit tests; QA test C12 |
| **One process for the whole app.** The engine used to run in a separate `:openvpn` process; the app's own process was frozen or killed in the background, so nothing could supervise the tunnel with the screen off. A process hosting an active VPN is kept alive by Android. This also fixes known issue C8 (connection details lost after the UI process was killed). | Manifest overlay; enforced in CI by `tools/manifest-policy.json` (`single_process`) | QA tests C10, C12 |
| **The same supervision when Android starts the VPN itself** (after v1.0.3): Always-on VPN after a reboot, or a service restart. The engine then retried its last relay for ever with nobody watching. The last session is now saved, recognised and supervised. A VPN that Android ends for another VPN app, or that the user turns off in Android's settings, is left off. | `TunnelManager.adopt`, `App.kt`, `Session.superviseOnce` | Local emulator, `docs/STATUS.md`; QA tests S8, R12 |
| **No list download during a switch** (after v1.0.3): it went through the dead tunnel and always timed out, adding 4 s to the outage. The saved list is used, and refreshed after the switch. | `SavedFirstCatalog` | Unit test; local emulator |
| **The app learns which relays drop.** Every drop is recorded against its relay; network switches on the phone's side are not counted. Recent drops (half-life 24 h) add up to 100 ms to a relay's Quick Connect score and cut its Best Connect score by up to 30%. | `ServerLedger.tunnelDropped`, `Scoring`, `Composite.score` | Unit tests |
| **Best Connect cannot hang:** each speed test has a hard 45 s limit; when a test is cancelled or times out, its connections are closed, which unblocks a write stuck on a stalled tunnel. "Connect to leader now" is checked every 0.25 s, even mid-test. | `SpeedTests.kt`, `HttpThroughputTester` | Unit tests (a speed test that never ends; finish-now mid-test) |
| **Honest status while reconnecting:** the status card names the server and says what happens next ("If it is not back within 20 seconds, the app switches to another server"). | `HomeScreen.kt` | |

**A regression caught on the way.** The first version of the `AUTH_FAILED` change (commit `654b31d`, CI run 53) let the engine write
`auth-retry nointeract` itself. The engine writes that line only for username/password profiles, but VPN Gate profiles authenticate
with a certificate, so the app's own profile check rejected every relay. All 8 emulators then reported "No server in Japan accepted
the connection" as INCONCLUSIVE. It never reached a release. Fixed: the app writes the line for every profile; a failing internal
check is an app fault (never a strike against the relay); and the emulator test now reports FAIL when every attempt fails instantly,
before any network round trip.

**A crash caught on the way.** In CI run 54, the Android 13 tablet crashed during Best Connect with Android's "startForegroundService()
did not then call startForeground()". When one test connection timed out, the engine's VPN service stopped (leaving the foreground),
and the next was started at once. Upstream skips going foreground whenever the app already shows any notification, and the app's own
progress notification was showing, so Android killed the app. This is a timing race in upstream code. It may have become more likely
now that the service shares the app's process, but the flaw is upstream's shortcut. Fixed by a guarded patch in `tools/prepare.sh`
(the service always goes foreground on start); the build fails if upstream changes that line. The same crash came back once on the
foldable (run 57). That was a second race: upstream reports "no process" and then calls stopSelf() on the old engine thread. A new
connection started in between was stopped with it. The app now waits, at most about 4 s, until the stopped engine has really exited
before it starts the next connection.

## 3. Lab results

Stock OpenVPN server with SoftEther's timings, real OpenVPN client, network namespaces, iptables blackouts and random loss.
"defaults" = the engine's own timing before this change; "app" = the new settings. Outage = longest gap in a 5-per-second ping
through the tunnel. Single runs unless noted; random-loss cases vary from run to run.

| Scenario | TCP defaults | TCP app | UDP defaults | UDP app |
|---|---|---|---|---|
| 6 s blackout | 7.0 s, no reconnect | 7.0 s, no reconnect | | |
| 12 s blackout (both ways) | 12.9 s, 1 reconnect | 12.5 s, 1 reconnect | 14.3 s, 1 reconnect | 13.3 s, 1 reconnect |
| 25 s blackout (both ways) | 31.0 s | **26.4 s**¹ | 25.7 s | not measured |
| Relay down for 30 s, then back | 40.2 s, 9 failed attempts | **32.3 s** | 41.7 s | **30.4 s** |
| 30% random loss for 60 s | 8.0 s, no reconnect | 3.2 / 3.4 s, no reconnect | 1.8 s | 1.4 s¹ |
| 50% random loss for 60 s | 59.0 s, 2 restarts | **31.8 / 17.0 / 23.6 s** (mean 24 s), 1-2 restarts | 73.3 s, 2 restarts | **2.5 / 3.7 / 3.9 s**, no restart |
| Relay gone for good (150 s) | 3 attempts, waits growing | an attempt every ≤ 15 s; the app switches after 20 s | | |

¹ measured with the rejected keepalive variant, whose retry timing is the same as "app". For TCP that variant behaves like "app" in a
blackout, since the relay ends the session at 10 s either way. The UDP 25 s case was not re-measured, because there the variant's
longer keepalive does change the result (30.2 s).

Twelve-second blackouts end the session whatever the client does (the relay deletes it at 10 s), so the gain there is nil. The gain is
in everything longer, and in lossy periods, where the old back-off left the tunnel down long after the network had recovered.

## 4. Considered and rejected (measured)

* **A longer client keepalive** (ignore the pushed `ping-restart 10`, use 30 s). On UDP it rides out a 12 s outage in the
  download direction without reconnecting (12.2 s, address kept). But it makes the common two-way outage much worse: 14.3 s became
  30.6 s, and upload-only 20.8 s became 37.4 s, because the client then waits 30 s before noticing that the relay has deleted its
  session. On TCP it changes nothing: the relay ends the session at 10 s anyway.
* **One-second client pings** (instead of the relay's 3 s). TCP under 50% loss: mean outage 24 s down to 15 s over three runs each,
  within the noise. On an idle tunnel (screen off, nothing but keepalives) under 50% loss for 120 s: no improvement (UDP 3 restarts
  became 5; TCP 3 and 3). There, the relay's own pings getting lost trigger the restarts, and the client cannot change those. Not
  worth the extra radio wake-ups.
* **Keeping the same VPN address across reconnects:** decided by the relay (section 1, cause 2); not possible from the client.

## 5. Live relays (CI job `stability`)

Each branch push runs `tools/stability-test.py` against 4 live relays (3 TCP, 1 UDP if listed). For each relay it:
1. connects with the app's relay-identity policy;
2. records what the relay pushes;
3. holds the tunnel for 45 s;
4. blacks out the relay for 12 s;
5. measures recovery, and whether the VPN address changed;
6. repeats with the engine defaults.

When recovery fails it prints the engine's log, with addresses masked. It is a report, not a gate, because live volunteers differ
on every run; the table is in the job summary.

First results (runs 50-52, 3 December 2026, 11 relays):
* **Every relay pushed `ping 3, ping-restart 10`**, as the source code says.
* **Every reconnect got a different VPN address.**
* **No restarts during the 45 s holds on TCP.** The CI network is clean. The UDP relays restarted twice during holds.
* **The relay often refused the session.** Recovery after the 12 s blackout, when the relay accepted the reconnect, took 3.5-9.5 s with
  either setting: the 12 s case is decided by the relay deleting the session, as in the lab. Every failed recovery, and every
  "no initial connection", was an `AUTH_FAILED` from the relay; the old and new timing were equally affected, since both exited.
  Part of the refusals is probably caused by the test itself: up to 4 parallel sessions from one runner address to VPN Gate's
  `public-vpn-*` relays, which share a network. A phone normally has one session; its reconnect can still meet the relay's
  previous session.

With refusals retried (run 53, `auth-retry nointeract` in the app variant):
* **On 2 of 3 TCP relays the old defaults never recovered.** The reconnect got `AUTH_FAILED` and OpenVPN exited.
* **The new settings recovered the same two relays in 11.0 s and 10.5 s.** No refusal occurred on those runs.
* **One relay refused every attempt during the test window.** The new settings kept retrying, about every 17 s (7 s until the refusal,
  then a 10 s pause), instead of exiting. In the app, that is a drop that does not recover, so after 20 s the app switches to another
  relay.
* **The UDP relay did not answer at all** that time, with either setting.

## 6. What remains (honest limits)

* **TCP relays cannot survive a blackout longer than about 8-10 s.** The relay ends the session, and TCP's own back-off eats part of
  the 10 seconds. UDP relays cope with loss far better (lab: 50% loss, no restart). Most listed relays are TCP. *Proposal, not
  implemented:* check whether TCP-listed relays also answer OpenVPN on UDP (SoftEther listens on UDP 1194 by default), and prefer UDP
  where they do. This needs a live survey first (the `stability` job is the place for it).
* **Every reconnect changes the VPN address**, so open calls and downloads restart. Fewer and shorter drops, and switching away from
  relays that keep dropping, reduce how often that happens; they cannot prevent it.
* **A switch leaves a few seconds unprotected**, as every connection change does, unless Android's "Block connections without VPN" is
  on (Settings > Kill switch explains how).
* **One process means a crash anywhere in the app also ends the tunnel.** Always-on VPN restarts it. The emulator matrix watches for
  crashes on every build.
* **Battery:** relays ping every 3 s in both directions, which keeps the radio awake while connected. That is VPN Gate's server
  setting; the app adds no timers while the tunnel is up (the supervisor's 1-second check runs only while it is down).
* **Relays refuse sessions intermittently** (`AUTH_FAILED`). The app retries and, after 20 s, switches; it cannot stop relays refusing.
* **Not yet confirmed on a phone:** QA tests C7, C10, C12 and R1-R3 in `docs/MANUAL_QA.md`. The number that matters is
  interruptions per hour on Wi-Fi and on mobile data, before and after this change.
