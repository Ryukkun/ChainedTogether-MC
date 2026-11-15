package fox.ryukkun_.chainedTogetherMC.config

import net.kyori.adventure.text.Component
import net.kyori.adventure.text.minimessage.MiniMessage
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver
import org.bukkit.command.CommandSender

/**
 * MiniMessage を用いたプラグイン共通のメッセージ出力ユーティリティ。
 */
object Messages {
    private val mm = MiniMessage.miniMessage()
    private const val PREFIX = "<dark_gray>[<gold>ChainedTogether</gold>]</dark_gray> "

    fun parse(template: String, vararg resolvers: TagResolver): Component =
        mm.deserialize(PREFIX + template, *resolvers)

    fun parseRaw(template: String, vararg resolvers: TagResolver): Component =
        mm.deserialize(template, *resolvers)

    fun send(sender: CommandSender, template: String, vararg resolvers: TagResolver) {
        sender.sendMessage(parse(template, *resolvers))
    }

    fun sendError(sender: CommandSender, message: String) {
        sender.sendMessage(parse("<red>$message</red>"))
    }

    fun sendSuccess(sender: CommandSender, message: String) {
        sender.sendMessage(parse("<green>$message</green>"))
    }

    fun sendInfo(sender: CommandSender, message: String) {
        sender.sendMessage(parse("<gray>$message</gray>"))
    }

    fun tag(key: String, value: String): TagResolver =
        Placeholder.unparsed(key, value)
}
