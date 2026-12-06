package fox.ryukkun_.chainedTogetherMC.physics

import kotlin.math.min

/**
 * 2ステップ合力ベクトル方式によるシンプル＆堅牢な PBD 速度射影物理演算。
 * Step 1: 各リンクが純粋な鎖方向の引き戻しベクトルのみを算出する（支点前提・二乗項なし）。
 * Step 2: プレイヤーごとに全リンクからの合力を合成し、1回だけ接線速度・バニラ同等減衰・重力射影を適用する。
 */
object ChainPhysicsCalculator {

    private const val GRAVITY_PER_TICK = -0.05
    private const val FLUID_GRAVITY_PER_TICK = -0.005 // バニラ getFluidFallingAdjustedMovement: -0.08 / 16.0
    private const val GROUND_PERP_HORIZONTAL_DAMPING = 0.65
    private const val AIR_PERP_HORIZONTAL_DAMPING = 0.90
    private const val AIR_PERP_VERTICAL_DAMPING = 0.98
    private const val PAPER_SAFE_MAX_SPEED = 3.5

    /**
     * プレイヤーの移動媒体・スニーク状態から「踏ん張り重み」を計算する。
     */
    fun computeWeight(state: PlayerPhysicsState, params: PhysicsParameters): Double {
        var base = when (state.medium) {
            MovementMedium.CLIMBING -> params.climbingWeight
            MovementMedium.GROUND -> params.groundWeight
            MovementMedium.BOAT -> params.groundWeight
            MovementMedium.MINECART -> params.groundWeight * 1.2
            MovementMedium.WATER -> params.groundWeight * 0.7
            MovementMedium.LAVA -> params.groundWeight * 0.8
            MovementMedium.FLYING -> params.groundWeight
            MovementMedium.RIDDEN_LIVING -> if (state.isOnGround) params.groundWeight else params.airWeight
            MovementMedium.AIR -> params.airWeight
        }
        if (params.sneakAnchorEnabled && state.isSneaking &&
            (state.medium == MovementMedium.GROUND || state.medium == MovementMedium.CLIMBING)
        ) {
            base *= params.sneakWeightMultiplier
        }
        return base.coerceAtLeast(0.01)
    }

