package com.atsuishio.superbwarfare.client.renderer.entity

import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity
import net.minecraft.client.renderer.entity.EntityRendererProvider

open class BasicAutoAimableRenderer(manager: EntityRendererProvider.Context) : GeoVehicleRenderer<VehicleEntity>(manager)