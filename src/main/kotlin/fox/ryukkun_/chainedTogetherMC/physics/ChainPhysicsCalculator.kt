package fox.ryukkun_.chainedTogetherMC.physics

import kotlin.math.min

/**
 * PBD 鎖軸速度射影法（Velocity Projection）を用いた物理演算ロジック。
 * 前tickの速度に力を加算するのではなく、「鎖方向の目標引き戻し速度」へ射影し、
 * 鎖に垂直な成分（落下速度や振り子運動）をそのまま保存することで、暴走を防ぎつつ自然な落下を実現する。
 */
object ChainPhysicsCalculator {

    private const val GRAVITY_PER_TICK = -0.075
    private const val GROUND_PERP_HORIZONTAL_DAMPING = 0.65
    private const val AIR_PERP_DAMPING = 0.98
    private const val MAX_CENTRIPETAL_SPEED = 0.6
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

        val targetA = projectEndpointVelocity(stateA, dirAB, desiredSpeedA, distance)
        val targetB = projectEndpointVelocity(stateB, dirBA, desiredSpeedB, distance)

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
        desiredPullSpeed: Double,
        distance: Double
    ): Vec3? {
        if (desiredPullSpeed <= 1e-4) return null

        val vParallel = state.velocity.dot(dirTowardOther)
        // 鎖と垂直な接線速度成分を抽出
        val vPerp = state.velocity - (dirTowardOther * vParallel)

        val adjustedPerp: Vec3
        val centripetalSpeed: Double

        if (state.isAnchoredSurface) {
            // 地上・ハシゴ上: 摩擦として水平接線成分を強めに減衰させ、地面めり込み(-Y)を防ぐ
            val perpY = if (state.isOnGround && vPerp.y < 0.0) 0.0 else vPerp.y
            adjustedPerp = Vec3(
                vPerp.x * GROUND_PERP_HORIZONTAL_DAMPING,
                perpY,
                vPerp.z * GROUND_PERP_HORIZONTAL_DAMPING
            )
            centripetalSpeed = 0.0
        } else {
            // 空中・スイング中:
            // 1. 重力ベクトル g=(0, GRAVITY_PER_TICK, 0) を鎖に垂直な接線平面へ射影し、振り子の復元加速度を得る
            val gDotU = GRAVITY_PER_TICK * dirTowardOther.y
            val gPerp = Vec3(
                -gDotU * dirTowardOther.x,
                GRAVITY_PER_TICK - gDotU * dirTowardOther.y,
                -gDotU * dirTowardOther.z
            )
            // 2. 空気抵抗のみの軽い減衰(0.98)でスイングの慣性を保持する
            adjustedPerp = (vPerp + gPerp) * AIR_PERP_DAMPING
            // 3. 接線速度に応じた向心速度補正 (v_perp^2 / L) を加えて円弧軌道を維持する
            centripetalSpeed = min(MAX_CENTRIPETAL_SPEED, adjustedPerp.lengthSquared() / distance.coerceAtLeast(0.5))
        }

        val effectivePullSpeed = min(PAPER_SAFE_MAX_SPEED, desiredPullSpeed + centripetalSpeed)

        // すでに目標速度以上で相手に向かって近づいている場合は介入せずスキップ（オーバーシュート・暴走防止）
        if (vParallel >= effectivePullSpeed - 1e-4) {
            return null
        }

        val pullVec = dirTowardOther * effectivePullSpeed
        val combined = pullVec + adjustedPerp
        return combined.clampLength(PAPER_SAFE_MAX_SPEED)
    }
}
