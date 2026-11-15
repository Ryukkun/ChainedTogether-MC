package fox.ryukkun_.chainedTogetherMC.model

import java.util.UUID

/**
 * 2人のプレイヤーを結ぶ無向の鎖リンクを表す値オブジェクト。
 * UUIDの順序に関わらず同一のペアとして扱われる。
 */
@ConsistentCopyVisibility
data class LinkPair private constructor(
    val first: UUID,
    val second: UUID
) {
    companion object {
        fun of(a: UUID, b: UUID): LinkPair {
            require(a != b) { "Cannot link a player to themselves: $a" }
            return if (a <= b) LinkPair(a, b) else LinkPair(b, a)
        }
    }

    fun contains(uuid: UUID): Boolean = first == uuid || second == uuid

    fun other(uuid: UUID): UUID? = when (uuid) {
        first -> second
        second -> first
        else -> null
    }
}
