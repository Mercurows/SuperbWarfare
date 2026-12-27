package com.atsuishio.superbwarfare.physics

import kotlin.math.cos
import kotlin.math.sin

/**
 * 现有炮管骨骼在父骨骼坐标系里的位移分量，单位由调用方决定。
 * 模型空间 +Z 朝炮尾，[pitchRotationRad] 是真正写到炮管骨骼上的绕 X 转角。
 */
internal data class RecoilBoneOffset(
    val x: Double,
    val y: Double,
    val z: Double,
)

/**
 * 把沿炮管自身轴向的向后行程换算到父骨骼坐标系。
 *
 * 骨骼先平移、再旋转，因此不能直接把行程加到承担俯仰的骨骼 Z 上；这里先把局部
 * `(0, 0, travelM)` 绕 X 转到耳轴/父骨骼系。俯仰为零时才退化为纯父系 Z 位移。
 */
internal fun recoilBoneOffset(pitchRotationRad: Float, travelM: Double): RecoilBoneOffset {
    if (!pitchRotationRad.isFinite() || !travelM.isFinite()) return RecoilBoneOffset(0.0, 0.0, 0.0)
    val angle = pitchRotationRad.toDouble()
    return RecoilBoneOffset(
        x = 0.0,
        y = -sin(angle) * travelM,
        z = cos(angle) * travelM,
    )
}

/**
 * 滑台复进弹簧阻尼力，沿耳轴当前 +Z 指向炮口。正后坐行程与正后坐速度负责压紧弹簧，
 * 因而正值把炮管推回零位。输入非有限时返回 NaN，由调用方拒绝本步施力。
 */
internal fun recoilSpringForceN(
    stiffnessNPerM: Float,
    dampingNsPerM: Float,
    travelM: Double,
    velocityMps: Double,
): Double {
    if (!stiffnessNPerM.isFinite() || !dampingNsPerM.isFinite() ||
        !travelM.isFinite() || !velocityMps.isFinite()
    ) return Double.NaN
    return stiffnessNPerM * travelM + dampingNsPerM * velocityMps
}
