package com.atsuishio.superbwarfare.data.gun

import com.atsuishio.superbwarfare.serialization.decodeFromCompoundTag
import com.atsuishio.superbwarfare.serialization.encodeToCompoundTag
import com.atsuishio.superbwarfare.serialization.structured.StructuredUUID
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import net.minecraft.nbt.CompoundTag

/**
 * Snapshot of one gun's persisted state
 */
@Serializable
data class GunState(
    // ---- identity / baseline ----
    @SerialName("UUID")
    val uuid: StructuredUUID? = null,
    /** Manufacturing time in epoch milliseconds; zero means an older weapon with no recorded date. */
    @SerialName("CreatedTime")
    val createdTime: Long = 0,
    @SerialName("DefaultData")
    val defaultDataId: String = "",

    /** Cosmetic only; blank or an unknown id renders the default weapon texture. */
    @SerialName("Skin")
    val skinId: String = "",

    /**
     * Monotonic revision of the persisted state, advanced by `GunData.persist` whenever the content
     * actually changes.
     */
    @SerialName("Revision")
    val revision: Long = 0,

    // ---- structural: changing these can change computed gun properties ----
    @SerialName("Override")
    val override: String = "",

    @SerialName("SelectedAmmoType")
    val selectedAmmoType: Int = 0,

    /** `null` means the key is absent, i.e. "use the owning item's default fire mode". */
    @SerialName("SelectedFireMode")
    val selectedFireMode: Int? = null,

    @SerialName("Level")
    val level: Int = 0,

    @SerialName("Zooming")
    val zooming: Boolean = false,

    // ---- runtime state ----
    @SerialName("Ammo")
    val ammo: Int = 0,
    @SerialName("VirtualAmmo")
    val virtualAmmo: Int = 0,
    @SerialName("BackupAmmoCount")
    val backupAmmoCount: Int = 0,
    @SerialName("FireIndex")
    val fireIndex: Int = 0,
    @SerialName("BurstAmount")
    val burstAmount: Int = 0,
    @SerialName("Exp")
    val exp: Double = 0.0,
    @SerialName("IsEmpty")
    val isEmpty: Boolean = false,
    @SerialName("CloseHammer")
    val closeHammer: Boolean = false,
    @SerialName("CloseStrike")
    val closeStrike: Boolean = false,
    @SerialName("Stopped")
    val stopped: Boolean = false,
    @SerialName("ForceStop")
    val forceStop: Boolean = false,
    @SerialName("LoadIndex")
    val loadIndex: Int = 0,
    @SerialName("HoldOpen")
    val holdOpen: Boolean = false,
    @SerialName("HideBulletChain")
    val hideBulletChain: Boolean = true,
    @SerialName("Sensitivity")
    val sensitivity: Int = 0,
    @SerialName("Heat")
    val heat: Double = 0.0,
    @SerialName("HeatCooldownRemaining")
    val heatCooldownRemaining: Int = 0,
    @SerialName("ShootTimer")
    val shootTimer: Int = 0,
    @SerialName("OverHeat")
    val overHeat: Boolean = false,
    @SerialName("weaponPitch")
    val weaponPitch: Double = 0.0,
    @SerialName("weaponYaw")
    val weaponYaw: Double = 0.0,

    // ---- reload / bolt / charge ----
    @SerialName("ReloadState")
    val reloadState: Int = 0,
    @SerialName("ReloadStage")
    val reloadStage: Int = 0,
    @SerialName("ReloadTime")
    val reloadTime: Int = 0,
    @SerialName("ReloadTotalTime")
    val reloadTotalTime: Int = 0,
    @SerialName("PrepareTime")
    val prepareTime: Int = 0,
    @SerialName("PrepareLoadTime")
    val prepareLoadTime: Int = 0,
    @SerialName("IterativeLoadTime")
    val iterativeLoadTime: Int = 0,
    @SerialName("FinishTime")
    val finishTime: Int = 0,
    @SerialName("ReloadFinishTotalTime")
    val reloadFinishTotalTime: Int = 0,
    @SerialName("StartReload")
    val startReload: Boolean = false,
    @SerialName("StartSingleReload")
    val startSingleReload: Boolean = false,
    @SerialName("StartStage3Forcefully")
    val startStage3Forcefully: Boolean = false,
    @SerialName("NeedBoltAction")
    val needBoltAction: Boolean = false,
    @SerialName("BoltActionTimeTime")
    val boltActionTime: Int = 0,
    @SerialName("BoltActionTotalTime")
    val boltActionTotalTime: Int = 0,
    @SerialName("ChargeTime")
    val chargeTime: Int = 0,
    @SerialName("StartCharge")
    val startCharge: Boolean = false,

    // ---- 主/副武器切换----
    /**
     * 当前操控的是哪一把枪：空 = 主武器，否则是副武器所在的 `AttachmentType` 枚举名（如 `"SUBWEAPON"`）
     */
    @SerialName("ActiveSlot")
    val activeSlot: String = "",

    /**
     * [activeSlot] 指向的那把副武器**所属宿主枪**的 UUID
     */
    @SerialName("ActiveOwner")
    val activeOwner: String = "",

    @SerialName("FlashlightOn")
    val flashlightOn: Boolean = false,

    @SerialName("FlashlightMode")
    val flashlightMode: Int? = null,
) {
    internal fun withShotHeat(added: Double, delay: Int): GunState {
        val nextHeat = (heat + added).coerceAtLeast(0.0)
        val remaining = if (nextHeat > 0.0) delay.coerceAtLeast(0) else 0
        if (nextHeat == heat && remaining == heatCooldownRemaining) return this
        return copy(heat = nextHeat, heatCooldownRemaining = remaining)
    }

    internal fun coolHeat(ticks: Int, coolingPerTick: Double): GunState {
        if (ticks <= 0 || (heat == 0.0 && !overHeat && heatCooldownRemaining == 0)) return this
        // ActionTickClock 可能一次推进多个 tick，只有跨过延迟的部分参与散热
        val waiting = minOf(ticks, heatCooldownRemaining)
        val remaining = heatCooldownRemaining - waiting
        val nextHeat = (heat - coolingPerTick * (ticks - waiting)).coerceAtLeast(0.0)
        val stillOverheated = overHeat && nextHeat >= 80.0
        if (nextHeat == heat && remaining == heatCooldownRemaining && stillOverheated == overHeat) return this
        return copy(heat = nextHeat, heatCooldownRemaining = remaining, overHeat = stillOverheated)
    }

    data class Structural(
        val override: String,
        val defaultDataId: String,
        val selectedAmmoType: Int,
        val selectedFireMode: Int?,
        val level: Int,
        val ammo: Int,
        val virtualAmmo: Int,
        val zooming: Boolean,
        val flashlightOn: Boolean,
        val flashlightMode: Int?,
    )

    /** Read-only view of the fields that can invalidate the PMC cache; see [Structural]. */
    val structural: Structural
        get() = Structural(
            override, defaultDataId, selectedAmmoType, selectedFireMode, level, ammo, virtualAmmo, zooming,
            flashlightOn, flashlightMode,
        )

    /**
     * Whether going from [other] to this state can change computed gun properties, i.e. whether the PMC
     * cache has to be rebuilt. [equals] only answers "did anything change at all".
     */
    fun structurallyDiffersFrom(other: GunState) = structural != other.structural

    /**
     * Writes this state into [tag], which is expected to be the live `GunData` sub-compound that also
     * carries the still tag-backed sections.
     */
    fun writeInto(tag: CompoundTag) {
        val encoded = encodeToCompoundTag(serializer(), this, encodeDefaults = false)

        locked(tag) {
            for (key in SERIALIZED_KEYS) {
                val value = encoded.get(key)
                if (value == null) {
                    tag.remove(key)
                } else if (tag.get(key) != value) {
                    tag.put(key, value)
                }
            }
        }
    }

    companion object {
        /** A fresh gun's state, all keys absent. */
        @JvmField
        val EMPTY: GunState = GunState()

        /** Identity key inside the gun tag, written by `GunItem.init` through [GunData.update]. */
        const val KEY_UUID: String = "UUID"

        /** [defaultDataId] key inside the gun tag; also written by pre-construction stack stamping. */
        const val KEY_DEFAULT_DATA: String = "DefaultData"

        /** [revision] key inside the gun tag. */
        const val KEY_REVISION: String = "Revision"

        /** [GunData]'s root key inside the item's custom data. */
        const val KEY_GUN_DATA: String = "GunData"

        /**
         * Whether [candidate] is a newer revision than [current].
         */
        @JvmStatic
        fun isNewerRevision(candidate: Long, current: Long): Boolean =
            candidate != current && candidate - current > 0

        /**
         * Serial names of every modelled field, taken from the serializer descriptor so they cannot drift
         * from the [SerialName] annotations above.
         */
        private val SERIALIZED_KEYS: Array<String> = serializer().descriptor.let { descriptor ->
            Array(descriptor.elementsCount) { descriptor.getElementName(it) }
        }

        /**
         * Runs [block] while holding the lock that guards the state entries of [tag].
         */
        fun <T> locked(tag: CompoundTag, block: () -> T): T = synchronized(tag, block)

        /** Reads a state out of its serialized form; missing keys fall back to the field defaults. */
        @JvmStatic
        fun fromTag(tag: CompoundTag): GunState = locked(tag) { decodeFromCompoundTag(serializer(), tag) }
    }
}
