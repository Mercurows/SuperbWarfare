package com.atsuishio.superbwarfare.physics

import com.atsuishio.superbwarfare.api.physics.VehiclePhysicsModel
import com.atsuishio.superbwarfare.data.vehicle.DefaultVehicleData
import com.atsuishio.superbwarfare.data.vehicle.subdata.EngineType
import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelRole
import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelSide
import com.atsuishio.superbwarfare.entity.vehicle.model.VehicleSkeleton
import com.atsuishio.superbwarfare.tools.OBB
import net.minecraft.world.phys.Vec3
import org.joml.Vector3d
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import com.atsuishio.superbwarfare.data.vehicle.subdata.OBBInfo
import com.atsuishio.superbwarfare.data.vehicle.subdata.WheelInfo

/**
 * Immutable, validated ground-vehicle geometry captured from one vehicle data
 * definition.  The coordinates are relative to the collision OBB centre and
 * include the configured centre-of-mass offset, matching [CollisionPart].
 */
data class GroundVehicleLayout(
    val engine: EngineType,
    val stations: List<WheelStationSpec>,
    val suspensionSides: List<SideSuspensionSpec>,
) {
    val tracked: Boolean get() = engine == EngineType.TRACK
}

data class GroundVehicleLayoutResult(
    val layout: GroundVehicleLayout? = null,
    val reason: String? = null,
) {
    val valid: Boolean get() = layout != null
}

/**
 * Converts the legacy wheel OBB representation and the newer explicit Wheels
 * representation into one physics layout.  This is deliberately a pure data
 * operation so it can run during the game-thread capture phase and be handed to
 * Spark without retaining any Minecraft objects.
 */
object GroundVehicleLayouts {
    @JvmOverloads
    fun resolve(
        data: DefaultVehicleData,
        collision: OBBInfo?,
        fallbackOrigin: Vec3? = null,
        allowTerrainCompatWheels: Boolean = false,
        model: VehiclePhysicsModel? = data.physics.model,
        boneCubes: (String) -> List<VehicleSkeleton.BindCube>? = { null },
    ): GroundVehicleLayoutResult = resolve(
        engine = when {
            model == null -> data.engineType
            model.isGround -> model.controlEngine(data.engineType)
            else -> EngineType.EMPTY
        },
        collision = collision,
        obb = data.obb,
        wheels = data.wheels,
        com = data.physics.centerOfMassOffset,
        terrainCompat = data.terrainCompat,
        fallbackOrigin = fallbackOrigin,
        allowTerrainCompatWheels = model == VehiclePhysicsModel.WHEEL_JOINT || (model == null && allowTerrainCompatWheels),
        boneCubes = boneCubes,
    )

    fun resolve(
        engine: EngineType,
        collision: OBBInfo?,
        obb: List<OBBInfo>,
        wheels: List<WheelInfo> = emptyList(),
        com: Vec3 = Vec3.ZERO,
        terrainCompat: List<Vec3> = emptyList(),
        fallbackOrigin: Vec3? = null,
        allowTerrainCompatWheels: Boolean = false,
        boneCubes: (String) -> List<VehicleSkeleton.BindCube>? = { null },
    ): GroundVehicleLayoutResult {
        val compatWheeled = engine == EngineType.WHEELCHAIR || (allowTerrainCompatWheels && terrainCompat.size >= 4)
        if (engine != EngineType.WHEEL && engine != EngineType.TRACK && !compatWheeled) {
            return GroundVehicleLayoutResult(reason = "engine type $engine is outside conventional ground physics")
        }
        val origin: Vec3 = collision?.position
            ?: (if (compatWheeled) fallbackOrigin else null)
            ?: return GroundVehicleLayoutResult(reason = "missing Collision OBB")

        val explicit = wheels.isNotEmpty()
        val stations = when {
            explicit -> wheels.mapIndexed { index, wheel ->
                WheelStationSpec(
                    index = wheel.index ?: wheels.take(index).count { it.side == wheel.side },
                    side = wheel.side,
                    role = wheel.role,
                    center = wheel.position.subtract(origin).subtract(com),
                    radius = wheel.radius,
                    halfWidth = wheel.width,
                    halfLength = wheel.radius,
                    contactRadius = wheel.contactRadius ?: wheel.radius,
                )
            }
            compatWheeled && obb.none { it.part == OBB.Part.WHEEL_LEFT || it.part == OBB.Part.WHEEL_RIGHT } ->
                terrainCompatStations(engine, terrainCompat, origin, com)
            else -> legacyStations(obb, origin, com, boneCubes)
        }

        // A whole-track OBB cannot tell us the number or positions of road wheels.
        // Never silently manufacture three supports for an authored track.
        if (engine == EngineType.TRACK && !explicit)
            return GroundVehicleLayoutResult(reason = "TRACK requires explicit Wheels with every road-wheel station")
        val wheeledLike = engine == EngineType.WHEEL || compatWheeled
        val normalized = stations
        val withSteering = if (wheeledLike) {
            val frontBySide = normalized.groupBy { it.side }.mapValues { (_, group) -> group.maxOf { it.center.z } }
            normalized.map { it.copy(steerable = it.center.z >= (frontBySide[it.side] ?: Double.POSITIVE_INFINITY) - .05) }
        } else normalized
        val indexed = if (wheeledLike) normalizeWheelIndices(withSteering) else withSteering
        val validation = validate(if (wheeledLike) EngineType.WHEEL else engine, indexed, explicit)
        if (validation != null) return GroundVehicleLayoutResult(reason = validation)

        val sides = buildSuspensionSides(indexed)
        if (sides.size != 2) return GroundVehicleLayoutResult(reason = "both LEFT and RIGHT support groups are required")
        return GroundVehicleLayoutResult(GroundVehicleLayout(engine, indexed, sides))
    }

