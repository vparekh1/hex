package ly.anoma.hex.speech

internal enum class S1Engine(val label: String) {
    Cpu("CPU"), Vulkan("Vulkan"), Draft("Vulkan fast"), Hexagon("Hexagon NPU");

    fun profile(firmware: String) = "s1-q6-v2/$name/$firmware"

    companion object {
        fun verified(saved: String?, firmware: String) =
            entries.firstOrNull { it.profile(firmware) == saved } ?: Cpu
    }
}

internal object S1Native {
    private external fun supportsDotProduct(): Boolean
    private external fun supportsI8mm(): Boolean

    private fun loadCpu(): String {
        try {
            System.loadLibrary("hexs1_features")
            if (supportsDotProduct()) {
                if (supportsI8mm()) {
                    try {
                        System.loadLibrary("hexs1_i8mm")
                        return "I8MM"
                    } catch (_: UnsatisfiedLinkError) { /* Try the dot product build. */ }
                }
                System.loadLibrary("hexs1_dot")
                return "dot product"
            }
        } catch (_: UnsatisfiedLinkError) { /* Fall through to baseline ARM64. */ }
        System.loadLibrary("hexs1")
        return "ARM64"
    }

    val kernel = when (android.app.Application.getProcessName().substringAfterLast(':')) {
        "s1_vk" -> "Vulkan".also { System.loadLibrary("hexs1_vk") }
        "s1_htp" -> "Hexagon".also { System.loadLibrary("hexs1_htp") }
        else -> loadCpu()
    }

    external fun setup(threads: Int, draft: Boolean, dir: ByteArray?): Boolean
    external fun configureVulkan(cache: ByteArray, probe: Boolean)
    external fun vulkanStatus(): String
    external fun load(path: ByteArray): Boolean
    external fun run(prompt: ByteArray, millis: Int, prepare: Boolean = false): ByteArray?
    external fun abort()
    external fun release()
}
