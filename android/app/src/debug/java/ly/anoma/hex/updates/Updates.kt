package ly.anoma.hex.updates

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.FileProvider
import kotlinx.coroutines.flow.MutableStateFlow
import ly.anoma.hex.Card
import ly.anoma.hex.Entry
import ly.anoma.hex.Rule
import ly.anoma.hex.Toggle
import ly.anoma.hex.keyboard.StripNotice
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

internal class DevPlusApkProvider : FileProvider()

internal class DevPlusUpdateJob : JobService() {
    private var running: AtomicBoolean? = null
    override fun onStartJob(params: JobParameters): Boolean {
        val active = AtomicBoolean(true)
        running = active
        return Updates.background(applicationContext, active) { retry ->
            if (active.compareAndSet(true, false)) jobFinished(params, retry)
        }
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running?.set(false)
        return true
    }
}

/** Dev Plus only. No update network or disk work on the keyboard thread. */
internal object Updates {
    private const val INTERVAL = 6 * 3_600_000L
    private const val JOB = 8421
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "Hex Dev Plus updates") }
    private val status = MutableStateFlow("Check GitHub for a newer signed build.")
    private val release = MutableStateFlow<DevPlusBuild?>(null)
    private val ready = MutableStateFlow(false)
    private val busy = MutableStateFlow(false)
    private fun prefs(c: Context) = c.getSharedPreferences("dev-plus-updates", Context.MODE_PRIVATE)
    private fun automatic(c: Context) = prefs(c).getBoolean("auto", false)

    private fun schedule(app: Context) {
        val scheduler = app.getSystemService(JobScheduler::class.java) ?: return
        if (!automatic(app)) scheduler.cancel(JOB)
        else if (scheduler.getPendingJob(JOB) == null) {
            scheduler.schedule(JobInfo.Builder(JOB, ComponentName(app, DevPlusUpdateJob::class.java))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_UNMETERED)
                .setPeriodic(INTERVAL).setPersisted(true).build())
        }
    }

    fun appOpened(context: Context) {
        val app = context.applicationContext
        if (!automatic(app)) return
        runCatching { schedule(app) }
        val age = System.currentTimeMillis() - prefs(app).getLong("checked", 0)
        if (age !in 0 until INTERVAL) check(app)
        else if (!ready.value) check(app, cached = true)
    }

    @Suppress("UNUSED_PARAMETER")
    fun keyboardShown(context: Context, secure: Boolean, show: (StripNotice?) -> Unit) = Unit

    fun background(app: Context, active: AtomicBoolean, done: (Boolean) -> Unit) =
        automatic(app) && check(app, active = active, done = done)

    private fun check(app: Context, manual: Boolean = false, cached: Boolean = false,
                      active: AtomicBoolean = AtomicBoolean(true), done: (Boolean) -> Unit = {}): Boolean {
        if (!busy.compareAndSet(false, true)) return false
        worker.execute {
            var retry = false
            try {
                if (!active.get() || (!manual && !automatic(app))) return@execute
                val saved = prefs(app)
                val text = if (cached) saved.getString("latest", null) ?: return@execute else {
                    status.value = "Checking GitHub…"
                    DevPlusChannel.latest()
                }
                val build = requireNotNull(DevPlusBuild.parse(text))
                if (!active.get() || (!manual && !automatic(app))) return@execute
                if (!cached) saved.edit().putLong("checked", System.currentTimeMillis()).putString("latest", text).apply()
                val (code, signer) = DevPlusChannel.installed(app)
                val state = build.state(code, signer, System.currentTimeMillis())
                ready.value = false
                release.value = build.takeIf { state == DevPlusBuild.State.AVAILABLE }
                DevPlusApk.prune(app, release.value)
                when (state) {
                    DevPlusBuild.State.WRONG_KEY -> status.value = "This install uses a different signing certificate."
                    DevPlusBuild.State.CURRENT -> status.value = "This Dev Plus build is current."
                    DevPlusBuild.State.EXPIRED -> status.value = "The GitHub Actions download expired."
                    DevPlusBuild.State.AVAILABLE -> {
                        status.value = "A newer build is available."
                        if (build.published && DevPlusApk.verified(app, build)) markReady()
                        else if (build.published && automatic(app) && DevPlusApk.unmetered(app)) {
                            download(app, build) { active.get() && automatic(app) && DevPlusApk.unmetered(app) }
                        }
                    }
                }
            } catch (_: Exception) {
                retry = true
                status.value = if (manual || automatic(app)) "Update failed. Check your connection and free space, then retry."
                    else "Automatic downloads are off."
            } finally {
                busy.value = false
                done(retry)
            }
        }
        return true
    }

    private fun markReady() {
        ready.value = true
        status.value = "Signed update verified. Tap Install to confirm in Android."
    }

    private fun download(app: Context, build: DevPlusBuild, allowed: () -> Boolean) {
        check(allowed())
        status.value = "Downloading Dev Plus…"
        var last = -1L
        DevPlusApk.fetch(app, build) { bytes, total ->
            val mb = bytes / 1_000_000
            if (mb != last) {
                check(allowed())
                last = mb
                status.value = if (total > 0) "Downloading ${bytes * 100 / total}% · $mb MB" else "Downloading $mb MB"
            }
        }
        markReady()
    }

    private fun tap(context: Context, build: DevPlusBuild) {
        val app = context.applicationContext
        fun open(intent: Intent) {
            try { context.startActivity(intent) }
            catch (_: Exception) { Toast.makeText(context, "Could not open Android installer or browser.", Toast.LENGTH_LONG).show() }
        }
        if (!build.published) {
            open(Intent(Intent.ACTION_VIEW, Uri.parse(build.link)))
            return
        }
        if (ready.value && !app.packageManager.canRequestPackageInstalls()) {
            status.value = "Allow installs from Hex Dev Plus, then return and tap Install."
            open(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}")))
            return
        }
        if (!busy.compareAndSet(false, true)) return
        val install = ready.value
        worker.execute {
            try {
                if (!install) download(app, build) { true }
                else {
                    status.value = "Verifying update…"
                    if (!DevPlusApk.verified(app, build)) {
                        ready.value = false
                        status.value = "Missing or invalid APK. Download again."
                        return@execute
                    }
                    val uri = FileProvider.getUriForFile(app, "${app.packageName}.updates", DevPlusApk.file(app, build))
                    markReady()
                    app.mainExecutor.execute {
                        open(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                    }
                }
            } catch (_: Exception) {
                status.value = "Could not download or verify this update. Please retry."
            } finally { busy.value = false }
        }
    }

    @Composable fun SettingsCard() {
        val app = LocalContext.current.applicationContext
        var enabled by remember { mutableStateOf(automatic(app)) }
        val note by status.collectAsState()
        val checking by busy.collectAsState()
        Card {
            Toggle("Dev Plus updates", "Check GitHub about every six hours. Download signed APKs automatically on unmetered networks. You confirm installation.",
                enabled, noteLines = 7) { value ->
                prefs(app).edit().putBoolean("auto", value).apply()
                enabled = value
                runCatching { schedule(app) }
                if (enabled) check(app)
                else status.value = "Automatic downloads are off."
            }
            Rule()
            Entry("Check for updates", note, "Check", if (checking) null else ({ check(app, manual = true) }), noteLines = 5)
        }
        UpdateCard()
    }

    @Composable fun HomeCard() = UpdateCard()

    @Composable private fun UpdateCard() {
        val item by release.collectAsState()
        val build = item ?: return
        val context = LocalContext.current
        val downloaded by ready.collectAsState()
        val waiting by busy.collectAsState()
        val note by status.collectAsState()
        val action = when {
            !build.published -> "GitHub"
            downloaded -> "Install"
            else -> "Download"
        }
        Card {
            Entry("Dev Plus ${build.version}", when {
                !build.published -> "Open the older build on GitHub. Sign in if prompted."
                downloaded || waiting -> note
                else -> "$note Tap Download to use your current connection, including mobile data."
            }, action, if (waiting) null else ({ tap(context, build) }), titleLines = 2, noteLines = 7)
        }
    }
}