    /** 将无轮 OBB 但声明了 4 点 TerrainCompat 的轻型轮式载具（轮椅、便携装配台）转为自研 4 轮独立悬挂站点。 */
    private fun terrainCompatStations(
        engine: EngineType,
        points: List<Vec3>,
        origin: Vec3,
        com: Vec3,
    ): List<WheelStationSpec> = points.mapIndexedNotNull { index, pt ->
        if (!pt.finite() || abs(pt.x) <= 0.05) return@mapIndexedNotNull null
        val side = if (pt.x > 0.0) WheelSide.LEFT else WheelSide.RIGHT
        val isWheelChair = engine == EngineType.WHEELCHAIR
        val radius = when {
            isWheelChair && pt.z > 0.0 -> 0.14
            isWheelChair -> 0.22
            else -> 0.22
        }
        val halfWidth = if (isWheelChair) 0.06 else 0.12
        WheelStationSpec(
            index = index,
            side = side,
            role = WheelRole.SUPPORT,
            center = Vec3(pt.x, pt.y + radius, pt.z).subtract(origin).subtract(com),
            radius = radius,
            halfWidth = halfWidth,
            halfLength = radius,
            contactRadius = radius,
        )
    }

    /** Model wheel bones use side-local ordinals, so do not expose OBB list offsets. */
    private fun normalizeWheelIndices(stations: List<WheelStationSpec>): List<WheelStationSpec> =
        stations.groupBy { it.side }.values.flatten().let { grouped ->
            grouped.groupBy { it.side }.flatMap { (side, values) ->
                values.sortedWith(compareByDescending<WheelStationSpec> { it.center.z }.thenBy { it.index })
                    .mapIndexed { ordinal, station -> station.copy(index = ordinal) }
            }
        }

    private fun legacyStations(
        obb: List<OBBInfo>,
        origin: Vec3,
        com: Vec3,
        boneCubes: (String) -> List<VehicleSkeleton.BindCube>?,
    ): List<WheelStationSpec> = obb.mapIndexedNotNull { index, info ->
        val side = when (info.part) {
            OBB.Part.WHEEL_LEFT -> WheelSide.LEFT
            OBB.Part.WHEEL_RIGHT -> WheelSide.RIGHT
            else -> return@mapIndexedNotNull null
        }
        val (pos, size) = resolveObbBox(info, boneCubes) ?: return@mapIndexedNotNull null
        if (!validExtents(size)) return@mapIndexedNotNull null
        WheelStationSpec(
            index = index,
            side = side,
            role = WheelRole.SUPPORT,
            center = pos.subtract(origin).subtract(com),
            radius = size.y,
            halfWidth = size.x,
            halfLength = size.z,
        )
    }

    /** 解析 OBB 条目的中心与半尺寸：骨骼驱动 OBB 自动聚合绑定态所有 cube 的包络盒。 */
    internal fun resolveObbBox(
        info: OBBInfo,
        boneCubes: (String) -> List<VehicleSkeleton.BindCube>?,
    ): Pair<Vec3, Vec3>? {
        val bone = info.bone
        if (bone != null) {
            val cubes = boneCubes(bone)
            if (!cubes.isNullOrEmpty()) {
                return mergeBindCubesBounds(cubes)
            }
        }
        return if (validExtents(info.size)) info.position to info.size else null
    }

