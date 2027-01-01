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

    @Test fun onlyOfferNewerSignedBuildsBeforeExpiry() {
        val item = requireNotNull(DevPlusBuild.parse(record))
        assertEquals(53070199887L, item.run)
        assertEquals(DevPlusBuild.State.AVAILABLE, item.state(10, signer, item.expires - 1))
        assertEquals(DevPlusBuild.State.EXPIRED, item.state(10, signer, item.expires))
        assertEquals(DevPlusBuild.State.CURRENT, item.state(11, signer, 1))
        assertEquals(DevPlusBuild.State.CURRENT, item.state(12, signer, 1))
        assertEquals(DevPlusBuild.State.WRONG_KEY, item.state(10, "c".repeat(64), 1))
    }

    @Test fun rejectUnexpectedLinksAndBadMetadata() {
        for (invalid in listOf("{}", record.take(70), record.replace("github.com", "example.org"),
            record.replace("/artifacts/1", "/artifacts/2"), record.replace("-dev-plus.", "-preview."),
            record.replace(signer, "a"), record.replace("2027-01", "2027-13"))) {
            assertNull(DevPlusBuild.parse(invalid))
        }
    }

    @Test fun durableReleaseMustMatchTheInstalledAppAndFeed() {
        val old = requireNotNull(DevPlusBuild.parse(record))
        val text = record.replaceFirst("{", "{\"release\":\"${old.url}\",")
        val build = requireNotNull(DevPlusBuild.parse(text))
        assertEquals(DevPlusBuild.State.AVAILABLE, build.state(10, signer, Long.MAX_VALUE))
        assertNull(DevPlusBuild.parse(text.replace("releases/download", "releases/elsewhere")))
        val apk = ApkIdentity("ly.anoma.hex.devplus", 11, build.version, signer)
        fun valid(item: ApkIdentity, code: Long = 10) = build.matches(apk.name, code, signer, item)
        assertTrue(valid(apk))
        assertFalse(valid(apk, 11))
        assertFalse(valid(apk.copy(name = "ly.anoma.hex")))
        assertFalse(valid(apk.copy(version = "wrong")))
        assertFalse(valid(apk.copy(code = 12)))
        assertFalse(valid(apk.copy(signer = "c".repeat(64))))
    }

    @Test fun onlyAllowGithubAssetRedirects() {
        fun allows(url: String) = DevPlusApk.allowedRedirect(java.net.URL(url))
        assertTrue(allows("https://release-assets.githubusercontent.com/path"))
        assertFalse(allows("http://release-assets.githubusercontent.com/path"))
        assertFalse(allows("https://release-assets.githubusercontent.com.example.org/path"))
        assertFalse(allows("https://bad@release-assets.githubusercontent.com/path"))
        assertFalse(allows("https://release-assets.githubusercontent.com:8443/path"))
    }

    @Test fun rejectDamagedAndOversizedDownloads() {
        val bytes = "test APK".toByteArray()
        val digest = DevPlusChannel.hex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes))
        val out = java.io.ByteArrayOutputStream()
        DevPlusApk.transfer(bytes.inputStream(), out, digest, -1)
        assertArrayEquals(bytes, out.toByteArray())
        for (size in listOf(0, 1, 20, Long.MAX_VALUE)) {
            assertThrows(IllegalArgumentException::class.java) {
                DevPlusApk.transfer(bytes.inputStream(), null, digest, size)
            }
        }
        bytes[0] = 0
        assertThrows(IllegalArgumentException::class.java) {
            DevPlusApk.transfer(bytes.inputStream(), null, digest, bytes.size.toLong())
        }
    }
}
