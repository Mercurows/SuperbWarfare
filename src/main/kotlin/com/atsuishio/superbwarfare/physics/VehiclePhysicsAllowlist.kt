package com.atsuishio.superbwarfare.physics

/**
 * 全载具物理准入与动力学模型注册表（覆盖全部 44 款正式载具：
 * 履带、轮式/轮椅/便携装配台、直升机、固定翼、无人机、飞艇、船舰与固定/牵引炮台）。
 *
 * 原 [GroundVehicleAllowlist] 作为兼容别名保留，地面轮式/履带专属筛选请调用 [isGroundModel]。
 */
internal object VehiclePhysicsAllowlist {
    /** 注册到 Spark/Bullet 多体物理的载具动力学模型分类。 */
    enum class Model {
        WHEEL_JOINT,
        TRACK_RUN,
        HELICOPTER_MULTIBODY,
        FIXED_WING_MULTIBODY,
        DRONE_MULTIBODY,
        AIRSHIP_MULTIBODY,
        SHIP_MULTIBODY,
        STATIC_TURRET,
    }

    private val enabled = linkedMapOf<String, Model>(
        // 地面履带车 (8)
        "superbwarfare:ztz_99a" to Model.TRACK_RUN,
        "superbwarfare:bmp_2" to Model.TRACK_RUN,
        "superbwarfare:bradley" to Model.TRACK_RUN,
        "superbwarfare:m_1a_2" to Model.TRACK_RUN,
        "superbwarfare:plz_05" to Model.TRACK_RUN,
        "superbwarfare:prism_tank" to Model.TRACK_RUN,
        "superbwarfare:t_90a" to Model.TRACK_RUN,
        "superbwarfare:yx_100" to Model.TRACK_RUN,
        // 地面轮式车、轮椅与便携载具装配台 (11)
        "superbwarfare:lav_150" to Model.WHEEL_JOINT,
        "superbwarfare:lav_25" to Model.WHEEL_JOINT,
        "superbwarfare:lav_ad" to Model.WHEEL_JOINT,
        "superbwarfare:sodayo_pick_up" to Model.WHEEL_JOINT,
        "superbwarfare:sodayo_pick_up_hmg" to Model.WHEEL_JOINT,
        "superbwarfare:sodayo_pick_up_tow" to Model.WHEEL_JOINT,
        "superbwarfare:sodayo_pick_up_rocket" to Model.WHEEL_JOINT,
        "superbwarfare:truck" to Model.WHEEL_JOINT,
        "superbwarfare:fh_77bw" to Model.WHEEL_JOINT,
        "superbwarfare:wheel_chair" to Model.WHEEL_JOINT,
        "superbwarfare:vehicle_assembling_table" to Model.WHEEL_JOINT,
        // 空中载具：直升机 (2)
        "superbwarfare:ah_6" to Model.HELICOPTER_MULTIBODY,
        "superbwarfare:mi_28" to Model.HELICOPTER_MULTIBODY,
        // 空中载具：固定翼与超轻机 (5)
        "superbwarfare:a_10a" to Model.FIXED_WING_MULTIBODY,
        "superbwarfare:ac_130h" to Model.FIXED_WING_MULTIBODY,
        "superbwarfare:ju_87" to Model.FIXED_WING_MULTIBODY,
        "superbwarfare:kv_16" to Model.FIXED_WING_MULTIBODY,
        "superbwarfare:tom_6" to Model.FIXED_WING_MULTIBODY,
        // 空中载具：遥控四旋翼与 FPV 穿越机 (2)
        "superbwarfare:drone" to Model.DRONE_MULTIBODY,
        "superbwarfare:fpv_drone" to Model.DRONE_MULTIBODY,
        // 空中载具：浮空飞艇 (3)
        "superbwarfare:kirov" to Model.AIRSHIP_MULTIBODY,
        "superbwarfare:happiest_ghast" to Model.AIRSHIP_MULTIBODY,
        "superbwarfare:air_sheep" to Model.AIRSHIP_MULTIBODY,
        // 水面舰艇 (2)
        "superbwarfare:speedboat" to Model.SHIP_MULTIBODY,
        "superbwarfare:tiny_speedboat" to Model.SHIP_MULTIBODY,
        // 固定炮台、防空塔与牵引火炮 (10)
        "superbwarfare:annihilator" to Model.STATIC_TURRET,
        "superbwarfare:bl_132" to Model.STATIC_TURRET,
        "superbwarfare:mle_1934" to Model.STATIC_TURRET,
        "superbwarfare:mk_42" to Model.STATIC_TURRET,
        "superbwarfare:hpj_11" to Model.STATIC_TURRET,
        "superbwarfare:waveforce_tower" to Model.STATIC_TURRET,
        "superbwarfare:laser_tower" to Model.STATIC_TURRET,
        "superbwarfare:tow" to Model.STATIC_TURRET,
        "superbwarfare:mortar" to Model.STATIC_TURRET,
        "superbwarfare:type_63" to Model.STATIC_TURRET,
    )

    fun contains(id: String): Boolean = id in enabled

    fun modelOf(id: String): Model = enabled[id] ?: Model.WHEEL_JOINT

    fun isGroundModel(model: Model): Boolean = model == Model.WHEEL_JOINT || model == Model.TRACK_RUN

    fun isAirModel(model: Model): Boolean =
        model == Model.HELICOPTER_MULTIBODY ||
            model == Model.FIXED_WING_MULTIBODY ||
            model == Model.DRONE_MULTIBODY ||
            model == Model.AIRSHIP_MULTIBODY

    fun isShipModel(model: Model): Boolean = model == Model.SHIP_MULTIBODY

    fun isStaticTurretModel(model: Model): Boolean = model == Model.STATIC_TURRET

    fun isGroundRegistered(id: String): Boolean = enabled[id]?.let(::isGroundModel) == true

    fun isAirRegistered(id: String): Boolean = enabled[id]?.let(::isAirModel) == true

    fun isShipRegistered(id: String): Boolean = enabled[id]?.let(::isShipModel) == true

    fun isStaticTurretRegistered(id: String): Boolean = enabled[id]?.let(::isStaticTurretModel) == true

    fun enabledIds(): Set<String> = enabled.keys
}
