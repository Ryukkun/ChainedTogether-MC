package fox.ryukkun_.chainedTogetherMC.visual

import fox.ryukkun_.chainedTogetherMC.config.PluginConfig
import fox.ryukkun_.chainedTogetherMC.manager.GroupManager
import fox.ryukkun_.chainedTogetherMC.model.LinkPair
import fox.ryukkun_.chainedTogetherMC.physics.Vec3
import org.bukkit.Bukkit
import org.bukkit.Chunk
import org.bukkit.Color
import org.bukkit.Location
import org.bukkit.NamespacedKey
import org.bukkit.World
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
    val pdcKey: NamespacedKey = NamespacedKey(plugin, "chain_display")

    /** LinkPair -> 現在そのペアの鎖を描画している BlockDisplay リスト */
    private val displayPools: MutableMap<LinkPair, MutableList<BlockDisplay>> = HashMap()

    /** 現在管理下にある有効な BlockDisplay の UUID セット（孤立判定用） */
    private val managedEntityIds: MutableSet<UUID> = HashSet()

    private var tickCounter: Long = 0L

    /**
     * 毎ティック物理タスクから呼び出され、アクティブな鎖の表示を更新する。
     */
    fun updateVisuals(activeLinkTensions: Map<LinkPair, Double>) {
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

        val blockData = config.blockMaterial.createBlockData()
        val identityRightRot = Quaternionf()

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
                val spawnLoc = Location(world, origin.x, origin.y, origin.z, 0f, 0f)
                val display = world.spawn(spawnLoc, BlockDisplay::class.java) { bd ->
                    bd.isPersistent = false
                    bd.persistentDataContainer.set(pdcKey, PersistentDataType.BYTE, 1.toByte())
                    bd.block = blockData
                    bd.shadowRadius = 0f
                    bd.shadowStrength = 0f
                    bd.teleportDuration = config.interpolationDuration
                    bd.interpolationDuration = config.interpolationDuration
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

            val shouldGlow = config.tensionGlowEnabled && tensionRatio >= config.tensionWarningRatio
            val glowColor = when {
                !shouldGlow -> null
                tensionRatio >= 1.0 -> Color.fromRGB(255, 50, 50)
                else -> Color.fromRGB(255, 170, 40)
            }

            // 各セグメントの座標と Transformation を更新
            for (i in segments.indices) {
                val seg = segments[i]
                val display = pool[i]

                if (display.block.material != config.blockMaterial) {
                    display.block = blockData
                }
                display.teleportDuration = config.interpolationDuration
                display.interpolationDuration = config.interpolationDuration
                display.interpolationDelay = 0

                display.teleport(Location(world, seg.origin.x, seg.origin.y, seg.origin.z, 0f, 0f))
                display.transformation = Transformation(
                    seg.translation,
                    seg.leftRotation,
                    seg.scale,
                    identityRightRot
                )

                if (shouldGlow && glowColor != null) {
                    display.isGlowing = true
                    display.glowColorOverride = glowColor
                } else if (display.isGlowing) {
                    display.isGlowing = false
                    display.glowColorOverride = null
                }
            }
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
