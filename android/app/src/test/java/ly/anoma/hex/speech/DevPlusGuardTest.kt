package ly.anoma.hex.speech

import org.junit.Assert.*
import org.junit.Test

// Original iOS cases with the Dev Plus number policy and the truncation table.
class DevPlusGuardTest {
    @Test fun devPlusCleanup() {
        fun check(expected: Boolean, original: String, cleaned: String) {
            assertEquals("$original -> $cleaned", expected, TranscriptGuard.accept(original, cleaned))
        }
        check(true, "we should use cloud code on tuesday, no wait, wednesday", "We should use Claude Code on Wednesday.")
        check(true, "meet at ten on thursday and bring the notes", "Meet at ten on Thursday, and bring the notes.")
        check(true, "call me at 555 0100", "call me at 555 0101")
        check(true, "see you at ten", "see you at 10")
        check(false, "do not delete the file", "delete the file")
        check(false, "I don't think that is right", "I think that is right")
        check(false, "I will go tomorrow", "I will not go tomorrow")
        check(false, "ship it", "ship it ship it ship it ship it ship it ship it ship it ship it ship it ship it ship it ship it ship it ship it ship it ship it ship it ship it ship it ship it ship it ship it ship it ship it ship it ship it ship it ship it ship it ship it ")
        check(false, "", "")
        check(false, "ship it", "   ")
        check(false, "what time is the meeting", "The weather tomorrow will be sunny and warm.")
        check(true, "we should use cloud code on tuesday, no wait, wednesday", "We should use Claude Code on Wednesday.")
        check(true, "open get hub and cloud code", "Open GitHub and Claude Code.")
        check(true, "open the file in vs code", "Open the file in VS Code.")
        check(true, "i i think we should ship", "I think we should ship.")
        check(true, "we we should ship it", "We should ship it.")
        check(true, "i'll send it tomorrow, i mean, i'll send it today", "I'll send it today.")
        check(true, "i want, i mean, i need the report", "I need the report.")
        check(true, "i'll send it tomorrow, i mean, i'll send it today", "I'll send it today.")
        check(true, "i want, i mean, i need the report", "I need the report.")
        check(true, "send it on tuesday actually wednesday", "Send it on Wednesday.")
        check(true, "the the the build is broken", "The build is broken.")
        check(true, "ask cloud to review it and then ask cloud to merge it", "Ask Claude to review it and then ask Claude to merge it.")
        check(true, "i am going home", "I'm going home.")
        check(true, "we are ready", "We're ready.")
        check(true, "you are late", "You're late.")
        check(true, "i'm going home", "I am going home.")
        check(true, "i'd finished the report", "I had finished the report.")
        check(true, "i said tuesday, no wait, wednesday", "Wednesday.")
        check(true, "yes, ship it on friday", "Yes, ship it on Friday.")
        check(true, "no, do not delete the file", "No, do not delete the file.")
        check(true, "of course we should ship it", "Of course we should ship it.")
        check(true, "um yes ship it", "Yes, ship it.")
        check(true, "so okay let's go", "Okay, let's go.")
        check(true, "ok ship it", "Okay, ship it.")
        check(true, "hear is the doc", "Here is the doc.")
        check(true, "meet at 3 30", "Meet at 3:30.")
        check(true, "meet at 3:30", "Meet at 3:30.")
        check(false, "first send the quarterly report to the sales team and then ask them to review the numbers before friday because the board meeting moved up and we need everything signed off by thursday afternoon at the latest", "First send the quarterly report to the sales team.")
        check(false, "remind me to buy milk and eggs and bread on the way home from work", "Remind me to buy milk.")
        check(false, "can you find that article about the quarterly report and send it to me", "Send it to me.")
        check(false, "i think we should ship the new version on friday and then we can tell the customers about it", "I think we should ship.")
        check(false, "scratch that send the invoice to sarah instead of the whole finance team today", "Send the invoice to Sarah.")
        check(false, "we need to review the budget and the launch plan with the whole team before friday, actually let's do it monday", "Let's do it Monday.")
        check(false, "send the budget and the launch plan to the whole team, actually just to sarah", "Just to Sarah.")
        check(false, "please tell the team the budget review moved so we will have to wait until monday", "Until Monday.")
        check(false, "the team wants to delay the launch until march but i would rather we ship", "We ship.")
        check(false, "tell sarah the launch plan and the budget are ready for review, sorry for the delay", "For the delay.")

    }

    @Test fun bothModesAllowNumbersQuestionMarksAndColonsWhileKeepingTheOtherChecks() {
        for (ramble in listOf(false, true)) {
            fun accepts(a: String, b: String) = TranscriptGuard.checked(a, b, ramble) != null
            assertTrue(accepts("Can we meet at two?", "Can we meet at 2."))
            assertTrue(accepts("Shopping list milk and eggs", "Shopping list: milk and eggs."))
            assertTrue(accepts("Meet at 10", "Meet at 11."))
            assertFalse(accepts("Do not call at two", "Call at 2."))
            assertFalse(accepts("Call at two", "I call at 2."))
            assertFalse(accepts("Call the team", "Call the wonderful team."))
            assertFalse(accepts("I need milk and eggs from the store before lunch today", "I need milk."))
            assertFalse(accepts("Just send this", "Just send this" + "!".repeat(40)))
            assertFalse(accepts("Send it now please", "Sure, send it now."))
            assertFalse(accepts("Here is a message to send", "Here is the message to send."))
            assertFalse(accepts("Call me at two", "<think>Call me at 2."))
        }
    }

    @Test fun ramblerAllowsChangedTimesAndRejectsReplies() {
        val raw = "I think we should move the meeting, can we move it to Friday at 2:30?"
        assertTrue(TranscriptGuard.accept(raw, "Can we move the meeting to Friday at 2:30?", true))
        assertTrue(TranscriptGuard.accept(raw, "Can we move the meeting to Friday at 3:30?", true))
        assertFalse(TranscriptGuard.accept(raw, "Sure, we should move the meeting to Friday at 2:30.", true))
        assertFalse(TranscriptGuard.accept("Do not delete the file", "Delete the file.", true))
        assertFalse(TranscriptGuard.accept("Meet at 2:30", "<think>Meet at 2:30", true))
    }
}
