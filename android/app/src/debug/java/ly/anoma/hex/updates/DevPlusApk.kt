package ly.anoma.hex.updates

import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.URL
import java.security.MessageDigest
import javax.net.ssl.HttpsURLConnection

/** Private, evictable files. The installer gets read access to one verified APK. */
internal object DevPlusApk {
    private const val LIMIT = 512L * 1024 * 1024
    private fun directory(c: Context) = File(c.cacheDir, "devplus-updates")
    fun file(c: Context, build: DevPlusBuild) = File(directory(c), "${build.sha256}.apk")
    fun unmetered(c: Context) =
        c.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered == false

    fun prune(c: Context, keep: DevPlusBuild?) {
        val current = keep?.let { file(c, it) }
        directory(c).listFiles()?.filter { it != current }?.forEach { it.delete() }
    }

    fun allowedRedirect(url: URL) = url.protocol == "https" && url.userInfo == null &&
        url.port in listOf(-1, 443) && url.host == "release-assets.githubusercontent.com"

    private fun connection(build: DevPlusBuild): HttpsURLConnection {
        require(build.published)
        var url = URL(build.url)
        repeat(3) {
            val conn = url.openConnection() as HttpsURLConnection
            try {
                conn.instanceFollowRedirects = false
                conn.connectTimeout = 15_000
                conn.readTimeout = 30_000
                conn.useCaches = false
                conn.setRequestProperty("User-Agent", "HexDevPlusUpdater/2")
                conn.setRequestProperty("Accept-Encoding", "identity")
                when (conn.responseCode) {
                    200 -> return conn
                    301, 302, 303, 307, 308 -> {
                        url = URL(requireNotNull(conn.getHeaderField("Location")))
                        require(allowedRedirect(url))
                    }
                    else -> throw IOException("Release unavailable")
                }
            } catch (e: Exception) {
                conn.disconnect()
                throw e
            }
            conn.disconnect()
        }
        throw IOException("Too many redirects")
    }

    fun transfer(input: InputStream, output: OutputStream?, expected: String, length: Long,
                 progress: (Long) -> Unit = {}) {
        require(length == -1L || length in 1..LIMIT)
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(128 * 1024)
        var size = 0L
        while (true) {
            val n = input.read(buffer)
            if (n < 0) break
            size += n
            require(size <= LIMIT)
            progress(size)
            digest.update(buffer, 0, n)
            output?.write(buffer, 0, n)
        }
        require(size > 0 && (length < 0 || length == size))
        require(DevPlusChannel.hex(digest.digest()) == expected)
    }

    private fun verifyPackage(c: Context, build: DevPlusBuild, apk: File) {
        val (code, signer) = DevPlusChannel.installed(c)
        val info = requireNotNull(c.packageManager.getPackageArchiveInfo(
            apk.absolutePath, PackageManager.GET_SIGNING_CERTIFICATES))
        require(build.matches(c.packageName, code, signer, ApkIdentity(info.packageName, info.longVersionCode,
            info.versionName, DevPlusChannel.certificate(info))))
    }

    fun verified(c: Context, build: DevPlusBuild): Boolean {
        val apk = file(c, build)
        if (!apk.isFile) return false
        return try {
            apk.inputStream().use { transfer(it, null, build.sha256, apk.length()) }
            verifyPackage(c, build, apk)
            true
        } catch (_: Exception) {
            apk.delete()
            false
        }
    }

    fun fetch(c: Context, build: DevPlusBuild, progress: (Long, Long) -> Unit) {
        val root = directory(c)
        check(root.isDirectory || root.mkdirs())
        val partial = File(root, "download.tmp.apk")
        val http = connection(build)
        try {
            val length = http.contentLengthLong
            if (length > root.usableSpace) throw IOException("Insufficient space")
            http.inputStream.use { input ->
                partial.outputStream().use { out ->
                    transfer(input, out, build.sha256, length) { progress(it, length) }
                }
            }
            verifyPackage(c, build, partial)
            check(partial.renameTo(file(c, build)))
        } finally {
            http.disconnect()
            partial.delete()
        }
    }
}
