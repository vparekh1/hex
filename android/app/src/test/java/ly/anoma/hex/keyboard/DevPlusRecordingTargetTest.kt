package ly.anoma.hex.keyboard

import org.junit.Assert.*
import org.junit.Test

class DevPlusRecordingTargetTest {
    private val chat = RecordingEditor("chat", 1001, 8, 1, 3, 3)

    @Test fun returnsToOriginalFieldButNeverFollowsAnotherSwitchOrCursorEdit() {
        val target = RecordingTarget(chat, 1)
        assertTrue(target.accepts(chat, 1))
        target.returnedTo(chat, 4)
        assertTrue(target.accepts(chat, 4))
        assertFalse(target.accepts(null, 4))
        assertFalse(target.accepts(chat.copy(start = 2, end = 2), 4))
        target.returnedTo(chat, 5)
        assertFalse(target.accepts(chat, 5))
    }

    @Test fun restartedAnonymousEditorsAndChangedDestinationsRequireExplicitInsertion() {
        for (other in listOf(chat.copy(app = "mail"), chat.copy(uid = 1002), chat.copy(type = 2),
            chat.copy(id = 9), chat.copy(end = 8), null)) {
            val target = RecordingTarget(chat, 1)
            target.returnedTo(other, 2)
            assertFalse(target.accepts(other, 2))
            target.returnedTo(chat, 3)
            assertFalse(target.accepts(chat, 3))
        }
        val anonymous = chat.copy(id = -1)
        val target = RecordingTarget(anonymous, 1)
        target.returnedTo(anonymous, 2)
        assertFalse(target.accepts(anonymous, 2))
    }
}
