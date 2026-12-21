package com.atsuishio.superbwarfare.physics.tracked

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import net.minecraft.world.phys.Vec3
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.round
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.acos
import kotlin.math.ceil
import kotlin.math.floor

/**
 * SBW-local terrain geometry revision identity. The old Spark 1.x token was a
 * runtime cache handle; M0 keeps only the immutable hash needed by pure mesh
 * planning DTOs.
 *
 * MIGRATION-TODO(TERRAIN-01): bind this to the new world-snapshot revision when
 * native tracked terrain reads are implemented.
 */
data class TrackedTerrainRevisionToken(val hash: Long)

/**
 * Vehicle terrain policy.
 *
 * The terrain itself is always a discrete Bullet triangle mesh for a tracked
 * vehicle. [BulletRamps] only controls whether a known vertical rise may be
 * replaced by a generated slope. Disabling it never falls back to raw block
 * AABB collision: every rise that is not a ramp stays a vertical mesh wall.
 */
@Serializable
data class TrackedTerrainDefinition(
    @SerialName("BulletRamps")
    var bulletRamps: BulletRampDefinition = BulletRampDefinition(),

    /**
     * Maximum horizontal reach before outward grid snapping. The compiled
     * envelope must fit; an oversized mechanism waits instead of being clipped.
     */
    @SerialName("WindowRadius")
    var windowRadiusBlocks: Int = 6,

    /** Number of blocks sampled above the chassis to cover upper floors and bridges. */
    @SerialName("VerticalAbove")
    var verticalAboveBlocks: Int = 8,

    /** Blocks sampled below the chassis: tall enough for drops, valleys and multi-level terrain. */
    @SerialName("VerticalBelow")
    var verticalBelowBlocks: Int = 10,
)

@Serializable
data class BulletRampDefinition(
    @SerialName("Enabled")
    var enabled: Boolean = false,

    /**
     * Maximum vertical rise of one generated ramp transition, metres.
     * Null means "not authored"; validator handles it only when enabled.
     */
    @SerialName("MaxClimb")
    var maxClimbM: Double? = null,

    /**
     * Horizontal length of the bottom edge of one generated ramp, metres.
     * Null means "not authored"; validator handles it only when enabled.
     * When [runPerRise] is also set, this acts as the maximum cap on a single ramp run.
     */
    @SerialName("Step")
    var stepM: Double? = null,

    /**
     * Optional horizontal-run to vertical-rise ratio (`cot(slopeAngle)`) for
     * generated ramps. When set, each ramp targets `clamp(rise * runPerRise, minRun, stepM)`
     * so half-slabs and 1-block steps produce compact non-integer slopes instead of
     * stretching to the full [stepM] cap.
     */
    @SerialName("RunPerRise")
    var runPerRise: Double? = null,

    /**
     * 是否启用三档速度梯度静态建坡（履带与轮式统一）：
     * - 静止与低速（<= 15 km/h）：1 格高及以下最大底边 1 格；
     * - 中速（15..40 km/h）：1 格高及以下最大底边 2 格；
     * - 高速（> 40 km/h）：1 格高及以下最大底边 3 格；
     * - 高于 1 格向上递减到 2 格高为 1 格底坡。
     */
    @SerialName("SpeedGraded")
    var speedGraded: Boolean = true,
)

/** Per-vehicle Physics.BulletRamps dimensions in blocks. Omitted fields inherit the running gear policy. */
@Serializable
data class VehicleRampSettings(
    @SerialName("MaxClimb") val maxClimb: Double? = null,
    @SerialName("MinRun") val minRun: Double? = null,
    @SerialName("MaxRun") val maxRun: Double? = null,
    @SerialName("RunPerRise") val runPerRise: Double? = null,
    /** 是否启用三档速度梯度建坡；省略时继承底盘策略（默认开启，除非显式只指定固定 RunPerRise）。 */
    @SerialName("SpeedGraded") val speedGraded: Boolean? = null,
    /** 低速/静止档（<= 15 km/h）1 格高最大底边（格），默认 1.0。 */
    @SerialName("LowSpeedMaxRun") val lowSpeedMaxRun: Double? = null,
    /** 中速档（15..40 km/h）1 格高最大底边（格），默认 2.0。 */
    @SerialName("MidSpeedMaxRun") val midSpeedMaxRun: Double? = null,
    /** 高速档（> 40 km/h）1 格高最大底边（格），默认 3.0。 */
    @SerialName("HighSpeedMaxRun") val highSpeedMaxRun: Double? = null,
    /** 2 格高度目标底边（格），高于 1 格时线性递减至此值，默认 1.0。 */
    @SerialName("HighClimbTopRun") val highClimbTopRun: Double? = null,
) {
    init {
        require(
            listOfNotNull(
                maxClimb, minRun, maxRun,
                lowSpeedMaxRun, midSpeedMaxRun, highSpeedMaxRun, highClimbTopRun,
            ).all { it.isFinite() && it > 0.0 },
        ) {
            "Physics.BulletRamps dimensions must be positive, finite lengths in blocks"
        }
        require(runPerRise == null || (runPerRise.isFinite() && runPerRise >= 0.05)) {
            "Physics.BulletRamps.RunPerRise must be finite and >= 0.05"
        }
        require(minRun == null || maxRun == null || minRun <= maxRun) {
            "Physics.BulletRamps.MinRun must not exceed MaxRun"
        }
    }
}

