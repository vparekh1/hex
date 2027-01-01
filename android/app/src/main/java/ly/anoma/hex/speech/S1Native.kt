package ly.anoma.hex.speech

internal object S1Native {
    private external fun supportsDotProduct(): Boolean

    init {
        if (android.app.Application.getProcessName().endsWith(":s1_vk")) {
            System.loadLibrary("hexs1_vk")
        } else {
            val optimized = try {
                System.loadLibrary("hexs1_features")
                supportsDotProduct().also { if (it) System.loadLibrary("hexs1_dot") }
            } catch (_: UnsatisfiedLinkError) { false }
            if (!optimized) System.loadLibrary("hexs1")
            android.util.Log.d("HexDevPlus", "S1-mini CPU dotprod=$optimized")
        }
    }
    external fun configureVulkan(cache: ByteArray, probe: Boolean)
    external fun vulkanStatus(): String
    external fun load(path: ByteArray): Boolean
    external fun run(prompt: ByteArray, millis: Int, prepare: Boolean = false): ByteArray?
    external fun abort()
    external fun release()
}
