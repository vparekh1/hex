package ly.anoma.hex.speech

internal enum class CleanupMode(val description: String, val usesS1: Boolean = false) {
    Standard("Use the built-in Android rules."),
    Smart("Remove fillers and false starts with CleanupTagger v3.1."),
    Intelligent("Run Smart, then use S1-mini to fix punctuation, false starts and spoken corrections.", true),
    Rambler("Run Smart and S1-mini, then trim repeated sentences while keeping your wording.", true);

    companion object {
        fun saved(name: String?) = entries.find { it.name == name } ?: Smart
    }

    /** Null requests the formatter's usual Android rules. */
    fun applyTo(tag: () -> String?, rewrite: (String) -> String?): String? {
        if (this == Standard) return null
        val tagged = tag()?.takeIf { it.isNotBlank() } ?: return null
        return if (usesS1) rewrite(tagged)?.takeIf { it.isNotBlank() } ?: tagged else tagged
    }
}