/** Immutable, compiled form of [TrackedTerrainDefinition]. */
data class CompiledTerrain(
    val rampsEnabled: Boolean,
    val maxClimbM: Double,
    val stepM: Double,
    val windowRadiusBlocks: Int,
    val verticalAboveBlocks: Int,
    val verticalBelowBlocks: Int,
    val runPerRise: Double? = null,
    val minRunM: Double = 0.0,
    val maxGrade: Double = Double.POSITIVE_INFINITY,
    val shortenHighRamps: Boolean = false,
    val speedGraded: Boolean = false,
    val lowSpeedMaxRunM: Double = DEFAULT_LOW_SPEED_MAX_RUN_M,
    val midSpeedMaxRunM: Double = DEFAULT_MID_SPEED_MAX_RUN_M,
    val highSpeedMaxRunM: Double = DEFAULT_HIGH_SPEED_MAX_RUN_M,
    val highClimbTopRunM: Double = DEFAULT_HIGH_CLIMB_TOP_RUN_M,
) {
    /** True when the planner should emit proportional world-space sheet ramps (speed-graded or fixed RunPerRise). */
    internal val usesProportionalRun: Boolean get() = speedGraded || runPerRise != null

    fun forVehicle(settings: VehicleRampSettings?, tracked: Boolean): CompiledTerrain {
        if (settings == null && !tracked) return this
        val minRun = settings?.minRun ?: minRunM
        val maxRun = settings?.maxRun ?: stepM
        require(minRun <= maxRun) { "Physics.BulletRamps.MinRun exceeds the effective MaxRun ($maxRun blocks)" }
        val resolvedSpeedGraded = when {
            settings?.speedGraded != null -> settings.speedGraded
            settings?.runPerRise != null -> false
            else -> speedGraded
        }
        return copy(
            maxClimbM = settings?.maxClimb ?: maxClimbM,
            minRunM = minRun,
            stepM = maxRun,
            runPerRise = settings?.runPerRise ?: runPerRise,
            maxGrade = if (tracked || !maxGrade.isFinite()) 2.0 else maxGrade,
            shortenHighRamps = tracked,
            speedGraded = resolvedSpeedGraded,
            lowSpeedMaxRunM = settings?.lowSpeedMaxRun ?: lowSpeedMaxRunM,
            midSpeedMaxRunM = settings?.midSpeedMaxRun ?: midSpeedMaxRunM,
            highSpeedMaxRunM = settings?.highSpeedMaxRun ?: highSpeedMaxRunM,
            highClimbTopRunM = settings?.highClimbTopRun ?: highClimbTopRunM,
        )
    }

    fun acceptsRun(rise: Double, run: Double): Boolean =
        run > 1.0e-4 && run + 1e-8 >= maxOf(minRunM, rise / maxGrade) && run <= stepM + 1e-8

    /**
     * 考虑 Minecraft 薄表层与微矮方块（村庄土径 0.9375、泥巴/灵魂沙 0.875、单层积雪 +0.125）的
     * 单格有效爬升上限：仅在相邻两面之一存在 0.01..0.25 m 非整格偏移时提供 +0.20 m 容差，
     * 依然严格阻挡 1.5 格半砖台阶与 2 格垂直墙。
     */
    internal fun climbCeilingFrom(lowY: Double, targetY: Double = Double.NaN): Double {
        if (maxClimbM < 0.99) return maxClimbM
        val lowFrac = lowY - floor(lowY)
        val highFrac = if (targetY.isFinite()) targetY - floor(targetY) else 0.0
        val subBlockSurface = (lowFrac > 0.74 && lowFrac < 0.999) || (highFrac > 0.001 && highFrac < 0.26)
        return if (subBlockSurface) maxClimbM + SUB_BLOCK_CLIMB_TOLERANCE_M else maxClimbM
    }

    internal fun allowsStepRise(lowY: Double, highY: Double): Boolean {
        val rise = highY - lowY
        return rise > 1.0e-4 && rise <= climbCeilingFrom(lowY, highY) + 1.0e-4
    }

    /**
     * Desired horizontal run for a rise of [riseM] metres. The motion band can
     * use the spare run up to MaxRun over the lower half of a tracked climb or
     * up to the wheeled climb limit. Slabs scale with the same run-to-rise ratio.
     *
     * Tracked vehicles shorten the target run over the upper half of their climb
     * range. The planner can still shorten it to fit supported, unobstructed ground.
     */
    fun targetRunFor(riseM: Double, speedBand: Int = 0): Double {
        if (riseM <= 1.0e-4 || stepM <= 1.0e-4) return 0.0
        if (speedGraded) {
            val band = speedBand.coerceIn(0, RampGate.RAMP_SPEED_BANDS)
            val bandBaseRun1 = when (band) {
                0 -> lowSpeedMaxRunM
                1 -> midSpeedMaxRunM
                else -> highSpeedMaxRunM
            }.coerceAtMost(stepM)
            val topRun2 = maxOf(
                minRunM,
                highClimbTopRunM,
                if (maxGrade.isFinite()) 2.0 / maxGrade else 0.0,
            ).coerceAtMost(stepM)
            val raw = if (riseM <= 1.0 + 1.0e-6) {
                // 1 格高度及以下：按当前速度档（1 / 2 / 3 格）等坡度比例缩放，保证半砖与整格连贯平滑。
                riseM * bandBaseRun1
            } else {
                // 高于 1 格向上线性递减至 2 格高度时的 1 格底坡，履带与轮式遵循同一规律。
                val highSpan = maxOf(maxClimbM - 1.0, 1.0)
                val fraction = ((riseM - 1.0) / highSpan).coerceIn(0.0, 1.0)
                bandBaseRun1 + (topRun2 - bandBaseRun1) * fraction
            }
            val quantized = round(raw * 1_000.0) / 1_000.0
            val effectiveMin = if (riseM <= 1.0 + 1.0e-6) {
                maxOf(MIN_PROPORTIONAL_RUN_M, minOf(minRunM, riseM * bandBaseRun1), riseM / maxGrade)
            } else {
                maxOf(MIN_PROPORTIONAL_RUN_M, minRunM, riseM / maxGrade)
            }
            return quantized.coerceIn(minOf(stepM, effectiveMin), stepM)
        }
        if (!shortenHighRamps && runPerRise == null) return stepM
        val turnRise = maxClimbM * 0.5
        val referenceRise = if (shortenHighRamps) turnRise else maxClimbM
        val ratio = runPerRise?.let { base ->
            val faster = if (referenceRise > 0.0) maxOf(base, stepM / referenceRise) else base
            base + (faster - base) * speedBand / RampGate.RAMP_SPEED_BANDS
        }
        val normalRun = ratio?.let { riseM * it } ?: stepM
        val raw = if (shortenHighRamps && turnRise > 0.0) {
            // The climb limit fixes the run independently of vehicle speed.
            val topRun = maxOf(minRunM, maxClimbM / maxGrade).coerceAtMost(stepM)
            if (riseM > turnRise) {
                val turnRun = ratio?.let { turnRise * it } ?: stepM
                val startRun = maxOf(topRun, turnRun).coerceAtMost(stepM)
                val fraction = ((riseM - turnRise) / turnRise).coerceAtMost(1.0)
                startRun + (topRun - startRun) * fraction
            } else {
                // Keep the target continuous at the midpoint for short custom ratios.
                maxOf(normalRun, topRun * riseM / turnRise)
            }
        } else {
            normalRun
        }
        val quantized = round(raw * 1_000.0) / 1_000.0
        return quantized.coerceIn(minOf(stepM, maxOf(MIN_PROPORTIONAL_RUN_M, minRunM, riseM / maxGrade)), stepM)
    }

    companion object {
        private const val MIN_PROPORTIONAL_RUN_M = 0.05
        private const val SUB_BLOCK_CLIMB_TOLERANCE_M = 0.20
        const val DEFAULT_LOW_SPEED_MAX_RUN_M = 1.0
        const val DEFAULT_MID_SPEED_MAX_RUN_M = 2.0
        const val DEFAULT_HIGH_SPEED_MAX_RUN_M = 3.0
        const val DEFAULT_HIGH_CLIMB_TOP_RUN_M = 1.0

        fun compile(definition: TrackedTerrainDefinition): CompiledTerrain {
            val ramps = definition.bulletRamps
            return CompiledTerrain(
                rampsEnabled = ramps.enabled,
                maxClimbM = ramps.maxClimbM ?: 1.0,
                stepM = ramps.stepM ?: 3.0,
                windowRadiusBlocks = definition.windowRadiusBlocks.coerceIn(3, 16),
                verticalAboveBlocks = definition.verticalAboveBlocks.coerceIn(2, 16),
                verticalBelowBlocks = definition.verticalBelowBlocks.coerceIn(2, 24),
                runPerRise = ramps.runPerRise,
                speedGraded = ramps.speedGraded,
            )
        }
    }
}

/** One detached Minecraft collision box in world coordinates. */
data class TerrainBox(
    val minX: Double,
    val minY: Double,
    val minZ: Double,
    val maxX: Double,
    val maxY: Double,
    val maxZ: Double,
) {
    fun intersects(other: TerrainBox): Boolean =
        minX < other.maxX && maxX > other.minX &&
            minY < other.maxY && maxY > other.minY &&
            minZ < other.maxZ && maxZ > other.minZ
}

/**
 * Conservative half-extents of the running gear in chassis-local coordinates.
 *
 * The sampling window must contain every wheel station and every belt run, or a
 * rebuild can install a mesh with the vehicle standing on nothing. The envelope
 * is derived from compiled geometry only, is never authored, and is deliberately
 * an over-estimate: a slightly larger window costs a few cached section reads, an
 * under-estimate costs the vehicle its support.
 */
