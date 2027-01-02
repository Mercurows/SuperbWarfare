package com.atsuishio.superbwarfare.mixins;

import com.atsuishio.superbwarfare.entity.mixin.ExplosionAccess;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.level.Explosion;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

/**
 * Implements ExplosionAccess to expose the explosion radius field
 * to both client and server code without reflection.
 */
@Mixin(Explosion.class)
public abstract class ExplosionMixin implements ExplosionAccess {

    @Shadow
    @Final
    private float radius;

    @Shadow @Final
    private DamageSource damageSource;

    @Unique
    @Override
    public DamageSource superbwarfare$getDamageSource() {
        return this.damageSource;
    }

    @Unique
    @Override
    public float superbwarfare$getRadius() {
        return this.radius;
    }
}
