function transformCustomModelPart(vehicle, model, poseStack, entityYaw, partialTicks, renderer) {
    const charge = model.getBone("move_charge")
    const energy = vehicle.getChargeProgress()
    if (charge != null) charge.zScale = energy

    for (let i = 1; i <= 7; i++) {
        let visible = energy >= (i / 7.0)

        let lightBone = `move_light_on${i}`
        let bone = model.getBone(lightBone)

        if (bone != null) {
            bone.visible = visible
        }

        let offBone = `move_light_off${i}`
        let off = model.getBone(offBone)

        if (off != null) {
            off.visible = !visible
        }
    }
}