data class TerrainEnvelope(
    val minX: Double,
    val maxX: Double,
    val minY: Double,
    val maxY: Double,
    val minZ: Double,
    val maxZ: Double,
) {
    val halfX: Double get() = max(-minX, maxX)
    val halfY: Double get() = max(-minY, maxY)
    val halfZ: Double get() = max(-minZ, maxZ)

    companion object {
        fun of(spec: TrackedVehicleSpec): TerrainEnvelope {
            var minX = 0.0
            var maxX = 0.0
            var minY = 0.0
            var maxY = 0.0
            var minZ = 0.0
            var maxZ = 0.0

            fun include(center: Vec3, half: Vec3) {
                minX = minOf(minX, center.x - half.x)
                maxX = maxOf(maxX, center.x + half.x)
                minY = minOf(minY, center.y - half.y)
                maxY = maxOf(maxY, center.y + half.y)
                minZ = minOf(minZ, center.z - half.z)
                maxZ = maxOf(maxZ, center.z + half.z)
            }

            fun includeWheel(wheel: CompiledWheel) {
                // Cylinder axis is authored in chassis coordinates. Its support
                // radius on each world axis is radial radius times the length
                // of that axis projected onto the cylinder plane, plus the
                // axial half-width projection.
                val axis = wheel.axleDirection
                fun extent(component: Double): Double =
                    wheel.radius * sqrt((1.0 - component * component).coerceAtLeast(0.0)) +
                        wheel.halfWidth * abs(component)
                include(
                    wheel.assemblyCenter,
                    Vec3(extent(axis.x), extent(axis.y), extent(axis.z)),
                )
            }

            fun includeRun(run: CompiledRun) {
                val rotation = run.rotation.toQuaternion()
                val xAxis = rotation.transform(org.joml.Vector3f(1f, 0f, 0f))
                val yAxis = rotation.transform(org.joml.Vector3f(0f, 1f, 0f))
                val zAxis = rotation.transform(org.joml.Vector3f(0f, 0f, 1f))
                val half = run.halfExtents
                include(
                    run.center,
                    Vec3(
                        abs(xAxis.x) * half.x + abs(yAxis.x) * half.y + abs(zAxis.x) * half.z,
                        abs(xAxis.y) * half.x + abs(yAxis.y) * half.y + abs(zAxis.y) * half.z,
                        abs(xAxis.z) * half.x + abs(yAxis.z) * half.y + abs(zAxis.z) * half.z,
                    ),
                )
            }

            for (side in TrackedSide.entries) {
                val compiled = spec.side(side)
                for (wheel in compiled.wheels) {
                    includeWheel(wheel)
                }
                for (run in if (compiled.segmentedEnvelopeRuns) emptyList() else compiled.runs) {
                    includeRun(run)
                }
                // The assembled belt may differ from the wheel-pair runs (anchor
                // chain, thickened units); the window must cover what is built.
                for (run in compiled.physicalRuns) for (link in run.links) {
                    val rotation = link.rotation.toQuaternion()
                    val xAxis = rotation.transform(org.joml.Vector3f(1f, 0f, 0f))
                    val yAxis = rotation.transform(org.joml.Vector3f(0f, 1f, 0f))
                    val zAxis = rotation.transform(org.joml.Vector3f(0f, 0f, 1f))
                    val half = if (link.stretchDirection != 0) link.halfExtents.add(0.0, 0.0,
                        (link.maxLengthM - link.halfExtents.z * 2) / 2) else link.halfExtents
                    val offset = rotation.transform(org.joml.Vector3f(0f, 0f,
                        (link.stretchDirection * half.z).toFloat()))
                    include(
                        link.center.add(offset.x.toDouble(), offset.y.toDouble(), offset.z.toDouble()),
                        Vec3(
                            abs(xAxis.x) * half.x + abs(yAxis.x) * half.y + abs(zAxis.x) * half.z,
                            abs(xAxis.y) * half.x + abs(yAxis.y) * half.y + abs(zAxis.y) * half.z,
                            abs(xAxis.z) * half.x + abs(yAxis.z) * half.y + abs(zAxis.z) * half.z,
                        ),
                    )
                }
                compiled.envelope?.let { belt ->
                    val half = belt.thicknessM / 2
                    for (link in belt.closedChain?.links.orEmpty()) {
                        val dy = link.end.y - link.start.y
                        val dz = link.end.z - link.start.z
                        // Include the box and both end bosses. The old run
                        // bounds omit the sagitta correction around end wheels.
                        include(link.center, Vec3(belt.widthM / 2,
                            abs(dy) / 2 + half, abs(dz) / 2 + half))
                    }
                }
            }
            return TerrainEnvelope(minX, maxX, minY, maxY, minZ, maxZ)
        }
    }
}

/** One generated slope transition, retained for diagnostics and tests. */
data class TerrainRampPlan(
    val direction: RampDirection,
    val lowX: Double,
    val lowY: Double,
    val lowZ: Double,
    val highX: Double,
    val highY: Double,
    val highZ: Double,
    val lateralMin: Double,
    val lateralMax: Double,
    val riseM: Double,
    val runM: Double,
)

enum class RampDirection { EAST, WEST, SOUTH, NORTH }

/**
 * Horizontal oriented box occupied by a vehicle chassis / running gear.
 *
 * New ramps are forbidden inside this footprint so sudden steering near side walls
 * never spawns triangles inside existing wheels or the hull belly.
 */
