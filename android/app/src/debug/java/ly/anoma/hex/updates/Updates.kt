package ly.anoma.hex.updates

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.flow.MutableStateFlow
import ly.anoma.hex.Card
import ly.anoma.hex.Entry
import ly.anoma.hex.Rule
import ly.anoma.hex.Toggle
import ly.anoma.hex.keyboard.StripNotice
import java.util.concurrent.Executors

/** Dev Plus only. Checks run outside the keyboard and never include input or settings. */
internal object Updates {
    private const val INTERVAL = 6 * 3_600_000L
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "Hex Dev Plus updates") }
    private val status = MutableStateFlow("Check GitHub for a newer signed build.")
    private val release = MutableStateFlow<DevPlusBuild?>(null)
    private val busy = MutableStateFlow(false)
    private fun prefs(c: Context) = c.getSharedPreferences("dev-plus-updates", Context.MODE_PRIVATE)
    private fun automatic(c: Context) = prefs(c).getBoolean("auto", false)

    fun appOpened(context: Context) {
        val app = context.applicationContext
        val saved = prefs(app)
        if (!automatic(app)) return
        val age = System.currentTimeMillis() - saved.getLong("checked", 0)
        if (age !in 0 until INTERVAL) check(app, false)
        else if (release.value == null) saved.getString("latest", null)?.let { text ->
            worker.execute { runCatching { show(app, text) } }
        }
    }

    @Suppress("UNUSED_PARAMETER")
    fun keyboardShown(context: Context, secure: Boolean, show: (StripNotice?) -> Unit) = Unit

    private fun show(app: Context, text: String) {
        val build = requireNotNull(DevPlusBuild.parse(text))
        val (code, signer) = DevPlusChannel.installed(app)
        release.value = null
        status.value = when (build.state(code, signer, System.currentTimeMillis())) {
            DevPlusBuild.State.WRONG_KEY -> "This install uses a different signing certificate."
            DevPlusBuild.State.CURRENT -> "This Dev Plus build is current."
            DevPlusBuild.State.EXPIRED -> "The latest GitHub download expired. Check again after the next build."
            DevPlusBuild.State.AVAILABLE -> {
                release.value = build
                "A signed update is available on the home screen."
            }
        }
    }

    private fun check(app: Context, manual: Boolean) {
        if (!busy.compareAndSet(false, true)) return
        status.value = "Checking GitHub…"
        worker.execute {
            try {
                val text = DevPlusChannel.latest()
                if (manual || automatic(app)) {
                    show(app, text)
                    prefs(app).edit().putLong("checked", System.currentTimeMillis()).putString("latest", text).apply()
                }
            } catch (_: Exception) {
                status.value = "Could not verify the latest build. Check your connection and try again."
            } finally { busy.value = false }
        }
    }

    @Composable fun SettingsCard() {
        val app = LocalContext.current.applicationContext
        var enabled by remember { mutableStateOf(automatic(app)) }
        val note by status.collectAsState()
        val checking by busy.collectAsState()
        Card {
            Toggle("Dev Plus updates", "Automatically check GitHub when you open Hex, at most once every six hours.",
                enabled, noteLines = 4) { value ->
                prefs(app).edit().putBoolean("auto", value).apply()
                enabled = value
                if (enabled) check(app, false)
                else status.value = "Automatic checks are off."
            }
            Rule()
            Entry("Check for updates", note, "Check", if (checking) null else ({ check(app, true) }), noteLines = 4)
        }
        UpdateCard()
    }

    @Composable fun HomeCard() = UpdateCard()

    @Composable private fun UpdateCard() {
        val item by release.collectAsState()
        val build = item ?: return
        val context = LocalContext.current
        Card {
            Entry("Dev Plus ${build.version}", "Open the signed APK on GitHub. Sign in if prompted, then confirm the update in Android.",
                "Update", {
                    try { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(build.link))) }
                    catch (_: Exception) { Toast.makeText(context, "No browser available.", Toast.LENGTH_SHORT).show() }
                }, titleLines = 2, noteLines = 5)
        }
    }
}
