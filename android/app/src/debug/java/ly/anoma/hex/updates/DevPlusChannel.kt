package ly.anoma.hex.updates

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

/** All URLs are derived locally from the public Dev Plus build record. */
internal data class DevPlusBuild(val version: String, val code: Long, val run: Long, val artifact: Long,
                                val sha256: String, val signer: String, val expires: Long, val published: Boolean) {
    val link get() = "https://github.com/vparekh1/hex/actions/runs/$run/artifacts/$artifact"

    val url get() = "https://github.com/vparekh1/hex/releases/download/dev-plus-$code-$artifact/Hex-Dev-Plus.apk"

    fun matches(packageName: String, installedCode: Long, installedSigner: String, apk: ApkIdentity) =
        published && packageName == "ly.anoma.hex.devplus" && apk.name == packageName && apk.code == code &&
            code > installedCode && apk.version == version && apk.signer == installedSigner && signer == installedSigner

    enum class State { WRONG_KEY, CURRENT, EXPIRED, AVAILABLE }

    fun state(installedCode: Long, certificate: String, now: Long): State = when {
        signer != certificate -> State.WRONG_KEY
        code <= installedCode -> State.CURRENT
        !published && expires <= now -> State.EXPIRED
        else -> State.AVAILABLE
    }

    companion object {
        private val digest = Regex("[a-f0-9]{64}")
        fun parse(text: String): DevPlusBuild? = runCatching {
            val json = JSONObject(text)
            val item = DevPlusBuild(json.getString("version"), json.getLong("version_code"),
                json.getLong("run_id"), json.getLong("artifact_id"), json.getString("sha256"),
                json.getString("signer_sha256"), java.time.Instant.parse(json.getString("expires_at")).toEpochMilli(),
                json.has("release"))
            require(item.code in 1..2100000000L && item.artifact > 0 && item.run > 0)
            require(item.version.matches(Regex("[0-9a-zA-Z.+_-]{1,64}-dev-plus[.][0-9]{1,12}")))
            require(digest.matches(item.sha256) && digest.matches(item.signer))
            require(json.getString("download") == item.link)
            if (item.published) require(json.getString("release") == item.url)
            item
        }.getOrNull()
    }
}

internal data class ApkIdentity(val name: String, val code: Long, val version: String?, val signer: String)

internal object DevPlusChannel {
    const val FEED = "https://raw.githubusercontent.com/vparekh1/hex/hex-builds/hex-dev-plus-latest.json"

    fun latest(): String {
        val http = URL(FEED).openConnection() as HttpsURLConnection
        try {
            http.connectTimeout = 15_000
            http.readTimeout = 20_000
            http.instanceFollowRedirects = false
            http.useCaches = false
            http.setRequestProperty("User-Agent", "HexDevPlusUpdater/1")
            if (http.responseCode != 200) throw IOException("Update feed unavailable")
            val out = ByteArrayOutputStream()
            http.inputStream.use { input ->
                val bytes = ByteArray(4096)
                while (true) {
                    val n = input.read(bytes)
                    if (n < 0) break
                    if (out.size() + n > 256 * 1024) throw IOException("Oversized build record")
                    out.write(bytes, 0, n)
                }
            }
            return out.toByteArray().decodeToString(throwOnInvalidSequence = true)
        } finally { http.disconnect() }
    }

    fun installed(c: Context): Pair<Long, String> {
        val info = c.packageManager.getPackageInfo(c.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        return info.longVersionCode to certificate(info)
    }

    fun certificate(info: PackageInfo): String {
        val cert = requireNotNull(info.signingInfo?.apkContentsSigners?.singleOrNull())
        return hex(MessageDigest.getInstance("SHA-256").digest(cert.toByteArray()))
    }

    fun hex(data: ByteArray) = data.joinToString("") { "%02x".format(it) }
}
