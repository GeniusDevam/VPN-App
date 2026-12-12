package io.github.geniusdevam.vpnapp.engine

import org.json.JSONObject

/**
 * In-app updates: which release is newer, which file to download, and whether a downloaded file may be installed.
 * Pure logic (no Android, no network), so every rule is unit-tested; the app does the I/O (update/Updater.kt).
 *
 * Trust model: an update is installed only if ALL of these hold for the downloaded file:
 *  - its SHA-256 equals the release's SHA256SUMS entry (and GitHub's own asset digest, and update.json, when present);
 *  - it is this app (same package name), with exactly the version code the release announced, newer than the installed one;
 *  - it is signed by the project's release key ([RELEASE_CERT_SHA256], the value published in the README), and the installed app
 *    is signed by that same key (Android would refuse anything else anyway; checking first gives a clear message).
 * A copy of the app signed with another key (a CI or development build) is never offered an update it could not install.
 */
object Updates {
    const val REPO = "GeniusDevam/VPN-App"
    const val LATEST_RELEASE_API = "https://api.github.com/repos/$REPO/releases/latest"
    const val RELEASES_PAGE = "https://github.com/$REPO/releases/latest"
    /**
     * The latest release's update.json, through GitHub's release downloads rather than its API. The API allows 60 unauthenticated
     * requests per hour per address, which people sharing a VPN Gate relay's address (and CI) run into; downloads have no such limit.
     */
    const val LATEST_MANIFEST_URL = "https://github.com/$REPO/releases/latest/download/update.json"
    /** SHA-256 of the project's permanent release-signing certificate (README, docs/RELEASE_SIGNING.md). */
    const val RELEASE_CERT_SHA256 = "0838262d4e4d35da8527a5555c90552221b07db3804d17966e273f2fe1e5998a"
    const val UNIVERSAL_APK = "VPN-App.apk"
    const val SUMS = "SHA256SUMS"
    const val MANIFEST = "update.json"
    /** A release APK is about 17-40 MB; anything far larger is not one of ours. */
    const val MAX_APK_BYTES = 150L * 1024 * 1024

    private val HEX64 = Regex("^[0-9a-f]{64}$")

    data class Asset(val name: String, val url: String, val size: Long, val sha256: String?)

    data class Release(
        val tag: String,
        val pageUrl: String,
        val notes: String,
        val assets: List<Asset>,
    ) {
        fun asset(name: String): Asset? = assets.firstOrNull { it.name == name }
    }

    /** What a release says about itself in update.json (releases from v1.0.2 on publish one). */
    data class Manifest(val tag: String?, val versionCode: Long, val files: Map<String, String>)

    /** Parses GitHub's "latest release" API response. Throws on malformed input. */
    fun parseRelease(json: String): Release {
        val o = JSONObject(json)
        val tag = o.getString("tag_name")
        val arr = o.optJSONArray("assets")
        val assets = ArrayList<Asset>()
        if (arr != null) for (i in 0 until arr.length()) {
            val a = arr.getJSONObject(i)
            val digest = a.optString("digest", "").removePrefix("sha256:").lowercase().takeIf { HEX64.matches(it) }
            assets.add(Asset(a.getString("name"), a.getString("browser_download_url"), a.optLong("size", -1), digest))
        }
        return Release(tag, o.optString("html_url", RELEASES_PAGE), o.optString("body", ""), assets)
    }

    fun parseManifest(json: String): Manifest {
        val o = JSONObject(json)
        val files = HashMap<String, String>()
        o.optJSONObject("files")?.let { f -> f.keys().forEach { k -> f.getString(k).lowercase().takeIf { HEX64.matches(it) }?.let { files[k] = it } } }
        return Manifest(o.optString("tag").ifEmpty { null }, o.getLong("versionCode"), files)
    }

    private val TAG_RE = Regex("""^v\d{1,4}\.\d{1,4}\.\d{1,4}$""")
    private val FILE_RE = Regex("""^[A-Za-z0-9._-]{1,100}$""")

    /** A release file's download address. The tag and name are checked first, since they come from downloaded text. */
    fun downloadUrl(tag: String, name: String): String {
        require(TAG_RE.matches(tag)) { "not a release tag" }
        require(FILE_RE.matches(name) && !name.startsWith(".")) { "not a release file name" }
        return "https://github.com/$REPO/releases/download/$tag/$name"
    }

    /**
     * A release as described by its own update.json, for when GitHub's API is not used (see [LATEST_MANIFEST_URL]). It lacks what only
     * the API provides: file sizes, GitHub's per-file digests and the notes. Nothing depends on those: the downloaded file must still
     * match SHA256SUMS and update.json (both required here), carry the announced version, and be signed with the release key.
     */
    fun releaseFromManifest(manifest: Manifest): Release {
        val tag = manifest.tag ?: throw IllegalArgumentException("update.json names no release")
        val assets = manifest.files.keys.sorted().filter { FILE_RE.matches(it) && !it.startsWith(".") }
            .map { Asset(it, downloadUrl(tag, it), size = -1, sha256 = null) }
        return Release(tag, "https://github.com/$REPO/releases/tag/$tag", notes = "", assets = assets)
    }

