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
        assertNull(zeroStep.targetVelocityA)
        assertNull(zeroStep.targetVelocityB)

        val stateWithin = stateSame.copy(position = Vec3(17.5, 64.0, 10.0))
        val withinStep = ChainPhysicsCalculator.calculateStep(stateSame, stateWithin, defaultParams)
        assertFalse(withinStep.isTaut)
        assertNull(withinStep.targetVelocityA)
        assertNull(withinStep.targetVelocityB)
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
        assertNull(step.targetVelocityA, "Player A already approaching fast enough should not be overridden")
        assertNotNull(step.targetVelocityB)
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
        val targetA = step.targetVelocityA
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
            val nextVel = step.targetVelocityA ?: velA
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

        val targetA = step.targetVelocityA!!
        val targetB = step.targetVelocityB!!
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
        assertEquals(defaultParams.maxPullVelocity, step.targetVelocityA!!.length(), 1e-6)
        assertEquals(defaultParams.maxPullVelocity, step.targetVelocityB!!.length(), 1e-6)
    }

    @Test
    fun `diagonal hanging player receives horizontal restoring acceleration toward directly below anchor`() {
        // 支点 B=(0, 64, 0) に対して A=(6, 58, 0) に斜め下にぶら下がっている状態 (距離 約8.48m > maxDistance 8.0m)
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
        val targetA = step.targetVelocityA!!
        // 鎖方向の引き戻しだけでなく、重力接線射影による支点直下(-X)方向への振り子加速が含まれること
        assertTrue(targetA.x < -0.05, "Hanging player should accelerate horizontally toward under anchor, was ${targetA.x}")
    }

    @Test
    fun `pendulum swing preserves tangential inertia and swings across bottom without exploding`() {
        val anchorPos = Vec3(0.0, 64.0, 0.0)
        val anchorB = PlayerPhysicsState(anchorPos, Vec3.ZERO, isOnGround = true, isClimbing = false, isSneaking = true)

        // 支点の真下 (0, 55.8, 0) を右向き(+X)の接線速度 0.5/tick で通過する瞬間から60tickシミュレート
        var posA = Vec3(0.0, 55.8, 0.0)
        var velA = Vec3(0.5, 0.0, 0.0)
        var maxPosX = 0.0

        for (tick in 1..60) {
            val stateA = PlayerPhysicsState(posA, velA, isOnGround = false, isClimbing = false, isSneaking = false)
            val step = ChainPhysicsCalculator.calculateStep(stateA, anchorB, defaultParams)
            val nextVel = step.targetVelocityA ?: Vec3(velA.x, velA.y - 0.075, velA.z)
            assertTrue(nextVel.length() < 2.0, "Pendulum speed should stay bounded at tick $tick: $nextVel")
            velA = nextVel
            posA += velA
            if (posA.x > maxPosX) maxPosX = posA.x
        }

        // 減衰に殺されず +X 側へしっかり振り子スイングすること (2.0ブロック以上振れる)
        assertTrue(maxPosX > 2.0, "Pendulum should swing significantly to +X side, reached maxPosX=$maxPosX")
    }
}
