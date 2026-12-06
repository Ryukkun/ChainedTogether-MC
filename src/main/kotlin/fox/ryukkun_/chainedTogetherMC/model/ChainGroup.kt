package fox.ryukkun_.chainedTogetherMC.model

import java.util.UUID

/**
 * 鎖で連結されたプレイヤーグループを表すオンメモリモデル。
 */
class ChainGroup(
    val name: String,
    members: List<UUID> = emptyList(),
    var topology: ChainTopology = ChainTopology.CHAIN,
    var maxDistanceOverride: Double? = null,
    var pullStrengthOverride: Double? = null,
    var friendlyFireOverride: FriendlyFireMode? = null,
    var sharedDeathOverride: Boolean? = null
) {
    private val _members: MutableList<UUID> = members.distinct().toMutableList()
    val members: List<UUID> get() = _members.toList()

    /** Hypixel Party 風のグループリーダー UUID（未設定なら先頭メンバー） */
    var leaderUuid: UUID? = _members.firstOrNull()
        private set

    /** 死亡10秒待機中などで一時的に鎖を解除しているプレイヤーUUID */
    private val suspendedMembers: MutableSet<UUID> = mutableSetOf()

    /** 復帰・TP合流直後の物理計算猶予期限（epochMilli） */
    private val graceUntilMillis: MutableMap<UUID, Long> = mutableMapOf()

    fun addMember(uuid: UUID): Boolean {
        if (uuid in _members) return false
        _members.add(uuid)
        if (leaderUuid == null) {
            leaderUuid = uuid
        }
        return true
    }

    fun removeMember(uuid: UUID): Boolean {
        suspendedMembers.remove(uuid)
        graceUntilMillis.remove(uuid)
        val removed = _members.remove(uuid)
        if (removed && leaderUuid == uuid) {
            leaderUuid = _members.firstOrNull()
        }
        return removed
    }

    fun transferLeader(newLeaderUuid: UUID): Boolean {
        if (newLeaderUuid !in _members) return false
        leaderUuid = newLeaderUuid
        return true
    }

    fun contains(uuid: UUID): Boolean = uuid in _members

    fun size(): Int = _members.size

    fun isEmpty(): Boolean = _members.isEmpty()

    /**
     * 死亡待機状態の設定（true の間は鎖のリンクから除外される）。
     */
    fun setSuspended(uuid: UUID, suspended: Boolean) {
        if (uuid !in _members) return
        if (suspended) suspendedMembers.add(uuid) else suspendedMembers.remove(uuid)
    }

    fun isSuspended(uuid: UUID): Boolean = uuid in suspendedMembers

    fun setGracePeriod(uuid: UUID, durationMillis: Long, nowMillis: Long = System.currentTimeMillis()) {
        if (durationMillis <= 0L) {
            graceUntilMillis.remove(uuid)
        } else {
            graceUntilMillis[uuid] = nowMillis + durationMillis
        }
    }

    fun isInGracePeriod(uuid: UUID, nowMillis: Long = System.currentTimeMillis()): Boolean {
        val until = graceUntilMillis[uuid] ?: return false
        if (nowMillis >= until) {
            graceUntilMillis.remove(uuid)
            return false
        }
        return true
    }

    /**
     * 現在鎖で連結すべきアクティブなメンバー一覧（死亡待機中を除外、かつ isPlayerActive を満たす者）を返す。
     */
    fun getActiveMembers(isPlayerActive: (UUID) -> Boolean): List<UUID> =
        _members.filter { uuid -> !isSuspended(uuid) && isPlayerActive(uuid) }

    /**
     * 現在有効な鎖リンクペアの一覧を計算する。
     * 死亡待機中のメンバーは一時的にスキップされ、残りの生存メンバー間でトポロジーが維持される。
     * HUB モード時はリーダーが中心になるよう並び替える。
     */
    fun computeActiveLinks(isPlayerActive: (UUID) -> Boolean): List<LinkPair> {
        val activeMembers = getActiveMembers(isPlayerActive)
        if (topology == ChainTopology.HUB) {
            val leader = leaderUuid
            if (leader != null && leader in activeMembers && activeMembers.firstOrNull() != leader) {
                val ordered = ArrayList<UUID>(activeMembers.size)
                ordered.add(leader)
                for (m in activeMembers) {
                    if (m != leader) ordered.add(m)
                }
                return topology.generateLinks(ordered)
            }
        }
        return topology.generateLinks(activeMembers)
    }
}
