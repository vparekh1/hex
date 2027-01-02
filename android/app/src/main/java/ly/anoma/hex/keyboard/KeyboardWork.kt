package ly.anoma.hex.keyboard

/** Only main-thread aggregate counts for Labs. No text, identifiers, URLs or timestamps.
 * Capture a snapshot on the main thread before the synthetic tests begin. */
internal object KeyboardWork {
    var previews = 0L
    var skippedAtLift = 0L
    var trailExpirations = 0L
    var trailRests = 0L
    var thumbnails = 0L
    var thumbnailRequests = 0L
    var animations = 0L
    var animationRequests = 0L
    var pauses = 0L

    fun snapshot() = """
        Keyboard activity since process start · counts only
        Swipe previews started $previews · eligible previews skipped at lift $skippedAtLift
        Trail expiry callbacks $trailExpirations · stationary tails left idle $trailRests
        Clipboard thumbnails requested $thumbnailRequests of $thumbnails tiles
        GIF previews requested $animationRequests of $animations tiles · offscreen pauses $pauses
        Zero means no activity observed. Counts measure work, not battery life.
    """.trimIndent()
}