data class FootprintExclusion(
    val centerX: Double,
    val centerZ: Double,
    val forwardX: Double,
    val forwardZ: Double,
    val halfWidthM: Double,
    val halfLengthM: Double,
    val centerY: Double = 0.0,
    val up: Vec3 = Vec3.ZERO,
    val bottomLocalY: Double = Double.NEGATIVE_INFINITY,
    val topLocalY: Double = Double.POSITIVE_INFINITY,
) {
    /**
     * Checks whether the portion of a linear ramp overlapping this vehicle's footprint
     * lies entirely below the chassis support plane (`bottomLocalY - 0.02`) or entirely
     * above the chassis roof (`topLocalY + 0.02`, e.g. an elevated overpass deck).
     *
     * Clipped to the exact 2D convex intersection of the ramp rectangle and the oriented
     * vehicle footprint so an adjacent wall's distant `highY` outside the vehicle never
     * deadlocks ramp generation when the nose or tail sits close to a pit wall.
     */
    fun clearsRamp(direction: RampDirection, minX: Double, maxX: Double, minZ: Double, maxZ: Double,
                   lowY: Double, highY: Double): Boolean {
        if (!overlapsRect(minX, maxX, minZ, maxZ)) return true
        if (up.y <= 0.0 || !lowY.isFinite() || !highY.isFinite()) return false
        val poly = clipRectToFootprint(minX, maxX, minZ, maxZ)
        val count = poly.size / 2
        if (count < 3) return true
        val spanX = (maxX - minX).coerceAtLeast(1.0e-9)
        val spanZ = (maxZ - minZ).coerceAtLeast(1.0e-9)
        val rise = highY - lowY
        var allBelow = true
        var allAbove = topLocalY.isFinite()
        for (i in 0 until count) {
            val vx = poly[i * 2]
            val vz = poly[i * 2 + 1]
            val t = when (direction) {
                RampDirection.EAST -> ((vx - minX) / spanX).coerceIn(0.0, 1.0)
                RampDirection.WEST -> ((maxX - vx) / spanX).coerceIn(0.0, 1.0)
                RampDirection.SOUTH -> ((vz - minZ) / spanZ).coerceIn(0.0, 1.0)
                RampDirection.NORTH -> ((maxZ - vz) / spanZ).coerceIn(0.0, 1.0)
            }
            val y = lowY + rise * t
            val localY = up.x * (vx - centerX) + up.y * (y - centerY) + up.z * (vz - centerZ)
            if (localY + 0.02 >= bottomLocalY) allBelow = false
            if (localY - 0.02 <= topLocalY) allAbove = false
            if (!allBelow && !allAbove) return false
        }
        return allBelow || allAbove
    }

    fun clears(ramp: TerrainRampPlan, low: Double = ramp.lateralMin, high: Double = ramp.lateralMax): Boolean {
        val alongX = ramp.direction == RampDirection.EAST || ramp.direction == RampDirection.WEST
        return clearsRamp(ramp.direction,
            if (alongX) minOf(ramp.lowX, ramp.highX) else low,
            if (alongX) maxOf(ramp.lowX, ramp.highX) else high,
            if (alongX) low else minOf(ramp.lowZ, ramp.highZ),
            if (alongX) high else maxOf(ramp.lowZ, ramp.highZ),
            ramp.lowY, ramp.highY)
    }

    fun clearsPanel(panel: TerrainRampPanel): Boolean {
        if (!overlapsRect(panel.x0, panel.x1, panel.z0, panel.z1)) return true
        if (up.y <= 0.0) return false
        val poly = clipRectToFootprint(panel.x0, panel.x1, panel.z0, panel.z1)
        val width = panel.x1 - panel.x0
        val depth = panel.z1 - panel.z0
        fun diagonal(x: Double, z: Double): Double {
            val u = (x - panel.x0) / width
            val v = (z - panel.z0) / depth
            return if (panel.otherDiagonal) u + v - 1.0 else u - v
        }
        var allBelow = true
        var allAbove = topLocalY.isFinite()
        fun visit(x: Double, z: Double): Boolean {
            val y = panel.heightAt(x, z)
            val localY = up.x * (x - centerX) + up.y * (y - centerY) + up.z * (z - centerZ)
            if (localY + 0.02 >= bottomLocalY) allBelow = false
            if (localY - 0.02 <= topLocalY) allAbove = false
            return allBelow || allAbove
        }
        // Each clipped triangle is affine. Its extrema include intersections with the diagonal.
        for (i in poly.indices step 2) {
            val j = (i + 2) % poly.size
            val x = poly[i]
            val z = poly[i + 1]
            if (!visit(x, z)) return false
            val a = diagonal(x, z)
            val b = diagonal(poly[j], poly[j + 1])
            if (a * b >= 0.0) continue
            val t = a / (a - b)
            if (!visit(x + t * (poly[j] - x), z + t * (poly[j + 1] - z))) return false
        }
        return allBelow || allAbove
    }

    fun clearsCorner(corner: TerrainRampCorner): Boolean {
        if (!overlapsRect(corner.minX, corner.maxX, corner.minZ, corner.maxZ)) return true
        if (up.y <= 0.0 || !corner.lowY.isFinite() || !corner.highY.isFinite()) return false
        val poly = clipRectToFootprint(corner.minX, corner.maxX, corner.minZ, corner.maxZ)
        val count = poly.size / 2
        if (count < 3) return true
        val spanX = (corner.maxX - corner.minX).coerceAtLeast(1.0e-9)
        val spanZ = (corner.maxZ - corner.minZ).coerceAtLeast(1.0e-9)
        val rise = corner.highY - corner.lowY
        var allBelow = true
        var allAbove = topLocalY.isFinite()
        fun visitPoint(vx: Double, vz: Double): Boolean {
            val tx = (1.0 - abs(vx - corner.apexX) / spanX).coerceIn(0.0, 1.0)
            val tz = (1.0 - abs(vz - corner.apexZ) / spanZ).coerceIn(0.0, 1.0)
            // The inside-turn diagonal plane ends at the height of the platform.
            val fraction = if (corner.insideTurn) minOf(1.0, tx + tz) else minOf(tx, tz)
            val y = corner.lowY + rise * fraction
            val localY = up.x * (vx - centerX) + up.y * (y - centerY) + up.z * (vz - centerZ)
            if (localY + 0.02 >= bottomLocalY) allBelow = false
            if (localY - 0.02 <= topLocalY) allAbove = false
            return allBelow || allAbove
        }
        for (i in 0 until count) {
            if (!visitPoint(poly[i * 2], poly[i * 2 + 1])) return false
        }
        // A piecewise affine bound on the clipped footprint attains its maximum at
        // a polygon vertex or where the bound's crease intersects a polygon edge.
        val farX = if (abs(corner.apexX - corner.minX) < abs(corner.apexX - corner.maxX)) corner.maxX else corner.minX
        val farZ = if (abs(corner.apexZ - corner.minZ) < abs(corner.apexZ - corner.maxZ)) corner.maxZ else corner.minZ
        val startZ = if (corner.insideTurn) farZ else corner.apexZ
        val endZ = if (corner.insideTurn) corner.apexZ else farZ
        val rdx = farX - corner.apexX
        val rdz = endZ - startZ
        for (i in 0 until count) {
            val ax = poly[i * 2]; val az = poly[i * 2 + 1]
            val j = (i + 1) % count
            val bx = poly[j * 2]; val bz = poly[j * 2 + 1]
            val edx = bx - ax; val edz = bz - az
            val denom = edx * rdz - edz * rdx
            if (abs(denom) <= 1.0e-12) continue
            val u = ((corner.apexX - ax) * rdz - (startZ - az) * rdx) / denom
            if (u in 0.0..1.0) {
                val ix = ax + u * edx
                val iz = az + u * edz
                if (!visitPoint(ix, iz)) return false
            }
        }
        return allBelow || allAbove
    }

    /** Sutherland-Hodgman 2D intersection of axis-aligned (minX..maxX) x (minZ..maxZ) with this OBB. */
    private fun clipRectToFootprint(minX: Double, maxX: Double, minZ: Double, maxZ: Double): DoubleArray {
        val norm = hypot(forwardX, forwardZ)
        val fx = if (norm > 1.0e-8) forwardX / norm else 0.0
        val fz = if (norm > 1.0e-8) forwardZ / norm else 1.0
        val rx = -fz
        val rz = fx

        var curX = DoubleArray(12)
        var curZ = DoubleArray(12)
        var nxtX = DoubleArray(12)
        var nxtZ = DoubleArray(12)
        var n = 4
        curX[0] = minX; curZ[0] = minZ
        curX[1] = maxX; curZ[1] = minZ
        curX[2] = maxX; curZ[2] = maxZ
        curX[3] = minX; curZ[3] = maxZ

        fun clipHalfPlane(nx: Double, nz: Double, limit: Double) {
            if (n == 0) return
            var out = 0
            var prevX = curX[n - 1]
            var prevZ = curZ[n - 1]
            var prevDist = (prevX - centerX) * nx + (prevZ - centerZ) * nz - limit
            var prevIn = prevDist <= 1.0e-9
            for (i in 0 until n) {
                val x = curX[i]
                val z = curZ[i]
                val dist = (x - centerX) * nx + (z - centerZ) * nz - limit
                val inside = dist <= 1.0e-9
                if (inside != prevIn) {
                    val denom = prevDist - dist
                    val t = if (abs(denom) > 1.0e-12) (prevDist / denom).coerceIn(0.0, 1.0) else 0.5
                    nxtX[out] = prevX + t * (x - prevX)
                    nxtZ[out] = prevZ + t * (z - prevZ)
                    out++
                }
                if (inside) {
                    nxtX[out] = x
                    nxtZ[out] = z
                    out++
                }
                prevX = x; prevZ = z; prevDist = dist; prevIn = inside
            }
            val tmpX = curX; curX = nxtX; nxtX = tmpX
            val tmpZ = curZ; curZ = nxtZ; nxtZ = tmpZ
            n = out
        }

        clipHalfPlane(fx, fz, halfLengthM)
        clipHalfPlane(-fx, -fz, halfLengthM)
        clipHalfPlane(rx, rz, halfWidthM)
        clipHalfPlane(-rx, -rz, halfWidthM)

        if (n < 3) return DoubleArray(0)
        val result = DoubleArray(n * 2)
        for (i in 0 until n) {
            result[i * 2] = curX[i]
            result[i * 2 + 1] = curZ[i]
        }
        return result
    }

    /** Exact 2D SAT overlap check against an axis-aligned world cell rectangle. Zero allocation. */
    fun overlapsRect(minX: Double, maxX: Double, minZ: Double, maxZ: Double): Boolean {
        val norm = hypot(forwardX, forwardZ)
        val fx = if (norm > 1.0e-8) forwardX / norm else 0.0
        val fz = if (norm > 1.0e-8) forwardZ / norm else 1.0
        val rx = -fz
        val rz = fx

        val rcx = 0.5 * (minX + maxX)
        val rcz = 0.5 * (minZ + maxZ)
        val rhx = 0.5 * (maxX - minX)
        val rhz = 0.5 * (maxZ - minZ)
        val dx = rcx - centerX
        val dz = rcz - centerZ
        val eps = 1.0e-6

        if (abs(dx) >= rhx + abs(rx) * halfWidthM + abs(fx) * halfLengthM - eps) return false
        if (abs(dz) >= rhz + abs(rz) * halfWidthM + abs(fz) * halfLengthM - eps) return false
        if (abs(dx * rx + dz * rz) >= halfWidthM + abs(rx) * rhx + abs(rz) * rhz - eps) return false
        if (abs(dx * fx + dz * fz) >= halfLengthM + abs(fx) * rhx + abs(fz) * rhz - eps) return false
        return true
    }
}

