package fox.ryukkun_.chainedTogetherMC.manager

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import java.util.UUID

class RequestManagerTest {

    private val u1 = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val u2 = UUID.fromString("00000000-0000-0000-0000-000000000002")

    @Test
    fun `request expires after timeout and can be consumed once`() {
        val manager = RequestManager { 30 }
        val now = 1_000_000L

        manager.createRequest(u1, u2, now)
        assertNotNull(manager.getPendingRequest(u2, u1, now + 10_000L))

        // 期限切れ (31秒後)
        assertNull(manager.getPendingRequest(u2, u1, now + 31_000L))
        assertEquals(0, manager.getPendingRequests(u2, now + 31_000L).size)

        // 再作成して残り秒数と consume を検証
        manager.createRequest(u1, u2, now)
        assertEquals(25, manager.getRemainingSeconds(u1, u2, now + 5_000L))
        assertEquals(1, manager.getPendingRequests(u2, now + 5_000L).size)
        val consumed = manager.consumeRequest(u2, null, now + 5_000L)
        assertNotNull(consumed)
        assertEquals(u1, consumed?.senderUuid)
        assertNull(manager.getPendingRequest(u2, u1, now + 5_000L))
    }
}
