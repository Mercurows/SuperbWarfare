package com.atsuishio.superbwarfare.client.renderer.special

import org.joml.Vector3d
import kotlin.math.*

/** 客户端链形，不参与载具受力 */
internal class TowCurve(val length: Double) {
    val nodes = Array(41) { Vector3d() }
    private val now = Array(41) { Vector3d() }
    private val prev = Array(41) { Vector3d() }
    val floors = DoubleArray(41) { Double.NEGATIVE_INFINITY }
    val start = Vector3d()
    val end = Vector3d()
    private val shift = Vector3d()
    private val span = Vector3d()
    private val oldSpan = Vector3d()
    private val sag = Vector3d()
    private var amplitude = 0.0
    private var count = 0
    private var clock = 0.0
    private var dynamic = false
    var segments = 1
        private set

    fun reset() {
        dynamic = false
        count = 0
        clock = 0.0
        floors.fill(Double.NEGATIVE_INFINITY)
    }

    fun sample(seconds: Double, near: Boolean, detail: Int) {
        end.sub(start, span)
        val distance = span.length()
        val slack = length - distance
        if (slack <= 0.005 || !distance.isFinite()) {
            segments = 1
            nodes[0].set(start)
            nodes[1].set(end)
            if (dynamic) reset()
            return
        }
        val animate = near && slack > (if (dynamic) 0.02 else 0.06)
        val n = if (animate) ceil(length / 0.4).toInt().coerceIn(8, 40) else detail
        segments = n
        if (animate && (now[0].distanceSquared(start) > 16 || now[n].distanceSquared(end) > 16)) reset()
        if (!animate || !dynamic || count != n) {
            if (count != n || oldSpan.distanceSquared(span) > 0.0001 || dynamic != animate) {
                sag.set(0.0, -1.0, 0.0)
                if (hypot(span.x, span.z) < 0.05) sag.set(1.0, -0.5, 0.0).normalize()
                var low = 0.0
                var high = length
                repeat(12) {
                    val mid = (low + high) * 0.5
                    var arc = 0.0
                    for (i in 1..n) {
                        val factor = 4.0 * mid * (n + 1 - 2 * i) / (n * n)
                        arc += shift.set(span).div(n.toDouble()).fma(factor, sag).length()
                    }
                    if (arc < length) low = mid else high = mid
                }
                amplitude = (low + high) * 0.5
                oldSpan.set(span)
                count = n
            }
            for (i in 0..n) {
                val t = i.toDouble() / n
                nodes[i].set(start).fma(t, span).fma(4 * amplitude * t * (1 - t), sag)
            }
            dynamic = animate
            if (!animate) return
            floors.fill(Double.NEGATIVE_INFINITY)
            for (i in 0..n) {
                now[i].set(nodes[i])
                prev[i].set(nodes[i])
            }
        }
        now[0].set(start)
        now[n].set(end)
        clock = min(clock + seconds.coerceAtLeast(0.0), 2 * DT)
        while (clock >= DT) {
            clock -= DT
            step(n)
        }
        val blend = (slack / (length * 0.05)).coerceIn(0.0, 1.0)
        nodes[0].set(start)
        nodes[n].set(end)
        for (i in 1 until n) {
            prev[i].lerp(now[i], clock / DT, shift)
            nodes[i].set(start).lerp(end, i.toDouble() / n).lerp(shift, blend)
        }
    }

    private fun step(n: Int) {
        val rest = length / n
        for (i in 1 until n) {
            val p = now[i]
            p.sub(prev[i], shift)
            prev[i].set(p)
            p.fma(if (p.y <= floors[i] + 0.002) 0.65 else 0.985, shift)
            p.y -= 9.81 * DT * DT
            if (p.y < floors[i]) {
                // 首次触地时让余链向两侧铺开
                if (prev[i].y > floors[i] + 0.01) {
                    val side = 0.025 * sin(2 * PI * i / n)
                    val horizontal = hypot(span.x, span.z)
                    if (horizontal < 0.01) p.z += side
                    else p.add(-span.z * side / horizontal, 0.0, span.x * side / horizontal)
                }
                p.y = floors[i]
                prev[i].y = p.y
            }
        }
        repeat(4) { pass ->
            for (j in 0 until n) {
                val i = if (pass % 2 == 0) j else n - 1 - j
                val a = now[i]
                val b = now[i + 1]
                val size = b.sub(a, shift).length()
                if (size < 1e-8) continue
                val correction = (1 - rest / size) * if (i == 0 || i + 1 == n) 1.0 else 0.5
                if (i > 0) a.fma(correction, shift)
                if (i + 1 < n) b.fma(-correction, shift)
            }
            for (i in 1 until n) now[i].y = max(now[i].y, floors[i])
        }
    }

    companion object {
        private const val DT = 1.0 / 60
    }
}
