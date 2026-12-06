package fox.ryukkun_.chainedTogetherMC.manager

import fox.ryukkun_.chainedTogetherMC.config.PluginConfig
import fox.ryukkun_.chainedTogetherMC.model.ChainGroup
import fox.ryukkun_.chainedTogetherMC.model.LinkPair
import fox.ryukkun_.chainedTogetherMC.physics.Vec3
import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.Sound
import org.bukkit.entity.Player
import java.util.UUID

/**
 * 視線方向から引き寄せ対象を選定するための候補データ（テスト可能な純粋モデル）。
 */
data class ReelCandidate(
    val uuid: UUID,
    val footY: Double,
    val bodyCenter: Vec3,
    val isAnchoredSurface: Boolean
)

/**
 * 視線方向に基づく引き寄せ対象選択・引き上げベクトル計算の純粋ロジック。
 */
object ReelTargetSelector {

    const val MIN_REEL_DISTANCE = 1.5
    const val MIN_HEIGHT_DIFF_FOR_ANCHORED = 0.5
    const val CLIFF_CLEARANCE_Y_OFFSET = 1.2
    const val LEVEL_CLEARANCE_Y_OFFSET = 0.6

    fun selectBestTarget(
        pullerEyePos: Vec3,
        pullerFootY: Double,
        pullerLookDir: Vec3,
        candidates: List<ReelCandidate>,
        minLookDot: Double
    ): ReelCandidate? {
        val lookNorm = pullerLookDir.normalizedOrZero()
        if (lookNorm.lengthSquared() < 1e-6) return null

        var bestCandidate: ReelCandidate? = null
        var bestDot = minLookDot

        for (candidate in candidates) {
            // 空中に浮いている、または引く側より 0.5m 以上下にいる相手のみ引き寄せ対象とする
            val isEligible = !candidate.isAnchoredSurface ||
                (pullerFootY - candidate.footY) >= MIN_HEIGHT_DIFF_FOR_ANCHORED
            if (!isEligible) continue

            val toTarget = candidate.bodyCenter - pullerEyePos
            val dist = toTarget.length()
            if (!dist.isFinite() || dist < MIN_REEL_DISTANCE) continue

            val dirToTarget = toTarget * (1.0 / dist)
            val dot = lookNorm.dot(dirToTarget)
            if (dot >= bestDot) {
                bestDot = dot
                bestCandidate = candidate
            }
        }
        return bestCandidate
    }

    fun computeReelPullVector(
        pullerFootPos: Vec3,
        targetBodyPos: Vec3,
        pullSpeed: Double
    ): Vec3? {
        val yOffset = if (targetBodyPos.y < pullerFootPos.y) {
            CLIFF_CLEARANCE_Y_OFFSET
        } else {
            LEVEL_CLEARANCE_Y_OFFSET
        }
        val destination = Vec3(
            pullerFootPos.x,
            pullerFootPos.y + yOffset,
            pullerFootPos.z
        )
        val diff = destination - targetBodyPos
        val dist = diff.length()
        if (!dist.isFinite() || dist < MIN_REEL_DISTANCE) return null
        return diff * (pullSpeed / dist)
    }
}

/**
 * スニーク＋素手右クリックによる「落ちた仲間の引き寄せ（リール巻き上げ）」セッションを管理する。
 */
