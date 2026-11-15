package fox.ryukkun_.chainedTogetherMC.listener

import fox.ryukkun_.chainedTogetherMC.visual.ChainVisualManager
import org.bukkit.event.EventHandler
import org.bukkit.event.Listener
import org.bukkit.event.world.ChunkLoadEvent

/**
 * チャンクロード時に、クラッシュ等で万が一残存した孤立鎖エンティティを自動清掃するリスナー。
 */
class EntityCleanupListener(
    private val visualManager: ChainVisualManager
) : Listener {

    @EventHandler
    fun onChunkLoad(event: ChunkLoadEvent) {
        visualManager.purgeOrphanedDisplaysInChunk(event.chunk)
    }
}
