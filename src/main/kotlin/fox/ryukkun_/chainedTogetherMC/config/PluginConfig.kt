package fox.ryukkun_.chainedTogetherMC.config

import dev.dejvokep.boostedyaml.YamlDocument
import dev.dejvokep.boostedyaml.dvs.versioning.BasicVersioning
import dev.dejvokep.boostedyaml.settings.dumper.DumperSettings
import dev.dejvokep.boostedyaml.settings.general.GeneralSettings
import dev.dejvokep.boostedyaml.settings.loader.LoaderSettings
import dev.dejvokep.boostedyaml.settings.updater.UpdaterSettings
import fox.ryukkun_.chainedTogetherMC.model.ChainTopology
import fox.ryukkun_.chainedTogetherMC.model.FriendlyFireMode
import org.bukkit.Material
import java.io.File
import java.io.InputStream

/**
 * BoostedYAML を用いて config.yml を読み書き・マイグレーションする設定マネージャー。
 */
class PluginConfig(
    private val dataFolder: File,
    private val defaultResourceProvider: () -> InputStream?
) {
    private lateinit var yaml: YamlDocument

    // Physics
    var maxDistance: Double = 8.0; private set
    var pullStrength: Double = 0.18; private set
    var damping: Double = 0.25; private set
    var maxPullVelocity: Double = 0.85; private set
    var groundWeight: Double = 1.0; private set
    var climbingWeight: Double = 1.5; private set
    var airWeight: Double = 0.35; private set
    var sneakAnchorEnabled: Boolean = true; private set
    var sneakWeightMultiplier: Double = 2.5; private set
    var reduceFallDistanceWhileHanging: Boolean = true; private set
    var pullVehicles: Boolean = true; private set
    var reelEnabled: Boolean = true; private set
    var reelItem: Material = Material.STICK; private set
    var reelDurationTicks: Int = 12; private set
    var reelPullSpeed: Double = 0.50; private set
    var reelMinLookDot: Double = 0.25; private set

    // Visual
    var visualEnabled: Boolean = true; private set
    var blockMaterial: Material = Material.IRON_CHAIN; private set
    var visualThickness: Double = 0.35; private set
    var maxSegmentsPerLink: Int = 12; private set
    var maxSag: Double = 1.2; private set
    var interpolationDuration: Int = 1; private set
    var updateIntervalTicks: Int = 1; private set
    var tensionGlowEnabled: Boolean = true; private set
    var tensionWarningRatio: Double = 0.8; private set
    var actionbarEnabled: Boolean = true; private set

    // Groups & Commands
    var defaultTopology: ChainTopology = ChainTopology.CHAIN; private set
    var maxGroupSize: Int = 8; private set
    var requireConsent: Boolean = true; private set
    var requestTimeoutSeconds: Int = 30; private set
    var allowSelfUnlink: Boolean = true; private set

    // Gameplay / Respawn
    var respawnWaitSeconds: Int = 10; private set
    var gracePeriodSeconds: Int = 3; private set
    var affectCreative: Boolean = true; private set
    var friendlyFireMode: FriendlyFireMode = FriendlyFireMode.OFF; private set
    var sharedDeath: Boolean = false; private set
    var preventLeaveWhileFalling: Boolean = true; private set

    /**
     * config.yml を読み込み、設定値の妥当性チェックに伴う警告メッセージ一覧を返す。
     */
    fun loadOrReload(): List<String> {
        val warnings = mutableListOf<String>()
        val configFile = File(dataFolder, "config.yml")
        val defaults = defaultResourceProvider()
            ?: error("Default config.yml not found in plugin resources")

        yaml = defaults.use { stream ->
            YamlDocument.create(
                configFile,
                stream,
                GeneralSettings.DEFAULT,
                LoaderSettings.builder().setAutoUpdate(true).build(),
                DumperSettings.DEFAULT,
                UpdaterSettings.builder().setVersioning(BasicVersioning("config-version")).build()
            )
        }
        yaml.update()
        yaml.save()

        val rawMaxDist = yaml.getDouble("physics.max-distance", 8.0)
        if (rawMaxDist < 1.0) warnings.add("physics.max-distance ($rawMaxDist) は 1.0 未満のため 1.0 に補正されました。")
        maxDistance = rawMaxDist.coerceAtLeast(1.0)

        pullStrength = yaml.getDouble("physics.pull-strength", 0.18).coerceAtLeast(0.01)
        damping = yaml.getDouble("physics.damping", 0.25).coerceIn(0.0, 1.0)

        val rawMaxVel = yaml.getDouble("physics.max-pull-velocity", 0.85)
        if (rawMaxVel !in 0.2..3.8) {
            warnings.add("physics.max-pull-velocity ($rawMaxVel) は安全範囲 (0.2〜3.8) 外のため補正されました。")
        }
        maxPullVelocity = rawMaxVel.coerceIn(0.2, 3.8)

        groundWeight = yaml.getDouble("physics.ground-weight", 1.0).coerceAtLeast(0.01)
        climbingWeight = yaml.getDouble("physics.climbing-weight", 1.5).coerceAtLeast(0.01)
        airWeight = yaml.getDouble("physics.air-weight", 0.35).coerceAtLeast(0.01)
        sneakAnchorEnabled = yaml.getBoolean("physics.sneak-anchor-enabled", true)
        sneakWeightMultiplier = yaml.getDouble("physics.sneak-weight-multiplier", 2.5).coerceAtLeast(1.0)
        reduceFallDistanceWhileHanging = yaml.getBoolean("physics.reduce-fall-distance-while-hanging", true)
        pullVehicles = yaml.getBoolean("physics.pull-vehicles", true)
        reelEnabled = yaml.getBoolean("physics.reel-enabled", true)
        val rawReelItemName = yaml.getString("physics.reel-item", "STICK")
        val resolvedReelItem = Material.matchMaterial(rawReelItemName)
        if (resolvedReelItem == null ||
            resolvedReelItem == Material.AIR ||
            resolvedReelItem == Material.CAVE_AIR ||
            resolvedReelItem == Material.VOID_AIR
        ) {
            warnings.add("physics.reel-item '$rawReelItemName' が無効なため 'STICK' にフォールバックしました。")
            reelItem = Material.STICK
        } else {
            reelItem = resolvedReelItem
        }
        reelDurationTicks = yaml.getInt("physics.reel-duration-ticks", 12).coerceIn(1, 40)
        reelPullSpeed = yaml.getDouble("physics.reel-pull-speed", 0.50).coerceIn(0.1, 2.0)
        reelMinLookDot = yaml.getDouble("physics.reel-min-look-dot", 0.25).coerceIn(-1.0, 0.99)

        visualEnabled = yaml.getBoolean("visual.enabled", true)
        val rawMatName = yaml.getString("visual.block-material", "IRON_CHAIN")
        val resolvedMat = resolveChainMaterial(rawMatName)
        if (!resolvedMat.name.equals(rawMatName, ignoreCase = true)) {
            warnings.add("visual.block-material '$rawMatName' が無効なため '${resolvedMat.name}' にフォールバックしました。")
        }
        blockMaterial = resolvedMat

        visualThickness = yaml.getDouble("visual.thickness", 0.35).coerceIn(0.05, 1.5)
        maxSegmentsPerLink = yaml.getInt("visual.max-segments-per-link", 12).coerceIn(2, 64)
        maxSag = yaml.getDouble("visual.max-sag", 1.2).coerceAtLeast(0.0)
        interpolationDuration = yaml.getInt("visual.interpolation-duration", 1).coerceIn(0, 10)
        updateIntervalTicks = yaml.getInt("visual.update-interval-ticks", 1).coerceIn(1, 20)
        tensionGlowEnabled = yaml.getBoolean("visual.tension-glow-enabled", true)
        tensionWarningRatio = yaml.getDouble("visual.tension-warning-ratio", 0.8).coerceIn(0.1, 1.0)
        actionbarEnabled = yaml.getBoolean("visual.actionbar-enabled", true)

        val rawTopoName = yaml.getString("groups.default-topology", "CHAIN")
        val parsedTopo = ChainTopology.fromStringOrNull(rawTopoName)
        if (parsedTopo == null) {
            warnings.add("groups.default-topology '$rawTopoName' が無効なため 'CHAIN' にフォールバックしました（有効値: CHAIN, RING, HUB）。")
        }
        defaultTopology = parsedTopo ?: ChainTopology.CHAIN

        maxGroupSize = yaml.getInt("groups.max-group-size", 8)
        requireConsent = yaml.getBoolean("groups.require-consent", true)
        requestTimeoutSeconds = yaml.getInt("groups.request-timeout-seconds", 30).coerceAtLeast(5)
        allowSelfUnlink = yaml.getBoolean("groups.allow-self-unlink", true)

        respawnWaitSeconds = yaml.getInt("gameplay.respawn-wait-seconds", 10).coerceIn(1, 120)
        gracePeriodSeconds = yaml.getInt("gameplay.grace-period-seconds", 3).coerceIn(0, 30)
        affectCreative = yaml.getBoolean("gameplay.affect-creative", true)

        val rawFf = yaml.getString("gameplay.friendly-fire", "off")
        val parsedFf = FriendlyFireMode.fromStringOrNull(rawFf)
        if (parsedFf == null) {
            warnings.add("gameplay.friendly-fire '$rawFf' が無効なため 'off' にフォールバックしました（有効値: off, knockback, on）。")
        }
        friendlyFireMode = parsedFf ?: FriendlyFireMode.OFF

        sharedDeath = yaml.getBoolean("gameplay.shared-death", false)
        preventLeaveWhileFalling = yaml.getBoolean("gameplay.prevent-leave-while-falling", true)

        return warnings
    }

    data class ConfigEntry(
        val category: String,
        val fullKey: String,
        val shortKey: String,
        val description: String,
        val rangeHint: String,
        val suggestions: List<String>,
        val getter: () -> String,
        val updater: (String) -> Result<Unit>
    )

    val configEntries: List<ConfigEntry> by lazy { buildConfigEntries() }

    fun findConfigEntry(key: String): ConfigEntry? {
        val normalized = key.trim().lowercase()
        return configEntries.firstOrNull {
            it.fullKey.equals(normalized, ignoreCase = true) ||
                it.shortKey.equals(normalized, ignoreCase = true)
        }
    }

    /**
     * /chain config <項目> <値> からグローバル設定を変更し、config.yml に即時保存する。
     */
    fun updateConfigValue(key: String, rawValue: String): Result<ConfigEntry> {
        val entry = findConfigEntry(key)
            ?: return Result.failure(IllegalArgumentException("不明な設定項目 '$key' です"))
        val res = entry.updater(rawValue)
        if (res.isFailure) {
            return Result.failure(res.exceptionOrNull() ?: IllegalArgumentException("設定値の更新に失敗しました"))
        }
        yaml.save()
        return Result.success(entry)
    }

    private fun buildConfigEntries(): List<ConfigEntry> = listOf(
        // physics (16)
        doubleEntry("physics", "max-distance", "鎖の最大長（ブロック単位）", 1.0, 64.0, listOf("6.0", "8.0", "12.0"), { maxDistance.toString() }) { maxDistance = it },
        doubleEntry("physics", "pull-strength", "超過距離に対する引き戻し強度", 0.01, 2.0, listOf("0.12", "0.18", "0.30"), { pullStrength.toString() }) { pullStrength = it },
        doubleEntry("physics", "damping", "相対速度の減衰係数", 0.0, 1.0, listOf("0.15", "0.25", "0.40"), { damping.toString() }) { damping = it },
        doubleEntry("physics", "max-pull-velocity", "1tickあたりの最大引き戻し速度", 0.2, 3.8, listOf("0.65", "0.85", "1.2"), { maxPullVelocity.toString() }) { maxPullVelocity = it },
        doubleEntry("physics", "ground-weight", "地面に立っているプレイヤーの踏ん張り重み", 0.01, 10.0, listOf("1.0", "1.5"), { groundWeight.toString() }) { groundWeight = it },
        doubleEntry("physics", "climbing-weight", "ハシゴ・ツタ・足場を登っているプレイヤーの重み", 0.01, 10.0, listOf("1.0", "1.5", "2.0"), { climbingWeight.toString() }) { climbingWeight = it },
        doubleEntry("physics", "air-weight", "空中にいるプレイヤーの重み（小さいほど引かれやすい）", 0.01, 10.0, listOf("0.2", "0.35", "0.5"), { airWeight.toString() }) { airWeight = it },
        boolEntry("physics", "sneak-anchor-enabled", "スニーク中の踏ん張り強化を有効にするか", { sneakAnchorEnabled }) { sneakAnchorEnabled = it },
        doubleEntry("physics", "sneak-weight-multiplier", "スニーク中の踏ん張り倍率", 1.0, 20.0, listOf("2.0", "2.5", "4.0"), { sneakWeightMultiplier.toString() }) { sneakWeightMultiplier = it },
        boolEntry("physics", "reduce-fall-distance-while-hanging", "宙吊り・引き上げ中の落下ダメージ蓄積を緩和するか", { reduceFallDistanceWhileHanging }) { reduceFallDistanceWhileHanging = it },
        boolEntry("physics", "pull-vehicles", "ボート・トロッコ等の乗り物ごと引っ張るか", { pullVehicles }) { pullVehicles = it },
        boolEntry("physics", "reel-enabled", "スニーク＋アイテム右クリックによる引き上げ機能", { reelEnabled }) { reelEnabled = it },
        ConfigEntry(
            category = "physics",
            fullKey = "physics.reel-item",
            shortKey = "reel-item",
            description = "引き上げに使用するアイテム（Material名）",
            rangeHint = "例: STICK, LEAD",
            suggestions = listOf("STICK", "LEAD", "IRON_CHAIN"),
            getter = { reelItem.name },
            updater = { raw ->
                val mat = Material.matchMaterial(raw)
                if (mat == null || mat == Material.AIR || mat == Material.CAVE_AIR || mat == Material.VOID_AIR) {
                    Result.failure(IllegalArgumentException("有効なアイテム名を指定してください（例: STICK, LEAD）"))
                } else {
                    reelItem = mat
                    yaml.set("physics.reel-item", mat.name)
                    Result.success(Unit)
                }
            }
        ),
        intEntry("physics", "reel-duration-ticks", "1回の右クリックで引き上げが持続するTick数", 1, 40, listOf("10", "12", "20"), { reelDurationTicks }) { reelDurationTicks = it },
        doubleEntry("physics", "reel-pull-speed", "引き上げ時の目標引き上げ速度（block/tick）", 0.1, 2.0, listOf("0.35", "0.5", "0.75"), { reelPullSpeed.toString() }) { reelPullSpeed = it },
        doubleEntry("physics", "reel-min-look-dot", "視線判定の許容内積（小さいほど広い範囲を対象）", -1.0, 0.99, listOf("0.0", "0.25", "0.5"), { reelMinLookDot.toString() }) { reelMinLookDot = it },

        // visual (10)
        boolEntry("visual", "enabled", "鎖の3D視覚表現（BlockDisplay）を表示するか", { visualEnabled }) { visualEnabled = it },
        ConfigEntry(
            category = "visual",
            fullKey = "visual.block-material",
            shortKey = "block-material",
            description = "鎖の見た目に使用するブロックマテリアル",
            rangeHint = "ブロック系Material（例: IRON_CHAIN）",
            suggestions = listOf("IRON_CHAIN", "CHAIN", "IRON_BARS", "LIGHTNING_ROD"),
            getter = { blockMaterial.name },
            updater = { raw ->
                val mat = Material.matchMaterial(raw)
                if (mat == null || !mat.isBlock) {
                    Result.failure(IllegalArgumentException("有効なブロックMaterial名を指定してください（例: IRON_CHAIN）"))
                } else {
                    blockMaterial = mat
                    yaml.set("visual.block-material", mat.name)
                    Result.success(Unit)
                }
            }
        ),
        doubleEntry("visual", "thickness", "鎖ブロックの太さ（スケール X / Z）", 0.05, 1.5, listOf("0.25", "0.35", "0.5"), { visualThickness.toString() }) { visualThickness = it },
        intEntry("visual", "max-segments-per-link", "1リンクあたりの最大セグメント数", 2, 64, listOf("8", "12", "16"), { maxSegmentsPerLink }) { maxSegmentsPerLink = it },
        doubleEntry("visual", "max-sag", "鎖に余裕があるときの最大垂れ下がり量", 0.0, 10.0, listOf("0.5", "1.2", "2.0"), { maxSag.toString() }) { maxSag = it },
        intEntry("visual", "interpolation-duration", "BlockDisplayの補間時間（tick）", 0, 10, listOf("1", "2"), { interpolationDuration }) { interpolationDuration = it },
        intEntry("visual", "update-interval-ticks", "鎖の視覚更新間隔（tick: 大きいほど軽量）", 1, 20, listOf("1", "2"), { updateIntervalTicks }) { updateIntervalTicks = it },
        boolEntry("visual", "tension-glow-enabled", "張力に応じて鎖の発光色を変化させるか", { tensionGlowEnabled }) { tensionGlowEnabled = it },
        doubleEntry("visual", "tension-warning-ratio", "張力警告色（オレンジ）が始まる割合", 0.1, 1.0, listOf("0.7", "0.8", "0.9"), { tensionWarningRatio.toString() }) { tensionWarningRatio = it },
        boolEntry("visual", "actionbar-enabled", "ActionBarに張力ゲージを表示するか", { actionbarEnabled }) { actionbarEnabled = it },

        // groups (5)
        ConfigEntry(
            category = "groups",
            fullKey = "groups.default-topology",
            shortKey = "default-topology",
            description = "新規グループのデフォルト連結形状",
            rangeHint = "CHAIN / RING / HUB",
            suggestions = listOf("CHAIN", "RING", "HUB"),
            getter = { defaultTopology.name },
            updater = { raw ->
                val topo = ChainTopology.fromStringOrNull(raw)
                    ?: return@ConfigEntry Result.failure(IllegalArgumentException("CHAIN / RING / HUB を指定してください"))
                defaultTopology = topo
                yaml.set("groups.default-topology", topo.name)
                Result.success(Unit)
            }
        ),
        intEntry("groups", "max-group-size", "1グループあたりの最大人数（0以下で無制限）", 0, 100, listOf("0", "4", "8", "16"), { maxGroupSize }) { maxGroupSize = it },
        boolEntry("groups", "require-consent", "連結招待時に相手の承認（accept）を必須にするか", { requireConsent }) { requireConsent = it },
        intEntry("groups", "request-timeout-seconds", "招待リクエストの有効期限（秒）", 5, 600, listOf("15", "30", "60"), { requestTimeoutSeconds }) { requestTimeoutSeconds = it },
        boolEntry("groups", "allow-self-unlink", "一般プレイヤーが自分でグループを離脱できるか", { allowSelfUnlink }) { allowSelfUnlink = it },

        // gameplay (6)
        intEntry("gameplay", "respawn-wait-seconds", "死亡から復帰までの観戦待機時間（秒）", 1, 120, listOf("5", "10", "15"), { respawnWaitSeconds }) { respawnWaitSeconds = it },
        intEntry("gameplay", "grace-period-seconds", "復帰・TP合流直後の物理計算猶予時間（秒）", 0, 30, listOf("2", "3", "5"), { gracePeriodSeconds }) { gracePeriodSeconds = it },
        boolEntry("gameplay", "affect-creative", "クリエイティブモードも鎖物理の対象にするか", { affectCreative }) { affectCreative = it },
        ConfigEntry(
            category = "gameplay",
            fullKey = "gameplay.friendly-fire",
            shortKey = "friendly-fire",
            description = "同一グループ内のPvP設定（無効 / ノックバックのみ / あり）",
            rangeHint = "off / knockback / on",
            suggestions = listOf("off", "knockback", "on"),
            getter = { friendlyFireMode.configValue },
            updater = { raw ->
                val mode = FriendlyFireMode.fromStringOrNull(raw)
                    ?: return@ConfigEntry Result.failure(IllegalArgumentException("off / knockback / on を指定してください"))
                friendlyFireMode = mode
                yaml.set("gameplay.friendly-fire", mode.configValue)
                Result.success(Unit)
            }
        ),
        boolEntry("gameplay", "shared-death", "連帯責任モード（誰か1人が死亡したら全員即死）", { sharedDeath }) { sharedDeath = it },
        boolEntry("gameplay", "prevent-leave-while-falling", "落下中の離脱・キック・解散を禁止するか", { preventLeaveWhileFalling }) { preventLeaveWhileFalling = it }
    )

    private inline fun boolEntry(
        category: String,
        shortKey: String,
        description: String,
        crossinline getter: () -> Boolean,
        crossinline setter: (Boolean) -> Unit
    ): ConfigEntry {
        val fullKey = "$category.$shortKey"
        return ConfigEntry(
            category = category,
            fullKey = fullKey,
            shortKey = shortKey,
            description = description,
            rangeHint = "true / false",
            suggestions = listOf("true", "false"),
            getter = { getter().toString() },
            updater = { raw ->
                val v = parseBooleanStrict(raw)
                    ?: return@ConfigEntry Result.failure(IllegalArgumentException("true または false を指定してください"))
                setter(v)
                yaml.set(fullKey, v)
                Result.success(Unit)
            }
        )
    }

    private inline fun doubleEntry(
        category: String,
        shortKey: String,
        description: String,
        min: Double,
        max: Double,
        suggestions: List<String>,
        crossinline getter: () -> String,
        crossinline setter: (Double) -> Unit
    ): ConfigEntry {
        val fullKey = "$category.$shortKey"
        return ConfigEntry(
            category = category,
            fullKey = fullKey,
            shortKey = shortKey,
            description = description,
            rangeHint = "$min 〜 $max",
            suggestions = suggestions,
            getter = { getter() },
            updater = { raw ->
                val v = raw.toDoubleOrNull()
                if (v == null || !v.isFinite() || v < min || v > max) {
                    return@ConfigEntry Result.failure(IllegalArgumentException("$min 〜 $max の数値を指定してください"))
                }
                setter(v)
                yaml.set(fullKey, v)
                Result.success(Unit)
            }
        )
    }

    private inline fun intEntry(
        category: String,
        shortKey: String,
        description: String,
        min: Int,
        max: Int,
        suggestions: List<String>,
        crossinline getter: () -> Int,
        crossinline setter: (Int) -> Unit
    ): ConfigEntry {
        val fullKey = "$category.$shortKey"
        return ConfigEntry(
            category = category,
            fullKey = fullKey,
            shortKey = shortKey,
            description = description,
            rangeHint = "$min 〜 $max の整数",
            suggestions = suggestions,
            getter = { getter().toString() },
            updater = { raw ->
                val v = raw.toIntOrNull()
                if (v == null || v < min || v > max) {
                    return@ConfigEntry Result.failure(IllegalArgumentException("$min 〜 $max の整数を指定してください"))
                }
                setter(v)
                yaml.set(fullKey, v)
                Result.success(Unit)
            }
        )
    }

    private fun parseBooleanStrict(raw: String): Boolean? = when (raw.trim().lowercase()) {
        "true", "on", "yes" -> true
        "false", "off", "no" -> false
        else -> null
    }

    private fun resolveChainMaterial(name: String): Material {
        val direct = Material.matchMaterial(name)
        if (direct != null && direct.isBlock) return direct
        return Material.matchMaterial("IRON_CHAIN")
            ?: Material.matchMaterial("CHAIN")
            ?: Material.IRON_BARS
    }
}
