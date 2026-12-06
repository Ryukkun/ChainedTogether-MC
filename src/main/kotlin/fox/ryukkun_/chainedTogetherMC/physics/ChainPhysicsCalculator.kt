package fox.ryukkun_.chainedTogetherMC.physics

import kotlin.math.min

/**
 * 2ステップ合力ベクトル方式によるシンプル＆堅牢な PBD 速度射影物理演算。
 * Step 1: 各リンクが純粋な鎖方向の引き戻しベクトルのみを算出する（支点前提・二乗項なし）。
 * Step 2: プレイヤーごとに全リンクからの合力を合成し、1回だけ接線速度・バニラ同等減衰・重力射影を適用する。
 */
object ChainPhysicsCalculator {

    private const val GROUND_PERP_HORIZONTAL_DAMPING = 0.65
    private const val AIR_PERP_HORIZONTAL_DAMPING = 0.91 // バニラ LivingEntity.travelInAir() 準拠
    private const val AIR_PERP_VERTICAL_DAMPING = 0.98   // バニラ LivingEntity.travelInAir() 準拠
    private const val COYOTE_TRANSITION_TICKS = 5
    private const val SOFT_ZONE_START_RATIO = 0.90
    private const val SOFT_BRAKE_FACTOR = 0.45
    private const val PAPER_SAFE_MAX_SPEED = 3.5

    /**
     * プレイヤーの移動媒体・スニーク状態・コヨーテタイムから「踏ん張り重み」を計算する。
     */
    fun computeWeight(state: PlayerPhysicsState, params: PhysicsParameters): Double {
        var base = when (state.medium) {
            MovementMedium.CLIMBING -> params.climbingWeight
            MovementMedium.GROUND -> params.groundWeight
            MovementMedium.BOAT -> params.groundWeight
            MovementMedium.MINECART -> params.groundWeight * 1.2
            MovementMedium.WATER -> params.groundWeight * 0.7
            MovementMedium.LAVA -> params.groundWeight * 0.8
            MovementMedium.FLYING, MovementMedium.ELYTRA -> params.groundWeight
            MovementMedium.RIDDEN_LIVING -> if (state.isOnGround) params.groundWeight else params.airWeight
            MovementMedium.AIR -> {
                if (state.ticksSinceGrounded in 1..COYOTE_TRANSITION_TICKS) {
                    val t = state.ticksSinceGrounded.toDouble() / (COYOTE_TRANSITION_TICKS + 1).toDouble()
                    params.groundWeight + (params.airWeight - params.groundWeight) * t
                } else {
                    params.airWeight
                }
            }
        }
        if (params.sneakAnchorEnabled && state.isSneaking &&
            (state.medium == MovementMedium.GROUND || state.medium == MovementMedium.CLIMBING)
        ) {
            base *= params.sneakWeightMultiplier
        }
        return base.coerceAtLeast(0.01)
    }

