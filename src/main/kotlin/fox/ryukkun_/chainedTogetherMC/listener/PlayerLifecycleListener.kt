package fox.ryukkun_.chainedTogetherMC.listener

import com.destroystokyo.paper.event.player.PlayerStopSpectatingEntityEvent
import fox.ryukkun_.chainedTogetherMC.config.Messages
import fox.ryukkun_.chainedTogetherMC.config.PluginConfig
import fox.ryukkun_.chainedTogetherMC.manager.GroupManager
import fox.ryukkun_.chainedTogetherMC.manager.RequestManager
import fox.ryukkun_.chainedTogetherMC.manager.RespawnManager
import fox.ryukkun_.chainedTogetherMC.visual.ChainVisualManager
import org.bukkit.Bukkit
import org.bukkit.event.EventHandler
import org.bukkit.event.EventPriority
import org.bukkit.event.Listener
import org.bukkit.event.entity.PlayerDeathEvent
import org.bukkit.event.player.PlayerChangedWorldEvent
import org.bukkit.event.player.PlayerInteractEvent
import org.bukkit.event.player.PlayerMoveEvent
import org.bukkit.event.player.PlayerQuitEvent
import org.bukkit.event.player.PlayerRespawnEvent
import org.bukkit.event.player.PlayerTeleportEvent
import org.bukkit.plugin.Plugin

/**
 * 死亡・リスポーン・スペクテイター強制ride・ログアウト離脱・ワールド移動の全員同時TPを制御するリスナー。
 */
