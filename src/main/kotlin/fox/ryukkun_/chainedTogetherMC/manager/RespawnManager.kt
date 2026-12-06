package fox.ryukkun_.chainedTogetherMC.manager

import fox.ryukkun_.chainedTogetherMC.config.Messages
import fox.ryukkun_.chainedTogetherMC.config.PluginConfig
import fox.ryukkun_.chainedTogetherMC.model.ChainGroup
import fox.ryukkun_.chainedTogetherMC.visual.ChainVisualManager
import net.kyori.adventure.title.Title
import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.Location
import org.bukkit.World
import org.bukkit.entity.Player
import org.bukkit.plugin.Plugin
import org.bukkit.potion.PotionEffect
import org.bukkit.potion.PotionEffectType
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
        var currentSpectateTargetUuid: UUID? = null,
        var attachDelayTicks: Int = 2
    )

    private val waitingSessions: MutableMap<UUID, RespawnWaitSession> = HashMap()

    /** プラグイン内部で spectatorTarget を変更・解除する際にイベントキャンセルをバイパスするガード */
    private val internalSpectateChangeGuard: MutableSet<UUID> = HashSet()

    /** ワールド移動追従TPの無限ループを防止するためのガードセット */
    val worldTransferGuard: MutableSet<UUID> = HashSet()

    /** 連帯責任死亡の連鎖発火を防止するガードセット */
    private val sharedDeathGuard: MutableSet<UUID> = HashSet()

    fun isWaitingForRespawn(uuid: UUID): Boolean = waitingSessions.containsKey(uuid)

    fun shouldFreezeInDarkness(uuid: UUID): Boolean {
        val session = waitingSessions[uuid] ?: return false
        return session.currentSpectateTargetUuid == null
    }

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

        // 連帯責任モードが有効な場合、この死亡が引き金なら他の生存メンバーも道連れで即死させる
        val isSharedDeathEnabled = group.sharedDeathOverride ?: config.sharedDeath
        if (isSharedDeathEnabled && !sharedDeathGuard.remove(uuid)) {
            val teammatesToKill = group.members.mapNotNull { memberUuid ->
                if (memberUuid == uuid) return@mapNotNull null
                val m = Bukkit.getPlayer(memberUuid) ?: return@mapNotNull null
                if (m.isOnline && !m.isDead && !isWaitingForRespawn(memberUuid)) m else null
            }
            if (teammatesToKill.isNotEmpty()) {
                for (member in group.members) {
                    val p = Bukkit.getPlayer(member) ?: continue
                    if (p.isOnline) {
                        Messages.send(
                            p,
                            "<red><bold>[連帯責任]</bold> <player> の死亡によりグループ全員が倒れました！</red>",
                            Messages.tag("player", player.name)
                        )
                    }
                }
                for (teammate in teammatesToKill) {
                    sharedDeathGuard.add(teammate.uniqueId)
                    try {
                        teammate.health = 0.0
                    } finally {
                        sharedDeathGuard.remove(teammate.uniqueId)
                    }
                }
            }
        }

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

        // リスポーン処理完了の 1 tick 後に待機モードへ移行（生存者がいれば SPECTATOR、いなければ ADVENTURE 暗転）
        Bukkit.getScheduler().runTask(plugin, Runnable {
            if (!player.isOnline || !waitingSessions.containsKey(player.uniqueId)) return@Runnable
            session.attachDelayTicks = 2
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

            updateSpectatorAttachment(player, group, session)

            // 1秒ごとにカウントダウン表示
            if (session.remainingTicks % 20 == 0) {
                val secondsLeft = ceil(session.remainingTicks / 20.0).toInt()
                val targetName = session.currentSpectateTargetUuid?.let { Bukkit.getPlayer(it)?.name }
                val subText = if (targetName != null) {
                    "<gray><white>$targetName</white> の視点を観戦中</gray>"
                } else {
                    "<yellow>生存メンバーなし（暗転待機中）</yellow>"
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
     * 生存メンバーの有無に応じて、SPECTATOR 強制憑依(ride) または ADVENTURE 暗転待機を切り替える。
     * 憑依が完了するまで毎ティック再試行し、TP/モード切替直後の2tickは暗転で地下透視を防ぐ。
     */
    fun updateSpectatorAttachment(player: Player, group: ChainGroup, session: RespawnWaitSession) {
        // 現在の憑依先がまだ生存しているか確認し、いなければ別の生存メンバーを探す
        val currentTarget = session.currentSpectateTargetUuid?.let { Bukkit.getPlayer(it) }
            ?.takeIf { isPlayerAliveAndActive(it) && group.contains(it.uniqueId) }
            ?: findAliveTeammate(group, player.uniqueId, player.world.uid)

        if (currentTarget != null) {
            val targetChanged = session.currentSpectateTargetUuid != currentTarget.uniqueId
            session.currentSpectateTargetUuid = currentTarget.uniqueId

            if (player.gameMode != GameMode.SPECTATOR) {
                player.gameMode = GameMode.SPECTATOR
                session.attachDelayTicks = 2
            }

            // 別ワールドまたは距離が離れている場合は、まず憑依先の座標へ移動させてエンティティを読み込ませる
            if (targetChanged ||
                player.world.uid != currentTarget.world.uid ||
                player.location.distanceSquared(currentTarget.location) > 256.0
            ) {
                safeTeleport(player, currentTarget.location)
                session.attachDelayTicks = 2
            }

            // TP/モード切替直後の数ティックはクライアントへ対象エンティティが同期されるまで待ち、暗転で透視を防ぐ
            if (session.attachDelayTicks > 0) {
                session.attachDelayTicks--
                applyBlindness(player, 25)
                return
            }

            // 乗り移りが完了するまで毎ティック強制設定する
            if (player.spectatorTarget?.uniqueId != currentTarget.uniqueId) {
                applyBlindness(player, 25)
                setSpectatorTargetSafely(player, currentTarget)
            } else {
                player.removePotionEffect(PotionEffectType.BLINDNESS)
            }
            player.removePotionEffect(PotionEffectType.INVISIBILITY)
        } else {
            // チームメンバーが誰も生きていない場合は SPECTATOR にせず ADVENTURE + 暗転固定にして地下透視を防止
            session.currentSpectateTargetUuid = null
            if (player.spectatorTarget != null) {
                setSpectatorTargetSafely(player, null)
            }
            if (player.gameMode != GameMode.ADVENTURE) {
                player.gameMode = GameMode.ADVENTURE
            }
            player.isCollidable = false
            player.allowFlight = true
            player.isFlying = true
            player.velocity = Vector(0.0, 0.0, 0.0)
            player.fallDistance = 0f
            applyBlindness(player, 40)
            player.addPotionEffect(PotionEffect(PotionEffectType.INVISIBILITY, 40, 0, false, false, false))
        }
    }

    private fun applyBlindness(player: Player, durationTicks: Int) {
        player.addPotionEffect(PotionEffect(PotionEffectType.BLINDNESS, durationTicks, 1, false, false, false))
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
            resolvePersonalSpawnLocation(player)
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
        player.removePotionEffect(PotionEffectType.BLINDNESS)
        player.removePotionEffect(PotionEffectType.INVISIBILITY)
        player.isCollidable = true
        player.gameMode = session.previousGameMode
        if (session.previousGameMode != GameMode.CREATIVE && session.previousGameMode != GameMode.SPECTATOR) {
            player.isFlying = false
            player.allowFlight = false
        }
        player.fallDistance = 0f
        player.fireTicks = 0
        player.velocity = Vector(0.0, 0.0, 0.0)
    }

    private fun setSpectatorTargetSafely(player: Player, target: Player?) {
        if (player.gameMode != GameMode.SPECTATOR) return
        val uuid = player.uniqueId
        internalSpectateChangeGuard.add(uuid)
        try {
            player.spectatorTarget = target
        } finally {
            internalSpectateChangeGuard.remove(uuid)
        }
    }

    private fun resolvePersonalSpawnLocation(player: Player): Location {
        val personal = player.respawnLocation
        if (personal != null && personal.world != null) {
            return personal
        }
        // ベッド・リスポーンアンカー未設定時は死亡ディメンション（ネザー/エンド等）ではなく、必ずオーバーワールドの初期スポーンへ戻す
        val overworld = Bukkit.getWorlds().firstOrNull { it.environment == World.Environment.NORMAL }
            ?: Bukkit.getWorlds().firstOrNull()
            ?: player.world
        return overworld.spawnLocation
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
