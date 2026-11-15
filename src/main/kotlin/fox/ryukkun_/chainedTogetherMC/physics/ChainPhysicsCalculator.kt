package fox.ryukkun_.chainedTogetherMC.physics

import kotlin.math.max

/**
 * 2人のプレイヤー間の鎖の張力・速度加算ベクトルを計算する純粋ロジック。
 */
object ChainPhysicsCalculator {

    /**
     * プレイヤーの接地・ハシゴ・スニーク状態から「踏ん張り重み」を計算する。
     * 重みが大きいほど引っ張られにくい。
     */
    fun computeWeight(state: PlayerPhysicsState, params: PhysicsParameters): Double {
        var base = when {
            state.isClimbing -> params.climbingWeight
            state.isOnGround -> params.groundWeight
            else -> params.airWeight
        }
        if (params.sneakAnchorEnabled && state.isSneaking && state.isAnchoredSurface) {
            base *= params.sneakWeightMultiplier
        }
        return base.coerceAtLeast(0.01)
    }

    /**
     * 2人のプレイヤーの状態から、今tickで加算すべき速度ベクトルを計算する。
     */
    fun calculateStep(
        stateA: PlayerPhysicsState,
        stateB: PlayerPhysicsState,
        params: PhysicsParameters
    ): PhysicsStepResult {
        val diffAB = stateB.position - stateA.position
        val distance = diffAB.length()
        val maxDist = params.maxDistance.coerceAtLeast(0.5)
        val tensionRatio = if (distance.isFinite()) distance / maxDist else 0.0

        // 自由移動範囲内、または同座標(ゼロ距離)の場合は力を加えない
        if (!distance.isFinite() || distance <= maxDist || distance < 1e-5) {
            return PhysicsStepResult(
                distance = if (distance.isFinite()) distance else 0.0,
                tensionRatio = tensionRatio,
                isTaut = false,
                deltaVelocityA = Vec3.ZERO,
                deltaVelocityB = Vec3.ZERO,
                isAHanging = false,
                isBHanging = false
            )
        }

        val dirAB = diffAB.normalizedOrZero()
        val excess = distance - maxDist

        // 離れる方向の相対速度成分 (vB - vA) ・ dirAB
        val relVelocityAlongChain = (stateB.velocity - stateA.velocity).dot(dirAB)
        val separatingSpeed = max(0.0, relVelocityAlongChain)

        // Spring-Damper による合成張力スカラー
        val totalForce = (excess * params.pullStrength) + (separatingSpeed * params.damping)

        // 重みの逆比で引き寄せ量を配分（重い側ほど動かされにくい）
        val weightA = computeWeight(stateA, params)
        val weightB = computeWeight(stateB, params)
        val totalWeight = weightA + weightB

        val shareA = weightB / totalWeight
        val shareB = weightA / totalWeight

        var deltaA = dirAB * (totalForce * shareA)
        var deltaB = dirAB * (-totalForce * shareB)

        // 宙吊り判定と落下ブレーキ補助：
        // 片方が地面/ハシゴに踏ん張っており、もう片方がそれより下で空中にぶら下がっている場合
        val isAHanging = !stateA.isAnchoredSurface && stateB.isAnchoredSurface &&
            (stateB.position.y - stateA.position.y) > 1.0
        val isBHanging = !stateB.isAnchoredSurface && stateA.isAnchoredSurface &&
            (stateA.position.y - stateB.position.y) > 1.0

        if (isAHanging && stateA.velocity.y < 0.0) {
            // 落下中の下向き速度を打ち消す方向の補助を加える
            val cancelDownward = (-stateA.velocity.y * 0.65).coerceAtMost(0.45)
            deltaA = Vec3(deltaA.x, deltaA.y + cancelDownward, deltaA.z)
        }
        if (isBHanging && stateB.velocity.y < 0.0) {
            val cancelDownward = (-stateB.velocity.y * 0.65).coerceAtMost(0.45)
            deltaB = Vec3(deltaB.x, deltaB.y + cancelDownward, deltaB.z)
        }

        val clampedA = deltaA.clampLength(params.maxPullVelocity)
        val clampedB = deltaB.clampLength(params.maxPullVelocity)

        return PhysicsStepResult(
            distance = distance,
            tensionRatio = tensionRatio,
            isTaut = true,
            deltaVelocityA = clampedA,
            deltaVelocityB = clampedB,
            isAHanging = isAHanging,
            isBHanging = isBHanging
        )
    }
}
