function transformCustomModelPart(vehicle, model, poseStack, entityYaw, partialTicks, renderer) {
    const root = model.getBone("root")
    if (vehicle.isWreck()) return

    const propeller = model.getBone("move_propeller")
    if (propeller != null && !vehicle.isPropellerDamaged("move_propeller")) {
        propeller.rotation.rotateZ(this.JsMath.lerp(partialTicks, vehicle.propellerRotO, vehicle.propellerRot))
    }
}
