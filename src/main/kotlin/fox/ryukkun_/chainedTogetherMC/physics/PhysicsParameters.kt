package fox.ryukkun_.chainedTogetherMC.physics

import kotlin.math.sqrt

/**
 * Bukkit API に依存しない純粋な3次元ベクトル。
 */
data class Vec3(
    val x: Double,
    val y: Double,
    val z: Double
) {
    operator fun plus(other: Vec3): Vec3 = Vec3(x + other.x, y + other.y, z + other.z)
    operator fun minus(other: Vec3): Vec3 = Vec3(x - other.x, y - other.y, z - other.z)
    operator fun times(scalar: Double): Vec3 = Vec3(x * scalar, y * scalar, z * scalar)

    fun dot(other: Vec3): Double = x * other.x + y * other.y + z * other.z

    fun lengthSquared(): Double = x * x + y * y + z * z

    fun length(): Double = sqrt(lengthSquared())

    fun normalizedOrZero(): Vec3 {
        val len = length()
        if (len < 1e-6 || !len.isFinite()) return ZERO
        return Vec3(x / len, y / len, z / len)
    }

    fun clampLength(maxLength: Double): Vec3 {
        if (!x.isFinite() || !y.isFinite() || !z.isFinite()) return ZERO
        val len = length()
        if (len <= maxLength || len < 1e-6) return this
        val scale = maxLength / len
        return Vec3(x * scale, y * scale, z * scale)
    }

    companion object {
        val ZERO = Vec3(0.0, 0.0, 0.0)
    }
}

/**
 * プレイヤー（または乗車中の乗り物）の現在の移動媒体。
 */
enum class MovementMedium {
    GROUND,
    AIR,
    CLIMBING,
    WATER,
    LAVA,
    FLYING,
    ELYTRA,
    BOAT,
    MINECART,
    RIDDEN_LIVING
}

/**
 * 物理計算に入力する各プレイヤーの状態スナップショット。
 */
data class PlayerPhysicsState(
    val position: Vec3,
    val velocity: Vec3,
    val isOnGround: Boolean,
    val isClimbing: Boolean,
    val isSneaking: Boolean,
    val medium: MovementMedium = when {
        isClimbing -> MovementMedium.CLIMBING
        isOnGround -> MovementMedium.GROUND
        else -> MovementMedium.AIR
    },
    val isSprinting: Boolean = false,
    val ticksSinceGrounded: Int = 999,
    val effectiveGravity: Double = 0.08
) {
    val isAnchoredSurface: Boolean
        get() = medium == MovementMedium.GROUND ||
            medium == MovementMedium.CLIMBING ||
            medium == MovementMedium.BOAT ||
            medium == MovementMedium.MINECART ||
            (medium == MovementMedium.RIDDEN_LIVING && isOnGround)
}

/**
 * 物理計算パラメータ。
 */
data class PhysicsParameters(
    val maxDistance: Double = 8.0,
    val pullStrength: Double = 0.18,
    val damping: Double = 0.25,
    val maxPullVelocity: Double = 0.85,
    val groundWeight: Double = 1.0,
    val climbingWeight: Double = 1.5,
    val airWeight: Double = 0.35,
    val sneakAnchorEnabled: Boolean = true,
    val sneakWeightMultiplier: Double = 2.5
)

/**
 * 1ペアに対する1tick分の物理計算結果（鎖方向の純粋な引き戻しベクトル）。
 * 介入が不要な場合（自由移動範囲内、またはすでに目標速度以上で相手へ近づいている場合）は pullVector が null になる。
 */
data class PhysicsStepResult(
    val distance: Double,
    val tensionRatio: Double,
    val isTaut: Boolean,
    val pullVectorA: Vec3?,
    val pullVectorB: Vec3?,
    val softBrakeA: Vec3? = null,
    val softBrakeB: Vec3? = null,
    val isAHanging: Boolean,
    val isBHanging: Boolean
)