    private fun mergeBindCubesBounds(cubes: List<VehicleSkeleton.BindCube>): Pair<Vec3, Vec3>? {
        var minX = Double.POSITIVE_INFINITY
        var minY = Double.POSITIVE_INFINITY
        var minZ = Double.POSITIVE_INFINITY
        var maxX = Double.NEGATIVE_INFINITY
        var maxY = Double.NEGATIVE_INFINITY
        var maxZ = Double.NEGATIVE_INFINITY
        val axisX = Vector3d()
        val axisY = Vector3d()
        val axisZ = Vector3d()
        for (cube in cubes) {
            val c = cube.center
            val h = cube.halfExtents
            if (!c.isFinite || !h.isFinite) continue
            axisX.set(h.x, 0.0, 0.0).rotate(cube.rotation)
            axisY.set(0.0, h.y, 0.0).rotate(cube.rotation)
            axisZ.set(0.0, 0.0, h.z).rotate(cube.rotation)
            val ex = abs(axisX.x) + abs(axisY.x) + abs(axisZ.x)
            val ey = abs(axisX.y) + abs(axisY.y) + abs(axisZ.y)
            val ez = abs(axisX.z) + abs(axisY.z) + abs(axisZ.z)
            minX = min(minX, c.x - ex)
            minY = min(minY, c.y - ey)
            minZ = min(minZ, c.z - ez)
            maxX = max(maxX, c.x + ex)
            maxY = max(maxY, c.y + ey)
            maxZ = max(maxZ, c.z + ez)
        }
        if (!minX.isFinite() || !maxX.isFinite()) return null
        val center = Vec3((minX + maxX) * 0.5, (minY + maxY) * 0.5, (minZ + maxZ) * 0.5)
        val half = Vec3((maxX - minX) * 0.5, (maxY - minY) * 0.5, (maxZ - minZ) * 0.5)
        return center to half
    }

    private fun validate(engine: EngineType, stations: List<WheelStationSpec>, explicit: Boolean): String? {
        if (stations.isEmpty()) return "no wheel or track stations found"
        if (stations.any { !validStation(it) }) return "station contains a non-finite or non-positive dimension"
        if (stations.distinctBy { it.side to it.index }.size != stations.size)
            return "duplicate side-local station index"
        if (stations.any { station ->
                (station.side == WheelSide.LEFT && station.center.x <= .02) ||
                    (station.side == WheelSide.RIGHT && station.center.x >= -.02)
            }) return "station lateral coordinate does not match its LEFT/RIGHT side"

        for (side in listOf(WheelSide.LEFT, WheelSide.RIGHT)) {
            val sideStations = stations.filter { it.side == side }
            if (sideStations.isEmpty()) return "missing $side stations"
            val supports = sideStations.count { it.role == WheelRole.SUPPORT }
            if (supports == 0) return "$side has no SUPPORT station"
            if (engine == EngineType.WHEEL && supports < 2) return "$side needs at least two independent SUPPORT wheels"
            if (engine == EngineType.WHEEL && sideStations.any { it.role != WheelRole.SUPPORT }) {
                return "WHEEL vehicles cannot declare guide stations"
            }
            if (engine == EngineType.TRACK && explicit) {
                if (sideStations.count { it.role == WheelRole.DRIVE_GUIDE } != 1) {
                    return "$side needs exactly one DRIVE_GUIDE station"
                }
                if (sideStations.count { it.role == WheelRole.IDLER_GUIDE } != 1) {
                    return "$side needs exactly one IDLER_GUIDE station"
                }
            }
            if (engine == EngineType.TRACK && sideStations.none { it.role == WheelRole.DRIVE_GUIDE }) {
                return "$side has no DRIVE_GUIDE station"
            }
            if (engine == EngineType.TRACK && sideStations.none { it.role == WheelRole.IDLER_GUIDE }) {
                return "$side has no IDLER_GUIDE station"
            }
        }
        return null
    }

    private fun buildSuspensionSides(stations: List<WheelStationSpec>): List<SideSuspensionSpec> =
        listOf(WheelSide.LEFT, WheelSide.RIGHT).mapNotNull { side ->
            val all = stations.filter { it.side == side }
            val support = all.filter { it.role == WheelRole.SUPPORT }
            if (all.isEmpty() || support.isEmpty()) return@mapNotNull null
            // One preprocessed rectangular bottom face per side. Guides only
            // animate: they cannot extend the flat footprint or set its height.
            val minX = support.minOf { it.center.x - it.halfWidth }
            val maxX = support.maxOf { it.center.x + it.halfWidth }
            val minZ = support.minOf { it.center.z - it.halfLength }
            val maxZ = support.maxOf { it.center.z + it.halfLength }
            val bottomY = support.minOf { it.center.y - it.contactRadius }
            SideSuspensionSpec(
                side = side,
                anchorX = (minX + maxX) * .5,
                bottomY = bottomY,
                centerZ = (minZ + maxZ) * .5,
                halfWidth = ((maxX - minX) * .5).coerceIn(.05, 2.0),
                halfLength = ((maxZ - minZ) * .5).coerceIn(.12, 8.0),
            )
        }

    private fun validStation(station: WheelStationSpec): Boolean =
        station.center.finite() && station.radius.isFinite() && station.halfWidth.isFinite() &&
            station.radius in .05..2.0 && station.contactRadius.isFinite() &&
            station.contactRadius in station.radius..2.0 && station.halfWidth in .05..2.0 &&
            station.halfLength in .05..8.0

    private fun validExtents(size: Vec3): Boolean =
        size.finite() && size.x > .05 && size.y > .05 && size.z > .05
}
