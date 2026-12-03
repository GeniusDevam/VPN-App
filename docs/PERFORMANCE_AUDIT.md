# Performance audit

3 December 2026. Covers connection stability and recovery, Best Connect, the app's CPU, memory, battery and start-up behaviour,
and APK size. **No physical phone was used**: figures come from the stability lab and live-relay CI job (`docs/STABILITY.md`), the
engine benchmarks (JVM, this machine: 4 CPUs, JDK 21), the CI emulator speed runs and device matrix (`docs/PERFORMANCE.md`), and code
review. Each finding says which.

## Summary

| # | Area | Finding | Evidence | Status |
|---|---|---|---|---|
| P1 | Connection recovery | Engine defaults waited up to 300 s between reconnect attempts and up to 120 s for one TCP connect, so the tunnel stayed down long after the network or relay came back | Upstream source; lab: relay down 30 s cost 40 s of outage, 50% loss for 60 s cost 59 s (TCP) and 73 s (UDP) | **Fixed**: 32 s, 24 s (mean of 3) and 3-4 s (`docs/STABILITY.md` section 3) |
| P2 | Connection stability | A relay that died or kept dropping was retried forever | Code review | **Fixed**: automatic switch after 20 s down, or on the 3rd drop in 10 min |
| P3 | Background supervision | The app's process was not kept alive while the VPN ran in `:openvpn`, so on Android 12+ it could be frozen with the screen off: no supervision, and connection details lost (C8) | Process model; Android's cached-app freezer | **Fixed**: one process, kept alive by the running VPN; CI rejects a separate process |
| P4 | Server choice | Ranking ignored how often a relay dropped the tunnel | Code review (`sessionEnded` saw only full disconnects, never reconnects) | **Fixed**: drops recorded per relay (24 h half-life), up to +100 ms on the Quick score and -30% on the Best score |
| P5 | Best Connect | One speed test could block for many minutes (an upload write on a stalled tunnel has no timeout); "Connect to leader now" waited for it | CI run 48 (Android TV, 25 min in one test); code review | **Fixed**: 45 s hard limit per test, connections closed on cancel, finish-now checked every 0.25 s; unit tests |
| P6 | UI work | The home screen read a 250 ms clock at the top, so the whole screen recomposed 4 times a second while visible, connected or not; the 2-second byte counters also rewrote the whole UI state, redrawing every card | Code review | **Fixed**: clocks only in the lines that show time (1 s; the Quick Connect ring 0.25 s only while it runs); counters in their own state, read by one line |
| P7 | Timers while connected | The new supervisor must not add wake-ups | Design | **By design**: it reacts to state changes; its 1 s check runs only while the tunnel is down |
| P8 | Battery while connected | Relays send a keepalive every 3 s and expect one every 3 s, so the radio and CPU wake about every 1.5 s while connected | SoftEther source (`ping 3` pushed, sent unconditionally) | **Inherent** to VPN Gate; client pings left at 3 s after measuring 1 s (no gain, `docs/STABILITY.md` section 4) |
| P9 | Disruption per drop | Each reconnect gets a new VPN address from the relay, so apps' connections restart | SoftEther source (per-session MAC) | **Inherent**; mitigated by fewer and shorter drops (P1, P2, P4) |
| P10 | TCP relays | Most relays are TCP; an outage beyond about 8-10 s always ends the session | Lab; SoftEther source | **Proposal**: survey UDP on TCP-listed relays and prefer UDP (`docs/STABILITY.md` section 6) |
| P11 | Cold start | Settings, server history and the server pool are decrypted and parsed on the main thread at start-up | Code review (`Session.init` → `Repo.init` from `MainActivity.onCreate`); benchmark below | **Proposal**: load off the main thread behind a short loading state. Today 0.8-2.3 s cold start on emulators; the history parse adds an estimated 0.1-0.2 s on a phone after weeks of use |
| P12 | APK size | 38.5 MB universal APK; about 8 MB is unshrunk code because upstream turns R8 off | `docs/PERFORMANCE.md` | **Proposal**: R8 for the app with upstream's keep rules (JNI, AIDL, serialized profiles), as its own change tested on the full device matrix |
| P14 | Reconnects ending in a disconnect | Live relays answer `AUTH_FAILED` intermittently; the engine exited on it, and the app blocked the relay for 7 days | CI job `stability` runs 51-52 (engine logs) | **Fixed**: `auth-retry nointeract`, soft failure (30 min after 2 in a row), old 7-day blocks of this kind lifted |
| P13 | Best Connect cost | 2.5-8 min and 60-300 MB per run (it speed-tests real tunnels) | CI matrix | Unchanged by design; data caps apply (60 MB on metered networks). P5 bounds the worst case |

## Engine CPU and memory (JVM benchmarks, `gradle benchCli --args="1500 5"`, median of 5)

| Case | 100 relays | 1000 relays | 1500 relays |
|---|---|---|---|
| Parse the server list | 10 ms | 72 ms | 116 ms |
| Validate, sanitize, check identity | 61 ms | 182 ms | 258 ms |
| Save the server history (JSON) | 3 ms (38 KB) | 12 ms (385 KB) | 9 ms (578 KB) |
| Load the server history | 5 ms | 20 ms | 19 ms |
| Quick Connect selection CPU (probes and tunnel faked) | 8.5 ms | 6.3 ms | 3.3 ms |
| Heap held by the pooled relays | 1.0 MB | 9.6 MB | 14.3 MB |

VPN Gate lists about 100 relays at a time, and the app pools those seen over 72 hours, so typical sizes are a few hundred. A phone is
several times slower than this machine: list processing stays well under a second, and it runs off the main thread. The new
drop tracking adds four numbers per relay to the history, which makes no measurable difference.

## Device figures (CI emulators, from `docs/PERFORMANCE.md`; not re-measured for this change)

Cold start 0.8-2.3 s and warm start 0.1-0.2 s, Android 6.0 to 16. Memory was 43-68 MB for the app process and 10-19 MB for the separate
VPN process; after P3 these become one process, whose size the next speed run will report. Quick Connect had the tunnel up 3.5-5.2 s
after the tap. The next `speedrun` workflow run and the device matrix will show any change; the matrix runs on every push.

## What a phone must confirm

These need `docs/MANUAL_QA.md` on a real device:
* interruptions per hour on Wi-Fi and on mobile data (C10);
* switching behaviour (C12);
* the Best Connect deadline (C7);
* battery use while connected for an hour (R5);
* memory and CPU (R6).

Emulators cannot show radio behaviour or real cell handovers.
