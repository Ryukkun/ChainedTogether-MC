package fox.ryukkun_.chainedTogetherMC.manager

import java.util.UUID

/**
 * プレイヤー間の鎖連結リクエスト（招待）を管理するマネージャー。
 */
class RequestManager(
    private val timeoutSecondsProvider: () -> Int
) {
    data class LinkRequest(
        val senderUuid: UUID,
        val targetUuid: UUID,
        val expiresAtMillis: Long
    ) {
        fun isExpired(nowMillis: Long = System.currentTimeMillis()): Boolean =
            nowMillis >= expiresAtMillis
    }

    /** targetUuid -> (senderUuid -> LinkRequest) */
    private val incomingRequests: MutableMap<UUID, MutableMap<UUID, LinkRequest>> = HashMap()

    fun createRequest(
        senderUuid: UUID,
        targetUuid: UUID,
        nowMillis: Long = System.currentTimeMillis()
    ): LinkRequest {
        cleanupExpired(nowMillis)
        val timeoutMillis = timeoutSecondsProvider().coerceAtLeast(5) * 1000L
        val request = LinkRequest(
            senderUuid = senderUuid,
            targetUuid = targetUuid,
            expiresAtMillis = nowMillis + timeoutMillis
        )
        incomingRequests.getOrPut(targetUuid) { LinkedHashMap() }[senderUuid] = request
        return request
    }

    fun getPendingRequest(
        targetUuid: UUID,
        senderUuid: UUID? = null,
        nowMillis: Long = System.currentTimeMillis()
    ): LinkRequest? {
        cleanupExpired(nowMillis)
        val map = incomingRequests[targetUuid] ?: return null
        return if (senderUuid != null) {
            map[senderUuid]
        } else {
            map.values.lastOrNull()
        }
    }

    fun getPendingRequests(
        targetUuid: UUID,
        nowMillis: Long = System.currentTimeMillis()
    ): List<LinkRequest> {
        cleanupExpired(nowMillis)
        return incomingRequests[targetUuid]?.values?.toList() ?: emptyList()
    }

    fun getRemainingSeconds(
        senderUuid: UUID,
        targetUuid: UUID,
        nowMillis: Long = System.currentTimeMillis()
    ): Int? {
        val req = getPendingRequest(targetUuid, senderUuid, nowMillis) ?: return null
        val diffMillis = (req.expiresAtMillis - nowMillis).coerceAtLeast(0L)
        return ((diffMillis + 999L) / 1000L).toInt()
    }

    fun consumeRequest(
        targetUuid: UUID,
        senderUuid: UUID? = null,
        nowMillis: Long = System.currentTimeMillis()
    ): LinkRequest? {
        cleanupExpired(nowMillis)
        val map = incomingRequests[targetUuid] ?: return null
        val keyToRemove = senderUuid ?: map.keys.lastOrNull() ?: return null
        val removed = map.remove(keyToRemove)
        if (map.isEmpty()) {
            incomingRequests.remove(targetUuid)
        }
        return removed
    }

    fun clearRequestsFor(uuid: UUID) {
        incomingRequests.remove(uuid)
        val iter = incomingRequests.entries.iterator()
        while (iter.hasNext()) {
            val entry = iter.next()
            entry.value.remove(uuid)
            if (entry.value.isEmpty()) {
                iter.remove()
            }
        }
    }

    fun clearAll() {
        incomingRequests.clear()
    }

    private fun cleanupExpired(nowMillis: Long) {
        val outerIter = incomingRequests.entries.iterator()
        while (outerIter.hasNext()) {
            val (_, senderMap) = outerIter.next()
            senderMap.entries.removeIf { it.value.isExpired(nowMillis) }
            if (senderMap.isEmpty()) {
                outerIter.remove()
            }
        }
    }
}
