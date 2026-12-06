package fox.ryukkun_.chainedTogetherMC.command

import fox.ryukkun_.chainedTogetherMC.config.Messages
import fox.ryukkun_.chainedTogetherMC.config.PluginConfig
import fox.ryukkun_.chainedTogetherMC.manager.GroupManager
import fox.ryukkun_.chainedTogetherMC.manager.RequestManager
import fox.ryukkun_.chainedTogetherMC.manager.RespawnManager
import fox.ryukkun_.chainedTogetherMC.model.ChainGroup
import fox.ryukkun_.chainedTogetherMC.model.ChainTopology
import fox.ryukkun_.chainedTogetherMC.model.FriendlyFireMode
import fox.ryukkun_.chainedTogetherMC.visual.ChainVisualManager
import org.bukkit.Bukkit
import org.bukkit.GameMode
import org.bukkit.Material
import org.bukkit.command.Command
import org.bukkit.command.CommandSender
import org.bukkit.command.TabExecutor
import org.bukkit.entity.Player

/**
 * /chain コマンドおよびタブ補完を処理するエグゼキューター。
 * OP権限がなくても遠距離から連結・自動TP合流が可能。
 */
class ChainCommandExecutor(
    private val config: PluginConfig,
    private val groupManager: GroupManager,
    private val requestManager: RequestManager,
    private val respawnManager: RespawnManager,
    private val visualManager: ChainVisualManager
) : TabExecutor {

    override fun onCommand(
        sender: CommandSender,
        command: Command,
        label: String,
        args: Array<out String>
    ): Boolean {
        if (args.isEmpty()) {
            sendHelp(sender)
            return true
        }

        when (args[0].lowercase()) {
            "party", "p" -> handleParty(sender, args)
            "config" -> handleConfig(sender, args)
            "admin" -> handleAdmin(sender, args)
            "help" -> sendHelp(sender)
            "link", "connect", "join", "invite" -> {
                Messages.sendError(sender, "コマンドが /chain party へ統合されました。", "使用方法: /chain party invite <プレイヤー名>")
            }
            "accept" -> {
                Messages.sendError(sender, "コマンドが /chain party へ統合されました。", "使用方法: /chain party accept [プレイヤー名]")
            }
            "deny" -> {
                Messages.sendError(sender, "コマンドが /chain party へ統合されました。", "使用方法: /chain party deny [プレイヤー名]")
            }
            "leave", "unlink" -> {
                Messages.sendError(sender, "コマンドが /chain party へ統合されました。", "使用方法: /chain party leave")
            }
            "info", "status" -> {
                Messages.sendError(sender, "コマンドが /chain party へ統合されました。", "使用方法: /chain party info")
            }
            else -> {
                Messages.sendError(
                    sender,
                    "不明なサブコマンド '${args[0]}' です。",
                    "/chain help で利用可能なコマンド一覧を確認してください。"
                )
            }
        }
        return true
    }

    private fun handleLink(sender: CommandSender, targetNameArg: String?) {
        val player = sender as? Player ?: run {
            Messages.sendError(
                sender,
                "このコマンドはゲーム内のプレイヤーのみ実行できます。",
                "コンソールからは /chain admin create <グループ名> <player1> <player2> を使用してください。"
            )
            return
        }
        if (!player.hasPermission("chainedtogether.use")) {
            Messages.sendError(
                player,
                "鎖の連結コマンドを実行する権限がありません。",
                "権限ノード 'chainedtogether.use' が必要です。サーバー管理者にお問い合わせください。"
            )
            return
        }
        if (respawnManager.isWaitingForRespawn(player.uniqueId)) {
            val sec = respawnManager.getRemainingRespawnSeconds(player.uniqueId)
            Messages.sendError(
                player,
                "復活待機中（残り ${sec}秒）は招待コマンドを実行できません。",
                "復活が完了してから再度 /chain party invite を実行してください。"
            )
            return
        }
        if (targetNameArg == null) {
            Messages.sendError(
                player,
                "招待する相手のプレイヤー名が指定されていません。",
                "使用方法: /chain party invite <プレイヤー名>（例: /chain party invite Steve）"
            )
            return
        }

        val target = Bukkit.getPlayerExact(targetNameArg) ?: run {
            Messages.sendError(
                player,
                "プレイヤー '$targetNameArg' は現在オンラインではありません。",
                "プレイヤー名のスペル（大文字・小文字）を確認するか、相手がログインしてから実行してください。"
            )
            return
        }
        if (target.uniqueId == player.uniqueId) {
            Messages.sendError(
                player,
                "自分自身を招待することはできません。",
                "他のオンラインプレイヤーの名前を指定してください。"
            )
            return
        }
        if (target.isDead || respawnManager.isWaitingForRespawn(target.uniqueId)) {
            val sec = respawnManager.getRemainingRespawnSeconds(target.uniqueId)
            val waitText = if (sec > 0) "（復活まで残り ${sec}秒）" else ""
            Messages.sendError(
                player,
                "対象プレイヤー '${target.name}' は現在死亡または復活待機中です$waitText。",
                "相手が復活した後に再度実行してください。"
            )
            return
        }

        val validationError = validateCanLink(player, target)
        if (validationError != null) {
            Messages.sendError(player, validationError.first, validationError.second)
            return
        }

        if (!config.requireConsent) {
            establishLinkAndTeleport(requester = player, accepter = target)
            return
        }

        // 相手が既に自分にリクエストを送っていた場合はそのまま即時成立させる
        val reverseRequest = requestManager.consumeRequest(targetUuid = player.uniqueId, senderUuid = target.uniqueId)
        if (reverseRequest != null) {
            establishLinkAndTeleport(requester = target, accepter = player)
            return
        }

        val existingRemaining = requestManager.getRemainingSeconds(player.uniqueId, target.uniqueId)
        if (existingRemaining != null) {
            Messages.sendError(
                player,
                "'${target.name}' には既に招待を送信済みです（残り ${existingRemaining}秒）。",
                "相手が /chain party accept ${player.name} を実行するまでお待ちください。"
            )
            return
        }

        requestManager.createRequest(senderUuid = player.uniqueId, targetUuid = target.uniqueId)
        Messages.send(
            player,
            "<green><target> に鎖パーティーの招待を送信しました（有効期限 ${config.requestTimeoutSeconds}秒）。</green>",
            Messages.tag("target", target.name)
        )

        val inviteMsg = "<aqua>${player.name}</aqua> <gray>から鎖パーティーの招待が届きました！</gray> " +
            "<green><bold><click:run_command:'/chain party accept ${player.name}'>" +
            "<hover:show_text:'<green>クリックして承認（相手がTPして合流します）</green>'>[承認]</hover></click></bold></green> " +
            "<red><bold><click:run_command:'/chain party deny ${player.name}'>" +
            "<hover:show_text:'<red>クリックして拒否</red>'>[拒否]</hover></click></bold></red>"
        target.sendMessage(Messages.parse(inviteMsg))
    }

    private fun handleAccept(sender: CommandSender, senderNameArg: String?) {
        val player = sender as? Player ?: run {
            Messages.sendError(sender, "このコマンドはプレイヤーのみ実行できます。")
            return
        }
        if (respawnManager.isWaitingForRespawn(player.uniqueId)) {
            val sec = respawnManager.getRemainingRespawnSeconds(player.uniqueId)
            Messages.sendError(
                player,
                "復活待機中（残り ${sec}秒）は招待を承認できません。",
                "復活が完了してから再度 /chain party accept を実行してください。"
            )
            return
        }

        val pendingList = requestManager.getPendingRequests(player.uniqueId)
        if (pendingList.isEmpty()) {
            Messages.sendError(
                player,
                "現在、承認待ちの招待がありません（または有効期限が切れました）。",
                "相手に /chain party invite ${player.name} を再送信してもらってください。"
            )
            return
        }

        val specifiedSender = if (senderNameArg != null) Bukkit.getPlayerExact(senderNameArg) else null
        if (senderNameArg != null && specifiedSender == null) {
            Messages.sendError(
                player,
                "プレイヤー '$senderNameArg' は現在オフラインです。",
                "招待送信者がログインしている状態で承認してください。"
            )
            return
        }
        if (senderNameArg == null && pendingList.size > 1) {
            val senderNames = pendingList.mapNotNull { Bukkit.getPlayer(it.senderUuid)?.name }.joinToString(", ")
            Messages.sendError(
                player,
                "複数のプレイヤーから招待が届いています（$senderNames）。",
                "/chain party accept <プレイヤー名> で承認する相手を指定してください。"
            )
            return
        }

        val req = requestManager.consumeRequest(
            targetUuid = player.uniqueId,
            senderUuid = specifiedSender?.uniqueId
        ) ?: run {
            val targetName = specifiedSender?.name ?: senderNameArg ?: "指定されたプレイヤー"
            Messages.sendError(
                player,
                "'$targetName' からの有効な招待が見つかりません。",
                "招待の有効期限（${config.requestTimeoutSeconds}秒）が切れた可能性があります。"
            )
            return
        }

        val requester = Bukkit.getPlayer(req.senderUuid) ?: run {
            Messages.sendError(
                player,
                "招待送信者がオフラインになったため合流できませんでした。",
                "相手が再ログインした後に再度 /chain party invite を実行してもらってください。"
            )
            return
        }
        if (requester.isDead || respawnManager.isWaitingForRespawn(requester.uniqueId)) {
            val sec = respawnManager.getRemainingRespawnSeconds(requester.uniqueId)
            val waitText = if (sec > 0) "（残り ${sec}秒）" else ""
            Messages.sendError(
                player,
                "${requester.name} は現在死亡または復活待機中です$waitText。",
                "相手が復活した後に再度招待を送ってもらってください。"
            )
            return
        }

        val validationError = validateCanLink(requester, player)
        if (validationError != null) {
            Messages.sendError(player, validationError.first, validationError.second)
            return
        }

        establishLinkAndTeleport(requester = requester, accepter = player)
    }

    private fun handleDeny(sender: CommandSender, senderNameArg: String?) {
        val player = sender as? Player ?: run {
            Messages.sendError(sender, "このコマンドはプレイヤーのみ実行できます。")
            return
        }
        val specifiedSender = if (senderNameArg != null) Bukkit.getPlayerExact(senderNameArg) else null
        if (senderNameArg != null && specifiedSender == null) {
            Messages.sendError(
                player,
                "プレイヤー '$senderNameArg' は現在オフラインです。",
                "プレイヤー名を指定せずに /chain party deny を実行するか、正しい名前を指定してください。"
            )
            return
        }
        val req = requestManager.consumeRequest(
            targetUuid = player.uniqueId,
            senderUuid = specifiedSender?.uniqueId
        ) ?: run {
            Messages.sendError(
                player,
                "拒否できる有効な招待がありません。",
                "既に期限切れ（${config.requestTimeoutSeconds}秒）または処理済みです。"
            )
            return
        }

        Messages.sendInfo(player, "パーティー招待を拒否しました。")
        Bukkit.getPlayer(req.senderUuid)?.let { requester ->
            Messages.send(
                requester,
                "<red><target> に鎖パーティーの招待を拒否されました。</red>",
                Messages.tag("target", player.name)
            )
        }
    }

    private fun handleLeave(sender: CommandSender) {
        val player = sender as? Player ?: run {
            Messages.sendError(sender, "このコマンドはプレイヤーのみ実行できます。")
            return
        }
        if (!config.allowSelfUnlink && !player.hasPermission("chainedtogether.admin")) {
            Messages.sendError(
                player,
                "このサーバーではプレイヤー自身による鎖の解除が禁止されています。",
                "解除が必要な場合はサーバー管理者（OP）に /chain admin remove を依頼してください。"
            )
            return
        }
        if (respawnManager.isWaitingForRespawn(player.uniqueId)) {
            val sec = respawnManager.getRemainingRespawnSeconds(player.uniqueId)
            Messages.sendError(
                player,
                "復活待機中（残り ${sec}秒）はグループから離脱できません。",
                "復活後に再度 /chain leave を実行してください。"
            )
            return
        }

        val currentGroup = groupManager.getGroupByPlayer(player.uniqueId) ?: run {
            Messages.sendError(
                player,
                "現在どの鎖グループにも所属していません。",
                "/chain link <プレイヤー名> で他のプレイヤーと鎖を繋ぐことができます。"
            )
            return
        }
        if (config.preventLeaveWhileFalling &&
            !player.hasPermission("chainedtogether.admin") &&
            isPlayerFallingDangerously(player)
        ) {
            Messages.sendError(
                player,
                "落下中はグループから離脱できません。",
                "安全な足場に着地してから /chain leave を実行してください。"
            )
            return
        }

        val wasLeader = currentGroup.leaderUuid == player.uniqueId
        visualManager.removeVisualsForPlayer(player.uniqueId)
        val remainingGroup = groupManager.removePlayerFromCurrentGroup(player.uniqueId, autoDisbandIfSingle = false)
        Messages.send(
            player,
            "<yellow>グループ '<group>' から離脱し、鎖を外しました。</yellow>",
            Messages.tag("group", currentGroup.name)
        )

        val newLeaderName = if (wasLeader && remainingGroup != null) {
            remainingGroup.leaderUuid?.let { Bukkit.getPlayer(it)?.name }
        } else {
            null
        }
        for (memberUuid in currentGroup.members) {
            val member = Bukkit.getPlayer(memberUuid) ?: continue
            Messages.send(
                member,
                "<yellow><player> がグループから離脱しました。</yellow>",
                Messages.tag("player", player.name)
            )
            if (newLeaderName != null) {
                Messages.send(
                    member,
                    "<aqua>パーティーリーダーが <leader> に引き継がれました。</aqua>",
                    Messages.tag("leader", newLeaderName)
                )
            }
        }
    }

    private fun handleInfo(sender: CommandSender) {
        val player = sender as? Player ?: run {
            Messages.sendError(
                sender,
                "コンソールからは個人のグループ情報を表示できません。",
                "全グループの一覧を見るには /chain admin list を使用してください。"
            )
            return
        }
        val group = groupManager.getGroupByPlayer(player.uniqueId) ?: run {
            Messages.sendInfo(player, "現在どの鎖グループにも所属していません。(/chain link <プレイヤー名> で連結)")
            return
        }

        val maxDist = group.maxDistanceOverride ?: config.maxDistance
        val ffMode = group.friendlyFireOverride ?: config.friendlyFireMode
        val sharedDeath = group.sharedDeathOverride ?: config.sharedDeath
        val leaderName = group.leaderUuid?.let { Bukkit.getPlayer(it)?.name ?: it.toString().take(8) } ?: "なし"
        val memberNames = group.members.joinToString(", ") { uuid ->
            val p = Bukkit.getPlayer(uuid)
            val prefix = if (uuid == group.leaderUuid) "★" else ""
            when {
                p == null || !p.isOnline -> "${prefix}オフライン"
                respawnManager.isWaitingForRespawn(uuid) -> "${prefix}${p.name}(復活待機中)"
                else -> "${prefix}${p.name}"
            }
        }
        Messages.send(
            player,
            "<gold>グループ情報:</gold> <white>${group.name}</white> " +
                "<gray>[リーダー: <yellow>$leaderName</yellow> / 形状: <aqua>${group.topology}</aqua> / 最大距離: <aqua>${maxDist}m</aqua>]</gray>"
        )
        Messages.send(
            player,
            "<gray>ルール:</gray> <white>FF=${ffMode.displayName} / 連帯責任=${if (sharedDeath) "ON" else "OFF"}</white>"
        )
        Messages.send(player, "<gray>メンバー (${group.size()}人):</gray> <white>$memberNames</white>")
    }

    private fun isPlayerFallingDangerously(player: Player): Boolean {
        if (!player.isOnline || player.isDead || respawnManager.isWaitingForRespawn(player.uniqueId)) return false
        if (player.gameMode == GameMode.CREATIVE || player.gameMode == GameMode.SPECTATOR) return false
        if (player.isFlying || player.isGliding || player.isClimbing || player.isInWater || player.isInLava) return false
        @Suppress("DEPRECATION")
        if (player.isOnGround) return false
        return player.fallDistance > 1.0f || player.velocity.y < -0.15
    }

    /**
     * 2人のプレイヤーが連結可能か検証し、不可の場合は (エラーメッセージ, ヒント) のペアを返す。
     */
    private fun validateCanLink(requester: Player, target: Player): Pair<String, String>? {
        val reqGroup = groupManager.getGroupByPlayer(requester.uniqueId)
        val targetGroup = groupManager.getGroupByPlayer(target.uniqueId)

        if (reqGroup != null && targetGroup != null) {
            if (reqGroup.name.equals(targetGroup.name, ignoreCase = true)) {
                return "既に同じグループ '${reqGroup.name}' に所属しています。" to
                    "/chain info で現在のメンバー状況を確認できます。"
            }
            // どちらも2人以上のグループに所属している場合は先に離脱が必要
            if (reqGroup.size() >= 2 && targetGroup.size() >= 2) {
                return "お互い既に別のグループ（'${reqGroup.name}' と '${targetGroup.name}'）に所属しています。" to
                    "合流するには、どちらか一方が先に /chain leave で現在のグループから離脱してください。"
            }
        }

        val effectiveGroup = when {
            targetGroup != null && targetGroup.size() >= 2 -> targetGroup
            reqGroup != null && reqGroup.size() >= 2 -> reqGroup
            targetGroup != null -> targetGroup
            else -> reqGroup
        }
        if (config.maxGroupSize > 0 && effectiveGroup != null && effectiveGroup.size() >= config.maxGroupSize) {
            return "グループ '${effectiveGroup.name}' は最大人数 (${effectiveGroup.size()}/${config.maxGroupSize}人) に達しています。" to
                "新しく別のグループを作るか、config.yml の groups.max-group-size を増やしてください。"
        }
        return null
    }

    /**
     * 連結を成立させ、新しく合流する側のプレイヤーを基準プレイヤー（生存メンバー）の場所へTPさせる。
     */
    private fun establishLinkAndTeleport(requester: Player, accepter: Player) {
        val reqGroup = groupManager.getGroupByPlayer(requester.uniqueId)
        val accGroup = groupManager.getGroupByPlayer(accepter.uniqueId)

        val group: ChainGroup
        val joiner: Player
        val anchor: Player

        when {
            accGroup != null && (reqGroup == null || reqGroup.size() <= 1) -> {
                group = accGroup
                groupManager.addPlayerToGroup(group.name, requester.uniqueId)
                joiner = requester
                anchor = accepter
            }
            reqGroup != null && accGroup == null -> {
                group = reqGroup
                groupManager.addPlayerToGroup(group.name, accepter.uniqueId)
                joiner = accepter
                anchor = requester
            }
            else -> {
                val newName = groupManager.nextAutoGroupName()
                group = groupManager.createGroup(
                    name = newName,
                    initialMembers = listOf(accepter.uniqueId, requester.uniqueId),
                    topology = config.defaultTopology
                )
                joiner = requester
                anchor = accepter
            }
        }

        // 基準プレイヤーが死亡待機中の場合は、グループ内の他の生存メンバーをTP先にする
        val tpTargetPlayer = if (respawnManager.isPlayerAliveAndActive(anchor)) {
            anchor
        } else {
            respawnManager.findAliveTeammate(group, joiner.uniqueId, anchor.world.uid) ?: anchor
        }

        if (respawnManager.isPlayerAliveAndActive(tpTargetPlayer)) {
            respawnManager.safeTeleport(joiner, tpTargetPlayer.location)
        }

        val graceMillis = config.gracePeriodSeconds * 1000L
        group.setGracePeriod(joiner.uniqueId, graceMillis)
        group.setGracePeriod(anchor.uniqueId, graceMillis)

        for (memberUuid in group.members) {
            val member = Bukkit.getPlayer(memberUuid) ?: continue
            Messages.send(
                member,
                "<green><req> と <acc> が鎖で連結されました！(グループ: <group>, 形状: <topo>)</green>",
                Messages.tag("req", requester.name),
                Messages.tag("acc", accepter.name),
                Messages.tag("group", group.name),
                Messages.tag("topo", group.topology.name)
            )
        }
    }

    // =========================================================================
    // Admin Commands (/chain admin ...)
    // =========================================================================

    private fun handleAdmin(sender: CommandSender, args: Array<out String>) {
        if (!sender.hasPermission("chainedtogether.admin")) {
            Messages.sendError(
                sender,
                "管理者権限がありません。",
                "このコマンドを実行するには権限ノード 'chainedtogether.admin' (OP) が必要です。"
            )
            return
        }
        if (args.size < 2) {
            sendAdminHelp(sender)
            return
        }

        when (args[1].lowercase()) {
            "create" -> handleAdminCreate(sender, args)
            "add" -> handleAdminAdd(sender, args)
            "remove" -> handleAdminRemove(sender, args)
            "delete" -> handleAdminDelete(sender, args)
            "list" -> handleAdminList(sender)
            "set" -> handleAdminSet(sender, args)
            "reload" -> handleAdminReload(sender)
            else -> {
                Messages.sendError(
                    sender,
                    "不明な管理者サブコマンド '${args[1]}' です。",
                    "create, add, remove, delete, list, set, reload のいずれかを指定してください。"
                )
            }
        }
    }

    private fun handleAdminReload(sender: CommandSender) {
        try {
            val warnings = config.loadOrReload()
            visualManager.clearAll()
            Messages.sendSuccess(sender, "config.yml を再読み込みしました。")
            for (warning in warnings) {
                Messages.sendWarning(sender, warning)
            }
        } catch (ex: Exception) {
            Bukkit.getLogger().severe("[ChainedTogether-MC] config.yml reload failed: ${ex.message}")
            ex.printStackTrace()
            Messages.sendError(
                sender,
                "config.yml の再読み込みに失敗しました: ${ex.message ?: ex::class.simpleName}",
                "YAMLの構文エラー（インデントやコロン等）を確認し、修正後に再度 /chain admin reload を実行してください。"
            )
        }
    }

    private fun handleAdminCreate(sender: CommandSender, args: Array<out String>) {
        if (args.size < 4) {
            Messages.sendError(
                sender,
                "引数が不足しています。",
                "使用方法: /chain admin create <グループ名> <player1> <player2> [players...]"
            )
            return
        }
        val groupName = args[2]
        if (groupName.length > 32 || !groupName.matches(Regex("^[a-zA-Z0-9_-]+$"))) {
            Messages.sendError(
                sender,
                "グループ名 '$groupName' は使用できません。",
                "半角英数字・ハイフン(-)・アンダースコア(_)のみで 32文字以内にしてください。"
            )
            return
        }
        if (groupManager.getGroupByName(groupName) != null) {
            Messages.sendError(
                sender,
                "グループ '$groupName' は既に存在します。",
                "別のグループ名を指定するか、既存グループに追加する場合は /chain admin add $groupName <プレイヤー名> を使用してください。"
            )
            return
        }

        val players = args.drop(3).mapNotNull { name ->
            Bukkit.getPlayerExact(name) ?: run {
                Messages.sendError(
                    sender,
                    "プレイヤー '$name' は現在オンラインではありません。",
                    "全員がログインしている状態で実行してください。"
                )
                return
            }
        }.distinctBy { it.uniqueId }

        if (players.size < 2) {
            Messages.sendError(
                sender,
                "グループ作成には2人以上の異なるオンラインプレイヤーが必要です（重複を除くと ${players.size}人）。",
                "同じプレイヤーを重複して指定していないか確認してください。"
            )
            return
        }

        val group = groupManager.createGroup(
            name = groupName,
            initialMembers = players.map { it.uniqueId },
            topology = config.defaultTopology
        )

        val leader = players.first()
        val graceMillis = config.gracePeriodSeconds * 1000L
        group.setGracePeriod(leader.uniqueId, graceMillis)

        for (i in 1 until players.size) {
            val member = players[i]
            if (respawnManager.isPlayerAliveAndActive(leader)) {
                respawnManager.safeTeleport(member, leader.location)
            }
            group.setGracePeriod(member.uniqueId, graceMillis)
        }

        Messages.sendSuccess(
            sender,
            "グループ '${group.name}' (${players.size}人, 形状: ${group.topology}) を作成し全員を合流させました。"
        )
    }

    private fun handleAdminAdd(sender: CommandSender, args: Array<out String>) {
        if (args.size < 4) {
            Messages.sendError(
                sender,
                "引数が不足しています。",
                "使用方法: /chain admin add <グループ名> <プレイヤー名>"
            )
            return
        }
        val group = groupManager.getGroupByName(args[2]) ?: run {
            Messages.sendError(
                sender,
                "グループ '${args[2]}' が見つかりません。",
                "/chain admin list で現在存在するグループ名を確認してください。"
            )
            return
        }
        val target = Bukkit.getPlayerExact(args[3]) ?: run {
            Messages.sendError(
                sender,
                "プレイヤー '${args[3]}' は現在オンラインではありません。",
                "オンラインプレイヤーの正確な名前を指定してください。"
            )
            return
        }

        val added = groupManager.addPlayerToGroup(group.name, target.uniqueId)
        if (!added) {
            Messages.sendError(
                sender,
                "${target.name} は既にグループ '${group.name}' に所属しています。",
                "別のグループに追加したい場合は、対象グループ名を確認してください。"
            )
            return
        }

        val aliveMember = respawnManager.findAliveTeammate(group, target.uniqueId)
        if (aliveMember != null) {
            respawnManager.safeTeleport(target, aliveMember.location)
        }
        group.setGracePeriod(target.uniqueId, config.gracePeriodSeconds * 1000L)
        Messages.sendSuccess(sender, "${target.name} をグループ '${group.name}' に追加しTPさせました。")
    }

    private fun handleAdminRemove(sender: CommandSender, args: Array<out String>) {
        if (args.size < 4) {
            Messages.sendError(
                sender,
                "引数が不足しています。",
                "使用方法: /chain admin remove <グループ名> <プレイヤー名>"
            )
            return
        }
        val group = groupManager.getGroupByName(args[2]) ?: run {
            Messages.sendError(
                sender,
                "グループ '${args[2]}' が見つかりません。",
                "/chain admin list でグループ一覧を確認してください。"
            )
            return
        }
        val target = Bukkit.getPlayerExact(args[3]) ?: run {
            Messages.sendError(
                sender,
                "プレイヤー '${args[3]}' は現在オンラインではありません。",
                "オンラインプレイヤー名を指定してください。"
            )
            return
        }
        if (!group.contains(target.uniqueId)) {
            Messages.sendError(
                sender,
                "${target.name} はグループ '${group.name}' に所属していません。",
                "別のグループに所属しているか未所属です。/chain admin list で確認できます。"
            )
            return
        }

        visualManager.removeVisualsForPlayer(target.uniqueId)
        groupManager.removePlayerFromCurrentGroup(target.uniqueId, autoDisbandIfSingle = false)
        Messages.sendSuccess(sender, "${target.name} をグループ '${group.name}' から外しました。")
    }

    private fun handleAdminDelete(sender: CommandSender, args: Array<out String>) {
        if (args.size < 3) {
            Messages.sendError(
                sender,
                "削除するグループ名が指定されていません。",
                "使用方法: /chain admin delete <グループ名>"
            )
            return
        }
        val group = groupManager.deleteGroup(args[2]) ?: run {
            Messages.sendError(
                sender,
                "グループ '${args[2]}' が見つかりません。",
                "/chain admin list で存在するグループ名を確認してください。"
            )
            return
        }
        for (memberUuid in group.members) {
            visualManager.removeVisualsForPlayer(memberUuid)
        }
        Messages.sendSuccess(sender, "グループ '${group.name}' を解散し、全ての鎖を解除しました。")
    }

    private fun handleAdminList(sender: CommandSender) {
        val groups = groupManager.getAllGroups()
        if (groups.isEmpty()) {
            Messages.sendInfo(sender, "現在アクティブな鎖グループはありません。")
            return
        }
        Messages.send(sender, "<gold>全グループ一覧 (${groups.size}件):</gold>")
        for (group in groups) {
            val maxDist = group.maxDistanceOverride ?: config.maxDistance
            val names = group.members.joinToString(", ") { Bukkit.getPlayer(it)?.name ?: it.toString().take(8) }
            sender.sendMessage(
                Messages.parseRaw(
                    " <gray>-</gray> <aqua>${group.name}</aqua> " +
                        "<gray>[形状: ${group.topology}, 距離: ${maxDist}m, 人数: ${group.size()}]</gray>: <white>$names</white>"
                )
            )
        }
    }

    private fun handleAdminSet(sender: CommandSender, args: Array<out String>) {
        if (args.size < 5) {
            Messages.sendError(
                sender,
                "引数が不足しています。",
                "使用方法: /chain admin set <グループ名> <topology|max-distance|pull-strength> <値>"
            )
            return
        }
        val group = groupManager.getGroupByName(args[2]) ?: run {
            Messages.sendError(
                sender,
                "グループ '${args[2]}' が見つかりません。",
                "/chain admin list でグループ名を確認してください。"
            )
            return
        }
        val key = args[3].lowercase()
        val value = args[4]

        when (key) {
            "topology" -> {
                val topo = ChainTopology.fromStringOrNull(value) ?: run {
                    Messages.sendError(
                        sender,
                        "'$value' は有効なトポロジーではありません。",
                        "有効な値: CHAIN（直列）, RING（円状）, HUB（中心固定）"
                    )
                    return
                }
                group.topology = topo
                Messages.sendSuccess(sender, "グループ '${group.name}' のトポロジーを $topo に変更しました。")
            }
            "max-distance" -> {
                if (value.equals("default", ignoreCase = true)) {
                    group.maxDistanceOverride = null
                    Messages.sendSuccess(sender, "グループ '${group.name}' の最大距離をデフォルトに戻しました。")
                } else {
                    val dist = value.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 1.0 } ?: run {
                        Messages.sendError(
                            sender,
                            "'$value' は最大距離として無効な値です。",
                            "1.0 以上の数値（例: 8.0）または 'default' を指定してください。"
                        )
                        return
                    }
                    group.maxDistanceOverride = dist
                    Messages.sendSuccess(sender, "グループ '${group.name}' の最大距離を ${dist}m に設定しました。")
                }
            }
            "pull-strength" -> {
                if (value.equals("default", ignoreCase = true)) {
                    group.pullStrengthOverride = null
                    Messages.sendSuccess(sender, "グループ '${group.name}' の引っ張り強度をデフォルトに戻しました。")
                } else {
                    val strength = value.toDoubleOrNull()?.takeIf { it.isFinite() && it in 0.01..2.0 } ?: run {
                        Messages.sendError(
                            sender,
                            "'$value' は引っ張り強度として無効な値です。",
                            "0.01 〜 2.0 の数値（例: 0.18）または 'default' を指定してください。"
                        )
                        return
                    }
                    group.pullStrengthOverride = strength
                    Messages.sendSuccess(sender, "グループ '${group.name}' の引っ張り強度を $strength に設定しました。")
                }
            }
            "friendly-fire" -> {
                if (value.equals("default", ignoreCase = true)) {
                    group.friendlyFireOverride = null
                    Messages.sendSuccess(sender, "グループ '${group.name}' のフレンドリーファイアをデフォルトに戻しました。")
                } else {
                    val mode = FriendlyFireMode.fromStringOrNull(value) ?: run {
                        Messages.sendError(sender, "'$value' は無効な値です。", "有効な値: off, knockback, on, default")
                        return
                    }
                    group.friendlyFireOverride = mode
                    Messages.sendSuccess(sender, "グループ '${group.name}' のフレンドリーファイアを ${mode.displayName} に設定しました。")
                }
            }
            "shared-death" -> {
                if (value.equals("default", ignoreCase = true)) {
                    group.sharedDeathOverride = null
                    Messages.sendSuccess(sender, "グループ '${group.name}' の連帯責任モードをデフォルトに戻しました。")
                } else {
                    val enabled = when (value.lowercase()) {
                        "true", "on" -> true
                        "false", "off" -> false
                        else -> {
                            Messages.sendError(sender, "'$value' は無効な値です。", "true / false / default を指定してください。")
                            return
                        }
                    }
                    group.sharedDeathOverride = enabled
                    Messages.sendSuccess(sender, "グループ '${group.name}' の連帯責任モードを ${if (enabled) "ON" else "OFF"} に設定しました。")
                }
            }
            else -> Messages.sendError(
                sender,
                "不明な設定項目 '$key' です。",
                "変更可能な項目: topology, max-distance, pull-strength, friendly-fire, shared-death"
            )
        }
    }

    private fun handleParty(sender: CommandSender, args: Array<out String>) {
        val player = sender as? Player ?: run {
            Messages.sendError(sender, "このコマンドはゲーム内のプレイヤーのみ実行できます。")
            return
        }
        val sub = args.getOrNull(1)?.lowercase() ?: "info"
        when (sub) {
            "invite", "link", "connect", "join" -> {
                handleLink(player, args.getOrNull(2))
                return
            }
            "accept" -> {
                handleAccept(player, args.getOrNull(2))
                return
            }
            "deny" -> {
                handleDeny(player, args.getOrNull(2))
                return
            }
            "leave", "unlink" -> {
                handleLeave(player)
                return
            }
            "info", "status" -> {
                handleInfo(player)
                return
            }
            "help" -> {
                sendPartyHelp(player)
                return
            }
        }

        val group = groupManager.getGroupByPlayer(player.uniqueId) ?: run {
            Messages.sendError(player, "現在どの鎖グループにも所属していません。", "/chain party invite <プレイヤー名> で招待できます。")
            return
        }
        if (group.leaderUuid != player.uniqueId) {
            val leaderName = group.leaderUuid?.let { Bukkit.getPlayer(it)?.name } ?: "別のメンバー"
            Messages.sendError(
                player,
                "この操作はパーティーリーダー（$leaderName）のみ実行できます。",
                "/chain party info で現在のリーダーを確認できます。"
            )
            return
        }

        when (sub) {
            "set" -> {
                if (args.size < 4) {
                    Messages.sendError(
                        player,
                        "引数が不足しています。",
                        "使用方法: /chain party set <friendly-fire|shared-death|topology|max-distance> <値>"
                    )
                    return
                }
                val key = args[2].lowercase()
                val value = args[3]
                val changeDesc: String = when (key) {
                    "friendly-fire" -> {
                        if (value.equals("default", ignoreCase = true)) {
                            group.friendlyFireOverride = null
                            "フレンドリーファイアをデフォルト（${config.friendlyFireMode.displayName}）"
                        } else {
                            val mode = FriendlyFireMode.fromStringOrNull(value) ?: run {
                                Messages.sendError(player, "'$value' は無効な値です。", "有効な値: off, knockback, on, default")
                                return
                            }
                            group.friendlyFireOverride = mode
                            "フレンドリーファイアを ${mode.displayName}"
                        }
                    }
                    "shared-death" -> {
                        if (value.equals("default", ignoreCase = true)) {
                            group.sharedDeathOverride = null
                            "連帯責任モードをデフォルト（${if (config.sharedDeath) "ON" else "OFF"}）"
                        } else {
                            val enabled = when (value.lowercase()) {
                                "true", "on" -> true
                                "false", "off" -> false
                                else -> {
                                    Messages.sendError(player, "'$value' は無効な値です。", "true / false / default を指定してください。")
                                    return
                                }
                            }
                            group.sharedDeathOverride = enabled
                            "連帯責任モードを ${if (enabled) "ON" else "OFF"}"
                        }
                    }
                    "topology" -> {
                        val topo = ChainTopology.fromStringOrNull(value) ?: run {
                            Messages.sendError(player, "'$value' は無効なトポロジーです。", "CHAIN / RING / HUB を指定してください。")
                            return
                        }
                        group.topology = topo
                        "鎖の形状を $topo"
                    }
                    "max-distance" -> {
                        if (value.equals("default", ignoreCase = true)) {
                            group.maxDistanceOverride = null
                            "鎖の最大距離をデフォルト（${config.maxDistance}m）"
                        } else {
                            val dist = value.toDoubleOrNull()?.takeIf { it.isFinite() && it in 2.0..30.0 } ?: run {
                                Messages.sendError(player, "'$value' は無効な距離です。", "2.0 〜 30.0 の数値または 'default' を指定してください。")
                                return
                            }
                            group.maxDistanceOverride = dist
                            "鎖の最大距離を ${dist}m"
                        }
                    }
                    else -> {
                        Messages.sendError(player, "不明な項目 '$key' です。", "変更可能: friendly-fire, shared-death, topology, max-distance")
                        return
                    }
                }
                for (memberUuid in group.members) {
                    Bukkit.getPlayer(memberUuid)?.let { member ->
                        Messages.send(
                            member,
                            "<aqua>[Party]</aqua> <white><leader></white> <gray>が設定を変更しました:</gray> <yellow>$changeDesc</yellow>",
                            Messages.tag("leader", player.name)
                        )
                    }
                }
            }
            "transfer" -> {
                if (args.size < 3) {
                    Messages.sendError(player, "移譲先のプレイヤー名を指定してください。", "使用方法: /chain party transfer <プレイヤー名>")
                    return
                }
                val target = Bukkit.getPlayerExact(args[2]) ?: run {
                    Messages.sendError(player, "プレイヤー '${args[2]}' は現在オンラインではありません。")
                    return
                }
                if (target.uniqueId == player.uniqueId) {
                    Messages.sendError(player, "すでにあなたがリーダーです。")
                    return
                }
                if (!group.transferLeader(target.uniqueId)) {
                    Messages.sendError(player, "${target.name} はこのパーティーのメンバーではありません。")
                    return
                }
                for (memberUuid in group.members) {
                    Bukkit.getPlayer(memberUuid)?.let { member ->
                        Messages.send(
                            member,
                            "<aqua>[Party]</aqua> <yellow>リーダー権限が <new> に移譲されました。</yellow>",
                            Messages.tag("new", target.name)
                        )
                    }
                }
            }
            "kick" -> {
                if (args.size < 3) {
                    Messages.sendError(player, "キックするプレイヤー名を指定してください。", "使用方法: /chain party kick <プレイヤー名>")
                    return
                }
                val target = Bukkit.getPlayerExact(args[2]) ?: run {
                    Messages.sendError(player, "プレイヤー '${args[2]}' は現在オンラインではありません。")
                    return
                }
                if (target.uniqueId == player.uniqueId) {
                    Messages.sendError(player, "自分自身をキックすることはできません。", "抜ける場合は /chain leave を使用してください。")
                    return
                }
                if (!group.contains(target.uniqueId)) {
                    Messages.sendError(player, "${target.name} はこのパーティーのメンバーではありません。")
                    return
                }
                if (config.preventLeaveWhileFalling &&
                    !player.hasPermission("chainedtogether.admin") &&
                    isPlayerFallingDangerously(target)
                ) {
                    Messages.sendError(player, "${target.name} は現在落下中のためキックできません。")
                    return
                }
                visualManager.removeVisualsForPlayer(target.uniqueId)
                groupManager.removePlayerFromCurrentGroup(target.uniqueId, autoDisbandIfSingle = false)
                Messages.send(player, "<yellow>${target.name} をパーティーから外しました。</yellow>")
                Messages.send(target, "<red>パーティーリーダーによりグループから外されました。</red>")
                for (memberUuid in group.members) {
                    if (memberUuid == player.uniqueId) continue
                    Bukkit.getPlayer(memberUuid)?.let { member ->
                        Messages.send(member, "<yellow>${target.name} がパーティーから外されました。</yellow>")
                    }
                }
            }
            "disband" -> {
                if (config.preventLeaveWhileFalling && !player.hasPermission("chainedtogether.admin")) {
                    val fallingMember = group.members.mapNotNull { Bukkit.getPlayer(it) }.firstOrNull { isPlayerFallingDangerously(it) }
                    if (fallingMember != null) {
                        Messages.sendError(player, "${fallingMember.name} が落下中のためパーティーを解散できません。")
                        return
                    }
                }
                val memberCopy = group.members
                groupManager.deleteGroup(group.name)
                for (memberUuid in memberCopy) {
                    visualManager.removeVisualsForPlayer(memberUuid)
                    Bukkit.getPlayer(memberUuid)?.let { member ->
                        Messages.send(member, "<red>[Party] リーダーによりグループが解散され、鎖が解除されました。</red>")
                    }
                }
            }
            else -> sendPartyHelp(player)
        }
    }

    private fun handleConfig(sender: CommandSender, args: Array<out String>) {
        if (!sender.hasPermission("chainedtogether.admin")) {
            Messages.sendError(sender, "グローバル設定を変更する権限がありません。", "権限ノード 'chainedtogether.admin' が必要です。")
            return
        }
        val categories = listOf("physics", "visual", "groups", "gameplay")
        if (args.size == 1) {
            Messages.send(sender, "<gold>グローバル設定カテゴリ（クリックで一覧表示 / 各項目ホバーで説明）:</gold>")
            val line = StringBuilder(" ")
            for (cat in categories) {
                val count = config.configEntries.count { it.category == cat }
                line.append("<aqua><bold><click:run_command:'/chain config $cat'>")
                line.append("<hover:show_text:'<yellow>クリックして $cat カテゴリの全${count}項目を表示</yellow>'>[$cat ($count)]</hover>")
                line.append("</click></bold></aqua> ")
            }
            sender.sendMessage(Messages.parseRaw(line.toString().trimEnd()))
            return
        }

        val arg1 = args[1].lowercase()
        if (args.size == 2 && arg1 in categories) {
            val entries = config.configEntries.filter { it.category == arg1 }
            Messages.send(sender, "<gold>設定カテゴリ [$arg1]（${entries.size}項目 / ホバーで説明・クリックで入力）:</gold>")
            for (entry in entries) {
                sendConfigEntryLine(sender, entry)
            }
            return
        }

        if (args.size == 2) {
            val entry = config.findConfigEntry(arg1)
            if (entry != null) {
                Messages.send(sender, "<gold>設定項目詳細:</gold>")
                sendConfigEntryLine(sender, entry)
            } else {
                Messages.sendError(
                    sender,
                    "不明なカテゴリまたは設定項目 '$arg1' です。",
                    "/chain config でカテゴリ一覧を確認してください。"
                )
            }
            return
        }

        val value = args[2]
        config.updateConfigValue(arg1, value).fold(
            onSuccess = { entry ->
                Messages.sendSuccess(sender, "設定 '${entry.fullKey}' を '${entry.getter()}' に更新し、config.yml に保存しました。")
            },
            onFailure = { err ->
                Messages.sendError(sender, "設定を更新できませんでした: ${err.message ?: "不明なエラー"}")
            }
        )
    }

    private fun sendConfigEntryLine(sender: CommandSender, entry: PluginConfig.ConfigEntry) {
        val hover = "<gold>${entry.fullKey}</gold><newline>" +
            "<white>${entry.description}</white><newline>" +
            "<gray>有効値/範囲: <yellow>${entry.rangeHint}</yellow></gray><newline>" +
            "<green>クリックでチャット欄に入力</green>"
        val line = " <gray>-</gray> " +
            "<click:suggest_command:'/chain config ${entry.fullKey} '>" +
            "<hover:show_text:'$hover'>" +
            "<aqua>${entry.fullKey}</aqua>: <white>${entry.getter()}</white> <dark_gray>[?]</dark_gray>" +
            "</hover></click>"
        sender.sendMessage(Messages.parseRaw(line))
    }

    private fun sendPartyHelp(sender: CommandSender) {
        Messages.send(sender, "<gold>パーティーコマンド (/chain party):</gold>")
        sender.sendMessage(Messages.parseRaw(" <aqua>/chain party invite <player></aqua> <gray>- プレイヤーを鎖パーティーに招待</gray>"))
        sender.sendMessage(Messages.parseRaw(" <aqua>/chain party accept [player]</aqua> <gray>- 招待を承認して合流する</gray>"))
        sender.sendMessage(Messages.parseRaw(" <aqua>/chain party deny [player]</aqua> <gray>- 招待を拒否する</gray>"))
        sender.sendMessage(Messages.parseRaw(" <aqua>/chain party leave</aqua> <gray>- 現在のグループから離脱する</gray>"))
        sender.sendMessage(Messages.parseRaw(" <aqua>/chain party info</aqua> <gray>- リーダー・メンバー・設定を表示</gray>"))
        val isLeader = sender is Player && groupManager.getGroupByPlayer(sender.uniqueId)?.leaderUuid == sender.uniqueId
        if (isLeader) {
            sender.sendMessage(Messages.parseRaw(" <yellow>/chain party set <項目> <値></yellow> <gray>- (リーダー) グループ設定変更</gray>"))
            sender.sendMessage(Messages.parseRaw(" <yellow>/chain party transfer <player></yellow> <gray>- (リーダー) リーダー譲渡</gray>"))
            sender.sendMessage(Messages.parseRaw(" <yellow>/chain party kick <player></yellow> <gray>- (リーダー) メンバーを外す</gray>"))
            sender.sendMessage(Messages.parseRaw(" <yellow>/chain party disband</aqua> <gray>- (リーダー) グループ解散</gray>"))
        }
    }

    private fun sendHelp(sender: CommandSender) {
        Messages.send(sender, "<gold>ChainedTogether コマンド一覧:</gold>")
        sender.sendMessage(Messages.parseRaw(" <aqua>/chain party ...</aqua> <gray>- 鎖パーティー操作（招待・承認・離脱・情報・リーダー操作）</gray>"))
        if (sender.hasPermission("chainedtogether.admin")) {
            sender.sendMessage(Messages.parseRaw(" <gold>/chain config [カテゴリ|項目] [値]</gold> <gray>- グローバル設定の表示・変更</gray>"))
            sender.sendMessage(Messages.parseRaw(" <gold>/chain admin ...</gold> <gray>- 管理者用グループ操作コマンド</gray>"))
        }
    }

    private fun sendAdminHelp(sender: CommandSender) {
        Messages.send(sender, "<gold>管理者コマンド (/chain admin):</gold>")
        sender.sendMessage(Messages.parseRaw(" <yellow>/chain admin create <group> <p1> <p2> [p3...]</yellow>"))
        sender.sendMessage(Messages.parseRaw(" <yellow>/chain admin add <group> <player></yellow>"))
        sender.sendMessage(Messages.parseRaw(" <yellow>/chain admin remove <group> <player></yellow>"))
        sender.sendMessage(Messages.parseRaw(" <yellow>/chain admin delete <group></yellow>"))
        sender.sendMessage(Messages.parseRaw(" <yellow>/chain admin list</yellow>"))
        sender.sendMessage(Messages.parseRaw(" <yellow>/chain admin set <group> <topology|max-distance|pull-strength|friendly-fire|shared-death> <value></yellow>"))
        sender.sendMessage(Messages.parseRaw(" <yellow>/chain admin reload</yellow>"))
    }

    override fun onTabComplete(
        sender: CommandSender,
        command: Command,
        alias: String,
        args: Array<out String>
    ): List<String> {
        if (args.size == 1) {
            val base = mutableListOf("party", "help")
            if (sender.hasPermission("chainedtogether.admin")) {
                base.add("config")
                base.add("admin")
            }
            return base.filter { it.startsWith(args[0], ignoreCase = true) }
        }

        when (args[0].lowercase()) {
            "party", "p" -> {
                val player = sender as? Player
                val group = player?.let { groupManager.getGroupByPlayer(it.uniqueId) }
                val isLeader = player != null && group != null && group.leaderUuid == player.uniqueId

                if (args.size == 2) {
                    val subs = mutableListOf("invite", "link", "accept", "deny", "info", "help")
                    if (group != null) {
                        subs.add("leave")
                    }
                    if (isLeader) {
                        subs.addAll(listOf("set", "transfer", "kick", "disband"))
                    }
                    return subs.filter { it.startsWith(args[1], ignoreCase = true) }
                }
                when (args[1].lowercase()) {
                    "invite", "link", "connect", "join", "accept", "deny" -> {
                        if (args.size == 3) {
                            return Bukkit.getOnlinePlayers()
                                .map { it.name }
                                .filter { it != sender.name && it.startsWith(args[2], ignoreCase = true) }
                        }
                    }
                    "transfer", "kick" -> {
                        if (!isLeader || group == null || player == null) return emptyList()
                        if (args.size == 3) {
                            return group.members.mapNotNull { uuid ->
                                if (uuid == player.uniqueId) null else Bukkit.getPlayer(uuid)?.name
                            }.filter { it.startsWith(args[2], ignoreCase = true) }
                        }
                    }
                    "set" -> {
                        if (!isLeader) return emptyList()
                        if (args.size == 3) {
                            return listOf("friendly-fire", "shared-death", "topology", "max-distance")
                                .filter { it.startsWith(args[2], ignoreCase = true) }
                        }
                        if (args.size == 4) {
                            val options = when (args[2].lowercase()) {
                                "friendly-fire" -> listOf("off", "knockback", "on", "default")
                                "shared-death" -> listOf("true", "false", "default")
                                "topology" -> listOf("CHAIN", "RING", "HUB")
                                "max-distance" -> listOf("8.0", "12.0", "default")
                                else -> emptyList()
                            }
                            return options.filter { it.startsWith(args[3], ignoreCase = true) }
                        }
                    }
                }
            }
            "config" -> {
                if (!sender.hasPermission("chainedtogether.admin")) return emptyList()
                if (args.size == 2) {
                    val candidates = mutableListOf("physics", "visual", "groups", "gameplay")
                    for (entry in config.configEntries) {
                        candidates.add(entry.fullKey)
                    }
                    return candidates.filter { it.startsWith(args[1], ignoreCase = true) }
                }
                if (args.size == 3) {
                    val entry = config.findConfigEntry(args[1]) ?: return emptyList()
                    return entry.suggestions.filter { it.startsWith(args[2], ignoreCase = true) }
                }
            }
            "admin" -> {
                if (!sender.hasPermission("chainedtogether.admin")) return emptyList()
                if (args.size == 2) {
                    return listOf("create", "add", "remove", "delete", "list", "set", "reload")
                        .filter { it.startsWith(args[1], ignoreCase = true) }
                }
                when (args[1].lowercase()) {
                    "create" -> {
                        if (args.size >= 4) {
                            return Bukkit.getOnlinePlayers()
                                .map { it.name }
                                .filter { it.startsWith(args.last(), ignoreCase = true) }
                        }
                    }
                    "add", "remove" -> {
                        if (args.size == 3) {
                            return groupManager.getAllGroups()
                                .map { it.name }
                                .filter { it.startsWith(args[2], ignoreCase = true) }
                        }
                        if (args.size == 4) {
                            return Bukkit.getOnlinePlayers()
                                .map { it.name }
                                .filter { it.startsWith(args[3], ignoreCase = true) }
                        }
                    }
                    "delete" -> {
                        if (args.size == 3) {
                            return groupManager.getAllGroups()
                                .map { it.name }
                                .filter { it.startsWith(args[2], ignoreCase = true) }
                        }
                    }
                    "set" -> {
                        if (args.size == 3) {
                            return groupManager.getAllGroups()
                                .map { it.name }
                                .filter { it.startsWith(args[2], ignoreCase = true) }
                        }
                        if (args.size == 4) {
                            return listOf("topology", "max-distance", "pull-strength", "friendly-fire", "shared-death")
                                .filter { it.startsWith(args[3], ignoreCase = true) }
                        }
                        if (args.size == 5) {
                            val options = when (args[3].lowercase()) {
                                "topology" -> listOf("CHAIN", "RING", "HUB")
                                "friendly-fire" -> listOf("off", "knockback", "on", "default")
                                "shared-death" -> listOf("true", "false", "default")
                                else -> emptyList()
                            }
                            return options.filter { it.startsWith(args[4], ignoreCase = true) }
                        }
                    }
                }
            }
        }
        return emptyList()
    }
}
