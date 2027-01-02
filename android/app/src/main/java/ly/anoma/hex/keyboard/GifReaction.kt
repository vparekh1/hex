package ly.anoma.hex.keyboard

/** Only a fixed search term can leave the keyboard, after an explicit tap.
 * Offline terms also match the tags in the bundled reaction pack. */
internal enum class GifReaction(val emoji: String, val search: String, val offline: String = search, vararg val phrases: String) {
    Celebration("🎉", "congratulations", "celebrate", "congrats", "congratulations", "congratz", "we did it", "you did it"),
    Birthday("🎂", "happy birthday", "party", "happy birthday", "happy bday", "hbd"),
    Cheers("🥂", "cheers", "cheers", "cheers", "happy new year"),
    Excited("🥳", "excited", "excited", "yay", "yayy", "woohoo", "so excited", "lets go", "let's go"),
    Applause("👏", "applause", "good job", "well done", "good job", "great job", "nailed it", "bravo"),
    Laugh("😂", "laughing", "laugh", "lol", "lmao", "lmfao", "rofl", "haha", "hahaha", "so funny"),
    Thanks("🙏", "thank you", "thank you", "thanks", "thank you", "thanks a lot", "thank you so much", "thx"),
    Love("❤️", "love you", "love", "love you", "love u", "love it", "love this", "xoxo"),
    Hugs("🤗", "hugs", "hugs", "hugs", "sending hugs", "big hug"),
    Miss("🥺", "miss you", "miss you", "miss you", "miss u"),
    Cute("😍", "cute", "cute", "aww", "awww", "so cute", "adorable"),
    Surprise("😮", "surprised", "surprise", "wow", "omg", "oh my god", "no way"),
    Sorry("😔", "sorry", "sorry", "sorry", "so sorry", "my bad"),
    Oops("😬", "oops", "oops", "oops", "uh oh", "awkward"),
    Facepalm("🤦", "facepalm", "ugh", "facepalm", "smh", "ugh"),
    Night("😴", "good night", "good night", "good night", "goodnight", "sweet dreams"),
    Hello("👋", "hello", "hello", "hello", "hey there", "good morning"),
    Bye("👋", "goodbye", "bye", "bye", "goodbye", "see you later", "see ya");

    companion object {
        private val byPhrase = buildMap {
            for (reaction in GifReaction.entries) for (phrase in reaction.phrases) put(phrase, reaction)
        }

        /** Match the last one to four whole words, longest first. Never cross a line,
         * match part of an address or use a predicted word the user hasn't entered. */
        fun match(before: String): GifReaction? {
            val tail = before.takeLast(48).trimEnd(' ', '.', '!', '?', ',', '…').substringAfterLast('\n')
                .lowercase().replace('’', '\'')
            var end = tail.length
            var result: GifReaction? = null
            repeat(4) {
                if (end <= 0) return result
                val start = tail.lastIndexOf(' ', end - 1) + 1
                if (tail.substring(start, end) in negations) return null
                byPhrase[tail.substring(start)]?.let { result = it }
                end = start - 1
            }
            return result
        }

        private val negations = setOf("not", "never", "don't", "didn't", "isn't", "wasn't", "can't")
    }
}
