package io.github.geniusdevam.vpnapp.engine

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UpdatesTest {
    private fun res(name: String) = javaClass.classLoader.getResource(name)!!.readText()
    /** GitHub's real API response for v1.0.1 (trimmed to the fields the app reads) and its real SHA256SUMS. */
    private val release = Updates.parseRelease(res("github-release-v1.0.1.json"))
    private val sums = Updates.parseSums(res("SHA256SUMS-v1.0.1"))
    private val cert = Updates.RELEASE_CERT_SHA256
    private val arm64 = listOf("arm64-v8a", "armeabi-v7a", "armeabi")

    @Test fun `reads the real v1_0_1 release`() {
        assertEquals("v1.0.1", release.tag)
        assertEquals(7, release.assets.size)
        assertEquals(1056L, Updates.versionCodeFromNotes(release.notes)) // "App version 1.0.1056-o2"
        assertEquals(5, sums.size)
        assertEquals("fb9f8a6e827270ece07efe3be3d1ef5727fcf58907c2713b47aa7ea856908afd", sums["VPN-App.apk"])
        assertEquals(sums["VPN-App.apk"], release.asset("VPN-App.apk")!!.sha256) // GitHub's digest agrees
    }

    @Test fun `an older install is offered the release, for its own processor type`() {
        val d = Updates.decide(release, null, sums, installedCode = 1048, installedCertSha256 = cert, supportedAbis = arm64)
        assertIs<Updates.Decision.Available>(d)
        assertEquals(1056L, d.versionCode)
        assertEquals("VPN-App-arm64-v8a.apk", d.apk.name)
        assertEquals("9d36873679b6a76e9677883f698a5001b60e3e97dd0fefa10d7cd531aa799743", d.sha256)
        // unknown processor type: the universal APK
        val u = Updates.decide(release, null, sums, 1048, cert, listOf("riscv64"))
        assertIs<Updates.Decision.Available>(u)
        assertEquals("VPN-App.apk", u.apk.name)
    }

    @Test fun `same version is up to date, a newer development build says so`() {
        val same = Updates.decide(release, null, sums, 1056, cert, arm64)
        assertIs<Updates.Decision.UpToDate>(same)
        assertTrue(!same.installedIsNewer)
        val dev = Updates.decide(release, null, sums, 1060, "someotherkey", arm64)
        assertIs<Updates.Decision.UpToDate>(dev)
        assertTrue(dev.installedIsNewer)
    }

    @Test fun `a copy signed with another key is told to reinstall, never offered a download`() {
        val d = Updates.decide(release, null, sums, 1048, "e73acd75265ca67ef3fb295538c49a8a81be0b122bacf72006f46691fe0efae4", arm64)
        assertIs<Updates.Decision.NotOfficialBuild>(d)
        assertIs<Updates.Decision.NotOfficialBuild>(Updates.decide(release, null, sums, 1048, null, arm64))
    }

    @Test fun `missing or contradictory checksums refuse the update`() {
        assertIs<Updates.Decision.Invalid>(Updates.decide(release, null, null, 1048, cert, arm64))
        val tampered = sums + ("VPN-App-arm64-v8a.apk" to "0".repeat(64)) // disagrees with GitHub's digest
        assertIs<Updates.Decision.Invalid>(Updates.decide(release, null, tampered, 1048, cert, arm64))
        val noArm = sums - "VPN-App-arm64-v8a.apk"
        assertIs<Updates.Decision.Invalid>(Updates.decide(release, null, noArm, 1048, cert, arm64))
        val noVersion = release.copy(notes = "no version here")
        assertIs<Updates.Decision.Invalid>(Updates.decide(noVersion, null, sums, 1048, cert, arm64))
    }

    @Test fun `update_json wins over the notes and must agree with the checksums`() {
        val m = Updates.parseManifest("""{"tag":"v1.0.1","versionCode":1056,"files":{"VPN-App-arm64-v8a.apk":"${sums["VPN-App-arm64-v8a.apk"]}"}}""")
        val ok = Updates.decide(release.copy(notes = ""), m, sums, 1048, cert, arm64)
        assertIs<Updates.Decision.Available>(ok)
        val wrongTag = m.copy(tag = "v9.9.9")
        assertIs<Updates.Decision.Invalid>(Updates.decide(release, wrongTag, sums, 1048, cert, arm64))
        val wrongHash = m.copy(files = mapOf("VPN-App-arm64-v8a.apk" to "1".repeat(64)))
        assertIs<Updates.Decision.Invalid>(Updates.decide(release, wrongHash, sums, 1048, cert, arm64))
        assertEquals(1057L, Updates.versionCodeFromNotes("- App version 1.0.2 (build 1057), built from"))
    }

    @Test fun `reads the real v1_0_2 release and its update_json, the first release with one`() {
        val rel = Updates.parseRelease(res("github-release-v1.0.2.json"))
        val man = Updates.parseManifest(res("update-v1.0.2.json"))
        val s = Updates.parseSums(res("SHA256SUMS-v1.0.2"))
        assertEquals("v1.0.2", rel.tag)
        assertEquals(8, rel.assets.size) // 5 APKs, SHA256SUMS, VPN-App.apk.sha256, update.json
        assertEquals(1064L, Updates.versionCodeFromNotes(rel.notes)) // "App version 1.0.2-o2 (build 1064)"
        assertEquals("v1.0.2", man.tag)
        assertEquals(1064L, man.versionCode)
        assertEquals(s, man.files) // update.json, SHA256SUMS and GitHub's digests all agree
        s.forEach { (name, sha) -> assertEquals(sha, rel.asset(name)!!.sha256) }
        // what a v1.0.2 install will see once v1.0.3 exists is exercised by the other tests; here, the published data itself:
        val older = Updates.decide(rel, man, s, installedCode = 1060, installedCertSha256 = cert, supportedAbis = arm64)
        assertIs<Updates.Decision.Available>(older)
        assertEquals("VPN-App-arm64-v8a.apk", older.apk.name)
        assertEquals("e3fb40c849cb2c0ef2eaf6305d02bfd67170eaf795f33eb6b6308475a9746404", older.sha256)
        val file = Updates.DownloadedFile(older.sha256, older.apk.size, "io.github.geniusdevam.vpnapp", 1064, listOf(cert))
        assertNull(Updates.verifyDownload(older, file, "io.github.geniusdevam.vpnapp", 1060, cert))
        val same = Updates.decide(rel, man, s, 1064, cert, arm64)
        assertIs<Updates.Decision.UpToDate>(same)
        assertTrue(!same.installedIsNewer)
    }

    @Test fun `without GitHub's API, update_json and SHA256SUMS alone drive the same offer`() {
        val man = Updates.parseManifest(res("update-v1.0.2.json"))
        val s = Updates.parseSums(res("SHA256SUMS-v1.0.2"))
        val rel = Updates.releaseFromManifest(man)
        assertEquals("v1.0.2", rel.tag)
        assertEquals("https://github.com/GeniusDevam/VPN-App/releases/tag/v1.0.2", rel.pageUrl)
        assertEquals(5, rel.assets.size) // the APKs update.json lists
        val d = Updates.decide(rel, man, s, installedCode = 1060, installedCertSha256 = cert, supportedAbis = arm64)
        assertIs<Updates.Decision.Available>(d)
        assertEquals("https://github.com/GeniusDevam/VPN-App/releases/download/v1.0.2/VPN-App-arm64-v8a.apk", d.apk.url)
        assertEquals("e3fb40c849cb2c0ef2eaf6305d02bfd67170eaf795f33eb6b6308475a9746404", d.sha256)
        assertEquals(-1L, d.apk.size) // unknown without the API: the checksum covers it
        val file = Updates.DownloadedFile(d.sha256, 17224953, "io.github.geniusdevam.vpnapp", 1064, listOf(cert))
        assertNull(Updates.verifyDownload(d, file, "io.github.geniusdevam.vpnapp", 1060, cert))
        assertNotNull(Updates.verifyDownload(d, file.copy(sha256 = "0".repeat(64)), "io.github.geniusdevam.vpnapp", 1060, cert))
        // the checksum list is still required, and must agree with update.json
        assertIs<Updates.Decision.Invalid>(Updates.decide(rel, man, null, 1060, cert, arm64))
        assertIs<Updates.Decision.Invalid>(Updates.decide(rel, man, s + ("VPN-App-arm64-v8a.apk" to "1".repeat(64)), 1060, cert, arm64))
        assertIs<Updates.Decision.UpToDate>(Updates.decide(rel, man, s, 1064, cert, arm64))
    }

    /** Exactly what a phone running v1.0.3 (build 1072) sees when it checks after v1.0.4 was published (the real files). */
    @Test fun `a v1_0_3 install is offered the real v1_0_4 for its processor type`() {
        val man = Updates.parseManifest(res("update-v1.0.4.json"))
        val s = Updates.parseSums(res("SHA256SUMS-v1.0.4"))
        val rel = Updates.releaseFromManifest(man)
        assertEquals(s, man.files)
        val d = Updates.decide(rel, man, s, installedCode = 1072, installedCertSha256 = cert, supportedAbis = arm64)
        assertIs<Updates.Decision.Available>(d)
        assertEquals("v1.0.4", d.tag)
        assertEquals(1083L, d.versionCode)
        assertEquals("https://github.com/GeniusDevam/VPN-App/releases/download/v1.0.4/VPN-App-arm64-v8a.apk", d.apk.url)
        assertEquals("75cf19421efe8c851357e362e4824b12d412b7719d397a5be3331b4d19fae18b", d.sha256)
        val file = Updates.DownloadedFile(d.sha256, 17237241, "io.github.geniusdevam.vpnapp", 1083, listOf(cert))
        assertNull(Updates.verifyDownload(d, file, "io.github.geniusdevam.vpnapp", 1072, cert))
        assertIs<Updates.Decision.UpToDate>(Updates.decide(rel, man, s, 1083, cert, arm64))
    }

    /** Exactly what a phone running v1.0.2 (build 1064) sees when it checks after v1.0.3 was published (the real files). */
    @Test fun `a v1_0_2 install is offered the real v1_0_3 for its processor type`() {
        val man = Updates.parseManifest(res("update-v1.0.3.json"))
        val s = Updates.parseSums(res("SHA256SUMS-v1.0.3"))
        val rel = Updates.releaseFromManifest(man)
        assertEquals(s, man.files)
        val d = Updates.decide(rel, man, s, installedCode = 1064, installedCertSha256 = cert, supportedAbis = arm64)
        assertIs<Updates.Decision.Available>(d)
        assertEquals("v1.0.3", d.tag)
        assertEquals(1072L, d.versionCode)
        assertEquals("https://github.com/GeniusDevam/VPN-App/releases/download/v1.0.3/VPN-App-arm64-v8a.apk", d.apk.url)
        assertEquals("68e7c5db6ef16afc11fdbf3922471b869bb9da6605f868962bc4c9c01d7aef2e", d.sha256)
        val file = Updates.DownloadedFile(d.sha256, 17233145, "io.github.geniusdevam.vpnapp", 1072, listOf(cert))
        assertNull(Updates.verifyDownload(d, file, "io.github.geniusdevam.vpnapp", 1064, cert))
        assertIs<Updates.Decision.UpToDate>(Updates.decide(rel, man, s, 1072, cert, arm64))
    }

    @Test fun `tags and file names from downloaded text never shape a URL they should not`() {
        val man = Updates.parseManifest(res("update-v1.0.2.json"))
        for (bad in listOf("v1.0.2/../../evil", "1.0.2", "v1.0", "v1.0.2?x=1", "v1.0.2#", "../v1.0.2", "")) {
            assertFailsWith<IllegalArgumentException>(bad) { Updates.releaseFromManifest(man.copy(tag = bad)) }
        }
        assertFailsWith<IllegalArgumentException> { Updates.releaseFromManifest(man.copy(tag = null)) }
        val odd = man.copy(files = man.files + mapOf("../x.apk" to "a".repeat(64), "a/b.apk" to "b".repeat(64), ".hidden" to "c".repeat(64)))
        assertEquals(man.files.keys.sorted(), Updates.releaseFromManifest(odd).assets.map { it.name })
        assertFailsWith<IllegalArgumentException> { Updates.downloadUrl("v1.0.2", "../SHA256SUMS") }
        assertEquals("https://github.com/GeniusDevam/VPN-App/releases/download/v1.0.2/SHA256SUMS", Updates.downloadUrl("v1.0.2", Updates.SUMS))
    }

    @Test fun `a downloaded file is installed only if every property checks out`() {
        val offer = Updates.decide(release, null, sums, 1048, cert, arm64) as Updates.Decision.Available
        val good = Updates.DownloadedFile(offer.sha256, offer.apk.size, "io.github.geniusdevam.vpnapp", 1056, listOf(cert))
        fun check(f: Updates.DownloadedFile, installedCert: String? = cert) =
            Updates.verifyDownload(offer, f, "io.github.geniusdevam.vpnapp", 1048, installedCert)
        assertNull(check(good))
        assertNotNull(check(good.copy(sha256 = "0".repeat(64))))
        assertNotNull(check(good.copy(size = good.size - 1)))
        assertNotNull(check(good.copy(packageName = "com.example.evil")))
        assertNotNull(check(good.copy(versionCode = 1055)))
        assertNotNull(check(good.copy(versionCode = null)))
        assertNotNull(check(good.copy(signerCertSha256 = listOf("ab".repeat(32)))))
        assertNotNull(check(good.copy(signerCertSha256 = listOf(cert, "ab".repeat(32)))))
        assertNotNull(check(good.copy(signerCertSha256 = emptyList())))
        assertNotNull(check(good, installedCert = "ab".repeat(32)))
    }
}