    /** `<sha256>  <file>` lines, as written by sha256sum. */
    fun parseSums(text: String): Map<String, String> = text.lineSequence().mapNotNull { line ->
        val m = Regex("""^([0-9a-fA-F]{64})\s+\*?(\S+)\s*$""").find(line.trim()) ?: return@mapNotNull null
        m.groupValues[2] to m.groupValues[1].lowercase()
    }.toMap()

    /**
     * The version code of a release that has no update.json (v1.0.1 and earlier): its notes say "App version 1.0.1056-o2" (versionName
     * 1.0.<versionCode>) or, from v1.0.2 on, "(build 1057)".
     */
    fun versionCodeFromNotes(notes: String): Long? {
        Regex("""\(build (\d{3,9})\)""").find(notes)?.let { return it.groupValues[1].toLong() }
        Regex("""App version 1\.0\.(\d{4,9})""").find(notes)?.let { return it.groupValues[1].toLong() }
        return null
    }

    /** The smallest APK that runs on this device: the build for its preferred processor type, else the universal APK. */
    fun pickApk(release: Release, supportedAbis: List<String>): Asset? {
        for (abi in supportedAbis) release.asset("VPN-App-$abi.apk")?.let { return it }
        return release.asset(UNIVERSAL_APK)
    }

    sealed interface Decision {
        /** Nothing newer. [installedIsNewer]: this build is newer than the latest release (a development build). */
        data class UpToDate(val tag: String, val releaseCode: Long, val installedIsNewer: Boolean) : Decision
        data class Available(val tag: String, val versionCode: Long, val apk: Asset, val sha256: String, val pageUrl: String) : Decision
        /** A newer release exists, but this copy is signed with another key, so Android would refuse to install it over this one. */
        data class NotOfficialBuild(val tag: String, val pageUrl: String) : Decision
        data class Invalid(val reason: String) : Decision
    }

    /**
     * @param installedCertSha256 SHA-256 of the installed app's signing certificate (null if it could not be read).
     * @param sums parsed SHA256SUMS of the release (required: without it nothing can be verified).
     */
    fun decide(
        release: Release,
        manifest: Manifest?,
        sums: Map<String, String>?,
        installedCode: Long,
        installedCertSha256: String?,
        supportedAbis: List<String>,
    ): Decision {
        val code = manifest?.versionCode ?: versionCodeFromNotes(release.notes)
            ?: return Decision.Invalid("The latest release (${release.tag}) does not say which version it is.")
        if (manifest?.tag != null && manifest.tag != release.tag) return Decision.Invalid("The release's update.json names another release.")
        if (code <= installedCode) return Decision.UpToDate(release.tag, code, installedIsNewer = code < installedCode)
        if (installedCertSha256?.lowercase() != RELEASE_CERT_SHA256) return Decision.NotOfficialBuild(release.tag, release.pageUrl)
        val apk = pickApk(release, supportedAbis) ?: return Decision.Invalid("The latest release (${release.tag}) has no APK for this device.")
        if (apk.size > MAX_APK_BYTES) return Decision.Invalid("The release file is unexpectedly large.")
        if (sums == null) return Decision.Invalid("The latest release (${release.tag}) has no checksum list, so its files cannot be verified.")
        val expected = sums[apk.name] ?: return Decision.Invalid("${apk.name} is missing from the release's checksum list.")
        // Every source that states the file's hash must agree.
        if (apk.sha256 != null && apk.sha256 != expected) return Decision.Invalid("GitHub's checksum of ${apk.name} differs from the release's checksum list.")
        manifest?.files?.get(apk.name)?.let { if (it != expected) return Decision.Invalid("update.json and the checksum list disagree about ${apk.name}.") }
        return Decision.Available(release.tag, code, apk, expected, release.pageUrl)
    }

    /** What the downloaded file turned out to be (read from the file by the app). */
    data class DownloadedFile(
        val sha256: String,
        val size: Long,
        val packageName: String?,
        val versionCode: Long?,
        /** SHA-256 of every signing certificate the package carries. */
        val signerCertSha256: List<String>,
    )

    /** Null when the file may be installed; otherwise why not. */
    fun verifyDownload(
        offer: Decision.Available,
        file: DownloadedFile,
        expectedPackage: String,
        installedCode: Long,
        installedCertSha256: String?,
    ): String? = when {
        file.sha256.lowercase() != offer.sha256 -> "The downloaded file does not match the release's checksum. It was deleted; nothing was installed."
        offer.apk.size >= 0 && file.size != offer.apk.size -> "The download is incomplete. Nothing was installed; try again."
        file.packageName != expectedPackage -> "The downloaded file is not VPN App. Nothing was installed."
        file.versionCode == null || file.versionCode != offer.versionCode -> "The downloaded file is not the announced version. Nothing was installed."
        file.versionCode <= installedCode -> "The downloaded file is not newer than this version. Nothing was installed."
        file.signerCertSha256.size != 1 -> "The downloaded file is not signed by exactly one key. Nothing was installed."
        file.signerCertSha256[0].lowercase() != RELEASE_CERT_SHA256 -> "The downloaded file is not signed with the project's release key. Nothing was installed."
        installedCertSha256?.lowercase() != RELEASE_CERT_SHA256 -> "This copy of the app is not signed with the release key, so the update cannot replace it."
        else -> null
    }
}
