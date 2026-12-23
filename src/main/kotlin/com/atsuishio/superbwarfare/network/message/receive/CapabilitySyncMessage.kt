package com.atsuishio.superbwarfare.network.message.receive

import com.atsuishio.superbwarfare.capability.sync.CapabilitySync
import com.atsuishio.superbwarfare.ksp.annotation.RegisterPacket
import com.atsuishio.superbwarfare.network.ClientPacketPayload
import com.atsuishio.superbwarfare.network.PayloadContext
import com.atsuishio.superbwarfare.serialization.kserializer.SerializedResourceLocation
import com.atsuishio.superbwarfare.tools.clientLevel
import kotlinx.serialization.Serializable

/**
 * 通用 Capability 同步包，由 [CapabilitySync] 统一发送。
 *
 * 一个包承载同一实体、同一同步目标下的所有 capability，因此新增自动同步的 capability
 * 不需要再新增包类型。
 *
 * 条目数据由各个 capability 独立编码，外层包统一由 Kotlin 序列化。
 */
@RegisterPacket
@Serializable
class CapabilitySyncMessage(
    private val entity: Int,
    private val full: Boolean,
    private val entries: List<Entry>,
) : ClientPacketPayload() {

    /** 单个 capability 的同步条目：id 与已经编码好的数据 */
    @Serializable
    class Entry(val id: SerializedResourceLocation, val data: ByteArray)

    override fun PayloadContext.handler() {
        val target = clientLevel?.getEntity(entity) ?: return

        for (entry in entries) {
            CapabilitySync.apply(target, entry.id, entry.data, full)
        }
    }
}
