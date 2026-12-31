package ly.anoma.hex.speech

import org.junit.Assert.*
import org.junit.Test

class DevPlusVulkanTest {
    @Test fun requireBothKnownResults() {
        val modes = mutableListOf<Boolean>()
        assertTrue(VulkanCheck.passes { text, ramble -> modes.add(ramble); text })
        assertEquals(listOf(false, true), modes)
        assertFalse(VulkanCheck.passes { _, _ -> null })
        assertFalse(VulkanCheck.passes { text, ramble -> if (ramble) "Ottawa." else text })
        assertFalse(VulkanCheck.passes { text, _ -> text.replace("not ", "") })
        assertFalse(VulkanCheck.passes { text, _ -> text.replace("2:30", "3:30") })
        assertFalse(VulkanCheck.passes { _, _ -> "UTOUTOগ্রUTOUTO" })
    }
}
