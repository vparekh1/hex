package ly.anoma.hex.updates

import org.junit.Assert.*
import org.junit.Test

class DevPlusUpdateTest {
    private val signer = "a".repeat(64)
    private val record = """
        {"version":"0.2.4-dev-plus.6","version_code":11,
         "run_id":53070199887,"artifact_id":18374760619,
         "download":"https://github.com/vparekh1/hex/actions/runs/53070199887/artifacts/18374760619",
         "signer_sha256":"$signer","sha256":"${"b".repeat(64)}","expires_at":"2027-01-15T01:52:04Z"}
    """.trimIndent()

    private val artifact by lazy { requireNotNull(DevPlusBuild.parse(record)) }
    private val release by lazy { record.replaceFirst("{", "{\"release\":\"${artifact.url}\",") }

    @Test fun onlyNewerSignedBuildsAreOfferedAndOnlyMatchingReleasesCanInstall() {
        assertEquals(53070199887L, artifact.run)
        val durable = requireNotNull(DevPlusBuild.parse(release))
        for (build in listOf(artifact, durable)) {
            val kind = if (build.published) "release" else "artifact"
            assertEquals(kind, DevPlusBuild.State.AVAILABLE, build.state(10, signer, artifact.expires - 1))
            for (code in listOf(11L, 12L))
                assertEquals("$kind installed=$code", DevPlusBuild.State.CURRENT, build.state(code, signer, 1))
            val otherKey = "c".repeat(64)
            assertEquals(kind, DevPlusBuild.State.WRONG_KEY, build.state(10, otherKey, 1))
            val apk = ApkIdentity("ly.anoma.hex.devplus", 11, build.version, signer)
            fun valid(item: ApkIdentity, code: Long = 10) = build.matches(apk.name, code, signer, item)
            assertEquals("$kind direct install", build === durable, valid(apk))
            assertFalse("$kind same version", valid(apk, 11))
            for (mismatch in listOf(apk.copy(name = "ly.anoma.hex"), apk.copy(version = "wrong"),
                apk.copy(code = 12), apk.copy(signer = otherKey)))
                assertFalse("$kind $mismatch", valid(mismatch))
        }
        assertEquals(DevPlusBuild.State.EXPIRED, artifact.state(10, signer, artifact.expires))
        assertEquals(DevPlusBuild.State.AVAILABLE, durable.state(10, signer, Long.MAX_VALUE))
    }

    @Test fun rejectUnexpectedLinksAndBadMetadata() {
        for (invalid in listOf("{}", record.take(70), record.replace("github.com", "example.org"),
            record.replace("/artifacts/1", "/artifacts/2"), record.replace("-dev-plus.", "-preview."),
            record.replace(signer, "a"), record.replace("2027-01", "2027-13"),
            release.replace("releases/download", "releases/elsewhere"))) {
            assertNull(invalid, DevPlusBuild.parse(invalid))
        }
    }

    @Test fun onlyAllowGithubAssetRedirects() {
        val host = "release-assets.githubusercontent.com"
        assertTrue(DevPlusApk.allowedRedirect(java.net.URI("https://$host/path").toURL()))
        for (url in listOf("http://$host/path", "https://$host.example.org/path",
            "https://bad@$host/path", "https://$host:8443/path"))
            assertFalse(url, DevPlusApk.allowedRedirect(java.net.URI(url).toURL()))
    }

    @Test fun rejectDamagedAndOversizedDownloads() {
        val bytes = "test APK".toByteArray()
        val digest = DevPlusChannel.hex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes))
        val out = java.io.ByteArrayOutputStream()
        DevPlusApk.transfer(bytes.inputStream(), out, digest, -1)
        assertArrayEquals(bytes, out.toByteArray())
        for (size in listOf(0, 1, 20, Long.MAX_VALUE)) {
            assertThrows("declared bytes=$size", IllegalArgumentException::class.java) {
                DevPlusApk.transfer(bytes.inputStream(), null, digest, size)
            }
        }
        bytes[0] = 0
        assertThrows(IllegalArgumentException::class.java) {
            DevPlusApk.transfer(bytes.inputStream(), null, digest, bytes.size.toLong())
        }
    }
}
