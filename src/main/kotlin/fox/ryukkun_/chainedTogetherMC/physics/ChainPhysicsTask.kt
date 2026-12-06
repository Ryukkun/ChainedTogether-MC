package fox.ryukkun_.chainedTogetherMC.physics

import fox.ryukkun_.chainedTogetherMC.config.PluginConfig
import fox.ryukkun_.chainedTogetherMC.manager.GroupManager
import fox.ryukkun_.chainedTogetherMC.manager.ReelManager
import fox.ryukkun_.chainedTogetherMC.model.ChainGroup
import fox.ryukkun_.chainedTogetherMC.model.LinkPair
import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.attribute.Attribute
import org.bukkit.entity.Boat
import org.bukkit.entity.Entity
import org.bukkit.entity.LivingEntity
import org.bukkit.entity.Minecart
import org.bukkit.entity.Player
import org.bukkit.potion.PotionEffectType
import org.bukkit.util.Vector
import java.util.LinkedHashMap
import java.util.UUID
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 毎ティック実行され、全グループの鎖の張力計算・Velocity適用・ActionBar表示を行うタスク。
 */
class ChainPhysicsTask(
    private val config: PluginConfig,
    private val groupManager: GroupManager,
    private val reelManager: ReelManager? = null,
    private val onVisualUpdate: (Map<LinkPair, Double>, Set<LinkPair>) -> Unit = { _, _ -> }
) : Runnable {

    private data class LastActionBarState(
        val cacheKey: Long,
        val sentTick: Long
    )

    private var tickCounter: Long = 0L

    /** クライアント主導移動のプレイヤーの実速度（落下速度含む）を算出するための前tick座標キャッシュ */
    private val lastPositions: MutableMap<UUID, Pair<UUID, Vec3>> = HashMap()
    private val currentTrueVelocities: MutableMap<UUID, Vec3> = HashMap()

    /** 通信ジッターで1〜2tick座標未更新になった際に速度をゼロ落ちさせないためのカウンタ */
    private val stationaryTicks: MutableMap<UUID, Int> = HashMap()

    /** ジャンプ時のコヨーテタイム重み遷移用：最後に接地していた tick */
    private val lastGroundedTick: MutableMap<UUID, Long> = HashMap()

    /** ActionBar の送信状態キャッシュ（同値再送スキップ用） */
    private val lastActionBars: MutableMap<UUID, LastActionBarState> = HashMap()

    /** (colorBucket, filledBars, distTenths, maxDistTenths) -> 合成済み Component LRUキャッシュ */
    private val actionBarComponentCache = object : LinkedHashMap<Long, Component>(128, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Component>): Boolean = size > 256
    }

    override fun run() {
        tickCounter++
        val nowMillis = System.currentTimeMillis()
        val activeLinkTensions = HashMap<LinkPair, Double>()
        val playerMaxTension = HashMap<UUID, Pair<Double, Double>>() // UUID -> (distance, maxDistance)

        val groups = groupManager.getAllGroups()

        // 全グループメンバーを1回だけ取得して実速度を更新し、オフライン分を掃除
        val activeMemberUuids = HashSet<UUID>()
        val onlinePlayers = HashMap<UUID, Player>()
        for (group in groups) {
            for (uuid in group.members) {
                activeMemberUuids.add(uuid)
                val p = Bukkit.getPlayer(uuid) ?: continue
                if (p.isOnline) {
                    onlinePlayers[uuid] = p
                    updateTrueVelocity(p)
                }
            }
        }
        lastPositions.keys.retainAll(activeMemberUuids)
        currentTrueVelocities.keys.retainAll(activeMemberUuids)
        stationaryTicks.keys.retainAll(activeMemberUuids)
        lastGroundedTick.keys.retainAll(activeMemberUuids)
        lastActionBars.keys.retainAll(activeMemberUuids)

        // キーを「速度適用対象エンティティUUID」に統一し、2人乗り乗り物への二重上書きを防止する
        val pendingPulls = HashMap<UUID, MutableList<Vec3>>()
        val pendingSoftBrakes = HashMap<UUID, MutableList<Vec3>>()
        val capturedStates = HashMap<UUID, PlayerPhysicsState>()
        val paramsByEntity = HashMap<UUID, PhysicsParameters>()
        val targetEntities = HashMap<UUID, Entity>()
        val hangingPlayers = HashSet<UUID>()

        for (group in groups) {
            val links = group.computeActiveLinks { uuid ->
                val p = onlinePlayers[uuid]
                p != null && isPlayerEligibleForChain(p)
            }
            if (links.isEmpty()) continue

            val params = buildPhysicsParams(group)

            for (link in links) {
                val playerA = onlinePlayers[link.first] ?: continue
                val playerB = onlinePlayers[link.second] ?: continue
                if (playerA.world.uid != playerB.world.uid) continue

                val entityA = resolveTargetEntity(playerA)
                val entityB = resolveTargetEntity(playerB)
                val entityIdA = entityA.uniqueId
                val entityIdB = entityB.uniqueId

                targetEntities[entityIdA] = entityA
                targetEntities[entityIdB] = entityB

                val stateA = capturedStates.getOrPut(entityIdA) { captureState(playerA, entityA) }
                val stateB = capturedStates.getOrPut(entityIdB) { captureState(playerB, entityB) }
                paramsByEntity[entityIdA] = params
                paramsByEntity[entityIdB] = params

                val step = ChainPhysicsCalculator.calculateStep(stateA, stateB, params)
                activeLinkTensions[link] = step.tensionRatio

                updatePlayerMaxTension(playerMaxTension, playerA.uniqueId, step.distance, params.maxDistance)
                updatePlayerMaxTension(playerMaxTension, playerB.uniqueId, step.distance, params.maxDistance)

                // 同じ乗り物に同乗している場合、または猶予時間中は物理引っ張りをスキップする
                if (entityIdA == entityIdB ||
                    group.isInGracePeriod(playerA.uniqueId, nowMillis) ||
                    group.isInGracePeriod(playerB.uniqueId, nowMillis)
                ) {
                    continue
                }

                if (step.isTaut) {
                    if (!playerA.isSleeping) {
                        step.pullVectorA?.let { pull ->
                            pendingPulls.getOrPut(entityIdA) { ArrayList(2) }.add(pull)
                        }
                    }
                    if (!playerB.isSleeping) {
                        step.pullVectorB?.let { pull ->
                            pendingPulls.getOrPut(entityIdB) { ArrayList(2) }.add(pull)
                        }
                    }
                    if (step.isAHanging) hangingPlayers.add(playerA.uniqueId)
                    if (step.isBHanging) hangingPlayers.add(playerB.uniqueId)
                } else {
                    if (!playerA.isSleeping) {
                        step.softBrakeA?.let { brake ->
                            pendingSoftBrakes.getOrPut(entityIdA) { ArrayList(2) }.add(brake)
                        }
                    }
                    if (!playerB.isSleeping) {
                        step.softBrakeB?.let { brake ->
                            pendingSoftBrakes.getOrPut(entityIdB) { ArrayList(2) }.add(brake)
                        }
                    }
                }
            }
        }

        // 右クリック引き寄せ（リール）のベクトルを合算
        val (reelPulls, reelingLinks) = reelManager?.tickAndCollectPulls(
            onlinePlayers = onlinePlayers,
            activeLinks = activeLinkTensions.keys,
            nowMillis = nowMillis
        ) ?: (emptyMap<UUID, List<Vec3>>() to emptySet())

        for ((targetPlayerUuid, pulls) in reelPulls) {
            val targetPlayer = onlinePlayers[targetPlayerUuid] ?: continue
            val entity = resolveTargetEntity(targetPlayer)
            targetEntities[entity.uniqueId] = entity
            pendingPulls.getOrPut(entity.uniqueId) { ArrayList(2) }.addAll(pulls)
            hangingPlayers.add(targetPlayerUuid)
        }

        // 全リンクの合力をエンティティごとに1回だけ解決し、目標速度を適用
        val entitiesToResolve = HashSet<UUID>(pendingPulls.keys.size + pendingSoftBrakes.keys.size)
        entitiesToResolve.addAll(pendingPulls.keys)
        entitiesToResolve.addAll(pendingSoftBrakes.keys)

        for (entityUuid in entitiesToResolve) {
            val targetEntity = targetEntities[entityUuid] ?: continue
            val state = capturedStates[entityUuid] ?: continue
            val params = paramsByEntity[entityUuid] ?: continue
            val pulls = pendingPulls[entityUuid] ?: emptyList()
            val brakes = pendingSoftBrakes[entityUuid] ?: emptyList()
            val resolvedVelocity = ChainPhysicsCalculator.resolvePlayerVelocity(state, pulls, params, brakes) ?: continue
            val safe = resolvedVelocity.clampLength(3.5) // Paper の Velocity component 上限(4.0)に対する絶対安全マージン
            targetEntity.velocity = Vector(safe.x, safe.y, safe.z)
        }

        if (config.reduceFallDistanceWhileHanging && hangingPlayers.isNotEmpty()) {
            for (playerUuid in hangingPlayers) {
                val player = onlinePlayers[playerUuid] ?: continue
                // 鎖で宙吊りまたは引き上げ中の間は落下ダメージ蓄積と飛行キック判定を緩和
                player.fallDistance = (player.fallDistance * 0.5f).coerceAtMost(2.5f)
            }
        }

        // 視覚表現マネージャーへ現在の有効リンクと張力率・引き寄せ中リンクを通知
        onVisualUpdate(activeLinkTensions, reelingLinks)

        // ActionBar 張力ゲージの更新（2 ticks ごとに差分チェックし、キャッシュ済み Component を送信）
        if (config.actionbarEnabled && tickCounter % 2L == 0L) {
            sendTensionActionBars(playerMaxTension, onlinePlayers)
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

    private fun resolveTargetEntity(player: Player): Entity =
        if (config.pullVehicles && player.isInsideVehicle) {
            player.vehicle ?: player
        } else {
            player
        }

    private fun detectMedium(player: Player, targetEntity: Entity, onGround: Boolean): MovementMedium = when {
        targetEntity is Boat -> MovementMedium.BOAT
        targetEntity is Minecart -> MovementMedium.MINECART
        targetEntity != player -> MovementMedium.RIDDEN_LIVING
        player.isGliding -> MovementMedium.ELYTRA
        player.isFlying -> MovementMedium.FLYING
        player.isInLava -> MovementMedium.LAVA
        player.isInWater -> MovementMedium.WATER
        player.isClimbing -> MovementMedium.CLIMBING
        onGround -> MovementMedium.GROUND
        else -> MovementMedium.AIR
    }

    private fun updateTrueVelocity(player: Player) {
        val targetEntity = resolveTargetEntity(player)
        val loc = targetEntity.location
        val worldUid = loc.world?.uid ?: return
        val currentPos = Vec3(loc.x, loc.y, loc.z)
        val prev = lastPositions.put(player.uniqueId, worldUid to currentPos)

        val serverVel = targetEntity.velocity
        val fallbackVel = Vec3(serverVel.x, serverVel.y, serverVel.z)

        val trueVel = if (prev != null && prev.first == worldUid) {
            val delta = currentPos - prev.second
            val lenSq = delta.lengthSquared()
            when {
                // テレポート直後などの極端な座標飛びは実速度として扱わない
                lenSq > 25.0 -> {
                    stationaryTicks[player.uniqueId] = 0
                    fallbackVel
                }
                // 通信ジッターによる 1〜2 tick の座標未更新では即座に ZERO へリセットしない
                lenSq < 1e-8 -> {
                    val stalled = (stationaryTicks[player.uniqueId] ?: 0) + 1
                    stationaryTicks[player.uniqueId] = stalled
                    if (stalled <= 2) {
                        (currentTrueVelocities[player.uniqueId] ?: Vec3.ZERO) * 0.90
                    } else {
                        Vec3.ZERO
                    }
                }
                else -> {
                    val prevStalled = stationaryTicks[player.uniqueId] ?: 0
                    stationaryTicks[player.uniqueId] = 0
                    if (prevStalled >= 1) {
                        // まとめ到着したパケットの過大差分を 1 tick 分へ正規化
                        delta * (1.0 / (prevStalled + 1).coerceAtMost(2).toDouble())
                    } else {
                        delta
                    }
                }
            }
        } else {
            stationaryTicks[player.uniqueId] = 0
            fallbackVel
        }
        currentTrueVelocities[player.uniqueId] = trueVel
    }

    private fun captureState(player: Player, targetEntity: Entity): PlayerPhysicsState {
        val loc = targetEntity.location
        val serverVel = targetEntity.velocity
        val vel = currentTrueVelocities[player.uniqueId] ?: Vec3(serverVel.x, serverVel.y, serverVel.z)
        @Suppress("DEPRECATION")
        val onGround = targetEntity.isOnGround
        val isPlayerSelf = targetEntity == player
        val medium = detectMedium(player, targetEntity, onGround)
        if (medium == MovementMedium.GROUND || medium == MovementMedium.CLIMBING) {
            lastGroundedTick[player.uniqueId] = tickCounter
        }
        val ticksSinceGrounded = (tickCounter - (lastGroundedTick[player.uniqueId] ?: -1000L)).toInt().coerceAtLeast(0)
        return PlayerPhysicsState(
            position = Vec3(loc.x, loc.y, loc.z),
            velocity = vel,
            isOnGround = onGround,
            isClimbing = if (isPlayerSelf) player.isClimbing else false,
            isSneaking = if (isPlayerSelf) player.isSneaking else false,
            medium = medium,
            isSprinting = if (isPlayerSelf) player.isSprinting else false,
            ticksSinceGrounded = ticksSinceGrounded,
            effectiveGravity = resolveEffectiveGravity(targetEntity, vel.y)
        )
    }

    private fun resolveEffectiveGravity(targetEntity: Entity, velY: Double): Double {
        val living = targetEntity as? LivingEntity ?: return 0.08
        val base = living.getAttribute(Attribute.GRAVITY)?.value ?: 0.08
        if (velY <= 0.0 && living.hasPotionEffect(PotionEffectType.SLOW_FALLING)) {
            return min(base, 0.01)
        }
        return base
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

    private fun sendTensionActionBars(
        playerMaxTension: Map<UUID, Pair<Double, Double>>,
        onlinePlayers: Map<UUID, Player>
    ) {
        for ((uuid, pair) in playerMaxTension) {
            val (distance, maxDistance) = pair
            val ratio = (distance / maxDistance).coerceAtLeast(0.0)
            // 鎖がある程度張っている時（60%以上）のみActionBarを表示して邪魔にならないようにする
            if (ratio < 0.60) continue

            val player = onlinePlayers[uuid] ?: continue
            val filledBars = (ratio.coerceIn(0.0, 1.0) * 10.0).roundToInt()
            val colorBucket = when {
                ratio >= 1.0 -> COLOR_RED
                ratio >= config.tensionWarningRatio -> COLOR_GOLD
                else -> COLOR_YELLOW
            }
            val distTenths = (distance * 10.0).roundToInt().coerceIn(0, 0xFFFFF)
            val maxDistTenths = (maxDistance * 10.0).roundToInt().coerceIn(0, 0xFFFFF)

            val cacheKey = (colorBucket.toLong() shl 48) or
                (filledBars.toLong() shl 40) or
                (distTenths.toLong() shl 20) or
                maxDistTenths.toLong()

            val prev = lastActionBars[uuid]
            if (prev != null && prev.cacheKey == cacheKey && (tickCounter - prev.sentTick) < ACTIONBAR_REFRESH_INTERVAL_TICKS) {
                continue
            }

            val component = actionBarComponentCache.getOrPut(cacheKey) {
                buildActionBarComponent(colorBucket, filledBars, distTenths, maxDistTenths)
            }
            player.sendActionBar(component)
            lastActionBars[uuid] = LastActionBarState(cacheKey, tickCounter)
        }
    }

    private fun buildActionBarComponent(
        colorBucket: Int,
        filledBars: Int,
        distTenths: Int,
        maxDistTenths: Int
    ): Component {
        val color = BUCKET_COLORS[colorBucket]
        val gaugeComponent = GAUGE_COMPONENTS[colorBucket][filledBars]
        val distText = " ${distTenths / 10}.${distTenths % 10} / ${maxDistTenths / 10}.${maxDistTenths % 10}m"
        return Component.text()
            .append(ACTIONBAR_PREFIX)
            .append(gaugeComponent)
            .append(Component.text(distText, color))
            .build()
    }

    companion object {
        private const val COLOR_YELLOW = 0
        private const val COLOR_GOLD = 1
        private const val COLOR_RED = 2
        private const val ACTIONBAR_REFRESH_INTERVAL_TICKS = 25L

        private val BUCKET_COLORS = arrayOf(
            NamedTextColor.YELLOW,
            NamedTextColor.GOLD,
            NamedTextColor.RED
        )

        private val ACTIONBAR_PREFIX: Component = Component.text("鎖の張力: ", NamedTextColor.GRAY)

        /** [colorBucket][filledBars] の全33通りを起動時に事前生成 */
        private val GAUGE_COMPONENTS: Array<Array<Component>> = Array(3) { bucket ->
            val color = BUCKET_COLORS[bucket]
            Array(11) { filled ->
                val empty = 10 - filled
                Component.text()
                    .color(color)
                    .append(Component.text("["))
                    .append(Component.text("■".repeat(filled)))
                    .append(Component.text("□".repeat(empty), NamedTextColor.DARK_GRAY))
                    .append(Component.text("]"))
                    .build()
            }
        }
    }
}
