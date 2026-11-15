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
    var pullStrengthOverride: Double? = null
) {
    private val _members: MutableList<UUID> = members.distinct().toMutableList()
    val members: List<UUID> get() = _members.toList()

    /** 死亡10秒待機中などで一時的に鎖を解除しているプレイヤーUUID */
    private val suspendedMembers: MutableSet<UUID> = mutableSetOf()

    /** 復帰・TP合流直後の物理計算猶予期限（epochMilli） */
    private val graceUntilMillis: MutableMap<UUID, Long> = mutableMapOf()

    fun addMember(uuid: UUID): Boolean {
        if (uuid in _members) return false
        _members.add(uuid)
        return true
    }

    fun removeMember(uuid: UUID): Boolean {
        suspendedMembers.remove(uuid)
        graceUntilMillis.remove(uuid)
        return _members.remove(uuid)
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
     */
    fun computeActiveLinks(isPlayerActive: (UUID) -> Boolean): List<LinkPair> {
        val activeMembers = getActiveMembers(isPlayerActive)
        return topology.generateLinks(activeMembers)
    }
}
