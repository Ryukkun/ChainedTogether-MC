package fox.ryukkun_.chainedTogetherMC.model

import fox.ryukkun_.chainedTogetherMC.manager.GroupManager
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID

class ChainTopologyAndGroupTest {

    private val u1 = UUID.fromString("00000000-0000-0000-0000-000000000001")
    private val u2 = UUID.fromString("00000000-0000-0000-0000-000000000002")
    private val u3 = UUID.fromString("00000000-0000-0000-0000-000000000003")
    private val u4 = UUID.fromString("00000000-0000-0000-0000-000000000004")

    @Test
    fun `LinkPair is order independent`() {
        assertEquals(LinkPair.of(u1, u2), LinkPair.of(u2, u1))
        assertEquals(LinkPair.of(u1, u2).hashCode(), LinkPair.of(u2, u1).hashCode())
    }

    @Test
    fun `CHAIN topology connects adjacent members linearly`() {
        assertTrue(ChainTopology.CHAIN.generateLinks(emptyList()).isEmpty())
        assertTrue(ChainTopology.CHAIN.generateLinks(listOf(u1)).isEmpty())

        val links = ChainTopology.CHAIN.generateLinks(listOf(u1, u2, u3, u4))
        assertEquals(
            listOf(
                LinkPair.of(u1, u2),
                LinkPair.of(u2, u3),
                LinkPair.of(u3, u4)
            ),
            links
        )
    }

    @Test
    fun `RING topology avoids duplicate link for 2 players and connects everyone to 2 neighbors for 3+ players`() {
        assertTrue(ChainTopology.RING.generateLinks(listOf(u1)).isEmpty())

        // 2人の場合は重複せず1本のみ
        val twoLinks = ChainTopology.RING.generateLinks(listOf(u1, u2))
        assertEquals(1, twoLinks.size)
        assertEquals(LinkPair.of(u1, u2), twoLinks.first())

        // 4人の場合は4本で、全員の次数(接続数)が2になる
        val fourMembers = listOf(u1, u2, u3, u4)
        val fourLinks = ChainTopology.RING.generateLinks(fourMembers)
        assertEquals(4, fourLinks.size)
        for (member in fourMembers) {
            val degree = fourLinks.count { it.contains(member) }
            assertEquals(2, degree, "Member $member should be connected to exactly 2 players in RING")
        }
    }

    @Test
    fun `HUB topology connects leader to all other members`() {
        val links = ChainTopology.HUB.generateLinks(listOf(u1, u2, u3, u4))
        assertEquals(
            listOf(
                LinkPair.of(u1, u2),
                LinkPair.of(u1, u3),
                LinkPair.of(u1, u4)
            ),
            links
        )
    }

    @Test
    fun `ChainGroup temporarily skips suspended dead players and reconnects on respawn`() {
        val group = ChainGroup("alpha", listOf(u1, u2, u3), ChainTopology.CHAIN)

        // 全員生存時: u1-u2, u2-u3
        assertEquals(
            listOf(LinkPair.of(u1, u2), LinkPair.of(u2, u3)),
            group.computeActiveLinks { true }
        )

        // u2 が死亡待機中: u1-u3 が一時連結される
        group.setSuspended(u2, true)
        assertEquals(
            listOf(LinkPair.of(u1, u3)),
            group.computeActiveLinks { true }
        )

        // u2 がリスポーン復帰: 再び u1-u2, u2-u3 に戻る
        group.setSuspended(u2, false)
        assertEquals(
            listOf(LinkPair.of(u1, u2), LinkPair.of(u2, u3)),
            group.computeActiveLinks { true }
        )
    }

    @Test
    fun `GroupManager manages membership and removes empty groups`() {
        val manager = GroupManager()
        val group = manager.createGroup("Alpha", listOf(u1, u2), ChainTopology.RING)
        assertNotNull(manager.getGroupByPlayer(u1))
        assertTrue(manager.isInSameGroup(u1, u2))

        // u1 がログアウト離脱しても u2 が残っている間はグループ枠が残る
        manager.removePlayerFromCurrentGroup(u1, autoDisbandIfSingle = false)
        assertNull(manager.getGroupByPlayer(u1))
        assertEquals(group, manager.getGroupByPlayer(u2))

        // 最後の1人 u2 も離脱するとグループが消滅する
        manager.removePlayerFromCurrentGroup(u2, autoDisbandIfSingle = false)
        assertNull(manager.getGroupByName("alpha"))
    }

    @Test
    fun `ChainGroup auto-transfers leader on leave and centers HUB topology on leader`() {
        val group = ChainGroup("Party", listOf(u1, u2, u3), ChainTopology.HUB)
        assertEquals(u1, group.leaderUuid)

        // リーダーを u2 へ移譲すると HUB の中心も u2 になること
        assertTrue(group.transferLeader(u2))
        assertEquals(u2, group.leaderUuid)
        assertEquals(
            listOf(LinkPair.of(u2, u1), LinkPair.of(u2, u3)),
            group.computeActiveLinks { true }
        )

        // リーダー u2 が抜けると、残存メンバーの先頭(u1)へ自動移譲されること
        assertTrue(group.removeMember(u2))
        assertEquals(u1, group.leaderUuid)
        assertEquals(listOf(LinkPair.of(u1, u3)), group.computeActiveLinks { true })
    }

    @Test
    fun `FriendlyFireMode parses off knockback and on including boolean aliases`() {
        assertEquals(FriendlyFireMode.OFF, FriendlyFireMode.fromStringOrNull("off"))
        assertEquals(FriendlyFireMode.OFF, FriendlyFireMode.fromStringOrNull("false"))
        assertEquals(FriendlyFireMode.KNOCKBACK_ONLY, FriendlyFireMode.fromStringOrNull("knockback"))
        assertEquals(FriendlyFireMode.KNOCKBACK_ONLY, FriendlyFireMode.fromStringOrNull("kb"))
        assertEquals(FriendlyFireMode.ON, FriendlyFireMode.fromStringOrNull("on"))
        assertEquals(FriendlyFireMode.ON, FriendlyFireMode.fromStringOrNull("true"))
        assertNull(FriendlyFireMode.fromStringOrNull("invalid"))
    }
}
