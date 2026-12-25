#!/usr/bin/env bash
# Prepares the Gradle build tree: pinned ics-openvpn checkout + this repo's overlay.
# Used by CI and for local builds:  tools/prepare.sh && (cd build-tree && ./gradlew :main:assembleSkeletonOvpn2Release)
set -euo pipefail
ROOT="$(cd "$(dirname "$0")/.." && pwd)"
REF="$(tr -d '[:space:]' < "$ROOT/tools/ICS_OPENVPN_REF")"
BUILD="${BUILD_DIR:-$ROOT/build-tree}"

if [ ! -d "$BUILD/.git" ]; then
  git clone --filter=blob:none -q https://github.com/schwabe/ics-openvpn "$BUILD"
fi
git -C "$BUILD" fetch -q origin "$REF" 2>/dev/null || true
git -C "$BUILD" checkout -q -f "$REF"
git -C "$BUILD" submodule sync -q
git -C "$BUILD" submodule update --init --recursive --depth 1 --jobs 8 -q

# 1. Overlay app files (sources, resources, manifests) onto the upstream :main module.
[ -d "$ROOT/app/overlay" ] && cp -a "$ROOT/app/overlay/." "$BUILD/main/" || true

# 2. Engine sources (pure Kotlin, also unit-tested standalone in ./engine) are compiled into the app.
if [ -d "$ROOT/engine/src/main/kotlin" ]; then
  mkdir -p "$BUILD/main/src/main/java"
  cp -a "$ROOT/engine/src/main/kotlin/." "$BUILD/main/src/main/java/"
fi

# 3. Extra Gradle configuration appended to upstream's build file (idempotent).
if ! grep -q "VPNAPP_EXTRA_BEGIN" "$BUILD/main/build.gradle.kts"; then
  { echo; cat "$ROOT/tools/extra.gradle.kts"; } >> "$BUILD/main/build.gradle.kts"
fi
# The Compose compiler plugin is applied in the :main module's plugins block.
if ! grep -q "kotlin.plugin.compose" "$BUILD/main/build.gradle.kts"; then
  sed -i '0,/alias(libs.plugins.android.application)/s//alias(libs.plugins.android.application)\n    id("org.jetbrains.kotlin.plugin.compose") version "2.4.10"/' "$BUILD/main/build.gradle.kts"
fi
# Gradle's default heap is too small once Compose is in the build (packaging ran out of memory intermittently).
if ! grep -q "org.gradle.jvmargs" "$BUILD/gradle.properties"; then
  printf '\norg.gradle.jvmargs=-Xmx4g -XX:MaxMetaspaceSize=1g\nkotlin.daemon.jvmargs=-Xmx2g\n' >> "$BUILD/gradle.properties"
fi
# 4. Two upstream helpers call Android 11/13 APIs and are only ever called behind a matching version check, but Lint does not
#    follow a check into a private method, so it reports them as NewApi errors. Annotating them with @RequiresApi states that
#    invariant, and Lint then verifies every caller instead of skipping the check. (Both files already import RequiresApi.)
annotate() { # file, exact method signature line, annotation
  local f="$BUILD/main/src/main/java/de/blinkt/openvpn/core/$1"
  if ! grep -qF -- "$3" "$f"; then
    grep -qxF -- "$2" "$f" || { echo "prepare.sh: upstream changed, '$2' not found in $1" >&2; exit 1; }
    python3 -I -c 'import sys; f,sig,ann=sys.argv[1:]; s=open(f).read(); open(f,"w").write(s.replace(sig+"\n", ann+"\n"+sig+"\n", 1))' "$f" "$2" "$3"
  fi
}
annotate OpenVPNService.java "    private void installRoutesExcluded(Builder builder, NetworkSpace routes)" \
  "    @RequiresApi(Build.VERSION_CODES.TIRAMISU) // vpnapp: both callers are inside SDK_INT >= TIRAMISU"
annotate StatusListener.java "    private void logExitNotification(ApplicationExitInfo aei, String s) {" \
  "    @RequiresApi(Build.VERSION_CODES.R) // vpnapp: only called from the @RequiresApi(R) method above"
# 5. Upstream's VPN service skips startForeground() when the app already shows any notification ("assume all our notifications are
#    foreground"). This app shows its own progress notification during Quick/Best Connect, so when a test connection is stopped and
#    the next one started at once, the service was started with startForegroundService(), never went foreground, was stopped, and
#    Android killed the app (RemoteServiceException, CI run 54, Android 13 tablet during Best Connect). Always going foreground on
#    start is what upstream's own comment intends; showNotification() just re-posts the same notification when it already is.
replace_line() { # file, exact line, replacement
  local f="$BUILD/main/src/main/java/de/blinkt/openvpn/core/$1"
  if ! grep -qF -- "$3" "$f"; then
    grep -qxF -- "$2" "$f" || { echo "prepare.sh: upstream changed, '$2' not found in $1" >&2; exit 1; }
    python3 -I -c 'import sys; f,a,b=sys.argv[1:]; s=open(f).read(); open(f,"w").write(s.replace(a+"\n", b+"\n", 1))' "$f" "$2" "$3"
  fi
}
replace_line OpenVPNService.java \
  "        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.M  || (!foregroundNotificationVisible())) {" \
  "        if (true) { // vpnapp: always go foreground on start (see tools/prepare.sh, step 5)"
# 6. Upstream keeps a copy of the engine's log (server addresses, connection times) in the app's cache folder, unencrypted, so that its
#    own log window survives a restart. This app has no such window, and what it stores is meant to be encrypted: no copy is written.
replace_line StatusListener.java \
  "                    VpnStatus.initLogCache(mCacheDir);" \
  "                    // vpnapp: the log is kept in memory only (see tools/prepare.sh, step 6)"
echo "build tree ready: $BUILD @ $REF"
