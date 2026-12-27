# VPN App

A free VPN app for Android with two ways to connect, each with its own country choice:

- **Quick Connect** finds a fast server and connects, in 35 seconds or less (usually a few seconds). It compares response times of a sample, so the pick is an estimate.
- **Best Connect** takes its time: it probes every server in the chosen country, speed-tests the most promising ones through real tunnels, re-tests the leaders, and connects to the fastest it measured.
- **Worldwide search** (optional, you start it explicitly) samples every country and speed-tests a shortlist. It can take up to 45 minutes and uses data and battery, and it says how much of the network it actually covered.

Servers are the free, volunteer-run relays of the [VPN Gate](https://www.vpngate.net) project (University of Tsukuba, Japan).

## Install on your phone

**Current release: [v1.0.4](https://github.com/GeniusDevam/VPN-App/releases/tag/v1.0.4)** (25 December 2026): fixes from a code audit.
With Always-on VPN, the app now looks after a VPN that Android starts by itself after a reboot, and switches servers if needed. The VPN
engine's saved profile is encrypted too. The app leaves the VPN alone when you start another VPN app, tells you when the VPN has ended
by itself, keeps "Report & avoid" after a restart, and no longer loses its server list at every restart on Android 6 to 8
([docs/STATUS.md](docs/STATUS.md)). v1.0.3 (21 December) had fixes from an external review; v1.0.2 (11 December) added in-app updates;
v1.0.1 (3 December) the connection-stability work ([docs/STABILITY.md](docs/STABILITY.md)). Signed with the project's permanent
signing key, like every release since v1.0.0.

1. On your Android phone, open this link: **[Download VPN-App.apk](https://github.com/GeniusDevam/VPN-App/releases/latest/download/VPN-App.apk)**
   (always the newest release; this exact version: [v1.0.4/VPN-App.apk](https://github.com/GeniusDevam/VPN-App/releases/download/v1.0.4/VPN-App.apk)).
   Already have an earlier version? On v1.0.2 or v1.0.3, use Settings > App > Check for updates; on v1.0.0 or v1.0.1, install this over it.
   Nothing to uninstall.
2. When the download finishes, tap **Open**.
3. If Android asks, allow your browser to **install unknown apps** (one-time switch), go back, and tap **Install**.
4. Open **VPN App**, read the short privacy notice, and tap **Quick Connect**. Android shows a one-time "Connection request" for VPN access: tap **OK**.

Updates: from v1.0.2 on, open **Settings > App > Check for updates**. The app downloads the new version for your phone's processor
type, checks it against the release's checksums and the project's signing key, and opens Android's install screen (Android always asks
you to confirm the first time). v1.0.0 and v1.0.1 have no such button: open the download link again and install over the top, once.
Your settings are kept, because every release from v1.0.0 on is signed with the same key.

> **Installed a build from before v1.0.0? Uninstall it first.** Earlier builds (including the former `latest` release, build #17, now
> deleted) were signed with a key that was published in this repository, so anyone could have made a look-alike. Android will not
> install v1.0.0 over them ("App not installed" / `INSTALL_FAILED_UPDATE_INCOMPATIBLE`), and it should not: keep nothing signed with
> the old key. Uninstalling deletes that build's settings and server history; they cannot be carried over.

**Works on Android 6.0 or newer** (about 99% of Android devices in use), on every kind of processor (64- and 32-bit ARM, 64- and
32-bit x86) and on phones, small phones with large text, tablets, foldables, Chromebooks and Android TV. `VPN-App.apk` is the one
to download: it contains all four processor types. Each release also lists four smaller files, one per processor type
(`VPN-App-arm64-v8a.apk` fits nearly every phone from the last eight years). Which devices were actually tested, and how: see
[Device support](#device-support).

## Verify the download (recommended)

| File (v1.0.4) | SHA-256 |
|---|---|
| `VPN-App.apk` | `f8206c9895b93ca9c26582c515af685598f06d578dd80581674ec6ee4b17ca38` |
| `VPN-App-arm64-v8a.apk` | `75cf19421efe8c851357e362e4824b12d412b7719d397a5be3331b4d19fae18b` |
| `VPN-App-armeabi-v7a.apk` | `58393f9b9c0c6fa4676570d8fc6589ac5ea94e890acdf603007f3d699650bdbb` |
| `VPN-App-x86.apk` | `c3ffe3231109a978c7e7e5c7f362bbe93729b30630c06cd0dc5b007ad349b504` |
| `VPN-App-x86_64.apk` | `5750ca6cfc8fc0f597058f5084489a65128fd1e07a5f6153c605ac8ef183f860` |

v1.0.4 is an immutable release: GitHub does not allow its files to be changed after publication. (Checksums of earlier releases are
in their release notes and `SHA256SUMS` files.)

Every release also lists these in `SHA256SUMS` and in its release notes. Three independent checks, on a computer:

1. **The file is the published one:** `sha256sum VPN-App.apk` (Windows PowerShell: `Get-FileHash VPN-App.apk -Algorithm SHA256`)
   must print the value above.
2. **It is signed by this project's key:** `apksigner verify --print-certs VPN-App.apk` (Android SDK build-tools) must report
   `Signer #1 certificate SHA-256 digest: 0838262d4e4d35da8527a5555c90552221b07db3804d17966e273f2fe1e5998a`. With only Java installed,
   `keytool -printcert -jarfile VPN-App.apk` shows the same certificate as `SHA256: 08:38:26:2D:...:99:8A`. Any other certificate:
   **do not install**.
3. **It was built by this repository's release workflow:** `gh attestation verify VPN-App.apk -R GeniusDevam/VPN-App` checks the
   build-provenance attestation (which workflow run and commit produced the file). It proves origin, not that the code is safe.

## Privacy: what encryption does and doesn't do

- Your traffic to the server is **encrypted** (modern ciphers only; weak ones are refused). Wi-Fi owners, your carrier and anyone on the network cannot read it.
- Everything the app stores on your phone (server list, settings, history) is **encrypted** with a key in the Android Keystore.
- The app has **no analytics, ads or trackers**.
- **But** each free server is run by an anonymous volunteer who can see which sites and addresses you connect to, and who can read any non-HTTPS traffic. VPN Gate states that it keeps connection logs for at least three months. Don't log in to banking or other important accounts through a free server, and use the Settings option to make such apps bypass the VPN.

## Known risks (read before relying on it)

- **Barely tested on a real phone.** The only results so far are the in-app updates from v1.0.2 to v1.0.3 and from v1.0.3 to v1.0.4 (Android 16), which the maintainer reports worked on their phone. Whether settings and server history were kept has not been checked. The rest of the physical-device plan ([docs/MANUAL_QA.md](docs/MANUAL_QA.md)) has not been run, so treat real-device behaviour as unverified. Every build is unit-tested (including the 35-second guarantee) and run in CI emulators against live VPN Gate servers: the Android 16 phone that gates releases, plus Android 6.0, 7.0, 8.0, a small phone at 200% font, a tablet, a foldable and Android TV (see [Device support](#device-support)). The emulator job reports **PASS, FAIL or INCONCLUSIVE** (the last means the live volunteer servers did not allow a verdict, and is never shown as success). In v1.0.4's release run, all eight emulators passed every check, including the country picker, a Quick Connect, a disconnect that stayed down, and a Best Connect with a named winner. In other runs some are INCONCLUSIVE, because a country with a single volunteer relay may simply not answer. Real-world behaviour on mobile data, when switching networks, over long sessions, with Always-on lockdown, for the worldwide search and after the app process is killed is **not tested**. Full matrix: [docs/STATUS.md](docs/STATUS.md).
- **"Strong only" finds no servers today.** All 96 relays in the latest live download declare AES-128-CBC; the setting exists for when that changes. The app only calls a cipher "verified" when the engine reported it; otherwise it says "not verified".
- **No kill switch by itself.** The app keeps its interface up while reconnecting, but only Android's *Always-on VPN* plus *Block connections without VPN* guarantees nothing leaks; the app cannot tell whether you enabled them. Details in docs/SECURITY.md.
- **Relay identity.** Servers must present a certificate for `opengw.net` from a trusted public CA. This stops impersonation by third parties and tampered lists; it does not make an individual volunteer trustworthy. Relays that don't meet it are skipped and counted in the Server list card.
- **The server list is partial by VPN Gate's design.** The app shows how many usable servers it has, not how many exist. Measured on 2026-11-05: one download holds about 96 OpenVPN servers (90 TCP, 6 UDP), almost all in Japan (53) and South Korea (31); most other countries have one. "Fastest in a country" is therefore only meaningful for a few countries.
- **Free servers are unreliable.** VPN Gate relays are volunteers' home PCs: they come and go hourly, many are slow, and some countries have few or none at a given moment. Quick Connect fails over to the next server automatically; if a country has no working server the app says so instead of silently picking another country.
- **Connections drop more often than on a paid VPN.** The relays end a session after 10 seconds without traffic, and give the phone a new VPN address on every reconnect, so a weak signal or a network switch restarts open downloads and calls. Since v1.0.1 the app reconnects within seconds, switches to another server in the same country if one stops working or keeps dropping (Settings > Stability), and ranks servers that drop lower. Details and measurements: [docs/STABILITY.md](docs/STABILITY.md).
- **Privacy is limited by the servers**, not by the app (see above).
- **Speed tests** use Cloudflare's public speed-test endpoints and use data (about 30 MB per server tested on Wi-Fi; far less on mobile data; figures are estimates). Their availability and terms can change.
- **Not included yet:** home-screen widget, app shortcuts, Always-on action, Tor mode, VPN Gate mirror support. See `PLAN.md`.
- **The Android layer has no unit tests**; it is checked by CI emulators and by hand on a local emulator. The engine has 172 unit tests plus real-OpenVPN tests for the certificate policy and the tls-auth probe, and a stability lab and live-relay blackout test (docs/STABILITY.md). A build is only meaningful if its Actions run is green.

## Device support

| | |
|---|---|
| Android versions | 6.0 (API 23) to 16 (API 36); the app targets the newest. Lint fails the build if code calls an API newer than 6.0 without a version check. On 6.0 and 7.0, which predate the Let's Encrypt roots, the app adds the two roots itself (pinned by fingerprint) for its own HTTPS requests. |
| Processors | arm64-v8a, armeabi-v7a, x86_64, x86. One build produces the universal APK and one APK per processor type; all are re-signed and published together. |
| Screens | Bottom navigation on phones; a side navigation rail and centred, width-limited content at 600 dp and wider (tablets, unfolded foldables, Chromebook windows, TV). Rotating, folding and resizing keep the current tab and open dialogs. Text up to 200% is supported on 320 dp phones. |
| TV | Appears in the TV launcher (leanback banner); touchscreen not required. Buttons, chips and list rows are standard focusable controls, but D-pad navigation itself has not been tested (the TV test taps the screen). |

Tested in CI emulators against live VPN Gate servers, on every build: Android 6.0, 7.0, 8.0 phones, a 320 dp Android 10 phone at 200%
font, an Android 13 tablet, an Android 16 foldable, Android TV 11 (32-bit x86) and the Android 16 phone that gates releases.
Results per device, with screenshots: the `compat-results` branch. Speed and memory figures: [docs/PERFORMANCE.md](docs/PERFORMANCE.md).
Emulators are not phones; see "Known risks".

## How it works

| Piece | What it does |
|---|---|
| `engine/` | Pure-Kotlin logic with unit tests: VPN Gate list parser, config sanitizer and relay-identity policy (volunteer configs are untrusted and rebuilt from an allowlist), the permanent server ledger, crash-safe ordered persistence, latency probes (including an HMAC-signed probe for tls-auth relays), the candidate-pool and failure-reason logic, the Quick, Best and worldwide search engines, the command coordinator. Randomized tests prove Quick Connect finishes within 35 s and that a disconnect can never be undone by older cleanup. |
| `app/overlay/` | The Android app (Jetpack Compose UI, encrypted storage, tunnel control), overlaid onto the [OpenVPN for Android](https://github.com/schwabe/ics-openvpn) engine at the commit pinned in `tools/ICS_OPENVPN_REF`. |
| `tools/prepare.sh` | Clones the pinned engine, overlays the app, and appends the build configuration. |
| `.github/workflows/ci.yml` | Runs the engine tests, real-OpenVPN tests (certificate policy, tls-auth probe), runs Lint's Android 6.0 API check, builds the universal and per-processor APKs, runs the Android 16 emulator test (PASS / FAIL / INCONCLUSIVE; FAIL blocks a release) and the device matrix (published on the `compat-results` branch) and, only if the release key secrets exist, publishes a versioned release with checksum and provenance. |
| `tools/` | `emulator-test.sh` (live UI assertions), `cert-policy-test.sh` and `probe-test.sh` (real OpenVPN), `vpngate-check.py` (live relays with and without the identity policy), `manifest-exports.py` (exported components of the built APK), release-key and result-redaction helpers. |
| `PLAN.md` | The original design plan. |

Build locally: `tools/prepare.sh && cd build-tree && ./gradlew :main:assembleSkeletonOvpn2Release` (needs the Android SDK and NDK).

## Signing key

| | Certificate SHA-256 | Status |
|---|---|---|
| **Release key** (since v1.0.0): `CN=VPN App release, O=GeniusDevam`, RSA 4096, valid until 2051 | `0838262d4e4d35da8527a5555c90552221b07db3804d17966e273f2fe1e5998a`<br>`08:38:26:2D:4E:4D:35:DA:85:27:A5:55:5C:90:55:22:21:B0:7D:B3:80:4D:17:96:6E:27:3F:2F:E1:E5:99:8A` | **Trusted.** Every official release is signed with it. |
| Old key, formerly committed as `tools/release.jks` | `e73acd75265ca67ef3fb295538c49a8a81be0b122bacf72006f46691fe0efae4` (`E7:3A:CD:75:...:FA:E4`) | **Compromised. Never trust an APK signed with it.** CI refuses to sign with it. |

Release builds are signed only by a protected CI job: the key lives only as secrets of the protected GitHub environment `release`
(required reviewer, version tags only), and ordinary builds, on any branch, are signed with a throw-away key and cannot read it. The
released APK is the one that was built and tested in the same run, re-signed; the release job refuses any certificate other than the
pinned one above. Design, limits and recovery procedures: [docs/RELEASE_SIGNING.md](docs/RELEASE_SIGNING.md).

## More documentation
[docs/STATUS.md](docs/STATUS.md) (project status and handoff: what is done, verified and pending), [docs/MANUAL_QA.md](docs/MANUAL_QA.md) (physical-device test plan), [docs/STABILITY.md](docs/STABILITY.md) (why connections dropped, what changed, measurements), [docs/PERFORMANCE_AUDIT.md](docs/PERFORMANCE_AUDIT.md) (performance audit), [docs/CI.md](docs/CI.md) (CI behaviour and optimisation proposals), [docs/FUTURE.md](docs/FUTURE.md) (future platform ideas, not planned work), [docs/PERFORMANCE.md](docs/PERFORMANCE.md) (speed, memory and size measurements), [docs/SECURITY.md](docs/SECURITY.md) (what is enforced and what is not, per finding), [docs/DIRECTORY.md](docs/DIRECTORY.md) (server list coverage, history and the 7-day rule, selection, measurement), [docs/AUDIT.md](docs/AUDIT.md) (dependencies and licences).

## License

Because it embeds OpenVPN for Android, this app is licensed under the **GNU GPL v2** (see `LICENSE`). OpenVPN for Android is © Arne Schwabe and contributors. Server list data is © the VPN Gate Academic Experiment. VPN use is restricted in some countries; you are responsible for following local law.
