package fox.ryukkun_.chainedTogetherMC.manager

import fox.ryukkun_.chainedTogetherMC.physics.Vec3
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.UUID

class ReelTargetSelectorTest {

    @Test
    fun `selects candidate best aligned with look direction`() {
        val pullerEye = Vec3(0.0, 71.6, 0.0)
        val pullerFootY = 70.0
        // +X 方向やや下向きを見ている
        val lookDir = Vec3(1.0, -0.8, 0.0)

        val frontTarget = ReelCandidate(
            uuid = UUID.randomUUID(),
            footY = 64.0,
            bodyCenter = Vec3(5.0, 64.9, 0.0),
            isAnchoredSurface = false
        )
        val sideTarget = ReelCandidate(
            uuid = UUID.randomUUID(),
            footY = 64.0,
            bodyCenter = Vec3(0.0, 64.9, 5.0),
            isAnchoredSurface = false
        )

        val selected = ReelTargetSelector.selectBestTarget(
            pullerEyePos = pullerEye,
            pullerFootY = pullerFootY,
            pullerLookDir = lookDir,
            candidates = listOf(sideTarget, frontTarget),
            minLookDot = 0.25
        )
        assertNotNull(selected)
        assertEquals(frontTarget.uuid, selected!!.uuid)
    }

    @Test
    fun `ignores candidates outside look cone`() {
        val pullerEye = Vec3(0.0, 71.6, 0.0)
        val lookDir = Vec3(1.0, 0.0, 0.0) // +X 向き
        val behindTarget = ReelCandidate(
            uuid = UUID.randomUUID(),
            footY = 64.0,
            bodyCenter = Vec3(-5.0, 64.9, 0.0), // 背後 (-X)
            isAnchoredSurface = false
        )

        val selected = ReelTargetSelector.selectBestTarget(
            pullerEyePos = pullerEye,
            pullerFootY = 70.0,
            pullerLookDir = lookDir,
            candidates = listOf(behindTarget),
            minLookDot = 0.25
        )
        assertNull(selected)
    }

    @Test
    fun `ignores grounded teammate on flat ground but includes lower ledge teammate`() {
        val pullerEye = Vec3(0.0, 71.6, 0.0)
        val lookDir = Vec3(1.0, -0.3, 0.0)

        val sameGroundTeammate = ReelCandidate(
            uuid = UUID.randomUUID(),
            footY = 70.0,
            bodyCenter = Vec3(4.0, 70.9, 0.0),
            isAnchoredSurface = true
        )
        assertNull(
            ReelTargetSelector.selectBestTarget(
                pullerEyePos = pullerEye,
                pullerFootY = 70.0,
                pullerLookDir = lookDir,
                candidates = listOf(sameGroundTeammate),
                minLookDot = 0.25
            )
        )

        val lowerLedgeTeammate = sameGroundTeammate.copy(
            footY = 68.0,
            bodyCenter = Vec3(4.0, 68.9, 0.0)
        )
        val selected = ReelTargetSelector.selectBestTarget(
            pullerEyePos = pullerEye,
            pullerFootY = 70.0,
            pullerLookDir = lookDir,
            candidates = listOf(lowerLedgeTeammate),
            minLookDot = 0.25
        )
        assertNotNull(selected)
        assertEquals(lowerLedgeTeammate.uuid, selected!!.uuid)
    }

    @Test
    fun `computeReelPullVector aims slightly above puller feet and stops when close`() {
        val pullerFoot = Vec3(0.0, 70.0, 0.0)
        val targetBody = Vec3(4.0, 65.0, 0.0)
        val pull = ReelTargetSelector.computeReelPullVector(pullerFoot, targetBody, 0.45)

        assertNotNull(pull)
        assertEquals(0.45, pull!!.length(), 1e-6)
        assertTrue(pull.x < 0.0 && pull.y > 0.0, "Pull vector should lift target up and toward puller")

        // 近すぎる (1.5m未満) 場合は null で完了
        val closePull = ReelTargetSelector.computeReelPullVector(pullerFoot, Vec3(0.5, 71.0, 0.0), 0.45)
        assertNull(closePull)
    }
}