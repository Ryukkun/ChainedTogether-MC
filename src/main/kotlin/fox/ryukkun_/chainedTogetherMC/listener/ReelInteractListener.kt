package fox.ryukkun_.chainedTogetherMC.listener

import fox.ryukkun_.chainedTogetherMC.manager.ReelManager
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.block.Action
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.inventory.EquipmentSlot

/**
 * スニーク＋素手右クリックで鎖を手繰り寄せる入力を検知するリスナー。
 */
class ReelInteractListener(
    private val reelManager: ReelManager
) : Listener {

    @EventHandler(priority = EventPriority.MONITOR)
    fun onPlayerInteract(event: PlayerInteractEvent) {
        if (event.hand != EquipmentSlot.HAND) return
        if (event.action != Action.RIGHT_CLICK_AIR && event.action != Action.RIGHT_CLICK_BLOCK) return

        val player = event.player
        if (!player.isSneaking) return
        if (!player.inventory.itemInMainHand.type.isAir) return

        val target = reelManager.triggerReel(player)
        if (target != null) {
            player.swingMainHand()
        }
    }
}