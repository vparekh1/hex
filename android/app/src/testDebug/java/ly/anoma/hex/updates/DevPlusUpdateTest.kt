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
}
