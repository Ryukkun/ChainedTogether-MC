package fox.ryukkun_.chainedTogetherMC.manager

import fox.ryukkun_.chainedTogetherMC.model.ChainGroup
import fox.ryukkun_.chainedTogetherMC.model.ChainTopology
import java.util.UUID

/**
 * 複数グループのオンメモリ管理を行うマネージャー。
 * プレイヤーは同時に1つのグループにのみ所属でき、ログアウト時にグループから離脱する。
 */
class GroupManager(
    private val defaultTopologyProvider: () -> ChainTopology = { ChainTopology.CHAIN }
) {
    /** グループ名(小文字) -> ChainGroup */
    private val groupsByName: MutableMap<String, ChainGroup> = LinkedHashMap()

    /** プレイヤーUUID -> グループ名(小文字) */
    private val playerToGroupKey: MutableMap<UUID, String> = HashMap()

    private var autoGroupCounter: Int = 1

    fun getAllGroups(): Collection<ChainGroup> = groupsByName.values.toList()

    fun getGroupByName(name: String): ChainGroup? = groupsByName[name.lowercase()]

    fun getGroupByPlayer(uuid: UUID): ChainGroup? {
        val key = playerToGroupKey[uuid] ?: return null
        return groupsByName[key]
    }

    fun isInSameGroup(a: UUID, b: UUID): Boolean {
        val groupA = playerToGroupKey[a] ?: return false
        return groupA == playerToGroupKey[b]
    }

    /**
     * 自動採番で新しいグループ名（例: team-1, team-2）を生成する。
     */
    fun nextAutoGroupName(): String {
        while (groupsByName.containsKey("team-$autoGroupCounter")) {
            autoGroupCounter++
        }
        return "team-${autoGroupCounter++}"
    }

    /**
     * 新規グループを作成する。
     * 指定されたメンバーが既に他グループに所属していた場合は自動的に元のグループから外す。
     */
    fun createGroup(
        name: String,
        initialMembers: List<UUID> = emptyList(),
        topology: ChainTopology = defaultTopologyProvider()
    ): ChainGroup {
        val key = name.lowercase()
        require(!groupsByName.containsKey(key)) { "Group '$name' already exists." }

        val distinctMembers = initialMembers.distinct()
        for (member in distinctMembers) {
            removePlayerFromCurrentGroup(member)
        }

        val group = ChainGroup(
            name = name,
            members = distinctMembers,
            topology = topology
        )
        groupsByName[key] = group
        for (member in distinctMembers) {
            playerToGroupKey[member] = key
        }
        return group
    }

    /**
     * 既存グループにプレイヤーを追加する。
     */
    fun addPlayerToGroup(groupName: String, uuid: UUID): Boolean {
        val key = groupName.lowercase()
        val group = groupsByName[key] ?: return false
        if (playerToGroupKey[uuid] == key) return false

        removePlayerFromCurrentGroup(uuid)
        val added = group.addMember(uuid)
        if (added) {
            playerToGroupKey[uuid] = key
        }
        return added
    }

    /**
     * プレイヤーを現在所属しているグループから離脱させる。
     * グループの残り人数が0人になった場合（または autoDisbandIfSingle=true で1人以下になった場合）はグループを削除する。
     * @return 離脱前に所属していたグループ（未所属なら null）
     */
    fun removePlayerFromCurrentGroup(uuid: UUID, autoDisbandIfSingle: Boolean = false): ChainGroup? {
        val key = playerToGroupKey.remove(uuid) ?: return null
        val group = groupsByName[key] ?: return null
        group.removeMember(uuid)

        if (group.isEmpty() || (autoDisbandIfSingle && group.size() <= 1)) {
            for (remaining in group.members) {
                playerToGroupKey.remove(remaining)
            }
            groupsByName.remove(key)
        }
        return group
    }

    /**
     * 指定グループを解散・削除する。
     */
    fun deleteGroup(groupName: String): ChainGroup? {
        val key = groupName.lowercase()
        val group = groupsByName.remove(key) ?: return null
        for (member in group.members) {
            playerToGroupKey.remove(member)
        }
        return group
    }

    /**
     * 全グループをクリアする（プラグイン終了時など）。
     */
    fun clearAll() {
        groupsByName.clear()
        playerToGroupKey.clear()
    }
}
