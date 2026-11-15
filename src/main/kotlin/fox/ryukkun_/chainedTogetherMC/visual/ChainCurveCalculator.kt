package fox.ryukkun_.chainedTogetherMC.visual

import fox.ryukkun_.chainedTogetherMC.physics.Vec3
import org.joml.Quaternionf
import org.joml.Vector3f
import kotlin.math.ceil
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * 1つの鎖セグメント（BlockDisplay 1個分）の空間配置情報。
 */
data class ChainSegmentTransform(
    val origin: Vec3,
    val translation: Vector3f,
    val leftRotation: Quaternionf,
    val scale: Vector3f
)

/**
 * 2点間のカテナリー近似（放物線たるみ）曲線と、各 BlockDisplay セグメントの Transformation を計算する。
 */
object ChainCurveCalculator {

    /**
     * 始点 start と終点 end を結ぶ鎖セグメント列を計算する。
     */
    fun computeSegments(
        start: Vec3,
        end: Vec3,
        maxDistance: Double,
        maxSag: Double,
        thickness: Double,
        maxSegments: Int
    ): List<ChainSegmentTransform> {
        val chord = end - start
        val distance = chord.length()
        if (!distance.isFinite() || distance < 0.05) return emptyList()

        val safeMaxDist = max(0.5, maxDistance)
        // 距離変動のたびに BlockDisplay を spawn/remove しないよう、maxDistance 基準の固定セグメント数にする
        val segmentCount = ceil(safeMaxDist * 1.6).toInt().coerceIn(4, max(4, maxSegments))

        // 余裕率から中央の最大垂れ下がり量 S を計算
        val ratio = (distance / safeMaxDist).coerceIn(0.0, 1.0)
        val slackFactor = sqrt(max(0.0, 1.0 - ratio * ratio))
        val nearDistanceAttenuation = min(1.0, distance / 2.0)
        val sag = maxSag * slackFactor * nearDistanceAttenuation

        val thicknessF = thickness.toFloat()
        val halfThickF = (thickness * 0.5).toFloat()

        return buildList(segmentCount) {
            var prevPoint = start
            for (i in 1..segmentCount) {
                val t = i.toDouble() / segmentCount.toDouble()
                val nextPoint = evaluateParabolaPoint(start, end, t, sag)
                val segVec = nextPoint - prevPoint
                val segLen = segVec.length()

                if (segLen > 1e-4) {
                    val dir = segVec * (1.0 / segLen)
                    val rotation = Quaternionf().rotationTo(
                        0f, 1f, 0f,
                        dir.x.toFloat(), dir.y.toFloat(), dir.z.toFloat()
                    )
                    // BlockDisplay の回転原点は角(0,0,0)にあるため、底面中心が origin に一致するよう回転後オフセットを補正
                    val centerOffset = Vector3f(-halfThickF, 0f, -halfThickF)
                    rotation.transform(centerOffset)

                    add(
                        ChainSegmentTransform(
                            origin = prevPoint,
                            translation = centerOffset,
                            leftRotation = rotation,
                            scale = Vector3f(thicknessF, segLen.toFloat(), thicknessF)
                        )
                    )
                }
                prevPoint = nextPoint
            }
        }
    }

    internal fun evaluateParabolaPoint(start: Vec3, end: Vec3, t: Double, sag: Double): Vec3 {
        val x = start.x + (end.x - start.x) * t
        val z = start.z + (end.z - start.z) * t
        val linearY = start.y + (end.y - start.y) * t
        val sagOffset = 4.0 * sag * t * (1.0 - t)
        return Vec3(x, linearY - sagOffset, z)
    }
}
