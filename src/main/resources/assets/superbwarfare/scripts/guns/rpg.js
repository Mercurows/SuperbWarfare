function transformCustomModelPart(stack, model, transformType, partialTick, renderer) {
    const projectile = model.getBone("projectile")
    if (projectile == null) {
        return
    }

    // 装填时由动画控制弹头，切枪中断后重新按实际弹量显示
    projectile.visible = renderer.scriptAmmo(stack) > 0 || renderer.scriptReloading(stack)
}
