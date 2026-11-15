package fox.ryukkun_.chainedTogetherMC.manager

import fox.ryukkun_.chainedTogetherMC.config.Messages
import fox.ryukkun_.chainedTogetherMC.config.PluginConfig
import fox.ryukkun_.chainedTogetherMC.model.ChainGroup
import fox.ryukkun_.chainedTogetherMC.visual.ChainVisualManager
import net.kyori.adventure.title.Title
import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.entity.Player
import org.bukkit.plugin.Plugin
import org.bukkit.util.Vector
import java.time.Duration
import java.util.UUID
import kotlin.math.ceil

/**
 * 死亡後の鎖一時解除・死亡画面スキップ・10秒間のスペクテイター強制憑依(ride)・復帰処理を管理するマネージャー。
 */
class RespawnManager(
    private val plugin: Plugin,
    private val config: PluginConfig,
    private val groupManager: GroupManager,
    private val visualManager: ChainVisualManager
) {
    data class RespawnWaitSession(
        val playerUuid: UUID,
        val previousGameMode: GameMode,
        var remainingTicks: Int,
        val deathWorldUid: UUID,
        var currentSpectateTargetUuid: UUID? = null
    )

    private val waitingSessions: MutableMap<UUID, RespawnWaitSession> = HashMap()

    /** プラグイン内部で spectatorTarget を変更・解除する際にイベントキャンセルをバイパスするガード */
    private val internalSpectateChangeGuard: MutableSet<UUID> = HashSet()

    /** ワールド移動追従TPの無限ループを防止するためのガードセット */
    val worldTransferGuard: MutableSet<UUID> = HashSet()

    fun isWaitingForRespawn(uuid: UUID): Boolean = waitingSessions.containsKey(uuid)

    fun getRemainingRespawnSeconds(uuid: UUID): Int {
        val session = waitingSessions[uuid] ?: return 0
        return ceil(session.remainingTicks / 20.0).toInt().coerceAtLeast(1)
    }

    fun isInternalSpectateChange(uuid: UUID): Boolean = uuid in internalSpectateChangeGuard

    /**
     * プレイヤーが現在「生存しているチームメンバー」として扱えるか判定する。
     */
    fun isPlayerAliveAndActive(player: Player): Boolean {
        if (!player.isOnline || player.isDead || !player.isValid) return false
        if (isWaitingForRespawn(player.uniqueId)) return false
        val group = groupManager.getGroupByPlayer(player.uniqueId)
        if (group != null && group.isSuspended(player.uniqueId)) return false
        return true
    }

    /**
     * グループ内の生存メンバー（自分以外）を検索する。
     * 基準プレイヤーと同じワールドにいる生存メンバーを優先し、いなければ別ワールドの生存メンバーを返す。
     */
    fun findAliveTeammate(group: ChainGroup, excludeUuid: UUID, preferredWorldUid: UUID? = null): Player? {
        val candidates = group.members.mapNotNull { memberUuid ->
            if (memberUuid == excludeUuid) return@mapNotNull null
            val p = Bukkit.getPlayer(memberUuid) ?: return@mapNotNull null
            if (isPlayerAliveAndActive(p)) p else null
        }
        if (candidates.isEmpty()) return null
        if (preferredWorldUid != null) {
            val sameWorld = candidates.firstOrNull { it.world.uid == preferredWorldUid }
            if (sameWorld != null) return sameWorld
        }
        return candidates.first()
    }

    /**
     * PlayerDeathEvent 時に呼び出される。
     * 鎖を一旦解除し、1 tick 後に死亡画面をスキップして10秒待機を開始する。
     */
    fun handlePlayerDeath(player: Player) {
        val group = groupManager.getGroupByPlayer(player.uniqueId) ?: return
        val uuid = player.uniqueId

        // 1. 鎖のつながりを一旦解除し、視覚エンティティを即時消去
        group.setSuspended(uuid, true)
        visualManager.removeVisualsForPlayer(uuid)

        val prevMode = waitingSessions[uuid]?.previousGameMode
            ?: if (player.gameMode == GameMode.SPECTATOR) GameMode.SURVIVAL else player.gameMode

        val waitTicks = (config.respawnWaitSeconds * 20).coerceAtLeast(20)
        waitingSessions[uuid] = RespawnWaitSession(
            playerUuid = uuid,
            previousGameMode = prevMode,
            remainingTicks = waitTicks,
            deathWorldUid = player.world.uid
        )

        // もし他の死亡待機中メンバーがこのプレイヤーに憑依していた場合、別の生存メンバーへ切り替える
        reassignSpectatorsTargeting(uuid, group)

        // 2. 同一スタックフレームでの respawn() 呼び出しバグを避けるため、1 tick 後に死亡画面をスキップ
        Bukkit.getScheduler().runTask(plugin, Runnable {
            if (player.isOnline && player.isDead) {
                player.spigot().respawn()
            }
        })
    }

    /**
     * PlayerRespawnEvent 時に呼び出される（spigot().respawn() 直後）。
     */
    fun handlePlayerRespawnEvent(player: Player): Location? {
        val session = waitingSessions[player.uniqueId] ?: return null
        val group = groupManager.getGroupByPlayer(player.uniqueId)
        if (group == null) {
            waitingSessions.remove(player.uniqueId)
            return null
        }

        val aliveTeammate = findAliveTeammate(group, player.uniqueId, player.world.uid)
        val initialSpectateLoc = aliveTeammate?.location ?: player.location

        // リスポーン処理完了の 1 tick 後にスペクテイターモードへ移行し、生存メンバーがいれば視点に強制憑依
        Bukkit.getScheduler().runTask(plugin, Runnable {
            if (!player.isOnline || !waitingSessions.containsKey(player.uniqueId)) return@Runnable
            player.gameMode = GameMode.SPECTATOR
            player.fallDistance = 0f
            updateSpectatorAttachment(player, group, session)
        })

        return initialSpectateLoc
    }

    /**
     * 毎ティック呼び出され、10秒待機タイマーの進行・スペクテイター視点固定維持・復帰処理を行う。
     */
    fun tick() {
        if (waitingSessions.isEmpty()) return

        val iterator = waitingSessions.entries.iterator()
        while (iterator.hasNext()) {
            val (uuid, session) = iterator.next()
            val player = Bukkit.getPlayer(uuid)
            if (player == null || !player.isOnline) {
                continue
            }

            val group = groupManager.getGroupByPlayer(uuid)
            if (group == null) {
                iterator.remove()
                restorePlayerStateFromSpectator(player, session)
                continue
            }

            if (player.isDead) {
                // まだ spigot().respawn() が完了する前の1tick目
                continue
            }

            session.remainingTicks--
            if (session.remainingTicks <= 0) {
                iterator.remove()
                completeRespawn(player, group, session)
                continue
            }

            // 待機中は常に SPECTATOR モードを維持
            if (player.gameMode != GameMode.SPECTATOR) {
                player.gameMode = GameMode.SPECTATOR
            }

            updateSpectatorAttachment(player, group, session)

            // 1秒ごとにカウントダウン表示
            if (session.remainingTicks % 20 == 0) {
                val secondsLeft = ceil(session.remainingTicks / 20.0).toInt()
                val targetName = session.currentSpectateTargetUuid?.let { Bukkit.getPlayer(it)?.name }
                val subText = if (targetName != null) {
                    "<gray><white>$targetName</white> の視点を観戦中</gray>"
                } else {
                    "<yellow>生存メンバーなし（自由移動可能）</yellow>"
                }
                player.showTitle(
                    Title.title(
                        Messages.parseRaw("<red>復活まで <bold>${secondsLeft}</bold> 秒</red>"),
                        Messages.parseRaw(subText),
                        Title.Times.times(Duration.ZERO, Duration.ofMillis(1200), Duration.ofMillis(200))
                    )
                )
            }
        }
    }

    /**
     * 生存メンバーの有無に応じて、スペクテイター視点の強制憑依(ride)または自由移動を切り替える。
     */
    fun updateSpectatorAttachment(player: Player, group: ChainGroup, session: RespawnWaitSession) {
        if (player.gameMode != GameMode.SPECTATOR) return

        // 現在の憑依先がまだ生存しているか確認し、いなければ別の生存メンバーを探す
        val currentTarget = session.currentSpectateTargetUuid?.let { Bukkit.getPlayer(it) }
            ?.takeIf { isPlayerAliveAndActive(it) && group.contains(it.uniqueId) }
            ?: findAliveTeammate(group, player.uniqueId, player.world.uid)

        if (currentTarget != null) {
            session.currentSpectateTargetUuid = currentTarget.uniqueId

            // 別ワールドまたは距離が離れている場合は、まず憑依先の座標へ移動させてエンティティを読み込ませる
            if (player.world.uid != currentTarget.world.uid ||
                player.location.distanceSquared(currentTarget.location) > 1024.0
            ) {
                safeTeleport(player, currentTarget.location)
            }

            if (player.spectatorTarget?.uniqueId != currentTarget.uniqueId) {
                setSpectatorTargetSafely(player, currentTarget)
            }
        } else {
            // チームメンバーが誰も生きていない場合は自由に動けるようにする
            session.currentSpectateTargetUuid = null
            if (player.spectatorTarget != null) {
                setSpectatorTargetSafely(player, null)
            }
        }
    }

    /**
     * プレイヤーが Shift 等でスペクテイター憑依から抜けようとした際にキャンセルすべきか判定する。
     */
    fun shouldPreventStopSpectating(player: Player): Boolean {
        val uuid = player.uniqueId
        if (uuid in internalSpectateChangeGuard) return false
        val session = waitingSessions[uuid] ?: return false
        val group = groupManager.getGroupByPlayer(uuid) ?: return false
        // 生存チームメンバーが1人でもいる間は強制憑依を維持し離脱を拒否する
        return findAliveTeammate(group, uuid, player.world.uid) != null && session.remainingTicks > 0
    }

    /**
     * 10秒経過後の本リスポーン復帰処理。
     * 生存メンバーがいればその近くで復帰し、誰もいなければ自身の spawnpoint で復帰して鎖を再接続する。
     */
    private fun completeRespawn(player: Player, group: ChainGroup, session: RespawnWaitSession) {
        setSpectatorTargetSafely(player, null)

        val aliveTeammate = findAliveTeammate(group, player.uniqueId, player.world.uid)
        val destination: Location = if (aliveTeammate != null) {
            findSafeNearbyLocation(aliveTeammate.location)
        } else {
            resolvePersonalSpawnLocation(player, session.deathWorldUid)
        }

        safeTeleport(player, destination)
        restorePlayerStateFromSpectator(player, session)

        // 再び鎖を連結し、復帰直後の猶予時間を設定
        group.setSuspended(player.uniqueId, false)
        group.setGracePeriod(player.uniqueId, config.gracePeriodSeconds * 1000L)

        if (aliveTeammate != null) {
            Messages.send(
                player,
                "<green><target> の近くで復活し、再び鎖が繋がりました！</green>",
                Messages.tag("target", aliveTeammate.name)
            )
        } else {
            Messages.sendSuccess(player, "スポーン地点で復活し、再び鎖が有効になりました！")
        }

        // 自分が復活したことで、まだ待機中だった他の仲間がいれば自分の視点へ憑依させる
        for (memberUuid in group.members) {
            if (memberUuid == player.uniqueId) continue
            val otherSession = waitingSessions[memberUuid] ?: continue
            val otherPlayer = Bukkit.getPlayer(memberUuid) ?: continue
            updateSpectatorAttachment(otherPlayer, group, otherSession)
        }
    }

    /**
     * ログアウト時に呼び出され、待機中だったプレイヤーの GameMode を確実に復元してからセッションを破棄する。
     */
    fun handlePlayerQuit(player: Player) {
        val uuid = player.uniqueId
        val session = waitingSessions.remove(uuid)
        if (session != null) {
            restorePlayerStateFromSpectator(player, session)
        }
        val group = groupManager.getGroupByPlayer(uuid)
        if (group != null) {
            reassignSpectatorsTargeting(uuid, group)
        }
    }

    /**
     * サーバー停止・プラグイン無効化時に、待機中だった全プレイヤーの GameMode を元に戻す。
     */
    fun restoreAllOnShutdown() {
        for ((uuid, session) in waitingSessions) {
            val player = Bukkit.getPlayer(uuid) ?: continue
            restorePlayerStateFromSpectator(player, session)
        }
        waitingSessions.clear()
        internalSpectateChangeGuard.clear()
        worldTransferGuard.clear()
    }

    /**
     * 安全にテレポートを実行する（乗車解除・落下距離リセット・ワールド移動ループ防止ガード付き）。
     */
    fun safeTeleport(player: Player, targetLocation: Location) {
        val uuid = player.uniqueId
        worldTransferGuard.add(uuid)
        try {
            if (player.isInsideVehicle) {
                player.leaveVehicle()
            }
            if (player.passengers.isNotEmpty()) {
                player.eject()
            }
            setSpectatorTargetSafely(player, null)
            player.fallDistance = 0f
            player.teleport(targetLocation)
            player.fallDistance = 0f
            player.portalCooldown = 100
        } finally {
            worldTransferGuard.remove(uuid)
        }
    }

    private fun reassignSpectatorsTargeting(unavailableTargetUuid: UUID, group: ChainGroup) {
        for (memberUuid in group.members) {
            val session = waitingSessions[memberUuid] ?: continue
            if (session.currentSpectateTargetUuid == unavailableTargetUuid) {
                session.currentSpectateTargetUuid = null
                val waitingPlayer = Bukkit.getPlayer(memberUuid) ?: continue
                updateSpectatorAttachment(waitingPlayer, group, session)
            }
        }
    }

    private fun restorePlayerStateFromSpectator(player: Player, session: RespawnWaitSession) {
        setSpectatorTargetSafely(player, null)
        player.gameMode = session.previousGameMode
        player.fallDistance = 0f
        player.fireTicks = 0
        player.velocity = Vector(0.0, 0.0, 0.0)
    }

    private fun setSpectatorTargetSafely(player: Player, target: Player?) {
        val uuid = player.uniqueId
        internalSpectateChangeGuard.add(uuid)
        try {
            player.spectatorTarget = target
        } finally {
            internalSpectateChangeGuard.remove(uuid)
        }
    }

    private fun resolvePersonalSpawnLocation(player: Player, fallbackWorldUid: UUID): Location {
        val personal = player.respawnLocation
        if (personal != null && personal.world != null) {
            return personal
        }
        val fallbackWorld = Bukkit.getWorld(fallbackWorldUid)
            ?: Bukkit.getWorlds().firstOrNull()
            ?: player.world
        return fallbackWorld.spawnLocation
    }

    private fun findSafeNearbyLocation(base: Location): Location {
        val world = base.world ?: return base
        val offsets = listOf(
            0.0 to 0.0,
            0.8 to 0.0,
            -0.8 to 0.0,
            0.0 to 0.8,
            0.0 to -0.8
        )
        for ((dx, dz) in offsets) {
            val candidate = base.clone().add(dx, 0.0, dz)
            val blockFeet = world.getBlockAt(candidate)
            val blockHead = world.getBlockAt(candidate.clone().add(0.0, 1.0, 0.0))
            if (blockFeet.isPassable && blockHead.isPassable) {
                return candidate
            }
        }
        return base.clone()
    }
}
