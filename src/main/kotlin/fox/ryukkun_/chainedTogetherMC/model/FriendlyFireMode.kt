package fox.ryukkun_.chainedTogetherMC.model

/**
 * 同一グループ内のフレンドリーファイア設定モード。
 */
enum class FriendlyFireMode(val configValue: String, val displayName: String) {
    OFF("off", "無効"),
    KNOCKBACK_ONLY("knockback", "ノックバックのみ"),
    ON("on", "あり");

    companion object {
        fun fromStringOrNull(raw: String?): FriendlyFireMode? = when (raw?.trim()?.lowercase()) {
            "off", "false", "none", "disable", "disabled" -> OFF
            "knockback", "knockback_only", "knockback-only", "kb" -> KNOCKBACK_ONLY
            "on", "true", "full", "enable", "enabled" -> ON
            else -> null
        }
    }
}
