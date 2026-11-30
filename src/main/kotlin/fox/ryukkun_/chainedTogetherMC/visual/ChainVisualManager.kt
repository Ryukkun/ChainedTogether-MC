package fox.ryukkun_.chainedTogetherMC.visual

import fox.ryukkun_.chainedTogetherMC.config.PluginConfig
import fox.ryukkun_.chainedTogetherMC.manager.GroupManager
import fox.ryukkun_.chainedTogetherMC.model.LinkPair
import fox.ryukkun_.chainedTogetherMC.physics.Vec3
import org.bukkit.Bukkit
import org.bukkit.Chunk
import org.bukkit.Color
import org.bukkit.Location
import org.bukkit.Material
import org.bukkit.NamespacedKey
import org.bukkit.World
import org.bukkit.block.data.BlockData
import org.bukkit.entity.BlockDisplay
import org.bukkit.entity.Entity
import org.bukkit.persistence.PersistentDataType
import org.bukkit.plugin.Plugin
import org.bukkit.util.Transformation
import org.joml.Quaternionf
import java.util.UUID

/**
 * BlockDisplay エンティティを用いた鎖の視覚描画とエンティティプール・クリーンアップを管理する。
 */
class ChainVisualManager(
    plugin: Plugin,
    private val config: PluginConfig,
    private val groupManager: GroupManager
) {
    private data class CachedLinkVisualState(
        val worldUid: UUID,
        val startPos: Vec3,
        val endPos: Vec3,
        val glowRgb: Int,
        val blockMaterial: Material,
        val interpolationDuration: Int,
        val maxDistance: Double,
        val maxSag: Double,
        val thickness: Double,
        val maxSegments: Int
    )

    val pdcKey: NamespacedKey = NamespacedKey(plugin, "chain_display")

    /** LinkPair -> 現在そのペアの鎖を描画している BlockDisplay リスト */
    private val displayPools: MutableMap<LinkPair, MutableList<BlockDisplay>> = HashMap()

    /** LinkPair -> 前回描画時の状態キャッシュ（静止時のスキップ判定用） */
    private val lastLinkStates: MutableMap<LinkPair, CachedLinkVisualState> = HashMap()

    /** 現在管理下にある有効な BlockDisplay の UUID セット（孤立判定用） */
    private val managedEntityIds: MutableSet<UUID> = HashSet()

    private var cachedMaterial: Material? = null
    private var cachedBlockData: BlockData? = null
    private val identityRightRot = Quaternionf()

    private var tickCounter: Long = 0L

    private fun getOrCreateBlockData(): BlockData {
        val mat = config.blockMaterial
        val existing = cachedBlockData
        if (existing != null && cachedMaterial == mat) {
            return existing
        }
        val created = mat.createBlockData()
        cachedMaterial = mat
        cachedBlockData = created
        return created
    }

    /**
     * 毎ティック物理タスクから呼び出され、アクティブな鎖の表示を更新する。
     */
    fun updateVisuals(
        activeLinkTensions: Map<LinkPair, Double>,
        reelingLinks: Set<LinkPair> = emptySet()
    ) {
        if (!config.visualEnabled) {
            if (displayPools.isNotEmpty()) clearAll()
            return
        }

        tickCounter++
        // 非アクティブになったリンクのエンティティは毎tick即座に消去する
        val staleLinks = displayPools.keys.filter { it !in activeLinkTensions.keys }
        for (stale in staleLinks) {
            removeLinkPool(stale)
        }

        if (tickCounter % config.updateIntervalTicks.toLong() != 0L) {
            return
        }

        val blockData = getOrCreateBlockData()
        val reusableLoc = Location(null, 0.0, 0.0, 0.0, 0f, 0f)

        for ((link, tensionRatio) in activeLinkTensions) {
            val playerA = Bukkit.getPlayer(link.first)
            val playerB = Bukkit.getPlayer(link.second)
            if (playerA == null || playerB == null || !playerA.isOnline || !playerB.isOnline ||
                playerA.world.uid != playerB.world.uid
            ) {
                removeLinkPool(link)
                continue
            }

            val world = playerA.world
            val group = groupManager.getGroupByPlayer(link.first)
            val maxDist = group?.maxDistanceOverride ?: config.maxDistance

            val startPos = getChainAnchor(playerA)
            val endPos = getChainAnchor(playerB)

            val glowColor = when {
                link in reelingLinks -> Color.fromRGB(80, 220, 255)
                config.tensionGlowEnabled && tensionRatio >= 1.0 -> Color.fromRGB(255, 50, 50)
                config.tensionGlowEnabled && tensionRatio >= config.tensionWarningRatio -> Color.fromRGB(255, 170, 40)
                else -> Color.fromRGB(155, 155, 155)
            }
            val glowRgb = glowColor.asRGB()

            val existingPool = displayPools[link]
            val prevState = lastLinkStates[link]
            if (existingPool != null && existingPool.isNotEmpty() && prevState != null &&
                prevState.worldUid == world.uid &&
                prevState.glowRgb == glowRgb &&
                prevState.blockMaterial == config.blockMaterial &&
                prevState.interpolationDuration == config.interpolationDuration &&
                prevState.maxDistance == maxDist &&
                prevState.maxSag == config.maxSag &&
                prevState.thickness == config.visualThickness &&
                prevState.maxSegments == config.maxSegmentsPerLink &&
                (startPos - prevState.startPos).lengthSquared() < 1e-4 &&
                (endPos - prevState.endPos).lengthSquared() < 1e-4 &&
                existingPool[0].isValid
            ) {
                continue
            }

            val segments = ChainCurveCalculator.computeSegments(
                start = startPos,
                end = endPos,
                maxDistance = maxDist,
                maxSag = config.maxSag,
                thickness = config.visualThickness,
                maxSegments = config.maxSegmentsPerLink
            )

            if (segments.isEmpty()) {
                removeLinkPool(link)
                continue
            }

            val pool = displayPools.getOrPut(link) { ArrayList(segments.size) }

            // 無効化されたエンティティまたは別ワールドのエンティティをプールから除去
            val iter = pool.iterator()
            while (iter.hasNext()) {
                val entity = iter.next()
                if (!entity.isValid || entity.world.uid != world.uid) {
                    managedEntityIds.remove(entity.uniqueId)
                    entity.remove()
                    iter.remove()
                }
            }

            // 足りない分をスポーン
            while (pool.size < segments.size) {
                val origin = segments[pool.size].origin
                reusableLoc.world = world
                reusableLoc.x = origin.x
                reusableLoc.y = origin.y
                reusableLoc.z = origin.z
                val display = world.spawn(reusableLoc, BlockDisplay::class.java) { bd ->
                    bd.isPersistent = false
                    bd.persistentDataContainer.set(pdcKey, PersistentDataType.BYTE, 1.toByte())
                    bd.block = blockData
                    bd.shadowRadius = 0f
                    bd.shadowStrength = 0f
                    bd.teleportDuration = config.interpolationDuration
                    bd.interpolationDuration = config.interpolationDuration
                    bd.interpolationDelay = 0
                    bd.isGlowing = true
                    bd.glowColorOverride = glowColor
                }
                managedEntityIds.add(display.uniqueId)
                pool.add(display)
            }

            // 余剰分を削除
            while (pool.size > segments.size) {
                val removed = pool.removeAt(pool.lastIndex)
                managedEntityIds.remove(removed.uniqueId)
                removed.remove()
            }

            // 各セグメントの座標と Transformation を更新（変化したプロパティのみ更新）
            reusableLoc.world = world
            for (i in segments.indices) {
                val seg = segments[i]
                val display = pool[i]

                if (display.block.material != config.blockMaterial) {
                    display.block = blockData
                }
                if (display.teleportDuration != config.interpolationDuration) {
                    display.teleportDuration = config.interpolationDuration
                }
                if (display.interpolationDuration != config.interpolationDuration) {
                    display.interpolationDuration = config.interpolationDuration
                }
                if (display.interpolationDelay != 0) {
                    display.interpolationDelay = 0
                }

                reusableLoc.x = seg.origin.x
                reusableLoc.y = seg.origin.y
                reusableLoc.z = seg.origin.z
                display.teleport(reusableLoc)
                display.transformation = Transformation(
                    seg.translation,
                    seg.leftRotation,
                    seg.scale,
                    identityRightRot
                )

                if (!display.isGlowing) {
                    display.isGlowing = true
                }
                if (display.glowColorOverride != glowColor) {
                    display.glowColorOverride = glowColor
                }
            }

            lastLinkStates[link] = CachedLinkVisualState(
                worldUid = world.uid,
                startPos = startPos,
                endPos = endPos,
                glowRgb = glowRgb,
                blockMaterial = config.blockMaterial,
                interpolationDuration = config.interpolationDuration,
                maxDistance = maxDist,
                maxSag = config.maxSag,
                thickness = config.visualThickness,
                maxSegments = config.maxSegmentsPerLink
            )
        }
    }

    /**
     * 特定プレイヤーに関連する全ての鎖表示を即座に削除する（死亡・ログアウト・離脱時）。
     */
    fun removeVisualsForPlayer(uuid: UUID) {
        val targetLinks = displayPools.keys.filter { it.contains(uuid) }
        for (link in targetLinks) {
            removeLinkPool(link)
        }
    }

    /**
     * 特定リンクペアの鎖表示を削除する。
     */
    fun removeLinkPool(link: LinkPair) {
        lastLinkStates.remove(link)
        val pool = displayPools.remove(link) ?: return
        for (entity in pool) {
            managedEntityIds.remove(entity.uniqueId)
            if (entity.isValid) {
                entity.remove()
            }
        }
    }

    /**
     * 全ての鎖エンティティを破棄する（onDisable / reload 時）。
     */
    fun clearAll() {
        for (pool in displayPools.values) {
            for (entity in pool) {
                if (entity.isValid) {
                    entity.remove()
                }
            }
        }
        displayPools.clear()
        lastLinkStates.clear()
        managedEntityIds.clear()
    }

    /**
     * 指定チャンク内の孤立した鎖 BlockDisplay エンティティを削除する。
     */
    fun purgeOrphanedDisplaysInChunk(chunk: Chunk) {
        for (entity in chunk.entities) {
            purgeIfOrphaned(entity)
        }
    }

    /**
     * 全ワールドのロード済みチャンクから孤立した鎖 BlockDisplay エンティティを削除する。
     */
    fun purgeAllOrphanedDisplays() {
        for (world: World in Bukkit.getWorlds()) {
            for (entity in world.entities) {
                purgeIfOrphaned(entity)
            }
        }
    }

    private fun purgeIfOrphaned(entity: Entity) {
        if (entity !is BlockDisplay) return
        if (entity.uniqueId in managedEntityIds) return
        if (entity.persistentDataContainer.has(pdcKey, PersistentDataType.BYTE)) {
            entity.remove()
        }
    }

    private fun getChainAnchor(player: org.bukkit.entity.Player): Vec3 {
        val loc = player.location
        val yOffset = if (player.isSneaking) 0.72 else 0.92
        return Vec3(loc.x, loc.y + yOffset, loc.z)
    }
}
