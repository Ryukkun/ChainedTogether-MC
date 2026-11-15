package fox.ryukkun_.chainedTogetherMC.physics

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChainPhysicsCalculatorTest {

    private val defaultParams = PhysicsParameters(
        maxDistance = 8.0,
        pullStrength = 0.2,
        damping = 0.25,
        maxPullVelocity = 1.6,
        groundWeight = 1.0,
        climbingWeight = 1.5,
        airWeight = 0.35,
        sneakAnchorEnabled = true,
        sneakWeightMultiplier = 2.5
    )

    @Test
    fun `no force applied within maxDistance or at zero distance`() {
        val stateSame = PlayerPhysicsState(
            position = Vec3(10.0, 64.0, 10.0),
            velocity = Vec3.ZERO,
            isOnGround = true,
            isClimbing = false,
            isSneaking = false
        )
        val zeroStep = ChainPhysicsCalculator.calculateStep(stateSame, stateSame, defaultParams)
        assertFalse(zeroStep.isTaut)
        assertEquals(Vec3.ZERO, zeroStep.deltaVelocityA)
        assertEquals(Vec3.ZERO, zeroStep.deltaVelocityB)

        val stateWithin = stateSame.copy(position = Vec3(17.5, 64.0, 10.0))
        val withinStep = ChainPhysicsCalculator.calculateStep(stateSame, stateWithin, defaultParams)
        assertFalse(withinStep.isTaut)
        assertEquals(Vec3.ZERO, withinStep.deltaVelocityA)
    }

    @Test
    fun `sneaking anchored player pulls falling airborne player much more strongly`() {
        // A: 崖の下で空中に落下中 (y = 54, 空中)
        val fallingA = PlayerPhysicsState(
            position = Vec3(0.0, 54.0, 0.0),
            velocity = Vec3(0.0, -0.5, 0.0),
            isOnGround = false,
            isClimbing = false,
            isSneaking = false
        )
        // B: 崖の上でスニーク踏ん張り中 (y = 64, 地上+スニーク -> 距離10m > 8m)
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

        // A は上向き(+Y)に強く引き上げられ、B が下向き(-Y)に引っ張られる量はごくわずかになる
        assertTrue(step.deltaVelocityA.y > 0.5, "Falling player A should receive strong upward pull")
        assertTrue(
            step.deltaVelocityA.length() > step.deltaVelocityB.length() * 5.0,
            "Airborne player should move much more than sneaking anchored player"
        )
    }

    @Test
    fun `climbing player is treated as anchored surface with higher weight than airborne`() {
        val airborneA = PlayerPhysicsState(
            position = Vec3(0.0, 50.0, 0.0),
            velocity = Vec3.ZERO,
            isOnGround = false,
            isClimbing = false,
            isSneaking = false
        )
        val climbingB = PlayerPhysicsState(
            position = Vec3(0.0, 60.0, 0.0),
            velocity = Vec3.ZERO,
            isOnGround = false,
            isClimbing = true,
            isSneaking = false
        )

        val weightAir = ChainPhysicsCalculator.computeWeight(airborneA, defaultParams)
        val weightClimb = ChainPhysicsCalculator.computeWeight(climbingB, defaultParams)
        assertTrue(weightClimb > weightAir)

        val step = ChainPhysicsCalculator.calculateStep(airborneA, climbingB, defaultParams)
        assertTrue(step.isAHanging)
        assertTrue(step.deltaVelocityA.length() > step.deltaVelocityB.length())
    }

    @Test
    fun `extreme distance clamps velocity to maxPullVelocity`() {
        val stateA = PlayerPhysicsState(Vec3(0.0, 64.0, 0.0), Vec3.ZERO, true, false, false)
        val stateB = PlayerPhysicsState(Vec3(1000.0, 64.0, 0.0), Vec3(50.0, 0.0, 0.0), true, false, false)

        val step = ChainPhysicsCalculator.calculateStep(stateA, stateB, defaultParams)
        assertTrue(step.deltaVelocityA.length() <= defaultParams.maxPullVelocity + 1e-6)
        assertTrue(step.deltaVelocityB.length() <= defaultParams.maxPullVelocity + 1e-6)
    }
}
