package com.atsuishio.superbwarfare.entity.vehicle.model

import java.util.regex.Pattern

/**
 * 仅用于数据（例如命中判定 OBB 的几何来源）的模型骨骼名前缀。
 *
 * 约定：主模型中以此前缀命名的骨骼及其子树**永不渲染**。客户端模型烘焙时会把它们保留为独立运行时
 * 骨骼（避免 cube 被静态合并进祖先骨骼的几何块），并在创建与每次姿态重置后强制隐藏；服务端骨架
 * 仍可读取这些骨骼的 cube 提供 OBB 几何（见 `docs/vehicle_bone_anchors.md`）。
 *
 * 因此不要把用于显示、动画、炮塔/炮管、摄像机或挂点的骨骼命名为 `obb_` 前缀。
 */
const val VEHICLE_OBB_BONE_PREFIX: String = "obb_"

/** 客户端烘焙时用于保留（随后隐藏）`obb_` 骨骼的全匹配正则，供 `BakerOptions` 使用。 */
val VEHICLE_OBB_BONE_PATTERN_REGEX: String = "^" + Pattern.quote(VEHICLE_OBB_BONE_PREFIX) + ".*"

/** 该骨骼名是否属于仅数据用途、永不渲染的 OBB 骨骼。 */
fun isVehicleObbBoneName(name: String): Boolean = name.startsWith(VEHICLE_OBB_BONE_PREFIX)
