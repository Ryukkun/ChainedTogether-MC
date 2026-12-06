package fox.ryukkun_.chainedTogetherMC

import fox.ryukkun_.chainedTogetherMC.command.ChainCommandExecutor
import fox.ryukkun_.chainedTogetherMC.config.PluginConfig
import fox.ryukkun_.chainedTogetherMC.listener.CombatListener
import fox.ryukkun_.chainedTogetherMC.listener.EntityCleanupListener
import fox.ryukkun_.chainedTogetherMC.listener.PlayerLifecycleListener
import fox.ryukkun_.chainedTogetherMC.listener.ReelInteractListener
import fox.ryukkun_.chainedTogetherMC.manager.GroupManager
import fox.ryukkun_.chainedTogetherMC.manager.ReelManager
import fox.ryukkun_.chainedTogetherMC.manager.RequestManager
import fox.ryukkun_.chainedTogetherMC.manager.RespawnManager
import fox.ryukkun_.chainedTogetherMC.physics.ChainPhysicsTask
import fox.ryukkun_.chainedTogetherMC.visual.ChainVisualManager
import org.bukkit.Bukkit
import org.bukkit.plugin.java.JavaPlugin
import org.bukkit.scheduler.BukkitTask

class ChainedTogetherMC : JavaPlugin() {

    lateinit var pluginConfig: PluginConfig
        private set
    lateinit var groupManager: GroupManager
        private set
    lateinit var requestManager: RequestManager
        private set
    lateinit var visualManager: ChainVisualManager
        private set
    lateinit var respawnManager: RespawnManager
        private set
    lateinit var reelManager: ReelManager
        private set

    private var mainTickTask: BukkitTask? = null

    override fun onEnable() {
        pluginConfig = PluginConfig(dataFolder) { getResource("config.yml") }
        val configWarnings = pluginConfig.loadOrReload()
        for (warning in configWarnings) {
            logger.warning(warning)
        }

        groupManager = GroupManager { pluginConfig.defaultTopology }
        requestManager = RequestManager { pluginConfig.requestTimeoutSeconds }
        visualManager = ChainVisualManager(this, pluginConfig, groupManager)
        respawnManager = RespawnManager(this, pluginConfig, groupManager, visualManager)
        reelManager = ReelManager(pluginConfig, groupManager, respawnManager)

        // 起動時に万が一残存していた孤立鎖エンティティを一掃
        visualManager.purgeAllOrphanedDisplays()

        val physicsTask = ChainPhysicsTask(
            config = pluginConfig,
            groupManager = groupManager,
            reelManager = reelManager,
            onVisualUpdate = { activeLinkTensions, reelingLinks ->
                visualManager.updateVisuals(activeLinkTensions, reelingLinks)
            }
        )

        // 毎ティック実行タスク（10秒リスポーン待機管理 ＋ 鎖物理演算 ＋ BlockDisplay描画更新）
        mainTickTask = Bukkit.getScheduler().runTaskTimer(
            this,
            Runnable {
                respawnManager.tick()
                physicsTask.run()
            },
            1L,
            1L
        )

        // イベントリスナー登録
        val pm = server.pluginManager
        pm.registerEvents(
            PlayerLifecycleListener(
                plugin = this,
                config = pluginConfig,
                groupManager = groupManager,
                respawnManager = respawnManager,
                requestManager = requestManager,
                visualManager = visualManager
            ),
            this
        )
        pm.registerEvents(CombatListener(pluginConfig, groupManager, respawnManager), this)
        pm.registerEvents(EntityCleanupListener(visualManager), this)
        pm.registerEvents(ReelInteractListener(pluginConfig, reelManager), this)

        // コマンド登録
        val commandExecutor = ChainCommandExecutor(
            config = pluginConfig,
            groupManager = groupManager,
            requestManager = requestManager,
            respawnManager = respawnManager,
            visualManager = visualManager
        )
        getCommand("chain")?.let { cmd ->
            cmd.setExecutor(commandExecutor)
            cmd.tabCompleter = commandExecutor
        }

        logger.info("ChainedTogether-MC v${pluginMeta.version} enabled successfully.")
    }

    override fun onDisable() {
        mainTickTask?.cancel()
        mainTickTask = null

        if (::reelManager.isInitialized) {
            reelManager.clearAll()
        }
        if (::respawnManager.isInitialized) {
            respawnManager.restoreAllOnShutdown()
        }
        if (::visualManager.isInitialized) {
            visualManager.clearAll()
        }
        if (::requestManager.isInitialized) {
            requestManager.clearAll()
        }
        if (::groupManager.isInitialized) {
            groupManager.clearAll()
        }

        logger.info("ChainedTogether-MC disabled and all chain entities cleaned up.")
    }
}
