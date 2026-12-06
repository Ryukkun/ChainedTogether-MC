package fox.ryukkun_.chainedTogetherMC.config

import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files

class PluginConfigTest {

    @Test
    fun `invalid config values produce clear warning messages and reload succeeds`() {
        val tempDir = Files.createTempDirectory("chainedtogether-config-test").toFile()
        tempDir.deleteOnExit()
        val configFile = File(tempDir, "config.yml")
        configFile.deleteOnExit()
        configFile.writeText(
            """
            config-version: 1
            physics:
              max-distance: 0.2
              max-pull-velocity: 10.0
            visual:
              block-material: INVALID_MAT_XYZ
            groups:
              default-topology: UNKNOWN_TOPO
            """.trimIndent()
        )

        val pluginConfig = PluginConfig(tempDir) {
            PluginConfig::class.java.classLoader.getResourceAsStream("config.yml")
        }
        val warnings = pluginConfig.loadOrReload()
        assertTrue(warnings.any { it.contains("physics.max-distance") })
        assertTrue(warnings.any { it.contains("physics.max-pull-velocity") })
        assertTrue(warnings.any { it.contains("visual.block-material") })
        assertTrue(warnings.any { it.contains("groups.default-topology") })

        // 再読み込み (/chain admin reload 相当) も問題なく成功すること
        val reloadWarnings = pluginConfig.loadOrReload()
        assertTrue(reloadWarnings.any { it.contains("physics.max-distance") })

        // デフォルト値と /chain config 相当の保存・再読み込み検証
        assertTrue(pluginConfig.preventLeaveWhileFalling)
        // 全37項目がレジストリに登録され、フルキー・短縮キーの両方で検索・更新できること
        assertTrue(pluginConfig.configEntries.size == 37)
        assertTrue(pluginConfig.updateConfigValue("gameplay.friendly-fire", "knockback").isSuccess)
        assertTrue(pluginConfig.updateConfigValue("shared-death", "true").isSuccess)
        assertTrue(pluginConfig.updateConfigValue("visual.max-segments-per-link", "10").isSuccess)
        assertTrue(pluginConfig.updateConfigValue("groups.max-group-size", "6").isSuccess)
        pluginConfig.loadOrReload()
        assertTrue(pluginConfig.friendlyFireMode == fox.ryukkun_.chainedTogetherMC.model.FriendlyFireMode.KNOCKBACK_ONLY)
        assertTrue(pluginConfig.sharedDeath)
        assertTrue(pluginConfig.maxSegmentsPerLink == 10)
        assertTrue(pluginConfig.maxGroupSize == 6)
    }
}
