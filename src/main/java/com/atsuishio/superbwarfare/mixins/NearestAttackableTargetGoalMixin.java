package com.atsuishio.superbwarfare.mixins;

import com.atsuishio.superbwarfare.entity.vehicle.remote.RemoteControl;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.target.NearestAttackableTargetGoal;
import net.minecraft.world.entity.ai.goal.target.TargetGoal;
import net.minecraft.world.entity.ai.targeting.TargetingConditions;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import javax.annotation.Nullable;
import java.util.function.Predicate;

@Mixin(NearestAttackableTargetGoal.class)
public abstract class NearestAttackableTargetGoalMixin extends TargetGoal {
    @Shadow
    @Final
    protected Class<?> targetType;

    @Shadow
    protected TargetingConditions targetConditions;

    @Shadow
    @Nullable
    protected LivingEntity target;

    @Unique
    private boolean superbwarfare$hasCustomSelector;

    protected NearestAttackableTargetGoalMixin(Mob mob, boolean mustSee) {
        super(mob, mustSee);
    }

    @Inject(method = "<init>(Lnet/minecraft/world/entity/Mob;Ljava/lang/Class;IZZLjava/util/function/Predicate;)V",
            at = @At("RETURN"))
    private void superbwarfare$recordSelector(Mob mob, Class<?> targetType, int randomInterval, boolean mustSee,
                                              boolean mustReach, @Nullable Predicate<LivingEntity> selector, CallbackInfo ci) {
        superbwarfare$hasCustomSelector = selector != null;
    }

    @Inject(method = "findTarget", at = @At("RETURN"))
    private void superbwarfare$considerOperatorBody(CallbackInfo ci) {
        // Custom selectors and goal subclasses can depend on the target being a Player.
        if (!getClass().equals(NearestAttackableTargetGoal.class) || superbwarfare$hasCustomSelector
                || (targetType != Player.class && targetType != ServerPlayer.class)) return;

        target = RemoteControl.selectPlayerOrBodyTarget(mob, targetConditions, getFollowDistance(), target);
    }
}