class PlayerLifecycleListener(
    private val plugin: Plugin,
    private val config: PluginConfig,
    private val groupManager: GroupManager,
    private val respawnManager: RespawnManager,
    private val requestManager: RequestManager,
    private val visualManager: ChainVisualManager
) : Listener {

    @EventHandler(priority = EventPriority.MONITOR)
    fun onPlayerDeath(event: PlayerDeathEvent) {
        respawnManager.handlePlayerDeath(event.player)
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    fun onPlayerRespawn(event: PlayerRespawnEvent) {
        val overrideLoc = respawnManager.handlePlayerRespawnEvent(event.player)
        if (overrideLoc != null) {
            event.respawnLocation = overrideLoc
        }
    }

    /**
     * 死亡後10秒待機中かつ生存メンバーがいる場合、Shift入力によるスペクテイター視点からの離脱を禁止する。
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onStopSpectating(event: PlayerStopSpectatingEntityEvent) {
        if (respawnManager.shouldPreventStopSpectating(event.player)) {
            event.isCancelled = true
            val sec = respawnManager.getRemainingRespawnSeconds(event.player.uniqueId)
            event.player.sendActionBar(
                Messages.parseRaw("<red>復活待機中（残り <bold>${sec}秒</bold>）はチームメンバーの視点から離れられません</red>")
            )
        }
    }

    /**
     * 死亡後10秒待機中（生存メンバー視点に強制固定中）にスペクテイターメニューで無関係な場所へTPすることを防ぐ。
     */
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    fun onSpectatorTeleport(event: PlayerTeleportEvent) {
        val player = event.player
        if (event.cause != PlayerTeleportEvent.TeleportCause.SPECTATE) return
        if (player.uniqueId in respawnManager.worldTransferGuard) return
        if (respawnManager.isInternalSpectateChange(player.uniqueId)) return

        if (respawnManager.shouldPreventStopSpectating(player)) {
            val group = groupManager.getGroupByPlayer(player.uniqueId) ?: return
            val targetTeammate = respawnManager.findAliveTeammate(group, player.uniqueId, player.world.uid)
            if (targetTeammate != null && event.to.distanceSquared(targetTeammate.location) > 25.0) {
                event.isCancelled = true
                val sec = respawnManager.getRemainingRespawnSeconds(player.uniqueId)
                player.sendActionBar(
                    Messages.parseRaw("<red>復活待機中（残り <bold>${sec}秒</bold>）は他の場所へ移動できません</red>")
                )
            }
        }
    }

    /**
     * 全員死亡による暗転待機中は、その場からの移動・ブロック操作を無効化する。
     */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onPlayerMoveWhileDarkWait(event: PlayerMoveEvent) {
        if (!event.hasChangedPosition()) return
        if (event.player.uniqueId in respawnManager.worldTransferGuard) return
        if (respawnManager.shouldFreezeInDarkness(event.player.uniqueId)) {
            event.isCancelled = true
        }
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    fun onPlayerInteractWhileWaiting(event: PlayerInteractEvent) {
        if (respawnManager.isWaitingForRespawn(event.player.uniqueId)) {
            event.isCancelled = true
        }
    }

    /**
     * ログアウト時はグループから離脱し、死亡待機中だった場合は GameMode を元に戻す。
     */
    @EventHandler(priority = EventPriority.MONITOR)
    fun onPlayerQuit(event: PlayerQuitEvent) {
        val player = event.player
        val uuid = player.uniqueId

        // 1. 死亡10秒待機中だった場合はスペクテイター状態を解除し元のGameModeへ復元
        respawnManager.handlePlayerQuit(player)

        // 2. 鎖エンティティと未承認リクエストをクリア
        visualManager.removeVisualsForPlayer(uuid)
        requestManager.clearRequestsFor(uuid)

        // 3. 所属グループから離脱（リーダーだった場合は自動引き継ぎ）
        val oldGroup = groupManager.getGroupByPlayer(uuid)
        val wasLeader = oldGroup?.leaderUuid == uuid
        val group = groupManager.removePlayerFromCurrentGroup(uuid, autoDisbandIfSingle = false) ?: return
        val newLeaderName = if (wasLeader) group.leaderUuid?.let { Bukkit.getPlayer(it)?.name } else null
        for (memberUuid in group.members) {
            val member = Bukkit.getPlayer(memberUuid) ?: continue
            Messages.send(
                member,
                "<yellow><player> がログアウトしたためグループから離脱しました。</yellow>",
                Messages.tag("player", player.name)
            )
            if (newLeaderName != null) {
                Messages.send(
                    member,
                    "<aqua>パーティーリーダーが <leader> に引き継がれました。</aqua>",
                    Messages.tag("leader", newLeaderName)
                )
            }
        }
    }

    /**
     * ワールド移動時は、誰か1人が移動すればグループ全員で一緒にそのワールド・座標へ移動する。
     */
    @EventHandler(priority = EventPriority.MONITOR)
    fun onPlayerChangedWorld(event: PlayerChangedWorldEvent) {
        val leader = event.player
        val leaderUuid = leader.uniqueId

        // 追従TPによる連鎖発火を防止
        if (leaderUuid in respawnManager.worldTransferGuard) return

        // 死亡待機中（スペクテイター）のプレイヤー自身の移動では全員TPを発火させない
        if (!leader.isOnline || leader.isDead || respawnManager.isWaitingForRespawn(leaderUuid)) return

        val group = groupManager.getGroupByPlayer(leaderUuid) ?: return

        // 旧ワールドに残っていた鎖表示を一旦クリア
        for (memberUuid in group.members) {
            visualManager.removeVisualsForPlayer(memberUuid)
        }

        // ディメンション移動直後のエンティティ・チャンク遷移が確定する 1 tick 後に全員を追従TPさせる
        Bukkit.getScheduler().runTask(plugin, Runnable {
            if (!leader.isOnline || leader.isDead) return@Runnable
            val currentGroup = groupManager.getGroupByPlayer(leaderUuid) ?: return@Runnable
            val destination = leader.location.clone()
            val targetWorldUid = destination.world?.uid ?: return@Runnable
            val graceMillis = config.gracePeriodSeconds * 1000L

            currentGroup.setGracePeriod(leaderUuid, graceMillis)

            for (memberUuid in currentGroup.members) {
                if (memberUuid == leaderUuid) continue
                val member = Bukkit.getPlayer(memberUuid) ?: continue
                if (!member.isOnline) continue

                if (member.world.uid != targetWorldUid) {
                    respawnManager.safeTeleport(member, destination)
                    currentGroup.setGracePeriod(memberUuid, graceMillis)
                    Messages.send(
                        member,
                        "<aqua><player> が別ワールドへ移動したため、グループ全員で一緒に移動しました！</aqua>",
                        Messages.tag("player", leader.name)
                    )
                }
            }
        })
    }
}
