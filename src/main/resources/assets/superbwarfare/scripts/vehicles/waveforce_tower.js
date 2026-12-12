function transformCustomModelPart(vehicle, model, poseStack, entityYaw, partialTicks, renderer) {
    const JsMath = this.JsMath

    let charge = model.getBone("move_charge")
    let energy = vehicle.chargeProgress
    let energyRate0 = renderer.getEnergy0()
    charge.zScale = JsMath.lerp(partialTicks, energyRate0, energy)
    renderer.setEnergy0(energy)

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