/** Stable identifier of one cell of an already-installed ramp kept while the vehicle traverses it. */
data class PreservedRampCell(
    val direction: RampDirection,
    val faceQ: Long,
    val lateralCell: Int,
    val lowY: Double,
    val highY: Double,
)

/** World-space corner footprint and height range. Used to retain the exact same surface across rebuilds. */
data class TerrainRampCorner(
    val minX: Double, val maxX: Double, val minZ: Double, val maxZ: Double,
    val apexX: Double, val apexZ: Double, val lowY: Double, val highY: Double,
    val insideTurn: Boolean = false,
)

/** One rectangular piece of the shared collision surface, in absolute block coordinates. */
data class TerrainRampPanel(
    val x0: Double, val x1: Double, val z0: Double, val z1: Double, val floorY: Double,
    val y00: Double, val y01: Double, val y11: Double, val y10: Double,
    val crestSplit: Boolean? = null,
) {
    val highest get() = maxOf(y00, y01, y11, y10)
    // Choose the split with the smaller peak triangle grade, especially at groove mouths.
    private val gradeX0 = (y10 - y00) / (x1 - x0)
    private val gradeX1 = (y11 - y01) / (x1 - x0)
    private val gradeZ0 = (y01 - y00) / (z1 - z0)
    private val gradeZ1 = (y11 - y10) / (z1 - z0)
    private val firstGradeSq = maxOf(gradeX1 * gradeX1 + gradeZ0 * gradeZ0, gradeX0 * gradeX0 + gradeZ1 * gradeZ1)
    private val secondGradeSq = maxOf(gradeX0 * gradeX0 + gradeZ0 * gradeZ0, gradeX1 * gradeX1 + gradeZ1 * gradeZ1)
    val otherDiagonal get() = crestSplit ?: (secondGradeSq < firstGradeSq)
    val maxGradeSq get() = if (otherDiagonal) secondGradeSq else firstGradeSq

    fun heightAt(x: Double, z: Double): Double {
        val u = (x - x0) / (x1 - x0)
        val v = (z - z0) / (z1 - z0)
        val opposite = if (otherDiagonal) maxOf(0.0, u + v - 1.0) else minOf(u, v)
        return y00 + u * (y10 - y00) + v * (y01 - y00) + opposite * (y11 + y00 - y10 - y01)
    }
}

/** Higher edge of a lateral blend. The strip is followed by a flat shoulder
 * up to [end], the world coordinate of the trailing ramp's crest. */
data class TerrainRampBlend(val edge: TerrainRampPlan, val end: Double, val trailingRunM: Double, val smooth: Boolean) {
    val alongX: Boolean get() = edge.direction == RampDirection.EAST || edge.direction == RampDirection.WEST
    val crest: Double get() = if (alongX) edge.highX else edge.highZ

    fun clears(footprint: FootprintExclusion): Boolean {
        if (!footprint.clears(edge)) return false
        val low = minOf(crest, end)
        val high = maxOf(crest, end)
        return footprint.clearsRamp(edge.direction,
            if (alongX) low else edge.lateralMin,
            if (alongX) high else edge.lateralMax,
            if (alongX) edge.lateralMin else low,
            if (alongX) edge.lateralMax else high,
            edge.highY, edge.highY)
    }
}

/**
 * Which rises may become ramps for one mesh build.
 *
 * Production meshes use world-space rises in every direction. A chassis
 * footprint only limits new geometry that would intersect the running gear.
 */
