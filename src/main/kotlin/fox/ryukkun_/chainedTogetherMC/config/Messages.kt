package fox.ryukkun_.chainedTogetherMC.config

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.format.NamedTextColor
import net.kyori.adventure.text.minimessage.MiniMessage
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import org.bukkit.Sound
import org.bukkit.command.CommandSender
import org.bukkit.entity.Player

/**
 * MiniMessage および Adventure Component を用いたプラグイン共通のメッセージ出力ユーティリティ。
 * 生の文字列（ユーザー入力や <player> 等）は Component.text 経由で出力し、タグ誤解釈を防ぐ。
 */
object Messages {
    private val mm = MiniMessage.miniMessage()
    private const val PREFIX = "<dark_gray>[<gold>ChainedTogether</gold>]</dark_gray> "
    private val prefixComponent: Component by lazy { mm.deserialize(PREFIX) }

    fun parse(template: String, vararg resolvers: TagResolver): Component =
        mm.deserialize(PREFIX + template, *resolvers)

    fun parseRaw(template: String, vararg resolvers: TagResolver): Component =
        mm.deserialize(template, *resolvers)

    fun send(sender: CommandSender, template: String, vararg resolvers: TagResolver) {
        sender.sendMessage(parse(template, *resolvers))
    }

    /**
     * エラーメッセージ（原因 + 任意の対処法ヒント）を送信し、プレイヤーにはエラー音を鳴らす。
     */
    fun sendError(sender: CommandSender, message: String, hint: String? = null) {
        val body = Component.text("✖ $message", NamedTextColor.RED)
        sender.sendMessage(prefixComponent.append(body))
        if (!hint.isNullOrBlank()) {
            val hintLine = Component.text("  ↳ ヒント: ", NamedTextColor.GRAY)
                .append(Component.text(hint, NamedTextColor.YELLOW))
            sender.sendMessage(hintLine)
        }
        if (sender is Player) {
            sender.playSound(sender.location, Sound.ENTITY_VILLAGER_NO, 0.6f, 1.0f)
        }
    }

    fun sendWarning(sender: CommandSender, message: String) {
        sender.sendMessage(prefixComponent.append(Component.text("⚠ $message", NamedTextColor.YELLOW)))
    }

    fun sendSuccess(sender: CommandSender, message: String) {
        sender.sendMessage(prefixComponent.append(Component.text("✔ $message", NamedTextColor.GREEN)))
    }

    fun sendInfo(sender: CommandSender, message: String) {
        sender.sendMessage(prefixComponent.append(Component.text(message, NamedTextColor.GRAY)))
    }

    fun tag(key: String, value: String): TagResolver =
        Placeholder.unparsed(key, value)
}
