package ly.anoma.hex.speech

import android.content.Context
import androidx.compose.runtime.Composable

/** The Qualcomm runtime, download and settings are exclusive to Dev Plus. */
@Suppress("UNUSED_PARAMETER")
internal object NpuSpeech {
    fun enabled(app: Context) = false
    fun disable(app: Context) {}
    fun refresh(app: Context) {}
    fun prepare(app: Context) {}
    fun decode(app: Context, pcm: ShortArray, count: Int, hints: List<String>, closeCall: ((String) -> Unit)?, cancelled: () -> Boolean): String? = null
    @Composable fun Settings(context: Context, fallbackReady: Boolean) {}
}
