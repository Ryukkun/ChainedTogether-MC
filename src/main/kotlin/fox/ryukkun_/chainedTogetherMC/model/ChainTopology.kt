package fox.ryukkun_.chainedTogetherMC.model

import java.util.UUID

/**
 * グループ内のメンバーをどのように鎖で連結するかを表すトポロジー。
 */
enum class ChainTopology {
    /** 直列（数珠つなぎ）: A - B - C - D */
    CHAIN,

    /** 円状（全員が2人と接続するリング型）: A - B - C - D - A */
    RING,

    /** 中心固定（ハブ型）: 先頭プレイヤー(A)と他の全メンバーを連結 */
    HUB;

    /**
     * 与えられたメンバーリストから連結ペアのリストを生成する。
     */
    fun generateLinks(members: List<UUID>): List<LinkPair> {
        val unique = members.distinct()
        if (unique.size < 2) return emptyList()
        return when (this) {
            CHAIN -> buildList(unique.size - 1) {
                for (i in 0 until unique.size - 1) {
                    add(LinkPair.of(unique[i], unique[i + 1]))
                }
            }
            RING -> buildList(unique.size) {
                for (i in 0 until unique.size - 1) {
                    add(LinkPair.of(unique[i], unique[i + 1]))
                }
                if (unique.size >= 3) {
                    add(LinkPair.of(unique.last(), unique.first()))
                }
            }.distinct()
            HUB -> buildList(unique.size - 1) {
                val hub = unique.first()
                for (i in 1 until unique.size) {
                    add(LinkPair.of(hub, unique[i]))
                }
            }
        }
    }

    companion object {
        fun fromStringOrNull(value: String): ChainTopology? = when (value.uppercase()) {
            "CHAIN", "LINE" -> CHAIN
            "RING", "CIRCLE", "LOOP" -> RING
            "HUB", "STAR" -> HUB
            else -> null
        }
    }
}
