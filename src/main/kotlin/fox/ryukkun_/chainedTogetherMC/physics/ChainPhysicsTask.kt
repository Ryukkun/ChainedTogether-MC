package fox.ryukkun_.chainedTogetherMC.physics

import fox.ryukkun_.chainedTogetherMC.config.Messages
import fox.ryukkun_.chainedTogetherMC.config.PluginConfig
import fox.ryukkun_.chainedTogetherMC.manager.GroupManager
import fox.ryukkun_.chainedTogetherMC.model.ChainGroup
import fox.ryukkun_.chainedTogetherMC.model.LinkPair
import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.entity.Entity
import org.bukkit.entity.Player
import org.bukkit.util.Vector
import java.util.UUID
import kotlin.math.roundToInt

/**
 * 毎ティック実行され、全グループの鎖の張力計算・Velocity適用・ActionBar表示を行うタスク。
 */
class ChainPhysicsTask(
    private val config: PluginConfig,
    private val groupManager: GroupManager,
    private val onVisualUpdate: (Map<LinkPair, Double>) -> Unit = {}
) : Runnable {

    private var tickCounter: Long = 0L

    override fun run() {
        tickCounter++
        val nowMillis = System.currentTimeMillis()
        val activeLinkTensions = HashMap<LinkPair, Double>()
        val playerMaxTension = HashMap<UUID, Pair<Double, Double>>() // UUID -> (distance, maxDistance)

        for (group in groupManager.getAllGroups()) {
            val links = group.computeActiveLinks { uuid ->
                val p = Bukkit.getPlayer(uuid)
                p != null && isPlayerEligibleForChain(p)
            }
            if (links.isEmpty()) continue

            val params = buildPhysicsParams(group)

            // 複数リンクから同時に引っ張られる場合の合成速度加算マップ
            val pendingVelocityDelta = HashMap<UUID, Vec3>()
            val hangingPlayers = HashSet<UUID>()

            for (link in links) {
                val playerA = Bukkit.getPlayer(link.first) ?: continue
                val playerB = Bukkit.getPlayer(link.second) ?: continue
                if (playerA.world.uid != playerB.world.uid) continue

                val stateA = captureState(playerA)
                val stateB = captureState(playerB)

                val step = ChainPhysicsCalculator.calculateStep(stateA, stateB, params)
                activeLinkTensions[link] = step.tensionRatio

                updatePlayerMaxTension(playerMaxTension, playerA.uniqueId, step.distance, params.maxDistance)
                updatePlayerMaxTension(playerMaxTension, playerB.uniqueId, step.distance, params.maxDistance)

                // 復帰・TP直後の猶予時間中は視覚表示のみ行い、物理引っ張りはスキップする
                if (group.isInGracePeriod(playerA.uniqueId, nowMillis) ||
                    group.isInGracePeriod(playerB.uniqueId, nowMillis)
                ) {
                    continue
                }

                if (step.isTaut) {
                    pendingVelocityDelta.merge(playerA.uniqueId, step.deltaVelocityA, Vec3::plus)
                    pendingVelocityDelta.merge(playerB.uniqueId, step.deltaVelocityB, Vec3::plus)
                    if (step.isAHanging) hangingPlayers.add(playerA.uniqueId)
                    if (step.isBHanging) hangingPlayers.add(playerB.uniqueId)
                }
            }

            // 合成された速度ベクトルを上限クランプして各プレイヤー（または乗車中の乗り物）に適用
            for ((uuid, rawDelta) in pendingVelocityDelta) {
                val player = Bukkit.getPlayer(uuid) ?: continue
                val delta = rawDelta.clampLength(params.maxPullVelocity)
                applyVelocityDelta(player, delta)

                if (config.reduceFallDistanceWhileHanging && uuid in hangingPlayers) {
                    // 鎖で宙吊りになっている間は落下ダメージ蓄積と飛行キック判定を緩和
                    player.fallDistance = (player.fallDistance * 0.5f).coerceAtMost(2.5f)
                }
            }
        }

        // 視覚表現マネージャーへ現在の有効リンクと張力率を通知
        onVisualUpdate(activeLinkTensions)

        // ActionBar 張力ゲージの更新（負荷軽減のため 2 ticks ごとに送信）
        if (config.actionbarEnabled && tickCounter % 2L == 0L) {
            sendTensionActionBars(playerMaxTension)
        }
    }

    fun isPlayerEligibleForChain(player: Player): Boolean {
        if (!player.isOnline || player.isDead || !player.isValid) return false
        if (player.gameMode == GameMode.SPECTATOR) return false
        if (!config.affectCreative && player.gameMode == GameMode.CREATIVE) return false
        return true
    }

    private fun buildPhysicsParams(group: ChainGroup): PhysicsParameters =
        PhysicsParameters(
            maxDistance = group.maxDistanceOverride ?: config.maxDistance,
            pullStrength = group.pullStrengthOverride ?: config.pullStrength,
            damping = config.damping,
            maxPullVelocity = config.maxPullVelocity,
            groundWeight = config.groundWeight,
            climbingWeight = config.climbingWeight,
            airWeight = config.airWeight,
            sneakAnchorEnabled = config.sneakAnchorEnabled,
            sneakWeightMultiplier = config.sneakWeightMultiplier
        )

    private fun captureState(player: Player): PlayerPhysicsState {
        val targetEntity: Entity = if (config.pullVehicles && player.isInsideVehicle) {
            player.vehicle ?: player
        } else {
            player
        }
        val loc = targetEntity.location
        val vel = targetEntity.velocity
        @Suppress("DEPRECATION")
        val onGround = targetEntity.isOnGround
        return PlayerPhysicsState(
            position = Vec3(loc.x, loc.y, loc.z),
            velocity = Vec3(vel.x, vel.y, vel.z),
            isOnGround = onGround,
            isClimbing = player.isClimbing,
            isSneaking = player.isSneaking
        )
    }

    private fun applyVelocityDelta(player: Player, delta: Vec3) {
        if (delta.lengthSquared() < 1e-8) return
        val targetEntity: Entity = if (config.pullVehicles && player.isInsideVehicle) {
            player.vehicle ?: player
        } else {
            player
        }
        val current = targetEntity.velocity
        val next = Vec3(current.x + delta.x, current.y + delta.y, current.z + delta.z)
            .clampLength(3.5) // Paper の Velocity component 上限(4.0)に対する絶対安全マージン
        targetEntity.velocity = Vector(next.x, next.y, next.z)
    }

    private fun updatePlayerMaxTension(
        map: MutableMap<UUID, Pair<Double, Double>>,
        uuid: UUID,
        distance: Double,
        maxDistance: Double
    ) {
        val existing = map[uuid]
        if (existing == null || (distance / maxDistance) > (existing.first / existing.second)) {
            map[uuid] = distance to maxDistance
        }
    }

    private fun sendTensionActionBars(playerMaxTension: Map<UUID, Pair<Double, Double>>) {
        for ((uuid, pair) in playerMaxTension) {
            val (distance, maxDistance) = pair
            val ratio = (distance / maxDistance).coerceAtLeast(0.0)
            // 鎖がある程度張っている時（60%以上）のみActionBarを表示して邪魔にならないようにする
            if (ratio < 0.60) continue

            val player = Bukkit.getPlayer(uuid) ?: continue
            val filledBars = (ratio.coerceIn(0.0, 1.0) * 10.0).roundToInt()
            val emptyBars = 10 - filledBars
            val colorTag = when {
                ratio >= 1.0 -> "red"
                ratio >= config.tensionWarningRatio -> "gold"
                else -> "yellow"
            }
            val barStr = "■".repeat(filledBars) + "<dark_gray>" + "□".repeat(emptyBars) + "</dark_gray>"
            val distStr = String.format("%.1f / %.1fm", distance, maxDistance)
            player.sendActionBar(
                Messages.parseRaw("<gray>鎖の張力:</gray> <$colorTag>[$barStr] $distStr</$colorTag>")
            )
        }
    }
}
