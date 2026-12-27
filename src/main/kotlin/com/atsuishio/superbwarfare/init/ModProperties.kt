package com.atsuishio.superbwarfare.init

import com.atsuishio.superbwarfare.Mod.Companion.loc
import com.atsuishio.superbwarfare.capability.living.RadiationCapability
import com.atsuishio.superbwarfare.event.ClientEventHandler
import com.atsuishio.superbwarfare.item.misc.MonitorItem
import com.atsuishio.superbwarfare.tools.localPlayer
import com.atsuishio.superbwarfare.tools.tag
import net.minecraft.client.renderer.item.ItemProperties
import net.neoforged.api.distmarker.Dist
import kotlin.math.roundToInt
import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.fml.common.EventBusSubscriber
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent

@EventBusSubscriber(Dist.CLIENT)
object ModProperties {
    @SubscribeEvent
    fun propertyOverrideRegistry(event: FMLClientSetupEvent) {
        event.enqueueWork {
            ItemProperties.register(ModItems.MONITOR.get(), loc("monitor_linked")) { stack, _, holder, _ ->
                val monitorId = MonitorItem.bindingId(stack)
                if (monitorId in ClientEventHandler.linkedMonitorIds && (holder == null || holder === localPlayer)) 1f else 0f
            }
        }
        event.enqueueWork {
            ItemProperties.register(ModItems.ARMOR_PLATE.get(), loc("armor_plate_infinite")) { itemStack, _, _, _ ->
                if (itemStack.tag?.getBoolean("Infinite") == true) 1f else 0f
            }
        }
        event.enqueueWork {
            ItemProperties.register(ModItems.GEIGER_COUNTER.get(), loc("radiation")) { _, _, holder, _ ->
                if (holder == null) 0f else RadiationCapability.getDosage(holder).roundToInt().toFloat()
            }
        }
    }
}
