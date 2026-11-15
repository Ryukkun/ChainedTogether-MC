package fox.ryukkun_.chainedTogetherMC.visual

import fox.ryukkun_.chainedTogetherMC.physics.Vec3
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class ChainCurveCalculatorTest {

    @Test
    fun `curve sags downward when slack and becomes straight when taut`() {
        val start = Vec3(0.0, 70.0, 0.0)
        val endSlack = Vec3(4.0, 70.0, 0.0)
        val endTaut = Vec3(8.0, 70.0, 0.0)

        // 余裕がある時 (距離4m / 最大8m) は中間地点のY座標が 70.0 より下に垂れ下がる
        val slackSegments = ChainCurveCalculator.computeSegments(
            start = start,
            end = endSlack,
            maxDistance = 8.0,
            maxSag = 1.2,
            thickness = 0.35,
            maxSegments = 16
        )
        assertTrue(slackSegments.size >= 2)
        val midSlackOrigin = slackSegments[slackSegments.size / 2].origin
        assertTrue(midSlackOrigin.y < 70.0 - 0.5, "Slack chain should sag below straight line")

        // ピンと張っている時 (距離8m / 最大8m) は垂れ下がりが0になり一直線になる
        val tautSegments = ChainCurveCalculator.computeSegments(
            start = start,
            end = endTaut,
            maxDistance = 8.0,
            maxSag = 1.2,
            thickness = 0.35,
            maxSegments = 16
        )
        assertTrue(tautSegments.size >= 2)
        assertEquals(
            slackSegments.size,
            tautSegments.size,
            "Segment count should remain constant across distance changes to avoid entity respawn churn"
        )
        for (seg in tautSegments) {
            assertEquals(70.0, seg.origin.y, 1e-5, "Taut chain should form a straight line with zero sag")
        }
    }

    @Test
    fun `returns empty list when players are at nearly identical position`() {
        val p = Vec3(10.0, 64.0, 10.0)
        val segments = ChainCurveCalculator.computeSegments(
            start = p,
            end = p.copy(x = 10.01),
            maxDistance = 8.0,
            maxSag = 1.2,
            thickness = 0.35,
            maxSegments = 16
        )
        assertTrue(segments.isEmpty())
    }
}
