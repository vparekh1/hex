package ly.anoma.hex.speech

internal object QwenNative {
    init { System.loadLibrary(if (android.app.Application.getProcessName().endsWith(":qwen_vk")) "hexqwen_vk" else "hexqwen") }
    external fun configureVulkan(cache: ByteArray, probe: Boolean)
    external fun vulkanStatus(): String
    external fun load(path: ByteArray): Boolean
    external fun run(prompt: ByteArray, millis: Int, prepare: Boolean = false): ByteArray?
    external fun abort()
    external fun release()
}
