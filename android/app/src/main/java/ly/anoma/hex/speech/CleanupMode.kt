package ly.anoma.hex.speech

internal enum class CleanupMode(val description: String, val usesQwen: Boolean = false) {
    Standard("Use the built-in Android rules."),
    Smart("Remove fillers and false starts with CleanupTagger v3.1."),
    Intelligent("Run Smart, then use the iPhone cleanup instructions and checks with Qwen.", true),
    Rambler("Run Smart, then let Qwen shorten and reorganize your wording.", true);

    companion object {
        fun saved(name: String?) = entries.find { it.name == name } ?: Smart
    }

    /** Null requests the formatter's usual Android rules. */
    fun applyTo(tag: () -> String?, rewrite: (String) -> String?): String? {
        if (this == Standard) return null
        val tagged = tag()?.takeIf { it.isNotBlank() } ?: return null
        return if (usesQwen) rewrite(tagged)?.takeIf { it.isNotBlank() } ?: tagged else tagged
    }
}