    /**
     * Step 1: 2人のプレイヤーの状態から、各リンクの純粋な鎖方向引き戻しベクトル（またはソフトゾーン減速）を計算する。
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
        val softStart = maxDist * SOFT_ZONE_START_RATIO

        // 自由移動範囲内（90%未満）、または同座標(ゼロ距離)の場合は介入しない
        if (!distance.isFinite() || distance < softStart || distance < 1e-5) {
            return PhysicsStepResult(
                distance = if (distance.isFinite()) distance else 0.0,
                tensionRatio = tensionRatio,
                isTaut = false,
                pullVectorA = null,
                pullVectorB = null,
                softBrakeA = null,
                softBrakeB = null,
                isAHanging = false,
                isBHanging = false
            )
        }

        val dirAB = diffAB.normalizedOrZero()
        val dirBA = dirAB * -1.0
        val weightA = computeWeight(stateA, params)
        val weightB = computeWeight(stateB, params)
        val totalWeight = weightA + weightB
        val shareA = weightB / totalWeight
        val shareB = weightA / totalWeight

        // ソフトゾーン（90%〜100%）: 相手から遠ざかる外向き速度だけを緩やかにブレーキし、境界往復を防ぐ
        if (distance <= maxDist) {
            val softFactor = ((distance - softStart) / (maxDist - softStart)).coerceIn(0.0, 1.0)
            return PhysicsStepResult(
                distance = distance,
                tensionRatio = tensionRatio,
                isTaut = false,
                pullVectorA = null,
                pullVectorB = null,
                softBrakeA = computeSoftBrakeVector(stateA, dirAB, softFactor, shareA),
                softBrakeB = computeSoftBrakeVector(stateB, dirBA, softFactor, shareB),
                isAHanging = false,
                isBHanging = false
            )
        }

        val excess = distance - maxDist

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
            softBrakeA = null,
            softBrakeB = null,
            isAHanging = isAHanging,
            isBHanging = isBHanging
        )
    }

    private fun computeSoftBrakeVector(
        state: PlayerPhysicsState,
        dirTowardOther: Vec3,
        softFactor: Double,
        share: Double
    ): Vec3? {
        val vParallel = state.velocity.dot(dirTowardOther)
        // 相手から遠ざかる向き（外向き）に動いているときだけ減速する
        if (vParallel >= -0.02) return null
        val brakeSpeed = (-vParallel) * SOFT_BRAKE_FACTOR * softFactor * share
        if (brakeSpeed <= 1e-4) return null
        return dirTowardOther * brakeSpeed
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
     * Step 2: プレイヤーに作用する全リンクの引き戻しベクトル（またはソフトブレーキ）を合算し、最終的な目標速度を1回だけ算出する。
     */
    fun resolvePlayerVelocity(
        state: PlayerPhysicsState,
        pullVectors: List<Vec3>,
        params: PhysicsParameters,
        softBrakes: List<Vec3> = emptyList()
    ): Vec3? {
        if (pullVectors.isEmpty()) {
            return resolveSoftBrakeVelocity(state, softBrakes, params)
        }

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
        val adjustedPerp = computeAdjustedPerp(state, vPerp, dir)
        return (netPull + adjustedPerp).clampLength(PAPER_SAFE_MAX_SPEED)
    }

    private fun resolveSoftBrakeVelocity(
        state: PlayerPhysicsState,
        softBrakes: List<Vec3>,
        params: PhysicsParameters
    ): Vec3? {
        if (softBrakes.isEmpty()) return null

        var netBrake = Vec3.ZERO
        for (b in softBrakes) netBrake += b

        if (state.medium == MovementMedium.BOAT || state.medium == MovementMedium.MINECART) {
            netBrake = Vec3(netBrake.x, 0.0, netBrake.z).clampLength(params.maxPullVelocity)
            val brakeLen = netBrake.length()
            if (brakeLen <= 1e-4) return null
            val dir = netBrake * (1.0 / brakeLen)
            val vParallel = state.velocity.dot(dir)
            if (vParallel >= -0.02) return null
            val newParallel = (vParallel + brakeLen).coerceAtMost(0.0)
            val vPerp = state.velocity - (dir * vParallel)
            return Vec3(
                dir.x * newParallel + vPerp.x,
                state.velocity.y,
                dir.z * newParallel + vPerp.z
            ).clampLength(PAPER_SAFE_MAX_SPEED)
        }

        netBrake = netBrake.clampLength(params.maxPullVelocity)
        val brakeLen = netBrake.length()
        if (brakeLen <= 1e-4) return null

        val dir = netBrake * (1.0 / brakeLen)
        val vParallel = state.velocity.dot(dir)
        if (vParallel >= -0.02) return null

        val newParallel = (vParallel + brakeLen).coerceAtMost(0.0)
        val vPerp = state.velocity - (dir * vParallel)
        val adjustedPerp = computeAdjustedPerp(state, vPerp, dir)
        return ((dir * newParallel) + adjustedPerp).clampLength(PAPER_SAFE_MAX_SPEED)
    }

