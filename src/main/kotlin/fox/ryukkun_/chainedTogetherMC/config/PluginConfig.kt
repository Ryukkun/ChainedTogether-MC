package fox.ryukkun_.chainedTogetherMC.config

import dev.dejvokep.boostedyaml.YamlDocument
import dev.dejvokep.boostedyaml.dvs.versioning.BasicVersioning
import dev.dejvokep.boostedyaml.settings.dumper.DumperSettings
import dev.dejvokep.boostedyaml.settings.general.GeneralSettings
import dev.dejvokep.boostedyaml.settings.loader.LoaderSettings
import dev.dejvokep.boostedyaml.settings.updater.UpdaterSettings
import fox.ryukkun_.chainedTogetherMC.model.ChainTopology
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
    var friendlyFire: Boolean = false; private set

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
        friendlyFire = yaml.getBoolean("gameplay.friendly-fire", false)

        return warnings
    }

    private fun resolveChainMaterial(name: String): Material {
        val direct = Material.matchMaterial(name)
        if (direct != null && direct.isBlock) return direct
        return Material.matchMaterial("IRON_CHAIN")
            ?: Material.matchMaterial("CHAIN")
            ?: Material.IRON_BARS
    }
}
