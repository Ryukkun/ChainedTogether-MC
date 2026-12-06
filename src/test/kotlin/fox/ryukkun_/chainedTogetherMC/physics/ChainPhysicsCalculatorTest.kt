package fox.ryukkun_.chainedTogetherMC.physics

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChainPhysicsCalculatorTest {

    private val defaultParams = PhysicsParameters(
        maxDistance = 8.0,
        pullStrength = 0.18,
        damping = 0.25,
        maxPullVelocity = 0.85,
        groundWeight = 1.0,
        climbingWeight = 1.5,
        airWeight = 0.35,
        sneakAnchorEnabled = true,
        sneakWeightMultiplier = 2.5
    )

    @Test
    fun `no intervention within maxDistance or at zero distance`() {
        val stateSame = PlayerPhysicsState(
            position = Vec3(10.0, 64.0, 10.0),
            velocity = Vec3.ZERO,
            isOnGround = true,
            isClimbing = false,
            isSneaking = false
        )
        val zeroStep = ChainPhysicsCalculator.calculateStep(stateSame, stateSame, defaultParams)
        assertFalse(zeroStep.isTaut)
        assertNull(zeroStep.pullVectorA)
        assertNull(zeroStep.pullVectorB)

        val stateWithin = stateSame.copy(position = Vec3(17.5, 64.0, 10.0))
        val withinStep = ChainPhysicsCalculator.calculateStep(stateSame, stateWithin, defaultParams)
        assertFalse(withinStep.isTaut)
        assertNull(withinStep.pullVectorA)
        assertNull(withinStep.pullVectorB)
    }

    @Test
    fun `no intervention when already approaching faster than desired pull speed`() {
        val stateA = PlayerPhysicsState(
            position = Vec3(0.0, 64.0, 0.0),
            velocity = Vec3(0.6, 0.0, 0.0), // すでに +X (B方向) へ 0.6/tick で移動中
            isOnGround = true,
            isClimbing = false,
            isSneaking = false
        )
        val stateB = PlayerPhysicsState(
            position = Vec3(9.0, 64.0, 0.0), // 超過 1.0m -> desiredPullSpeed は約 0.09/tick
            velocity = Vec3.ZERO,
            isOnGround = true,
            isClimbing = false,
            isSneaking = false
        )
        val step = ChainPhysicsCalculator.calculateStep(stateA, stateB, defaultParams)
        assertTrue(step.isTaut)
        assertNull(step.pullVectorA, "Player A already approaching fast enough should not be overridden")
        assertNotNull(step.pullVectorB)
    }

    @Test
    fun `falling velocity is preserved when pulled horizontally`() {
        val fallingA = PlayerPhysicsState(
            position = Vec3(0.0, 80.0, 0.0),
            velocity = Vec3(0.0, -1.2, 0.0), // 落下中 (-Y)
            isOnGround = false,
            isClimbing = false,
            isSneaking = false
        )
        val anchoredB = PlayerPhysicsState(
            position = Vec3(10.0, 80.0, 0.0), // 横(+X)に10m離れている
            velocity = Vec3.ZERO,
            isOnGround = true,
            isClimbing = false,
            isSneaking = false
        )

        val step = ChainPhysicsCalculator.calculateStep(fallingA, anchoredB, defaultParams)
        val targetA = ChainPhysicsCalculator.resolvePlayerVelocity(fallingA, listOfNotNull(step.pullVectorA), defaultParams)
        assertNotNull(targetA)
        assertTrue(targetA!!.x > 0.1, "Player A should be pulled horizontally toward B")
        assertTrue(targetA.y <= -1.2, "Falling velocity (-1.2) should be preserved with gravity compensation")
    }

    @Test
    fun `repeated 100 ticks of pulling never diverges or explodes`() {
        var posA = Vec3(0.0, 64.0, 0.0)
        var velA = Vec3.ZERO
        val posB = Vec3(12.0, 64.0, 0.0)
        val stateB = PlayerPhysicsState(posB, Vec3.ZERO, isOnGround = true, isClimbing = false, isSneaking = true)

        for (tick in 1..100) {
            val stateA = PlayerPhysicsState(posA, velA, isOnGround = true, isClimbing = false, isSneaking = false)
            val step = ChainPhysicsCalculator.calculateStep(stateA, stateB, defaultParams)
            val resolved = ChainPhysicsCalculator.resolvePlayerVelocity(stateA, listOfNotNull(step.pullVectorA), defaultParams)
            val nextVel = resolved ?: velA
            assertTrue(nextVel.length() <= defaultParams.maxPullVelocity + 0.1, "Velocity diverged at tick $tick: $nextVel")
            velA = nextVel
            posA += velA
        }

        // 100tick後には maxDistance 以内に落ち着いていること
        val finalDist = (posB - posA).length()
        assertTrue(finalDist <= defaultParams.maxDistance + 0.5, "Final distance should settle within maxDistance, was $finalDist")
    }

    @Test
    fun `sneaking anchored player pulls falling airborne player much more strongly`() {
        val fallingA = PlayerPhysicsState(
            position = Vec3(0.0, 54.0, 0.0),
            velocity = Vec3(0.0, -0.5, 0.0),
            isOnGround = false,
            isClimbing = false,
            isSneaking = false
        )
        val anchoredB = PlayerPhysicsState(
            position = Vec3(0.0, 64.0, 0.0),
            velocity = Vec3.ZERO,
            isOnGround = true,
            isClimbing = false,
            isSneaking = true
        )

        val step = ChainPhysicsCalculator.calculateStep(fallingA, anchoredB, defaultParams)
        assertTrue(step.isTaut)
        assertTrue(step.isAHanging)
        assertFalse(step.isBHanging)

        val targetA = ChainPhysicsCalculator.resolvePlayerVelocity(fallingA, listOfNotNull(step.pullVectorA), defaultParams)!!
        val targetB = ChainPhysicsCalculator.resolvePlayerVelocity(anchoredB, listOfNotNull(step.pullVectorB), defaultParams)!!
        assertTrue(targetA.y > 0.2, "Falling player A should receive upward pull")
        assertTrue(
            targetA.length() > targetB.length() * 5.0,
            "Airborne player should move much more than sneaking anchored player"
        )
    }

    @Test
    fun `climbing player has higher weight than airborne`() {
        val airborneA = PlayerPhysicsState(Vec3(0.0, 50.0, 0.0), Vec3.ZERO, false, false, false)
        val climbingB = PlayerPhysicsState(Vec3(0.0, 60.0, 0.0), Vec3.ZERO, false, true, false)
        assertTrue(ChainPhysicsCalculator.computeWeight(climbingB, defaultParams) >
            ChainPhysicsCalculator.computeWeight(airborneA, defaultParams))
    }

    @Test
    fun `extreme distance clamps pull speed to maxPullVelocity`() {
        val stateA = PlayerPhysicsState(Vec3(0.0, 64.0, 0.0), Vec3.ZERO, true, false, false)
        val stateB = PlayerPhysicsState(Vec3(1000.0, 64.0, 0.0), Vec3.ZERO, true, false, false)

        val step = ChainPhysicsCalculator.calculateStep(stateA, stateB, defaultParams)
        val targetA = ChainPhysicsCalculator.resolvePlayerVelocity(stateA, listOfNotNull(step.pullVectorA), defaultParams)!!
        val targetB = ChainPhysicsCalculator.resolvePlayerVelocity(stateB, listOfNotNull(step.pullVectorB), defaultParams)!!
        assertEquals(defaultParams.maxPullVelocity, targetA.length(), 1e-6)
        assertEquals(defaultParams.maxPullVelocity, targetB.length(), 1e-6)
    }

    @Test
    fun `diagonal hanging player receives horizontal restoring acceleration toward directly below anchor`() {
        // B=(0, 64, 0) に対して A=(6, 58, 0) に斜め下にぶら下がっている状態 (距離 約8.48m > maxDistance 8.0m)
        val hangingA = PlayerPhysicsState(
            position = Vec3(6.0, 58.0, 0.0),
            velocity = Vec3.ZERO,
            isOnGround = false,
            isClimbing = false,
            isSneaking = false
        )
        val anchorB = PlayerPhysicsState(
            position = Vec3(0.0, 64.0, 0.0),
            velocity = Vec3.ZERO,
            isOnGround = true,
            isClimbing = false,
            isSneaking = true
        )

        val step = ChainPhysicsCalculator.calculateStep(hangingA, anchorB, defaultParams)
        val targetA = ChainPhysicsCalculator.resolvePlayerVelocity(hangingA, listOfNotNull(step.pullVectorA), defaultParams)!!
        // 重力接線射影による支点直下(-X)方向への振り子加速が含まれること
        assertTrue(targetA.x < -0.05, "Hanging player should accelerate horizontally toward under anchor, was ${targetA.x}")
    }

    @Test
    fun `holding W key while hanging for 200 ticks does not cause velocity runaway`() {
        val anchorB = PlayerPhysicsState(Vec3(0.0, 64.0, 0.0), Vec3.ZERO, isOnGround = true, isClimbing = false, isSneaking = true)
        var posA = Vec3(0.0, 55.0, 0.0)
        var velA = Vec3.ZERO

        for (tick in 1..200) {
            // バニラの空中移動(W長押し相当: +X方向へ毎tick +0.025 の加速)を模擬
            val inputVel = velA + Vec3(0.025, -0.05, 0.0)
            val stateA = PlayerPhysicsState(posA, inputVel, isOnGround = false, isClimbing = false, isSneaking = false)
            val step = ChainPhysicsCalculator.calculateStep(stateA, anchorB, defaultParams)
            val resolved = ChainPhysicsCalculator.resolvePlayerVelocity(stateA, listOfNotNull(step.pullVectorA), defaultParams)
            velA = resolved ?: inputVel
            posA += velA

            assertTrue(
                velA.length() < 1.0,
                "Velocity should stay bounded and never run away while holding W at tick $tick: $velA"
            )
        }
    }

    @Test
    fun `multiple links combine as net force without diluting strong pull or breaking tug of war`() {
        val center = PlayerPhysicsState(Vec3(0.0, 64.0, 0.0), Vec3.ZERO, isOnGround = true, isClimbing = false, isSneaking = false)
        val left = PlayerPhysicsState(Vec3(-10.0, 64.0, 0.0), Vec3.ZERO, isOnGround = true, isClimbing = false, isSneaking = false)
        val right = PlayerPhysicsState(Vec3(10.0, 64.0, 0.0), Vec3.ZERO, isOnGround = true, isClimbing = false, isSneaking = false)

        // 1. 対称な綱引き (左右等距離): 合力が相殺されて null (静止) になること
        val stepLeft = ChainPhysicsCalculator.calculateStep(center, left, defaultParams)
        val stepRight = ChainPhysicsCalculator.calculateStep(center, right, defaultParams)
        val tugResult = ChainPhysicsCalculator.resolvePlayerVelocity(
            center,
            listOfNotNull(stepLeft.pullVectorA, stepRight.pullVectorA),
            defaultParams
        )
        assertNull(tugResult, "Symmetric tug-of-war should cancel out")

        // 2. 片方だけ強く張っている場合 (もう片方は緩い=null): 強い方の力が薄まらずそのまま適用されること
        val slackRight = PlayerPhysicsState(Vec3(4.0, 64.0, 0.0), Vec3.ZERO, isOnGround = true, isClimbing = false, isSneaking = false)
        val stepSlack = ChainPhysicsCalculator.calculateStep(center, slackRight, defaultParams)
        val singlePull = ChainPhysicsCalculator.resolvePlayerVelocity(center, listOfNotNull(stepLeft.pullVectorA), defaultParams)!!
        val combinedPull = ChainPhysicsCalculator.resolvePlayerVelocity(
            center,
            listOfNotNull(stepLeft.pullVectorA, stepSlack.pullVectorA),
            defaultParams
        )!!
        assertEquals(singlePull.x, combinedPull.x, 1e-6, "Slack link must not dilute strong link's pull")
    }

    @Test
    fun `boat and minecart preserve Y velocity completely even when pulled diagonally`() {
        val boatState = PlayerPhysicsState(
            position = Vec3(0.0, 62.0, 0.0),
            velocity = Vec3(0.0, 0.02, 0.0),
            isOnGround = false,
            isClimbing = false,
            isSneaking = false,
            medium = MovementMedium.BOAT
        )
        val highAnchor = PlayerPhysicsState(Vec3(10.0, 70.0, 0.0), Vec3.ZERO, isOnGround = true, isClimbing = false, isSneaking = false)
        val stepBoat = ChainPhysicsCalculator.calculateStep(boatState, highAnchor, defaultParams)
        val resolvedBoat = ChainPhysicsCalculator.resolvePlayerVelocity(boatState, listOfNotNull(stepBoat.pullVectorA), defaultParams)!!

        assertTrue(resolvedBoat.x > 0.05, "Boat should be pulled horizontally")
        assertEquals(0.02, resolvedBoat.y, 1e-6, "Boat Y velocity must remain completely untouched")

        val cartState = boatState.copy(velocity = Vec3(0.0, -0.04, 0.0), medium = MovementMedium.MINECART)
        val stepCart = ChainPhysicsCalculator.calculateStep(cartState, highAnchor, defaultParams)
        val resolvedCart = ChainPhysicsCalculator.resolvePlayerVelocity(cartState, listOfNotNull(stepCart.pullVectorA), defaultParams)!!
        assertEquals(-0.04, resolvedCart.y, 1e-6, "Minecart Y velocity must remain completely untouched")
    }

    @Test
    fun `water lava and flying media apply vanilla fluid or zero gravity`() {
        val anchorB = PlayerPhysicsState(Vec3(10.0, 64.0, 0.0), Vec3.ZERO, isOnGround = true, isClimbing = false, isSneaking = false)

        // 水中・溶岩（通常時）はバニラ準拠の -0.005/tick が適用されること
        for (medium in listOf(MovementMedium.WATER, MovementMedium.LAVA)) {
            val stateA = PlayerPhysicsState(
                position = Vec3(0.0, 64.0, 0.0),
                velocity = Vec3.ZERO,
                isOnGround = false,
                isClimbing = false,
                isSneaking = false,
                medium = medium,
                isSprinting = false
            )
            val step = ChainPhysicsCalculator.calculateStep(stateA, anchorB, defaultParams)
            val resolved = ChainPhysicsCalculator.resolvePlayerVelocity(stateA, listOfNotNull(step.pullVectorA), defaultParams)!!
            assertTrue(resolved.x > 0.05, "$medium should be pulled horizontally")
            assertEquals(-0.005, resolved.y, 1e-6, "$medium should apply vanilla -0.005/tick sinking")
        }

        // スプリント泳ぎ中および飛行中は重力 0.0 であること
        for (stateA in listOf(
            PlayerPhysicsState(Vec3(0.0, 64.0, 0.0), Vec3.ZERO, false, false, false, MovementMedium.WATER, isSprinting = true),
            PlayerPhysicsState(Vec3(0.0, 64.0, 0.0), Vec3.ZERO, false, false, false, MovementMedium.FLYING)
        )) {
            val step = ChainPhysicsCalculator.calculateStep(stateA, anchorB, defaultParams)
            val resolved = ChainPhysicsCalculator.resolvePlayerVelocity(stateA, listOfNotNull(step.pullVectorA), defaultParams)!!
            assertEquals(0.0, resolved.y, 1e-6, "${stateA.medium} (sprint=${stateA.isSprinting}) should have 0 gravity")
        }
    }

    @Test
    fun `vanilla air gravity and drag formula matches LivingEntity travelInAir`() {
        val fallingA = PlayerPhysicsState(
            position = Vec3(0.0, 80.0, 0.0),
            velocity = Vec3(0.0, -1.0, 0.0),
            isOnGround = false,
            isClimbing = false,
            isSneaking = false,
            medium = MovementMedium.AIR
        )
        val anchorB = PlayerPhysicsState(Vec3(10.0, 80.0, 0.0), Vec3.ZERO, isOnGround = true, isClimbing = false, isSneaking = false)
        val step = ChainPhysicsCalculator.calculateStep(fallingA, anchorB, defaultParams)
        val resolved = ChainPhysicsCalculator.resolvePlayerVelocity(fallingA, listOfNotNull(step.pullVectorA), defaultParams)!!

        // バニラ計算: (-1.0 - 0.08) * 0.98 = -1.0584
        assertEquals((-1.0 - 0.08) * 0.98, resolved.y, 1e-6)

        // Attribute.GRAVITY 変更時 (例: 低重力 0.04) も追従すること
        val lowGravA = fallingA.copy(effectiveGravity = 0.04)
        val stepLow = ChainPhysicsCalculator.calculateStep(lowGravA, anchorB, defaultParams)
        val resolvedLow = ChainPhysicsCalculator.resolvePlayerVelocity(lowGravA, listOfNotNull(stepLow.pullVectorA), defaultParams)!!
        assertEquals((-1.0 - 0.04) * 0.98, resolvedLow.y, 1e-6)
    }

    @Test
    fun `coyote time smoothly transitions weight after leaving ground`() {
        val airTick1 = PlayerPhysicsState(Vec3.ZERO, Vec3.ZERO, false, false, false, MovementMedium.AIR, ticksSinceGrounded = 1)
        val airTick3 = airTick1.copy(ticksSinceGrounded = 3)
        val airTick10 = airTick1.copy(ticksSinceGrounded = 10)

        val w1 = ChainPhysicsCalculator.computeWeight(airTick1, defaultParams)
        val w3 = ChainPhysicsCalculator.computeWeight(airTick3, defaultParams)
        val w10 = ChainPhysicsCalculator.computeWeight(airTick10, defaultParams)

        assertTrue(w1 > w3 && w3 > w10, "Weight should transition smoothly: w1=$w1, w3=$w3, w10=$w10")
        assertEquals(defaultParams.airWeight, w10, 1e-6)
    }

    @Test
    fun `soft zone brakes only outward movement between 90 and 100 percent maxDistance`() {
        val anchorB = PlayerPhysicsState(Vec3(7.6, 64.0, 0.0), Vec3.ZERO, isOnGround = true, isClimbing = false, isSneaking = false)

        // 95%地点で相手から遠ざかる(-X)方向へ歩いている場合: 緩やかに減速し、逆走はしない
        val movingAwayA = PlayerPhysicsState(Vec3(0.0, 64.0, 0.0), Vec3(-0.25, 0.0, 0.0), isOnGround = true, isClimbing = false, isSneaking = false)
        val stepAway = ChainPhysicsCalculator.calculateStep(movingAwayA, anchorB, defaultParams)
        assertFalse(stepAway.isTaut)
        assertNull(stepAway.pullVectorA)
        assertNotNull(stepAway.softBrakeA)
        val resolvedAway = ChainPhysicsCalculator.resolvePlayerVelocity(
            movingAwayA,
            emptyList(),
            defaultParams,
            listOfNotNull(stepAway.softBrakeA)
        )!!
        assertTrue(resolvedAway.x > -0.25 && resolvedAway.x < 0.0, "Soft brake should slow outward speed without reversing: ${resolvedAway.x}")

        // 静止または相手方向へ歩いている場合は介入しない
        val movingTowardA = movingAwayA.copy(velocity = Vec3(0.20, 0.0, 0.0))
        val stepToward = ChainPhysicsCalculator.calculateStep(movingTowardA, anchorB, defaultParams)
        assertNull(stepToward.softBrakeA)
        assertNull(ChainPhysicsCalculator.resolvePlayerVelocity(movingTowardA, emptyList(), defaultParams, emptyList()))
    }

    @Test
    fun `elytra preserves tangential glide momentum with 0_99 horizontal and 0_98 vertical drag`() {
        val elytraA = PlayerPhysicsState(
            position = Vec3(0.0, 100.0, 0.0),
            velocity = Vec3(0.0, -0.5, 1.0), // Z方向へ高速滑空中
            isOnGround = false,
            isClimbing = false,
            isSneaking = false,
            medium = MovementMedium.ELYTRA
        )
        val anchorB = PlayerPhysicsState(Vec3(10.0, 100.0, 0.0), Vec3.ZERO, isOnGround = true, isClimbing = false, isSneaking = false)
        val step = ChainPhysicsCalculator.calculateStep(elytraA, anchorB, defaultParams)
        val resolved = ChainPhysicsCalculator.resolvePlayerVelocity(elytraA, listOfNotNull(step.pullVectorA), defaultParams)!!

        assertEquals(0.99, resolved.z, 1e-6, "Elytra horizontal tangential glide should use 0.99 drag")
        assertEquals(-0.5 * 0.98, resolved.y, 1e-6, "Elytra vertical tangential glide should use 0.98 drag without extra -0.08 gravity")
    }
}