    /**
     * Step 1: 2人のプレイヤーの状態から、各リンクの純粋な鎖方向引き戻しベクトル（不要なら null）を計算する。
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
                pullVectorA = null,
                pullVectorB = null,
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

        // 超過距離に比例した「目標引き戻し速さ」
        val basePullSpeed = excess * params.pullStrength
        val desiredSpeedA = min(params.maxPullVelocity, basePullSpeed * shareA)
        val desiredSpeedB = min(params.maxPullVelocity, basePullSpeed * shareB)

        val isAHanging = stateA.medium == MovementMedium.AIR && stateB.isAnchoredSurface &&
            (stateB.position.y - stateA.position.y) > 1.0
        val isBHanging = stateB.medium == MovementMedium.AIR && stateA.isAnchoredSurface &&
            (stateA.position.y - stateB.position.y) > 1.0

        val pullA = computeLinkPullVector(stateA, dirAB, desiredSpeedA)
        val pullB = computeLinkPullVector(stateB, dirBA, desiredSpeedB)

        return PhysicsStepResult(
            distance = distance,
            tensionRatio = tensionRatio,
            isTaut = true,
            pullVectorA = pullA,
            pullVectorB = pullB,
            isAHanging = isAHanging,
            isBHanging = isBHanging
        )
    }

    private fun computeLinkPullVector(
        state: PlayerPhysicsState,
        dirTowardOther: Vec3,
        desiredPullSpeed: Double
    ): Vec3? {
        if (desiredPullSpeed <= 1e-4) return null
        // すでに目標速度以上で相手に向かって近づいている場合はこのリンクからの引き戻しは不要
        if (state.velocity.dot(dirTowardOther) >= desiredPullSpeed - 1e-4) {
            return null
        }
        return dirTowardOther * desiredPullSpeed
    }

    /**
     * Step 2: プレイヤーに作用する全リンクの引き戻しベクトルを合算し、最終的な目標速度を1回だけ算出する。
     */
    fun resolvePlayerVelocity(
        state: PlayerPhysicsState,
        pullVectors: List<Vec3>,
        params: PhysicsParameters
    ): Vec3? {
        if (pullVectors.isEmpty()) return null

        var netPull = Vec3.ZERO
        for (p in pullVectors) {
            netPull += p
        }

        // ボート・トロッコは Y 軸に一切介入せず水平方向のみ引き戻す（水没・強制降車・脱線防止）
        if (state.medium == MovementMedium.BOAT || state.medium == MovementMedium.MINECART) {
            netPull = Vec3(netPull.x, 0.0, netPull.z).clampLength(params.maxPullVelocity)
            val horizSpeed = netPull.length()
            if (horizSpeed <= 1e-4) return null

            val dir = netPull * (1.0 / horizSpeed)
            val vParallel = state.velocity.dot(dir)
            if (vParallel >= horizSpeed - 1e-4) return null

            val vPerp = state.velocity - (dir * vParallel)
            val horizDrag = if (state.medium == MovementMedium.BOAT) 0.90 else 0.85
            return Vec3(
                netPull.x + vPerp.x * horizDrag,
                state.velocity.y,
                netPull.z + vPerp.z * horizDrag
            ).clampLength(PAPER_SAFE_MAX_SPEED)
        }

        netPull = netPull.clampLength(params.maxPullVelocity)

        val pullSpeed = netPull.length()
        if (pullSpeed <= 1e-4) return null

        val dir = netPull * (1.0 / pullSpeed)
        val vParallel = state.velocity.dot(dir)
        // 合力方向に対してすでに十分な速度で動いている場合は介入しない
        if (vParallel >= pullSpeed - 1e-4) {
            return null
        }

        val vPerp = state.velocity - (dir * vParallel)
        val adjustedPerp = when (state.medium) {
            MovementMedium.GROUND, MovementMedium.CLIMBING -> {
                val perpY = if (state.isOnGround && vPerp.y < 0.0) 0.0 else vPerp.y
                Vec3(
                    vPerp.x * GROUND_PERP_HORIZONTAL_DAMPING,
                    perpY,
                    vPerp.z * GROUND_PERP_HORIZONTAL_DAMPING
                )
            }
            MovementMedium.WATER -> computeFluidPerp(
                vPerp = vPerp,
                dir = dir,
                horizDrag = if (state.isSprinting) 0.90 else 0.80,
                applyGravity = !state.isSprinting
            )
            MovementMedium.LAVA -> computeFluidPerp(
                vPerp = vPerp,
                dir = dir,
                horizDrag = 0.50,
                applyGravity = !state.isSprinting
            )
            MovementMedium.FLYING -> Vec3(vPerp.x * 0.91, vPerp.y * 0.91, vPerp.z * 0.91)
            MovementMedium.RIDDEN_LIVING -> {
                if (state.isOnGround) {
                    val perpY = if (vPerp.y < 0.0) 0.0 else vPerp.y
                    Vec3(
                        vPerp.x * GROUND_PERP_HORIZONTAL_DAMPING,
                        perpY,
                        vPerp.z * GROUND_PERP_HORIZONTAL_DAMPING
                    )
                } else {
                    computeAirPerp(vPerp, dir)
                }
            }
            MovementMedium.AIR, MovementMedium.BOAT, MovementMedium.MINECART -> computeAirPerp(vPerp, dir)
        }

        return (netPull + adjustedPerp).clampLength(PAPER_SAFE_MAX_SPEED)
    }

    private fun computeFluidPerp(vPerp: Vec3, dir: Vec3, horizDrag: Double, applyGravity: Boolean): Vec3 {
        val damped = Vec3(vPerp.x * horizDrag, vPerp.y * 0.80, vPerp.z * horizDrag)
        if (!applyGravity) return damped
        // バニラ水中・溶岩の緩やかな沈降 (-0.005/tick) を鎖に直交する方向へ再現
        val gDotDir = FLUID_GRAVITY_PER_TICK * dir.y
        val gPerp = Vec3(
            -gDotDir * dir.x,
            FLUID_GRAVITY_PER_TICK - gDotDir * dir.y,
            -gDotDir * dir.z
        )
        return damped + gPerp
    }

    private fun computeAirPerp(vPerp: Vec3, dir: Vec3): Vec3 {
        // 重力を合力方向の直交平面へ射影して緩やかな振り子復元力を得つつ、バニラ同等の水平減衰(0.90)でWキー暴走を防ぐ
        val gDotDir = GRAVITY_PER_TICK * dir.y
        val gPerp = Vec3(
            -gDotDir * dir.x,
            GRAVITY_PER_TICK - gDotDir * dir.y,
            -gDotDir * dir.z
        )
        val withGravity = vPerp + gPerp
        return Vec3(
            withGravity.x * AIR_PERP_HORIZONTAL_DAMPING,
            withGravity.y * AIR_PERP_VERTICAL_DAMPING,
            withGravity.z * AIR_PERP_HORIZONTAL_DAMPING
        )
    }
}
