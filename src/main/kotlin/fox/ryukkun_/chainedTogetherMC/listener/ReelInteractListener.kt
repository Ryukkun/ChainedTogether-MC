package fox.ryukkun_.chainedTogetherMC.listener

import fox.ryukkun_.chainedTogetherMC.config.PluginConfig
import fox.ryukkun_.chainedTogetherMC.manager.ReelManager
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.inventory.EquipmentSlot

/**
 * スニーク＋指定アイテム（デフォルト: 棒 STICK）右クリックで鎖を手繰り寄せる入力を検知するリスナー。
 */
class ReelInteractListener(
    private val config: PluginConfig,
    private val reelManager: ReelManager
) : Listener {

    @EventHandler(priority = EventPriority.MONITOR)
    fun onPlayerInteract(event: PlayerInteractEvent) {
        if (event.action != Action.RIGHT_CLICK_AIR && event.action != Action.RIGHT_CLICK_BLOCK) return
        val hand = event.hand ?: return
        if (hand != EquipmentSlot.HAND && hand != EquipmentSlot.OFF_HAND) return

        val player = event.player
        if (!player.isSneaking) return
        if (event.item?.type != config.reelItem) return

        val target = reelManager.triggerReel(player)
        if (target != null) {
            if (hand == EquipmentSlot.OFF_HAND) {
                player.swingOffHand()
            } else {
                player.swingMainHand()
            }
        }
    }
}