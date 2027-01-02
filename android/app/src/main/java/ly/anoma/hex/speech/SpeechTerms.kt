package ly.anoma.hex.speech

/** Single-word alternatives that exist as whole pieces in Parakeet. A pair
 * is eligible only if both words competed at the same acoustic frame. */
internal val speechPairs = listOf("their" to "there", "than" to "then", "were" to "where",
    "from" to "form", "some" to "sum", "well" to "will", "with" to "which",
    "far" to "for", "off" to "of", "as" to "has", "an" to "and", "in" to "on"
).flatMap { (a, b) -> listOf(a to b, b to a) }.toMap()

private val acronym = Regex("[A-Z]{3,6}s?")
internal fun technical(value: String): Boolean = acronym.matches(value) ||
    value.length in 4..32 && value.all { it in 'A'..'Z' || it in 'a'..'z' } &&
    value.any(Char::isLowerCase) && value.drop(1).any(Char::isUpperCase)
internal fun variants(value: String): List<String> = if (acronym.matches(value)) {
    val base = value.removeSuffix("s")
    listOf(base, base + "s")
} else listOf(value)