class ReelManager(
    private val config: PluginConfig,
    private val groupManager: GroupManager,
    private val respawnManager: RespawnManager
) {
    private data class ReelSession(
        val pullerUuid: UUID,
        val targetUuid: UUID,
        var expireTick: Long
    )

    private val sessionsByPuller: MutableMap<UUID, ReelSession> = HashMap()
    private val lastSoundTickByPuller: MutableMap<UUID, Long> = HashMap()
    private var currentTick: Long = 0L

    /**
     * スニーク＋素手右クリック時に呼ばれ、視線方向にいる落下/下方メンバーの引き寄せを開始・延長する。
     */
    fun triggerReel(puller: Player): Player? {
        if (!config.reelEnabled) return null
        if (!puller.isSneaking || puller.gameMode == GameMode.SPECTATOR || puller.isDead) return null
        if (puller.isInsideVehicle || puller.isSleeping) return null
        if (respawnManager.isWaitingForRespawn(puller.uniqueId)) return null

        @Suppress("DEPRECATION")
        val pullerAnchored = puller.isOnGround || puller.isClimbing
        if (!pullerAnchored) return null

        val group = groupManager.getGroupByPlayer(puller.uniqueId) ?: return null
        val nowMillis = System.currentTimeMillis()
        if (group.isInGracePeriod(puller.uniqueId, nowMillis)) return null

        val activeLinks = group.computeActiveLinks { uuid ->
            val p = Bukkit.getPlayer(uuid)
            p != null && p.isOnline && !p.isDead && p.gameMode != GameMode.SPECTATOR
        }

        val candidates = ArrayList<ReelCandidate>(activeLinks.size)
        val candidatePlayers = HashMap<UUID, Player>()
        for (link in activeLinks) {
            if (!link.contains(puller.uniqueId)) continue
            val otherUuid = if (link.first == puller.uniqueId) link.second else link.first
            if (group.isInGracePeriod(otherUuid, nowMillis)) continue
            val other = Bukkit.getPlayer(otherUuid) ?: continue
            if (other.world.uid != puller.world.uid) continue
            if (other.isInsideVehicle || other.isSleeping) continue

            @Suppress("DEPRECATION")
            val otherAnchored = other.isOnGround || other.isClimbing
            val otherLoc = other.location
            candidates.add(
                ReelCandidate(
                    uuid = otherUuid,
                    footY = otherLoc.y,
                    bodyCenter = Vec3(otherLoc.x, otherLoc.y + 0.9, otherLoc.z),
                    isAnchoredSurface = otherAnchored
                )
            )
            candidatePlayers[otherUuid] = other
        }

        if (candidates.isEmpty()) return null

        val eyeLoc = puller.eyeLocation
        val lookVec = eyeLoc.direction
        val selected = ReelTargetSelector.selectBestTarget(
            pullerEyePos = Vec3(eyeLoc.x, eyeLoc.y, eyeLoc.z),
            pullerFootY = puller.location.y,
            pullerLookDir = Vec3(lookVec.x, lookVec.y, lookVec.z),
            candidates = candidates,
            minLookDot = config.reelMinLookDot
        ) ?: return null

        val targetPlayer = candidatePlayers[selected.uuid] ?: return null
        sessionsByPuller[puller.uniqueId] = ReelSession(
            pullerUuid = puller.uniqueId,
            targetUuid = selected.uuid,
            expireTick = currentTick + config.reelDurationTicks.toLong()
        )

        // 連打時の耳障りを防ぐため 4 ticks に1回だけ巻き上げ音を再生
        val lastSound = lastSoundTickByPuller[puller.uniqueId] ?: -100L
        if (currentTick - lastSound >= 4L) {
            lastSoundTickByPuller[puller.uniqueId] = currentTick
            puller.playSound(puller.location, Sound.BLOCK_CHAIN_STEP, 0.7f, 1.35f)
            targetPlayer.playSound(targetPlayer.location, Sound.BLOCK_CHAIN_STEP, 0.6f, 1.35f)
        }

        return targetPlayer
    }

    /**
     * 毎ティック物理タスクから呼ばれ、有効な引き寄せセッションからターゲットごとの引き上げベクトルと引き寄せ中リンク集合を返す。
     */
    fun tickAndCollectPulls(
        onlinePlayers: Map<UUID, Player>,
        activeLinks: Set<LinkPair>,
        nowMillis: Long
    ): Pair<Map<UUID, List<Vec3>>, Set<LinkPair>> {
        currentTick++
        if (sessionsByPuller.isEmpty()) {
            return emptyMap<UUID, List<Vec3>>() to emptySet()
        }

        val pullsByTarget = HashMap<UUID, MutableList<Vec3>>()
        val reelingLinks = HashSet<LinkPair>()

        val iterator = sessionsByPuller.entries.iterator()
        while (iterator.hasNext()) {
            val session = iterator.next().value
            if (currentTick > session.expireTick || !config.reelEnabled) {
                iterator.remove()
                continue
            }

            val puller = onlinePlayers[session.pullerUuid]
            val target = onlinePlayers[session.targetUuid]
            if (puller == null || target == null ||
                puller.isDead || target.isDead ||
                puller.gameMode == GameMode.SPECTATOR || target.gameMode == GameMode.SPECTATOR ||
                puller.isInsideVehicle || target.isInsideVehicle ||
                puller.isSleeping || target.isSleeping ||
                puller.world.uid != target.world.uid ||
                !puller.isSneaking
            ) {
                iterator.remove()
                continue
            }

            @Suppress("DEPRECATION")
            val pullerAnchored = puller.isOnGround || puller.isClimbing
            if (!pullerAnchored) {
                iterator.remove()
                continue
            }

            val link = LinkPair.of(puller.uniqueId, target.uniqueId)
            if (link !in activeLinks) {
                iterator.remove()
                continue
            }

            val group = groupManager.getGroupByPlayer(puller.uniqueId)
            if (group == null ||
                group.isInGracePeriod(puller.uniqueId, nowMillis) ||
                group.isInGracePeriod(target.uniqueId, nowMillis)
            ) {
                iterator.remove()
                continue
            }

            val pLoc = puller.location
            val tLoc = target.location
            val pullVec = ReelTargetSelector.computeReelPullVector(
                pullerFootPos = Vec3(pLoc.x, pLoc.y, pLoc.z),
                targetBodyPos = Vec3(tLoc.x, tLoc.y + 0.9, tLoc.z),
                pullSpeed = config.reelPullSpeed
            )

            if (pullVec == null) {
                // 十分近づいたため引き寄せ完了
                iterator.remove()
                continue
            }

            pullsByTarget.getOrPut(target.uniqueId) { ArrayList(2) }.add(pullVec)
            reelingLinks.add(link)
        }

        return pullsByTarget to reelingLinks
    }

    fun clearAll() {
        sessionsByPuller.clear()
        lastSoundTickByPuller.clear()
    }
}