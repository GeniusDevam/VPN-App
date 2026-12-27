# Project status

Audit baseline `c1bc238`. This file separates **confirmed fixes**, **tested behaviour**, **open issues** and
**unverified risks**. "Verified" means demonstrated by a test or CI run that actually executed; evidence is named for each row.

## Current state (27 December 2026), read this first

**v1.0.4 released (25 December 2026, [release](https://github.com/GeniusDevam/VPN-App/releases/tag/v1.0.4), build 1083, verified as
described in `docs/RELEASE_SIGNING.md`).** It contains the audit fixes below. In release run
[#83](https://github.com/GeniusDevam/VPN-App/actions/runs/51824495232) all 8 emulators passed every check, with no crash (14 checks each;
12 on Android TV, whose image gives no root for the two storage checks). Quick Connect connected in 4-18 s by the app's clock.
On a local Android 13 emulator running the published v1.0.3, its own Check for updates offered v1.0.4 and started the download, and
Cancel stopped it without leaving a partial file; the installation that follows was not completed there. **The maintainer reports that
the in-app update from v1.0.3 to v1.0.4 worked on their phone, and that the app then says it is the latest version (Android 16, reported
27 December 2026; QA test U7, parts (b) and (a)).** Whether settings and history were kept was not checked. Nothing else in v1.0.4 has
been reported from a real phone.

**v1.0.3 released (21 December 2026, [release](https://github.com/GeniusDevam/VPN-App/releases/tag/v1.0.3), build 1072, verified as
described in `docs/RELEASE_SIGNING.md`).** It contains the review fixes below and the Best Connect speed-test fix (`docs/CI.md`,
section 3). Release run #72: the gating emulator passed all 11 checks, and 6 of the 7 other emulators did too. The 200%-font phone was
INCONCLUSIVE: the CI network could not load the server list. This is the first release a v1.0.2 install can update to by itself. **The maintainer
reports that the in-app update from v1.0.2 to v1.0.3 worked on their phone (21 December 2026),** the first in-app update on a real
device (QA test U7, part (b)). Whether settings and history were kept was not reported; the other parts of U7 were not run.

**Code audit of v1.0.3 (24 December 2026): seven problems, and four more found while fixing them. Released in v1.0.4.**
"Shown by" says how each was reproduced on the old code: "emulator" is a local Android 13 emulator running the released v1.0.3 against
live relays, "unit test" a new test that fails on the old code.

| Problem in v1.0.3 | Shown by | Change |
|---|---|---|
| When Android itself started the VPN (Always-on VPN after a reboot, or the service restarted after the app's process ended), nothing supervised it: no server name on screen, and no switch when the server was gone. With "Block connections without VPN" the phone stayed offline until the app was opened and reconnected | emulator: the app's process ended, Android restarted the VPN, its server was cut off; nothing happened for 2.5 minutes, until the app was opened | the app's logic starts with its process (`App.kt`); the last session is saved (encrypted) and recognised (`TunnelManager.adopt`), then supervised like any other. With Always-on, upstream's keep-alive job can no longer undo an explicit disconnect |
| The engine left the last server's profile (including the apps that skip the VPN) and its log unencrypted in the app's private storage, although the app says that everything it stores is encrypted | emulator: both files readable after one connection | the profile is encrypted with the app's Keystore key (`ProfileEncryption.java`), the log is no longer written to storage (`tools/prepare.sh`, step 6), and files left by earlier versions are removed at the first start |
| When Android ended the VPN because another VPN app was started, or the user turned it off in Android's settings, the automatic switch took the VPN back within seconds (found while fixing) | emulator: a new tunnel about 6 s later | recognised as the user's decision (`DropReason.REVOKED`): the app stays disconnected and says why |
| The VPN could end without the user noticing: only a banner inside the app said so | code | a notification, "The VPN is off", when the app is not on screen |
| "Report & avoid" was undone by a restart if the server's last failure was a refused login; two ordinary failures also cut the 7-day block to 30 minutes | unit tests | who set a block is saved; a block is never shortened (4 unit tests) |
| Connect tapped right after Disconnect ran unseen: the finishing disconnect wiped the new run off the screen and stopped its foreground service. A run could also start while a cancelled one was still reconnecting the previous server (found while fixing) | unit tests | the screen belongs to the latest command (`RunCoordinator`, 5 unit tests) |
| The worldwide search dialog did not scroll: in landscape or at large font sizes its warnings and the box that must be ticked were cut off | emulator, landscape | it scrolls; checked on every emulator |
| An automatic switch first waited 4 s for a list download through the dead tunnel | emulator: 4.1 s | it uses the saved list at once (0.03 s on the same emulator) and refreshes it after the switch (unit test) |
| The Quick Settings tile opens the app with a "connect now" instruction, which Android replays when it rebuilds the screen after the app's process ended: opening the app could start a Quick Connect nobody asked for (found while fixing) | emulator | the instruction counts only when the screen is opened afresh |
| On older Android versions the saved server list was cut short on every save: given more than 64 KB at once, their Keystore cipher returns only the first and the last block. The list was lost at every restart and quietly downloaded again, so nobody noticed unless VPN Gate was slow; a saved server history above 64 KB would have been lost for good (found while fixing) | Android 7.0 emulator: 93 KB saved instead of about 1 MB, no list after a restart; the same effect on 6.0 and 8.0 in CI | everything is encrypted and decrypted in 32 KB pieces (`SecureVault.inPieces`) |

Results with the fixed code:
* **CI run [#78](https://github.com/GeniusDevam/VPN-App/actions/runs/51712493756)** (`17a7bce`, 25 December 2026): seven of the 8
  emulators PASS, no crash on any device. The two new checks (the worldwide dialog can be used; no stored file holds readable server
  data) passed wherever they ran: the dialog on all 8, the storage check on 7 (the TV image gives no root, which it needs). The
  200%-font phone was INCONCLUSIVE: no server in Canada accepted the connection; Any country then connected, and Best Connect finished.
  Quick Connect took 5-19 s by the app's clock; in the slower runs the log shows a server that answered late or not at all.
  `lint` first failed because the Maven repository refused the download (HTTP 429) and passed when run again.
* **CI run [#79](https://github.com/GeniusDevam/VPN-App/actions/runs/51749197017)** (`213726c`): the Android 16 phone FAILED because of the
  test itself. It tapped the welcome screen's button while its middle was still behind Android's navigation bar, so the app never got
  the tap. The test now scrolls on first.
* **CI run [#80](https://github.com/GeniusDevam/VPN-App/actions/runs/51751277471)** (`03721cb`): green, no crash; 5 of the 8 emulators
  PASS. No server in Finland answered the 200%-font phone. Android 6.0 and 8.0 (and 6.0, 7.0 and 8.0 in run #79) reported that the
  server list could not be loaded right after the app was restarted. The test counted that as INCONCLUSIVE, but it was the cut-short
  list in the last row above. The test now fails when a list that was loaded is gone after a restart, and checks the saved file's size.
  With the fix, the Android 7.0 emulator saved 1,076,491 bytes and had its list after two restarts without a network.
* **CI run [#81](https://github.com/GeniusDevam/VPN-App/actions/runs/51789586074)** (`13c2556`): red because of the new size check, which
  could not read the file on six devices and took that for an empty one; corrected since. Everything else passed on all 8 emulators,
  with no crash: Quick Connect in 4-8 s in the chosen country, also right after the restart on Android 6.0, 7.0 and 8.0.
* **Local emulator** (Android 13): a VPN that Android had restarted was recognised within 5 s, three times, without the app being opened. After
  its server was cut off, the app began looking for another one by itself after 10 s and 29 s (two tries). Within 2 minutes it was connected
  to another server in the first try; in the second, none of the three servers it had tried by then accepted. When Android ended the
  VPN, it stayed off and the notification appeared. Files left by v1.0.3 were removed at the first start.
* **A reboot with Always-on VPN and "Block connections without VPN"** (same emulator, once): Android started the VPN by itself and the app
  recognised it without being opened. Its old server no longer answered. The app tried others and was connected to a new one on its third
  round, about 5 minutes after recognising the VPN (the rounds are spaced 1, 2, 4 ... minutes apart). This emulator was very slow: Android
  first ended the app's process because the engine's own start-up code took over 20 s, and started it again a minute later. To keep the
  app from adding to that, its saved data is now loaded beside the start of the VPN service, not before it (after `17a7bce`): the engine
  started 0.2 s after the process, and the data was ready 2 s later.
* **Left to Android:** in one of five such restarts, Android 13 never restarted the VPN service after the app's process was killed (it had
  unbound the service just before it noticed the process was gone). The engine's keep-alive job covers that case, but it runs only every
  15 minutes; when triggered by hand it brought the VPN back, and the app recognised it.

The latest CI run on the app code of v1.0.3 read for this file, [#75](https://github.com/GeniusDevam/VPN-App/actions/runs/51521683665) (`756e46d`, 24 December 2026), is
green, with no crash on any device. Seven of the 8 emulators passed all 11 checks, with Quick Connect in 4-6 s by the app's clock.
The 200%-font phone was INCONCLUSIVE: no server in France accepted the connection, and the retry with Any country also found no
working server in its time limit (of 4 relays tried, 1 refused the login and 3 timed out). Best Connect was therefore not tested on
that device.

**External code review of v1.0.2 (12 December 2026), released in v1.0.3.** Each finding was checked against the code
before anything was changed.

| Finding | Verdict | Change |
|---|---|---|
| Keystore key unusable makes every encrypted write fail | Confirmed: writes failed until the app's data was cleared (lock-screen changes cannot cause it, since the key needs no user authentication) | `SecureVault.write` retries once, then replaces the key and writes again |
| A cancel or disconnect right after a launch could be skipped | Confirmed, and wider than reported: (a) the engine's status still said "not connected" from before; (b) its `stopVPN()` returns false until its command channel is up; (c) after `AUTH_FAILED` upstream reports "not active" although `auth-retry nointeract` keeps it retrying | `stopEngine` repeats the stop until it is accepted while a launch is settling (6 s), and treats `AUTH_FAILED` as possibly running |
| A drop in the 1.5 s cipher grace window was ignored | Confirmed: the session opened on a dead tunnel, with no drop for supervision to see | the wait ends on any state change; an engine that stopped fails the attempt; a reconnect in progress is applied to the new session |
| A refused start cleared the UI of the run that won | Confirmed (an automatic switch racing a tap) | `RunCoordinator.start(onAccepted, body)` shows a run only when it is accepted, before its body starts (unit test) |
| Automatic switch had no wall-clock watchdog | Confirmed | Quick Connect and the switch share one real-time budget |
| Session length used the wall clock; callback ran under a lock | Confirmed | elapsed-realtime durations; `onSessionEnded` runs outside the lock |
| Speed test: stalled transfers and inflated upload | Confirmed. A stalled upload threw away the whole result, and uploads counted bytes entering the phone's send buffer. The review's "hang" was also real, although the earlier note here said the 45 s deadline covered it: CI run 70 on Android TV showed a test the deadline could not end (24 minutes), because the caller's scope waited for the cancelled test | each phase closes its connections when it ends; upload is sampled like download, without its first second; `boundedSpeedTest` no longer waits for a cancelled test (new unit test, which hangs on the old code) |
| Updater: API rate limit, double install, orphan sessions, no cancel, lost download | Confirmed (CI hit the rate limit on 3 devices across runs 60, 61 and 66) | reads `update.json` and `SHA256SUMS` through release downloads first, with the API as fallback (2 new unit tests); install guarded; failed sessions abandoned; Cancel button; `.part` files removed; an intact earlier download is reused and verified again |
| Notification service: late Cancel, dropped last update | Confirmed | stops itself when a Cancel finds no run; a held-back update is shown when the 1 s limit ends |
| VPN Gate mirrors; dependency locking and CVE scanning | Not bugs; open suggestions | not done (see the maintainer's decision) |

CI run [#68](https://github.com/GeniusDevam/VPN-App/actions/runs/49010066903) on `8a2d8a3` (all of the above) is fully green. Every one
of the 8 emulators passed all 11 checks, with none inconclusive and no crash. The checks include Quick Connect (4-5 s by the app's
clock), the explicit disconnect staying down for 20 s, Best Connect, and Check for updates. The check's answer does not show whether
the download links or the API answered.

None of the app-side fixes can be exercised on purpose in CI: the emulator test cannot produce a broken Keystore, a cancel inside the
first moments of a launch, or a relay dropping in a 1.5 s window. CI shows the changes compile, pass Lint and break nothing in the
normal flows. Testing on a phone is still to do.

**v1.0.2 released (11 December 2026, [release](https://github.com/GeniusDevam/VPN-App/releases/tag/v1.0.2), verified as described in
`docs/RELEASE_SIGNING.md`).** It adds:
* an in-app **Check for updates** (Settings > App). It downloads the release APK for the device and verifies it: checksums, version,
  and the pinned release signing key. It then hands it to Android's installer. Logic in `engine/.../Updates.kt` (7 unit tests), app side in
  `update/Updater.kt`.
* an **Open-source licences** screen (Settings > About), the GPL notice for the bundled engine.
* releases named after their tag, plus an `update.json` asset.

Every emulator build taps the button. A CI build is newer than the latest release, so the expected answer is "newer than the latest
release". CI does not exercise the download-and-install path; the maintainer reported it working twice, from v1.0.2 to v1.0.3 and
from v1.0.3 to v1.0.4 (QA test U7 (b)). v1.0.0 and v1.0.1 have no button; their users install the current release over the top once.

Release run [#64](https://github.com/GeniusDevam/VPN-App/actions/runs/48850722201) (tag v1.0.2, commit `7ed6084`): every gating job
passed, the deployment was approved by the key holder, and the release was published.

Per device:
* Android 16 phone (the release gate): **PASS**. Quick Connect connected in South Korea in 5 s; Check for updates as expected.
* Android 6.0, 7.0 and 8.0 phones: **PASS**.
* Android 10 at 200% font: **INCONCLUSIVE**. No Croatian relay accepted the connection; Any country then connected.
* Android 16 foldable: **INCONCLUSIVE**. Of 7 attempts, 4 relays answered `AUTH_FAILED` and 3 timed out. On the same commit in run
  #63 it connected 13 times. Across runs 62-64 every device sees some `AUTH` answers (0-6 per run).
* Android 13 tablet: **FAIL of the test, not of the app**. Android's "Pixel Launcher isn't responding" dialog covered the home
  screen on a slow boot; there was no crash. The test now clears such dialogs on every screen read (`47dff9c`).
* Android TV 11: **no verdict**. Quick Connect (Japan, 5 s), disconnect and Check for updates passed. The job then logged nothing
  for 43 minutes after the Best Connect tap and was cancelled at its 50-minute limit, so it never collected the app's log. The
  test's Best Connect wait counted looks, not minutes, and on this slow image each look could take minutes. It is now limited to
  25 minutes and logs progress (`docs/CI.md`, section 3). Runs 62, 63 and 65 finished Best Connect on the same image.

Run [#65](https://github.com/GeniusDevam/VPN-App/actions/runs/48860213474) (`69aa38f`, after the release) is fully green. Check for
updates read the published v1.0.2 release, the first with `update.json`, and said "This build (1065) is newer than the latest
release (v1.0.2, build 1064)" on all 8 emulators. The Android 13 tablet passed. Quick Connect connected in 5-6 s on six devices.
The Android 16 phone and the 200%-font phone found no working relay in their chosen country (Japan, India) and connected with Any
country, so those two are INCONCLUSIVE.

The device jobs do not gate a release.

CI run [#62](https://github.com/GeniusDevam/VPN-App/actions/runs/47909846619) on `3263017` is fully green (18 jobs, the 3 release-only
jobs skipped):
* Check for updates gave the expected answer, "This build (1062) is newer than the latest release (v1.0.1, build 1056)", on all 8
  emulators: Android 6.0, 7.0, 8.0, 10 at 200% font, 13 tablet, 16 phone, 16 foldable and TV 11;
* Quick Connect connected on all 8, in 4-9 s by the app's own clock (29 s on the TV image), and Best Connect named a winner on all 8;
* there were no crashes.

When GitHub rate-limits the CI network (runs 60-61, two devices), the app says so and the test counts it as INCONCLUSIVE, not as a pass.
Until run 61 the test's own Quick Connect times also included the script's scrolling (up to 15 flings per look while the screen was
changing); the report now gives the app's own time next to the script's.

**v1.0.1 released (3 December 2026,
[release](https://github.com/GeniusDevam/VPN-App/releases/tag/v1.0.1), verified as described in `docs/RELEASE_SIGNING.md`).** It
contains the connection-stability work below. Before it, the maintainer reported an unstable connection ("keeps disconnecting and
reconnecting, even on Best Connect servers"). Root causes, changes and measurements are in [docs/STABILITY.md](STABILITY.md); the
wider audit is in [docs/PERFORMANCE_AUDIT.md](PERFORMANCE_AUDIT.md). In short:
* faster reconnects;
* automatic switch to another server when one dies or keeps dropping;
* the app is now one process, so supervision works with the screen off and issue C8 is fixed;
* relays that drop are remembered and ranked down;
* a relay's intermittent `AUTH_FAILED` is retried instead of ending the tunnel, and it no longer blocks the relay for 7 days (found
  against live relays);
* Best Connect can no longer hang in a speed test;
* less UI work.

Verified in a local lab (SoftEther's timings, real OpenVPN), by engine unit tests, against live relays (CI job `stability`), and by
CI run [#55](https://github.com/GeniusDevam/VPN-App/actions/runs/47144817802) on commit `ccc7d73`. That run is fully green:
* Quick Connect and Best Connect worked on 6 emulators, and on the 200%-font small phone with "Any country";
* the tablet was INCONCLUSIVE because the CI network could not resolve VPN Gate;
* there were no crashes on any device.

Two regressions were found and fixed on the way (`docs/STABILITY.md`, "caught on the way"). **Not yet on a phone:** QA tests C7, C10,
C12 and R1-R3.

**Released:** [v1.0.0](https://github.com/GeniusDevam/VPN-App/releases/tag/v1.0.0), the first release signed with the permanent key,
built from commit `f95296a` on `main` (CI run [#48](https://github.com/GeniusDevam/VPN-App/actions/runs/45664646878), deployment
approved by the key holder). Universal APK SHA-256 `57c68ef8...2649`; signing certificate SHA-256
`0838262d4e4d35da8527a5555c90552221b07db3804d17966e273f2fe1e5998a`. These were checked independently against the published APK
itself (`keytool -printcert -jarfile`, `jarsigner -verify`), the release notes, GitHub's asset digests, the `sign` job log and the README.

**Done:** release-signing setup (protected environment `release` with required reviewer, no administrator bypass, `v*` tags only;
tag ruleset; default-branch ruleset; read-only workflow token; outside-contributor approval), permanent key generated and backed up by
the key holder and uploaded with `tools/upload-release-key.sh`, old leaked-key release deleted, default branch switched to `main`.
**The signing setup needs no further work; never generate a replacement key unless the current one is lost or compromised**
(`docs/RELEASE_SIGNING.md` has the recovery procedure).

**Verified (by CI, not on real phones):** unit tests, real-OpenVPN tests, Android 6.0-16 emulator matrix including tablet, foldable,
small phone at 200% font and Android TV, key tools on Linux, macOS and Windows. See sections 4 and 4b.

**Pending:** physical-device testing, run by the maintainer: [docs/MANUAL_QA.md](MANUAL_QA.md). **The only results from a real phone
so far are the in-app updates to v1.0.3 and to v1.0.4 (U7 (b)) and the "latest version" message (U7 (a)).** Do not describe the app as
production-ready before that is done.

**Open issues (details in [docs/CI.md](CI.md)):**
1. Best Connect stall (Android TV runs in #48 and #70): **fixed and released in v1.0.3**. The 45 s limit per speed test, released in
   v1.0.1, was not enough, because the run still waited for a stuck test to end; now it does not (unit test). Needs device confirmation
   (manual test C7).
2. Build #48 shows "failure" only because the macOS `keygen` job never got a runner within its 15-minute limit; the release path does
   not depend on it. Workflow options proposed, not implemented.
3. GitHub release immutability: **enabled** (v1.0.1 is immutable; v1.0.0, published earlier, is not).
4. C8 (below): **fixed and released in v1.0.1** by making the app one process, and in v1.0.4 for a VPN that Android starts by itself.
   Needs device confirmation.
6. Connection stability on real networks: see [docs/STABILITY.md](STABILITY.md) section 6 for what cannot be fixed on the client
   (relays end a TCP session after about 10 s of silence; every reconnect changes the VPN address).
5. The old branch `ccr-49f3cc12-faye7c` (pre-cleanup history) still exists; deleting it is the maintainer's decision.

**Document map:** `README.md` (users: install, verify, risks), `docs/RELEASE_SIGNING.md` (signing design, release procedure, recovery),
`docs/MANUAL_QA.md` (device test plan and results), `docs/CI.md` (CI behaviour, findings, optimisation proposals),
`docs/PERFORMANCE.md`, `docs/SECURITY.md`, `docs/DIRECTORY.md`, `docs/AUDIT.md`, `docs/FUTURE.md` (ideas only), `PLAN.md` (original
design, annotated).

## 0. Maintainer actions
Done (25 November 2026): delete the old `latest` release (build #17); GitHub environment and rulesets; create, back up and upload
the release key; publish v1.0.0; switch the default branch to `main`. The `emulator-results` and `compat-results` branches are now
replaced by a single redacted commit on every run, so the old unredacted commits are no longer reachable from them.

Remaining (as of 27 December 2026; latest release v1.0.4; later commits on `main` change only documentation and tests):
1. Run the physical-device tests in [docs/MANUAL_QA.md](MANUAL_QA.md) and report results. U7 (in-app update) parts (a) and (b)
   are reported done. Still open: (c) and (d), which can be run on v1.0.4 now, and "settings and history kept" and (e), the Cancel
   button, which need a phone still on v1.0.3 or the next release.
2. Decide on the proposals in [docs/CI.md](CI.md): release-gate hardening, CI speed-ups. (The Best Connect stall: the 3 December fix
   was incomplete; fixed again on 13 December, see CI.md section 3.)
3. Decide on the two suggestions from the external review that are not bug fixes: built-in mirrors for the VPN Gate server list (it
   would widen who supplies the list), and Gradle dependency locking with a vulnerability scan in CI.
4. Decide whether to delete the branch `ccr-49f3cc12-faye7c` and the old Actions runs whose commit messages predate the history
   clean-up.
5. ~~Tag `v1.0.1`~~ (done 3 December 2026; published and verified).
6. ~~Enable release immutability~~ (done; v1.0.1 is immutable).

## 1. Problems found during testing
| Problem | What happened and what changed |
|---|---|
| Android layer did not compile at `c290a38` | CI run 18 on that commit failed to compile on both ABIs (`Session.kt:131`: a trailing lambda bound to the new `authPolicy` parameter). Fixed in `a7ffb1b`; run 19 built. |
| Emulator job reported green after failures | The emulator script ended in `exit 0` after any Quick/Best failure and the job was `continue-on-error`, so run 19's emulator (which could not get past the onboarding screen because the longer privacy text pushed the button off-screen) was reported green. Now assertions decide the status (section 4). |
| tls-auth probe has no live target | Built and verified (C3), but see section 3: **0 of 96 live relays currently use tls-auth/crypt**, so it helps nothing today. |
| Removing an "unused" permission broke the VPN | `RECEIVE_BOOT_COMPLETED` looked unused, but upstream's persisted keep-alive job needs it. Removing it crashed the VPN process on every connect (emulator run 27 FAIL, `IllegalArgumentException: Requested job cannot be persisted without holding RECEIVE_BOOT_COMPLETED`). Restored; the emulator test is what caught it. |
| Release signing lacked a v1 signature | `tools/resign-apk.sh` signed releases **without a v1 signature** and checked them only for Android 8.0+. When support was widened to Android 6.0, which accepts only v1, a real release would have been refused there (or stopped by the publish job's own minSdk-23 check). The APKs CI tested were build-signed with v1, which hid it. Fixed in `c95481a`: v1+v2+v3, all verified for minSdk 23, and the Android 6.0 test device now installs the re-signed APK. |
| Android 10 small phone: Quick Connect reported as hung (compat run 35) | Two different things. A real layout bug (at 200% font the country rows were squeezed off the picker) and a harness misreading: Quick Connect **had connected** in 23 s (its banner said so), then the volunteer dropped the tunnel and OpenVPN was reconnecting; the harness only looked for "Connected" and reported a hang. Layout fixed; the harness now reports "connected, then dropped" separately (INCONCLUSIVE, not PASS). |
| Android 6.0: picker crash, then keyboard over the picker | Run 39 found a **crash on Android 6.0** the moment the country picker opened (Material 3 `ModalBottomSheet`: "offset read before being initialized"). The first fix, a dialog, then made the **keyboard pop up over the list on Android 6.0-8.1** (pre-Android 9 windows focus their first control, which was the search field); run 41 caught that too. Fixed in `ebea947` and `8f59f14`. Everything else on Android 6.0 (list download over HTTPS with the bundled roots, Quick Connect 6/6, Best Connect) already worked in the 6.0 speed run. |
| Small phone at 200% font failed (run 41) | Not the app: the emulator's system server died 15 s after launch (the Nexus S profile has ~343 MB RAM). The device now runs with 2 GB. |
| Published logs were over-redacted | Redaction was too aggressive: every line containing "token" and every UI dump (uiautomator marks each node `password="false"`) was dropped, which hid the reason above. Now only lines that can carry keys or credentials are dropped; a CI test checks both directions. |
| Emulator FAILs caused by the test itself | Two FAILs were bugs in the test steps: the onboarding button below the fold (run 19), and the app-picker button below the fold, which left the test stranded on Settings (run 30). Both now scroll like a user and return Home. A FAIL must be read, not assumed. |

## 2. Findings matrix
Legend: **Fixed** = changed and tested; **Mitigated** = reduced, not eliminated; **Open**; **Unverified** = no evidence either way.

### A. Requested features
| Item | Status | Evidence / caveat |
|---|---|---|
| A1 directory coverage | **Best compliant effort, no measured gain.** One official HTTPS endpoint (`/api/iphone/`), 72 h union pool, polite refresh, diagnostics, stale-cache fallback. | Live: **96 rows, 90 TCP + 6 UDP, all AES-128-CBC** in one download; pooled view in the emulator showed **98 usable** (union added 2). The "before" figure was about 100. **No increase.** The list is deliberately partial; no mirror or hidden endpoint was used or found. Total advertised relays (thousands) are mostly SoftEther/L2TP-only and not OpenVPN-usable through this API. |
| A2 fastest in a chosen country | **Built; verified in the real UI and with a live connection.** | Emulator runs 21-22: picker opened with real counts (Japan 53, South Korea 31, ...), the choice applied to Quick only (Best stayed on Any) and persisted across process death. **Run 22: Quick Connect inside the chosen country (Austria) connected in 25 s, and run 23 inside Japan in 26 s; the status card showed that country both times.** Run 21: India (1 server) failed honestly in 32 s with a message naming India. Scope is enforced in `PoolSelection`; tests prove no other country is ever probed or connected. Note "fastest" here is a latency estimate for Quick and a measured throughput for Best; most countries have 1 server, so there is nothing to rank. |
| A3 optional global search | **Built and engine-tested; not exercised live.** | `GlobalSearchEngine` tests (batching, budgets, pause/finish/cancel, resume). Consent dialog, foreground service, metered/battery guards exist. No emulator or device run of the worldwide search; background survival under Doze/process kill is **NOT TESTED**. |
| A4 history + 7-day absence | **Fixed.** | `LedgerAndDirectoryTest` (absence counted only on usable listings, 36 h cap per listing, failed fetch never advances it, old measurements never deleted). New per-server history lines (`RecordSummary`, 7 tests). Encrypted at rest; clear-history in Settings. |
| A5 every Android version and device type (2026-11-07) | **Built; verified on an emulator matrix, not on phones.** | `minSdk 23` (Android 6.0); universal APK plus one per processor type (arm64-v8a, armeabi-v7a, x86_64, x86); navigation rail and width-limited content at 600 dp and wider; picker usable at 200% font on a 320 dp phone; Android TV launcher entry, no touchscreen requirement. Lint NewApi is a hard gate (two upstream helpers annotated so Lint verifies their callers). Android 6.0/7.0: Let's Encrypt roots added in code for the app's own HTTPS, upstream `java.util.Base64` desugared, portable engine code. Per-device verdicts: section 4b. Speed and memory: `docs/PERFORMANCE.md`. |

### B. Security
| Item | Status | Evidence / caveat |
|---|---|---|
| B1 signing key | **Fixed (25 November 2026)** | Permanent key created by the key holder and stored only in the protected environment `release`; v1.0.0 signed with it and published (certificate `0838262d...998a`, checked against the published APK). The release key is readable only by the `sign` job (tag releases only, manual approval, read-only token); every other build uses a throw-away key and no other job references a secret (checked on every build; 13 mutation tests). Releases re-sign the already-tested APK; the certificate is pinned and the leaked key is refused by fingerprint. Old key remains in git history and must never be trusted (README). |
| B2 server identity | **Fixed, live-checked** | Real OpenVPN: genuine cert connects; wrong name / wrong EKU / untrusted CA rejected; control without policy accepts the wrong name (CI, 7/7, OpenVPN 2.7.0). **Live relays: 15/24 connected with the policy and 15/24 without; every relay that reached TLS presented `CN=opengw.net`.** Residual: authenticates VPN Gate's software, not an individual volunteer. |
| B3 HTTP fallback | **Fixed** | HTTPS only; cleartext disabled app-wide. |
| B4 leak protection | **Not guaranteed by an app; documented.** | `persist-tun`, IPv6 blocking, forced DNS. Always-on + "Block connections without VPN" were **not tested** (no device). Probe sockets bypass the tunnel by design. |
| B5 disconnect vs restore | **Fixed** | `RunCoordinator` + epoch guard; deterministic and 500-seed tests. Two remaining paths were closed later (Quick watchdog timeout, generic exception). **Runs 22 and 23 (emulator): after an explicit Disconnect the VPN stayed down for 20 s.** |
| B6 cipher policy | **Fixed** | One gate for every path; declared cipher never reported as verified. Added a bounded wait for the negotiated-cipher log line so a good tunnel is not shown as unverified. Live: every connection negotiated AES-128-CBC/SHA1. |
| B7 compression | **Fixed** (removed) | Source reading plus real-OpenVPN acceptance. |
| B8 validation | **Fixed** | Address matrix, 600-seed sanitizer fuzz, CSV fuzz. |
| B9 logs and CI output | **Fixed** (owner: delete old branch) | Redacted publishing; debug-gated logging. |
| B10 dependencies / licences | **Attack surface reduced and gated; vulnerability scan still not done** | Components reachable by other apps: **18/23 -> 5/23** (the 5 are the launcher activity and four that need a system-only permission), enforced as a hard CI gate by `tools/manifest-policy.json`; unused permissions removed; unused upstream external-control API and boot receiver removed. Verified live (run 31): Quick/Best/disconnect work and the split-tunnel picker lists 18 apps without `QUERY_ALL_PACKAGES`. `ACCESS_LOCAL_NETWORK` removal cannot be tested before Android 17. **No advisory database was reachable, so "no known vulnerabilities" is not claimed.** |

### C. Functional
| Item | Status | Evidence / caveat |
|---|---|---|
| C1 error in wrong field | **Fixed** | `ConnectResult` only via `connected()`/`failed()`. |
| C2 false "scan every server" | **Fixed** | No silent 400 cap; coverage and confidence claims carried in reports. |
| C3 probe comparability | **Improved** | tls-auth relays get an HMAC-signed reset with verified reply (real OpenVPN: answered; wrong key not). tls-crypt still weak TCP fallback (penalised, labelled). |
| C4 speed-test cost | **Mitigated** | Tunnel-egress check, overhead allowance, caps. Real device cost not measured. |
| C5 honest 35 s | **Partly verified** | Engine proof in virtual time; watchdog on elapsed-realtime. Emulator: a country-bound success took 25-26 s from the tap (runs 22-23, includes the VPN consent dialog and a cold list), and a country-bound failure ended honestly at 32 s (run 21). Earlier any-country runs connected in 8-10 s. Wall-clock on a real phone and network: not measured. |
| C6 reputation | **Fixed** (unit-tested) | |
| C7 atomicity / ordering | **Fixed** | `PersistenceTest`: crash between temp write and commit keeps old file; 30 rounds x 400 racing saves always end on the newest. The old design reordered writes in 30/30 rounds. Keystore failure / power loss **NOT TESTED**. |
| C8 lifecycle | **Fixed in two steps, v1.0.1 and v1.0.4; not device-tested** | Tile and service logic reviewed. The UI process could be killed while the VPN process lived on, losing the server and cipher shown on screen. Since v1.0.1 the app is one process (manifest overlay, enforced in CI). That left one case: a tunnel that Android starts in a new process (Always-on VPN after a reboot, a service restart) still had no server on screen and no supervision. Fixed in v1.0.4. Not tested on a device (QA C10, S8). |
| C9 UX truthfulness | **Improved** | Three distinct failure reasons; picker states (loading / unavailable / stale / empty); chosen-but-empty country stays visible; screen-reader selectable rows. No TalkBack run. |
| C10 documentation | **Updated** | README, docs/. |

### D. CI and release
| Item | Status |
|---|---|
| D1 tests fail when behaviour fails | **Fixed (new)**: emulator exit 0/1/3 = PASS/FAIL/INCONCLUSIVE; the job is no longer `continue-on-error`; the release needs it and prints the verdict in its notes. INCONCLUSIVE is a warning, never success. All three verdicts have been produced by real runs (FAIL: runs 27 and 30, section 4). |
| D2 supply chain | **Mitigated and verified in CI**: read-only workflow token; secrets only in the protected `release` environment and only in the `sign` job (checked every build, with 13 mutation tests); tag-only releases gated on default-branch history; actions pinned by commit SHA (one documented exception, `actions/attest-build-provenance@v2`, in the secret-free `publish` job); versioned releases with checksum and attestation; script-injection rule (no `github.*` context in `run:`). The GitHub settings are in place too: required reviewer, no administrator bypass, tag-only deployment rule, tag and branch rulesets (docs/RELEASE_SIGNING.md). |
| D3 tests | See section 5. |
| D4 physical device | **NOT TESTED**, except the in-app updates to v1.0.3 and v1.0.4 and the "latest version" message, as reported by the maintainer (U7 (b) and (a)). |

### E. Backlog (not built)
Widget, shortcuts, easier Always-on setup, optional Tor, background pre-scan, mirror support. None claimed. (Auto-failover, formerly
listed here, was built in v1.0.1: the automatic switch to another server.)

## 3. Live measurements (CI, real VPN Gate volunteers, 2026-11-05)
* Directory: 96 rows; 90 TCP, 6 UDP; 96/96 `AES-128-CBC`; 96 with embedded certificate; **0 with tls-auth/tls-crypt**.
* Pooled usable relays seen by the app in the emulator: **98**, in at least 10 countries (Japan 53, South Korea 31, Thailand 4, United States 4, India/Mexico/Romania/Russia/Taiwan/Vietnam 1 each). Because Japan and Korea hold about 85%, "fastest in country" is only meaningful there.
* Stock OpenVPN: 15/24 connected; with the app's identity policy: 15/24. Failures were volunteers that never finished a TLS handshake or timed out. Not a population estimate (24-relay sample, different relays failing each run).

## 4. Emulator verdicts (Android 16 x86_64, CI)
| Run | Verdict | Notes |
|---|---|---|
| 19 (`a7ffb1b`) | reported green by the old script | Could not find the onboarding button; no connection was tested. |
| 21 (`b6610cb`) | **INCONCLUSIVE**, 6 assertions passed, 0 failed | Both modes shown, picker opens, list loaded, per-mode scope, persistence across process death, honest failure naming the country. Inconclusive: the single relay in India did not answer within 32 s. |
| 22 (`793ef28`) | **PASS** (9 assertions, 0 failed, 0 inconclusive) | The above, plus: Quick Connect connected in 25 s, the connected server was in the chosen country (Austria), an explicit disconnect stayed down for 20 s, and Best Connect finished with a named winner. (This run's overall CI status was still red because of the probe-test harness bug fixed in `cfc4508`; the emulator job itself passed.) |
| 23 (`cfc4508`) | **PASS** (9 assertions, 0 failed, 0 inconclusive); the whole CI run was green | First run with the fixed probe step and the "largest country" script. Quick Connect inside **Japan** (53 servers) connected in 26 s and the status card showed Japan; disconnect stayed down for 20 s; Best Connect named a winner. |
| 24, 25 (docs-only commits) | not read | Same code as run 23; their emulator results were not inspected. |
| 27 (`31aee81`, label "run 27") | **FAIL** (genuine app bug) | VPN process crashed on connect after `RECEIVE_BOOT_COMPLETED` was removed (see corrections). |
| 30 (`8c41185`) | **FAIL** (harness bug, no crash) | The new app-picker step did not scroll and stranded the test on Settings. |
| 31 (`d29abbc`) | **PASS** (10 assertions, 0 failed); the whole CI run was green | Includes: app picker lists 18 apps without `QUERY_ALL_PACKAGES`; Quick Connect inside **Japan** in 22 s; disconnect stayed down 20 s; Best Connect named a winner; no crash. First PASS on the cleaned manifest (5 reachable components). |

(Run numbers in the `emulator-results` branch are GitHub's run numbers, so they can differ from the labels used in older notes.)

Two PASS and one INCONCLUSIVE out of three runs with real assertions is **not** a reliability figure; live volunteers vary from run to run, and the one INCONCLUSIVE used a country with a single relay.

## 4b. Compatibility matrix (CI emulators, live VPN Gate)
Release run #48 (`f95296a`, the v1.0.0 commit); full numbers and history in `docs/PERFORMANCE.md`, per-device screenshots on the
`compat-results` branch.

| Device | Verdict | Quick Connect | Best Connect |
|---|---|---|---|
| Android 16 phone (release gate) | PASS | connected (Japan) | done |
| Android 16 foldable | PASS | 23 s (Japan) | 4:16 |
| Android 13 tablet | PASS | 23 s (Japan) | 5:19 |
| Android 10, 320 dp, 200% font | PASS | 19 s (Indonesia) | 3:07 |
| Android 8.0 phone | PASS | 18 s (Japan) | 3:37 |
| Android 7.0 phone | PASS | 17 s (Japan) | 2:32 |
| Android 6.0 phone (installs the release-re-signed APK) | PASS | 19 s (Japan) | 3:56 |
| Android TV 11 (32-bit x86) | **INCONCLUSIVE** | 25 s (Japan) | did not finish in 26 min: suspected stall, `docs/CI.md` section 3 |

The job of an INCONCLUSIVE device still shows green in the Actions list; read the verdict, not the tick.

The Quick Connect times in this table are the test script's, measured from the tap, and include its own screen reading and scrolling.
Since run 61 the report also gives the app's own time ("Connected to ... in N s"), which in run 62 was 4-9 s on seven of the eight devices.

## 5. Test matrix
* Engine unit tests (JVM): **172** on `main` (171 in v1.0.4), all passing. Added during hardening: persistence 7, pool/failure reasons 8+5, record summary 7, tls-auth probe 6.
* Real OpenVPN in CI: relay-identity 7/7 (OpenVPN 2.7.0, runs 19-23). tls-auth probe: 4/4 locally on 2.6.19 and **passed in CI (run 23, OpenVPN 2.7.0)** after its first CI run failed for a harness reason (the step ran Gradle as a different user than the previous root-owned step, and hid the error; fixed in `cfc4508`).
* Live OpenVPN against VPN Gate (workflow `vpngate-check`): see section 3.
* Emulator UI assertions: section 4.
* Documentation: README, PLAN.md (status table and dated notes on every superseded passage), SECURITY, DIRECTORY, AUDIT and RELEASE_SIGNING were updated to match; the plan's original text is kept and annotated.
* Not covered: country picker with zero or stale directory in the UI (engine state logic is unit-tested, the screens are not), worldwide search, Quick Settings tile, notification actions, process recreation with the VPN up and Always-on VPN (tried once on a local emulator, not in CI), network switching, screen-off, Doze, split tunnelling, IPv6/DNS leaks, downloading and installing an update (done twice by the maintainer, U7 (b)), TalkBack.

## 6. Physical-device testing
The full plan, with procedures, pass criteria, evidence to collect and a results table, is [docs/MANUAL_QA.md](MANUAL_QA.md).
**Status: started. Only U7 (a) and (b), the in-app updates to v1.0.3 and v1.0.4, have been reported; everything else is NOT RUN.**

## 7. Deferred, by priority
1. Physical-device testing (`docs/MANUAL_QA.md`), then fix what it finds.
2. Release-gate hardening and CI speed-ups (`docs/CI.md`), after approval.
3. Dependency locking and a vulnerability scan (needs network access to advisory databases), if the maintainer wants them.
4. Mirror of upstream sources for GPL.
5. tls-crypt-aware probe (no live relay uses it today, so low value).
6. Backlog E. Future platforms are research notes only (`docs/FUTURE.md`).

Done since this list was first written: the Best Connect per-test deadline (v1.0.1, completed in v1.0.3), connection details lost when
the app's process was killed (C8, v1.0.1), in-app licence notices (v1.0.2).
