package fox.ryukkun_.chainedTogetherMC.listener

import fox.ryukkun_.chainedTogetherMC.config.Messages
import fox.ryukkun_.chainedTogetherMC.config.PluginConfig
import fox.ryukkun_.chainedTogetherMC.manager.GroupManager
import fox.ryukkun_.chainedTogetherMC.manager.RespawnManager
import org.bukkit.entity.Player
import org.bukkit.entity.Projectile
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.entity.EntityDamageByEntityEvent
import org.bukkit.event.entity.EntityDamageEvent
import java.util.UUID

/**
 * 同一グループ内のフレンドリーファイア（同士討ち）防止と、死亡待機中プレイヤーのダメージ保護を行うリスナー。
 */
class CombatListener(
    private val config: PluginConfig,
    private val groupManager: GroupManager,
    private val respawnManager: RespawnManager
) : Listener {

    private val lastNotifyMillis: MutableMap<UUID, Long> = HashMap()

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onEntityDamage(event: EntityDamageEvent) {
        val victim = event.entity as? Player ?: return
        if (respawnManager.isWaitingForRespawn(victim.uniqueId)) {
            event.isCancelled = true
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onEntityDamageByEntity(event: EntityDamageByEntityEvent) {
        val victim = event.entity as? Player ?: return
        val attacker: Player = when (val damager = event.damager) {
            is Player -> damager
            is Projectile -> damager.shooter as? Player ?: return
            else -> return
        }

        if (victim.uniqueId == attacker.uniqueId) return
        if (!config.friendlyFire && groupManager.isInSameGroup(victim.uniqueId, attacker.uniqueId)) {
            event.isCancelled = true
            val now = System.currentTimeMillis()
            val last = lastNotifyMillis[attacker.uniqueId] ?: 0L
            if (now - last >= 3000L) {
                lastNotifyMillis[attacker.uniqueId] = now
                attacker.sendActionBar(
                    Messages.parseRaw("<yellow>同じ鎖グループの仲間にはダメージを与えられません</yellow>")
                )
            }
        }
    }
}
