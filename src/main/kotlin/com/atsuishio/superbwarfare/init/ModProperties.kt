package com.atsuishio.superbwarfare.init

import com.atsuishio.superbwarfare.Mod.Companion.loc
import com.atsuishio.superbwarfare.event.ClientEventHandler
import com.atsuishio.superbwarfare.tools.localPlayer
import com.atsuishio.superbwarfare.tools.tag
import net.minecraft.client.renderer.item.ItemProperties
import net.neoforged.api.distmarker.Dist
import net.neoforged.bus.api.SubscribeEvent
import net.neoforged.fml.common.EventBusSubscriber
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent

@EventBusSubscriber(Dist.CLIENT)
object ModProperties {
    @SubscribeEvent
    fun propertyOverrideRegistry(event: FMLClientSetupEvent) {
        event.enqueueWork {
            ItemProperties.register(ModItems.MONITOR.get(), loc("monitor_linked")) { _, _, holder, _ ->
                if (ClientEventHandler.hasRemoteBinding && (holder == null || holder === localPlayer)) 1f else 0f
            }
        }
        event.enqueueWork {
            ItemProperties.register(ModItems.ARMOR_PLATE.get(), loc("armor_plate_infinite")) { itemStack, _, _, _ ->
                if (itemStack.tag?.getBoolean("Infinite") == true) 1f else 0f
            }
        }

    }
}
