package fox.ryukkun_.chainedTogetherMC.physics

import kotlin.math.min

/**
 * PBD 鎖軸速度射影法（Velocity Projection）を用いた物理演算ロジック。
 * 前tickの速度に力を加算するのではなく、「鎖方向の目標引き戻し速度」へ射影し、
 * 鎖に垂直な成分（落下速度や振り子運動）をそのまま保存することで、暴走を防ぎつつ自然な落下を実現する。
 */
object ChainPhysicsCalculator {

    private const val GRAVITY_COMPENSATION_PER_TICK = -0.05
    private const val PERP_HORIZONTAL_DAMPING = 0.65
    private const val PAPER_SAFE_MAX_SPEED = 3.5

    /**
     * プレイヤーの接地・ハシゴ・スニーク状態から「踏ん張り重み」を計算する。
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
     * 2人のプレイヤーの状態から、今tickで適用すべき目標速度ベクトル（不要なら null）を計算する。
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

        // 自由移動範囲内、または同座標(ゼロ距離)の場合は介入しない
        if (!distance.isFinite() || distance <= maxDist || distance < 1e-5) {
            return PhysicsStepResult(
                distance = if (distance.isFinite()) distance else 0.0,
                tensionRatio = tensionRatio,
                isTaut = false,
                targetVelocityA = null,
                targetVelocityB = null,
                isAHanging = false,
                isBHanging = false
            )
        }

        val dirAB = diffAB.normalizedOrZero()
        val dirBA = dirAB * -1.0
        val excess = distance - maxDist

        val weightA = computeWeight(stateA, params)
        val weightB = computeWeight(stateB, params)
        val totalWeight = weightA + weightB

        val shareA = weightB / totalWeight
        val shareB = weightA / totalWeight

        // 超過距離に比例した「目標引き戻し速さ」（前tickに加算しないため絶対に発散しない）
        val basePullSpeed = excess * params.pullStrength
        val desiredSpeedA = min(params.maxPullVelocity, basePullSpeed * shareA)
        val desiredSpeedB = min(params.maxPullVelocity, basePullSpeed * shareB)

        val isAHanging = !stateA.isAnchoredSurface && stateB.isAnchoredSurface &&
            (stateB.position.y - stateA.position.y) > 1.0
        val isBHanging = !stateB.isAnchoredSurface && stateA.isAnchoredSurface &&
            (stateA.position.y - stateB.position.y) > 1.0

        val targetA = projectEndpointVelocity(stateA, dirAB, desiredSpeedA)
        val targetB = projectEndpointVelocity(stateB, dirBA, desiredSpeedB)

        return PhysicsStepResult(
            distance = distance,
            tensionRatio = tensionRatio,
            isTaut = true,
            targetVelocityA = targetA,
            targetVelocityB = targetB,
            isAHanging = isAHanging,
            isBHanging = isBHanging
        )
    }

    private fun projectEndpointVelocity(
        state: PlayerPhysicsState,
        dirTowardOther: Vec3,
        desiredPullSpeed: Double
    ): Vec3? {
        if (desiredPullSpeed <= 1e-4) return null

        val vParallel = state.velocity.dot(dirTowardOther)
        // すでに目標速度以上で相手に向かって近づいている場合は介入せずスキップ（オーバーシュート・暴走防止）
        if (vParallel >= desiredPullSpeed - 1e-4) {
            return null
        }

        // 鎖と垂直な速度成分（横引っ張り時の落下速度Yや振り子成分）を抽出して保持
        val vPerp = state.velocity - (dirTowardOther * vParallel)
        val dampedPerpX = vPerp.x * PERP_HORIZONTAL_DAMPING
        val dampedPerpZ = vPerp.z * PERP_HORIZONTAL_DAMPING
        var perpY = if (state.isOnGround && vPerp.y < 0.0) 0.0 else vPerp.y

        // 空中で setVelocity するとクライアント側で1tick分の重力が抜けるため、重力補償を加えて自然な落下を保つ
        if (!state.isAnchoredSurface) {
            perpY += GRAVITY_COMPENSATION_PER_TICK
        }

        val pullVec = dirTowardOther * desiredPullSpeed
        val combined = Vec3(
            pullVec.x + dampedPerpX,
            pullVec.y + perpY,
            pullVec.z + dampedPerpZ
        )
        return combined.clampLength(PAPER_SAFE_MAX_SPEED)
    }
}