data class RampGate(
    val originX: Double,
    val originZ: Double,
    val forwardX: Double,
    val forwardZ: Double,
    val lateralHalfWidthM: Double,
    val minAlignment: Double = 0.5,
    val allowNewRamps: Boolean = true,
    val bidirectional: Boolean = true,
    val vehicleCenterX: Double = originX,
    val vehicleCenterZ: Double = originZ,
    val minForwardM: Double = Double.NEGATIVE_INFINITY,
    val exclusion: FootprintExclusion? = null,
    val preservedCells: Map<PreservedRampCell, Double> = emptyMap(),
    val installedCorners: Set<TerrainRampCorner> = emptySet(),
    val installedJoins: Set<TerrainRampPlan> = emptySet(),
    val installedBlends: Set<TerrainRampBlend> = emptySet(),
    val installedPanels: Set<TerrainRampPanel> = emptySet(),
    private val stableHeadingBucket: Int? = null,
    val speedBand: Int = 0,
    val pivotDirection: Int = 0,
    val retainOccupiedPanels: Boolean = true,
    private val worldSpace: Boolean = false,
) {
    internal val regionalSurface: Boolean get() = worldSpace || exclusion != null

    internal fun clears(plan: TerrainMeshPlan): Boolean =
        plan.ramps.all(::clearsAtInstall) && plan.corners.all(::allowsCorner) &&
            plan.joins.all(::allowsJoin) && plan.blends.all(::allowsBlend) && plan.panels.all(::allowsPanel)

    val headingBucket: Int get() = stableHeadingBucket ?: bucketOf(forwardX, forwardZ)

    /** Discrete change in climb directions, even if the heading bucket is held by hysteresis. */
    val climbDirections: Int get() {
        val x = if (bidirectional) abs(forwardX) else forwardX
        val z = if (bidirectional) abs(forwardZ) else forwardZ
        var mask = 0
        if (x >= minAlignment) mask = mask or 1
        if (z >= minAlignment) mask = mask or 2
        if (bidirectional && x >= minAlignment || forwardX <= -minAlignment) mask = mask or 4
        if (bidirectional && z >= minAlignment || forwardZ <= -minAlignment) mask = mask or 8
        return mask
    }

    /** Recheck a possibly re-merged strip against the pose at native commit. */
    fun clearsAtInstall(ramp: TerrainRampPlan): Boolean {
        val footprint = exclusion ?: return true
        if (footprint.clears(ramp)) return true
        val alongX = ramp.direction == RampDirection.EAST || ramp.direction == RampDirection.WEST
        val face = if (alongX) ramp.highX else ramp.highZ
        for (cell in floor(ramp.lateralMin).toInt() until ceil(ramp.lateralMax).toInt()) {
            if (kept(ramp.direction, face, cell, ramp.lowY, ramp.highY, ramp.runM)) continue
            if (!footprint.clears(ramp, maxOf(cell.toDouble(), ramp.lateralMin), minOf(cell + 1.0, ramp.lateralMax))) return false
        }
        return true
    }

    fun allowsJoin(join: TerrainRampPlan): Boolean =
        exclusion == null || join in installedJoins || exclusion.clears(join)

    fun allowsCorner(corner: TerrainRampCorner): Boolean =
        exclusion == null || corner in installedCorners || exclusion.clearsCorner(corner)

    fun allowsBlend(blend: TerrainRampBlend): Boolean =
        exclusion == null || blend in installedBlends || blend.clears(exclusion)

    fun allowsPanel(panel: TerrainRampPanel): Boolean =
        exclusion == null || panel in installedPanels || exclusion.clearsPanel(panel)

    internal fun preservedRun(direction: RampDirection, face: Double, cell: Int, lowY: Double, highY: Double): Double? {
        if (preservedCells.isEmpty()) return null
        return preservedCells[PreservedRampCell(direction, (face * 10_000).roundToLong(), cell, lowY, highY)]
    }

    private fun kept(direction: RampDirection, face: Double, cell: Int, lowY: Double, highY: Double, run: Double): Boolean {
        val previous = preservedRun(direction, face, cell, lowY, highY) ?: return false
        return abs(previous - run) <= 5.0e-5
    }

    /** Legacy geometric gate check (without footprint check). */
    fun allows(direction: RampDirection, face: Double, lateralCell: Int): Boolean =
        allowsCandidate(direction, face, lateralCell, face - 0.5, face + 0.5, lateralCell.toDouble(), lateralCell + 1.0)

    /** Check measured strip clearance or the direction of a legacy approach probe. */
    fun allowsCandidate(
        direction: RampDirection,
        face: Double,
        lateralCell: Int,
        footMinX: Double,
        footMaxX: Double,
        footMinZ: Double,
        footMaxZ: Double,
        lowY: Double = Double.NaN,
        highY: Double = Double.NaN,
        forCornerShoulder: Boolean = false,
    ): Boolean {
        val run = if (direction == RampDirection.EAST || direction == RampDirection.WEST) footMaxX - footMinX else footMaxZ - footMinZ
        if (kept(direction, face, lateralCell, lowY, highY, run)) {
            return true
        }
        if (!allowNewRamps) return false
        if (worldSpace) return true
        // Real stair and partial-block candidates have known heights. Their
        // clearance depends on the hull, even when approached sideways.
        if (exclusion != null && lowY.isFinite() && highY.isFinite()) {
            return exclusion.clearsRamp(direction, footMinX, footMaxX, footMinZ, footMaxZ, lowY, highY)
        }

        val climbX = when (direction) {
            RampDirection.EAST -> 1.0
            RampDirection.WEST -> -1.0
            else -> 0.0
        }
        val climbZ = when (direction) {
            RampDirection.SOUTH -> 1.0
            RampDirection.NORTH -> -1.0
            else -> 0.0
        }
        val faceX = if (climbX != 0.0) face else lateralCell + 0.5
        val faceZ = if (climbZ != 0.0) face else lateralCell + 0.5
        val offsetX = faceX - vehicleCenterX
        val offsetZ = faceZ - vehicleCenterZ
        val alignmentLimit = minAlignment - 1.0e-6
        val footprint = exclusion
        if (pivotDirection != 0 && !forCornerShoulder && footprint != null) {
            // An in-place turn moves each corner tangentially about the chassis centre.
            val tangent = pivotDirection * (offsetZ * climbX - offsetX * climbZ)
            // Keep the search radius independent of run so shortening a toe
            // for clearance cannot disqualify an otherwise reachable face.
            val reach = hypot(footprint.halfWidthM, footprint.halfLengthM) + PIVOT_LOOKAHEAD_M
            val radius = hypot(offsetX, offsetZ)
            // The approach is on the pivot's side of the riser. A matching
            // tangent at the back of a block is across its solid top.
            val nearSide = offsetX * climbX + offsetZ * climbZ >= 0.0
            if (nearSide && radius <= reach && tangent > 0.0 && tangent >= radius * alignmentLimit) {
                return footprint.clearsRamp(direction, footMinX, footMaxX, footMinZ, footMaxZ, lowY, highY)
            }
        }

        val rawAlignment = climbX * forwardX + climbZ * forwardZ
        val alignment = if (bidirectional) abs(rawAlignment) else rawAlignment
        if (forCornerShoulder) {
            if (abs(rawAlignment) >= alignmentLimit) return false
        } else if (alignment < alignmentLimit) {
            return false
        }

        val lateral = abs(offsetX * forwardZ - offsetZ * forwardX)
        if (lateral > lateralHalfWidthM) return false

        val forwardProj = offsetX * forwardX + offsetZ * forwardZ
        val approach = when {
            !bidirectional -> forwardProj
            forCornerShoulder -> abs(forwardProj)
            rawAlignment < 0.0 -> -forwardProj
            else -> forwardProj
        }
        if (approach < minForwardM) return false

        if (footprint != null && !footprint.clearsRamp(direction, footMinX, footMaxX, footMinZ, footMaxZ, lowY, highY)) {
            return false
        }
        return true
    }

    companion object {
        /**
         * 3 档离散速度梯度（0 = 静止/低速 <= 15 km/h，1 = 中速 15..40 km/h，2 = 高速 > 40 km/h）。
         * 每档共享一份完全静态的世界空间地形门控，保证同档内彻底零重建与多车瓦片复用。
         */
        internal const val RAMP_SPEED_BANDS = 2
        /** 低速 -> 中速升档阈值：15 km/h（4.1667 m/s）。 */
        internal const val SPEED_BAND_MID_UP_MPS = 15.0 / 3.6
        /** 中速 -> 低速降档滞回阈值：11.5 km/h（3.1944 m/s），防止临界车速反复抖动建坡。 */
        internal const val SPEED_BAND_MID_DOWN_MPS = 11.5 / 3.6
        /** 中速 -> 高速升档阈值：40 km/h（11.1111 m/s）。 */
        internal const val SPEED_BAND_HIGH_UP_MPS = 40.0 / 3.6
        /** 高速 -> 中速降档滞回阈值：34.0 km/h（9.4444 m/s），防止临界车速反复抖动建坡。 */
        internal const val SPEED_BAND_HIGH_DOWN_MPS = 34.0 / 3.6

        private val WORLD_BY_SPEED_BAND = Array(RAMP_SPEED_BANDS + 1) { band ->
            RampGate(0.0, 0.0, 0.0, 0.0, 0.0, speedBand = band, worldSpace = true)
        }

        /** Same shape for every approach at stationary / low speed (band 0). */
        internal val WORLD: RampGate = WORLD_BY_SPEED_BAND[0]

        /** 返回指定速度档（0/1/2）对应的不可变静态世界空间门控单例。 */
        internal fun worldForSpeedBand(speedBand: Int): RampGate =
            WORLD_BY_SPEED_BAND[speedBand.coerceIn(0, RAMP_SPEED_BANDS)]

        const val BUCKET_COUNT = 12
        private const val HEADING_WEIGHT = 0.70
        private const val VELOCITY_WEIGHT = 0.30
        private const val EXCLUSION_LATERAL_MARGIN_M = 0.15
        private const val EXCLUSION_LONGITUDINAL_MARGIN_M = 0.05
        private const val PRESERVE_MARGIN_M = 0.55
        // Allow an oblique shoulder at 17 degrees, while keeping a perpendicular wall solid.
        private const val MOTION_MIN_ALIGNMENT = 0.28
        private const val REVERSE_ROLL_DEADBAND_MPS = 0.05
        private const val PIVOT_LOOKAHEAD_M = 2.0

        internal fun speedBandFor(speedMps: Double, previous: Int): Int {
            val speed = if (speedMps.isFinite() && speedMps > 0.0) speedMps else 0.0
            val prev = previous.coerceIn(0, RAMP_SPEED_BANDS)
            return when (prev) {
                0 -> when {
                    speed >= SPEED_BAND_HIGH_UP_MPS -> 2
                    speed >= SPEED_BAND_MID_UP_MPS -> 1
                    else -> 0
                }
                1 -> when {
                    speed >= SPEED_BAND_HIGH_UP_MPS -> 2
                    speed < SPEED_BAND_MID_DOWN_MPS -> 0
                    else -> 1
                }
                else -> when {
                    speed < SPEED_BAND_MID_DOWN_MPS -> 0
                    speed < SPEED_BAND_HIGH_DOWN_MPS -> 1
                    else -> 2
                }
            }
        }

        fun bucketOf(forwardX: Double, forwardZ: Double): Int {
            if (hypot(forwardX, forwardZ) < 1.0e-8) return 3
            val step = Math.PI / 6.0
            var bucket = round(atan2(forwardZ, forwardX) / step).toInt()
            bucket %= BUCKET_COUNT
            if (bucket < 0) bucket += BUCKET_COUNT
            return bucket
        }

        fun forwardOf(bucket: Int): Pair<Double, Double> {
            val angle = bucket * Math.PI / 6.0
            return cos(angle) to sin(angle)
        }

        /**
         * Extra degrees a heading must pass a bucket boundary before the bucket
         * changes. Without it a vehicle driving near 15 degrees off an axis would
         * swap between "one axis" and "both axes" and rebuild every few ticks.
         */
        const val HYSTERESIS_DEGREES = 7.5

        /**
         * Bucket for a heading, keeping [previous] while the heading stays within
         * half a bucket plus [HYSTERESIS_DEGREES] of it.
         */
        fun bucketWithHysteresis(forwardX: Double, forwardZ: Double, previous: Int?): Int {
            val fresh = bucketOf(forwardX, forwardZ)
            if (previous == null || previous !in 0 until BUCKET_COUNT || previous == fresh) return fresh
            if (hypot(forwardX, forwardZ) < 1.0e-8) return previous
            val (px, pz) = forwardOf(previous)
            val cosine = ((forwardX * px + forwardZ * pz) / hypot(forwardX, forwardZ)).coerceIn(-1.0, 1.0)
            val limit = Math.toRadians(15.0 + HYSTERESIS_DEGREES)
            return if (acos(cosine) <= limit) previous else fresh
        }

        /** Snap heading to a 30 degree bucket so a small yaw reuses the mesh. */
        fun forVehicle(
            originX: Double,
            originZ: Double,
            forwardX: Double,
            forwardZ: Double,
            lateralHalfWidthM: Double,
            previousBucket: Int? = null,
        ): RampGate {
            val (fx, fz) = forwardOf(bucketWithHysteresis(forwardX, forwardZ, previousBucket))
            return RampGate(originX, originZ, fx, fz, lateralHalfWidthM)
        }

        /**
         * Existing strip cells close enough to the footprint to keep their exact geometry
         * as the vehicle moves. Evaluate against the desired strip list at the same pose
         * when recording the result of a mesh build.
         */
        internal fun preservedCellsFor(
            exclusion: FootprintExclusion?,
            ramps: List<TerrainRampPlan>,
        ): Map<PreservedRampCell, Double> {
            if (exclusion == null || ramps.isEmpty()) return emptyMap()
            val preserveBox = exclusion.copy(
                halfWidthM = exclusion.halfWidthM + PRESERVE_MARGIN_M - EXCLUSION_LATERAL_MARGIN_M,
                halfLengthM = exclusion.halfLengthM + PRESERVE_MARGIN_M - EXCLUSION_LONGITUDINAL_MARGIN_M,
            )
            val kept = HashMap<PreservedRampCell, Double>()
            for (ramp in ramps) {
                val alongX = ramp.direction == RampDirection.EAST || ramp.direction == RampDirection.WEST
                val minX = if (alongX) minOf(ramp.lowX, ramp.highX) else ramp.lateralMin
                val maxX = if (alongX) maxOf(ramp.lowX, ramp.highX) else ramp.lateralMax
                val minZ = if (alongX) ramp.lateralMin else minOf(ramp.lowZ, ramp.highZ)
                val maxZ = if (alongX) ramp.lateralMax else maxOf(ramp.lowZ, ramp.highZ)
                if (!preserveBox.overlapsRect(minX, maxX, minZ, maxZ)) continue
                val face = if (alongX) ramp.highX else ramp.highZ
                val faceQ = (face * 10_000.0).roundToLong()
                val latStart = floor(ramp.lateralMin + 1.0e-4).toInt()
                val latEnd = ceil(ramp.lateralMax - 1.0e-4).toInt() - 1
                // A merged strip is one surface. Holding only the cells below
                // the wheels would create a new seam through that surface.
                for (cell in latStart..latEnd) {
                    kept[PreservedRampCell(ramp.direction, faceQ, cell, ramp.lowY, ramp.highY)] = ramp.runM
                }
            }
            return kept
        }

        /**
         * Motion-aware ramp gate for live articulated ground vehicles:
         * speed gate disabled so stationary / low-speed hill starts build forward ramps
         * seamlessly, while still steering the corridor along hull heading + velocity,
         * excluding cells under the current hull footprint, and preserving already-installed
         * ramps under the vehicle until it drives clear.
         */
        fun forVehicleMotion(
            windowOriginX: Double,
            windowOriginZ: Double,
            centerX: Double,
            centerZ: Double,
            forwardX: Double,
            forwardZ: Double,
            velX: Double,
            velZ: Double,
            envelope: TerrainEnvelope,
            lateralHalfWidthM: Double,
            previousBucket: Int? = null,
            installedRamps: List<TerrainRampPlan> = emptyList(),
            driveInput: Double = 0.0,
            centerY: Double = 0.0,
            up: Vec3 = Vec3.ZERO,
            previousSpeedBand: Int = 0,
            pivotDirection: Int = 0,
        ): RampGate {
            val fNorm = hypot(forwardX, forwardZ)
            val hx = if (fNorm > 1.0e-8) forwardX / fNorm else 0.0
            val hz = if (fNorm > 1.0e-8) forwardZ / fNorm else 1.0

            val horizSpeed = hypot(velX, velZ)
            val longitudinalSpeed = velX * hx + velZ * hz
            // Require real rearward rolling (> 5 cm/s) before flipping a coasting vehicle's
            // forward ramp corridor to the tail; solver settle noise (~1e-5 m/s) must never flip it.
            val dirSign = when {
                driveInput < 0.0 -> -1.0
                driveInput > 0.0 -> 1.0
                longitudinalSpeed < -REVERSE_ROLL_DEADBAND_MPS -> -1.0
                else -> 1.0
            }
            val reversing = longitudinalSpeed * dirSign < -REVERSE_ROLL_DEADBAND_MPS
            val ax = hx * dirSign
            val az = hz * dirSign
            val blendedX: Double
            val blendedZ: Double
            if (!reversing && horizSpeed > 1e-6) {
                val vx = velX / horizSpeed
                val vz = velZ / horizSpeed
                val weight = VELOCITY_WEIGHT * horizSpeed.coerceAtMost(1.0)
                val rawX = ax * HEADING_WEIGHT + vx * weight
                val rawZ = az * HEADING_WEIGHT + vz * weight
                val len = hypot(rawX, rawZ)
                if (len > 1.0e-6) {
                    blendedX = rawX / len
                    blendedZ = rawZ / len
                } else {
                    blendedX = ax
                    blendedZ = az
                }
            } else {
                blendedX = ax
                blendedZ = az
            }

            val bucket = bucketWithHysteresis(blendedX, blendedZ, previousBucket)
            // Tilt projects the local vertical extent into the horizontal footprint.
            val upForward = up.x * hx + up.z * hz
            val upRight = -up.x * hz + up.z * hx
            val width = envelope.halfX + abs(upRight) * envelope.halfY
            val length = envelope.halfZ + abs(upForward) * envelope.halfY
            val exclusion = FootprintExclusion(
                centerX = centerX,
                centerZ = centerZ,
                forwardX = hx,
                forwardZ = hz,
                halfWidthM = width + EXCLUSION_LATERAL_MARGIN_M,
                halfLengthM = length + EXCLUSION_LONGITUDINAL_MARGIN_M,
                centerY = centerY,
                up = up,
                bottomLocalY = envelope.minY,
                topLocalY = envelope.maxY,
            )

            return RampGate(
                originX = windowOriginX,
                originZ = windowOriginZ,
                forwardX = blendedX,
                forwardZ = blendedZ,
                lateralHalfWidthM = lateralHalfWidthM,
                minAlignment = MOTION_MIN_ALIGNMENT,
                bidirectional = reversing,
                vehicleCenterX = centerX,
                vehicleCenterZ = centerZ,
                minForwardM = 0.0,
                exclusion = exclusion,
                preservedCells = preservedCellsFor(exclusion, installedRamps),
                stableHeadingBucket = bucket,
                speedBand = speedBandFor(horizSpeed, previousSpeedBand),
                pivotDirection = pivotDirection,
            )
        }
    }
}