    private fun computeAdjustedPerp(state: PlayerPhysicsState, vPerp: Vec3, dir: Vec3): Vec3 =
        when (state.medium) {
            MovementMedium.GROUND -> {
                val perpY = if (state.isOnGround && vPerp.y < 0.0) 0.0 else vPerp.y
                Vec3(
                    vPerp.x * GROUND_PERP_HORIZONTAL_DAMPING,
                    perpY,
                    vPerp.z * GROUND_PERP_HORIZONTAL_DAMPING
                )
            }
            MovementMedium.CLIMBING -> {
                // ハシゴ・ツタ: 上昇中の速度を保護し、横滑りだけ軽く抑える
                Vec3(
                    vPerp.x * GROUND_PERP_HORIZONTAL_DAMPING,
                    vPerp.y,
                    vPerp.z * GROUND_PERP_HORIZONTAL_DAMPING
                )
            }
            MovementMedium.WATER -> computeFluidPerp(
                vPerp = vPerp,
                dir = dir,
                horizDrag = if (state.isSprinting) 0.90 else 0.80,
                applyGravity = !state.isSprinting,
                effectiveGravity = state.effectiveGravity
            )
            MovementMedium.LAVA -> computeFluidPerp(
                vPerp = vPerp,
                dir = dir,
                horizDrag = 0.50,
                applyGravity = !state.isSprinting,
                effectiveGravity = state.effectiveGravity
            )
            MovementMedium.FLYING -> Vec3(vPerp.x * 0.91, vPerp.y * 0.91, vPerp.z * 0.91)
            MovementMedium.ELYTRA -> Vec3(vPerp.x * 0.99, vPerp.y * 0.98, vPerp.z * 0.99)
            MovementMedium.RIDDEN_LIVING -> {
                if (state.isOnGround) {
                    val perpY = if (vPerp.y < 0.0) 0.0 else vPerp.y
                    Vec3(
                        vPerp.x * GROUND_PERP_HORIZONTAL_DAMPING,
                        perpY,
                        vPerp.z * GROUND_PERP_HORIZONTAL_DAMPING
                    )
                } else {
                    computeAirPerp(vPerp, dir, state.effectiveGravity)
                }
            }
            MovementMedium.AIR, MovementMedium.BOAT, MovementMedium.MINECART -> computeAirPerp(vPerp, dir, state.effectiveGravity)
        }

    private fun computeFluidPerp(
        vPerp: Vec3,
        dir: Vec3,
        horizDrag: Double,
        applyGravity: Boolean,
        effectiveGravity: Double
    ): Vec3 {
        val damped = Vec3(vPerp.x * horizDrag, vPerp.y * 0.80, vPerp.z * horizDrag)
        if (!applyGravity) return damped
        // バニラ水中・溶岩の緩やかな沈降 (-effectiveGravity / 16.0) を鎖に直交する方向へ再現
        val fluidGravity = -(effectiveGravity / 16.0)
        val gDotDir = fluidGravity * dir.y
        val gPerp = Vec3(
            -gDotDir * dir.x,
            fluidGravity - gDotDir * dir.y,
            -gDotDir * dir.z
        )
        return damped + gPerp
    }

    private fun computeAirPerp(vPerp: Vec3, dir: Vec3, effectiveGravity: Double): Vec3 {
        // バニラ LivingEntity.travelInAir() と同じ順序（重力 -effectiveGravity 加算 → 水平 0.91 / 垂直 0.98 減衰）で接線成分を保つ
        val airGravity = -effectiveGravity
        val gDotDir = airGravity * dir.y
        val gPerp = Vec3(
            -gDotDir * dir.x,
            airGravity - gDotDir * dir.y,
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