/**
 * Immutable mesh plus enough provenance to validate that the physics thread
 * installed exactly the geometry the sampler produced.
 *
 * [terrainRevisionHash] is the terrain cache revision the geometry was built
 * from; a plan whose token no longer matches the cache is stale and must be
 * discarded even if its triangles look plausible. [requestId] and
 * [runtimeGeneration] order plans from the same runtime so a slow build can
 * never overwrite a newer one.
 */
class TerrainMeshPlan(
    val originX: Double,
    val originY: Double,
    val originZ: Double,
    val vertices: FloatArray,
    val indices: IntArray,
    val ramps: List<TerrainRampPlan>,
    val wallQuadCount: Int,
    val triangleCount: Int,
    val contentHash: Long,
    val complete: Boolean = true,
    /** Region this plan covers, in world coordinates. */
    val region: TerrainBox = TerrainBox(0.0, 0.0, 0.0, 0.0, 0.0, 0.0),
    /** Terrain-cache revision mixture the geometry came from. */
    val terrainRevisionHash: Long = Long.MIN_VALUE,
    /** Monotonic per-runtime request order. */
    val requestId: Long = -1L,
    /** Runtime generation that issued the request. */
    val runtimeGeneration: Long = -1L,
    /** Full section identity; null is allowed for standalone geometry tests only. */
    val terrainRevision: TrackedTerrainRevisionToken? = null,
    /**
     * Heading bucket the ramp gate used. `-1` means the plan was built without
     * a vehicle gate and may contain a ramp in every world direction.
     */
    val rampHeadingBucket: Int = -1,
    /**
     * One flag per triangle. True only for triangles added as a generated ramp,
     * using the same index order as [indices].
     */
    val rampTriangles: BooleanArray = BooleanArray(indices.size / 3),
    /** Corner cones joining perpendicular ramps; included in [rampTriangles]. */
    val corners: Set<TerrainRampCorner> = emptySet(),
    val joins: Set<TerrainRampPlan> = emptySet(),
    val blends: Set<TerrainRampBlend> = emptySet(),
    val rampSpeedBand: Int = 0,
    val rampPivotDirection: Int = 0,
    val panels: Set<TerrainRampPanel> = emptySet(),
    /** A vehicle may temporarily occupy every approach in a small window. */
    val hasRampCandidates: Boolean = panels.isNotEmpty() || ramps.isNotEmpty(),
) {
    val rampCount: Int get() = ramps.size + panels.size
    val cornerPatchCount: Int get() = corners.size
    val isEmpty: Boolean get() = indices.isEmpty()
    /** Only the builder may attach shared geometry, before publishing the request. */
    internal class Geometry(plan: TerrainMeshPlan, tileCache: TrackedTerrainTiles.Cache? = null) {
        val tiles by lazy { TrackedTerrainTiles.split(plan, tileCache) }
        val surface by lazy {
            if (plan.isEmpty) null else TrackedTerrainSurface.of(plan).also { it.prepareFeatures() }
        }
    }

    internal var geometry = Geometry(this)
    internal val tiles get() = geometry.tiles
    internal val surface get() = geometry.surface

    /** Reuse only immutable geometry. The consumer must see the new request's revision and order. */
    internal fun forRequest(revision: TrackedTerrainRevisionToken, request: Long, generation: Long) = TerrainMeshPlan(
        originX, originY, originZ, vertices, indices, ramps, wallQuadCount, triangleCount, contentHash,
        complete, region, revision.hash, request, generation, revision, rampHeadingBucket, rampTriangles,
        corners, joins, blends, rampSpeedBand, rampPivotDirection, panels, hasRampCandidates,
    ).also { it.geometry = geometry }

    /** True when [other] supersedes this plan for the same runtime. */
    fun isSupersededBy(other: TerrainMeshPlan): Boolean =
        other.runtimeGeneration > runtimeGeneration ||
            (other.runtimeGeneration == runtimeGeneration && other.requestId > requestId)
}

/** Builder-facing result: either a complete mesh or the reason it cannot be used. */
sealed interface TrackedTerrainSampleResult {
    data class Ready(val plan: TerrainMeshPlan) : TrackedTerrainSampleResult
    data class Missing(val reason: String) : TrackedTerrainSampleResult
}
