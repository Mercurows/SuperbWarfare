package com.atsuishio.superbwarfare.mixins;

import com.atsuishio.superbwarfare.client.camera.VehicleBoneCamera;
import com.atsuishio.superbwarfare.client.gun.GravityBeam;
import com.atsuishio.superbwarfare.client.lighting.GunMuzzleLightRenderer;
import com.atsuishio.superbwarfare.client.overlay.FlashbangOverlay;
import com.atsuishio.superbwarfare.client.renderer.gun.BladeTrailRenderer;
import com.atsuishio.superbwarfare.client.renderer.projectile.SwordWaveRenderer;
import com.atsuishio.superbwarfare.client.renderer.scope.ScopeLensPostProcessor;
import com.atsuishio.superbwarfare.client.renderer.scope.ScopeThermalRenderer;
import com.atsuishio.superbwarfare.client.renderer.special.ExplosionParticleRenderer;
import com.atsuishio.superbwarfare.client.renderer.special.NuclearExplosionRenderer;
import com.atsuishio.superbwarfare.compat.shader.ShaderCompat;
import com.atsuishio.superbwarfare.config.client.ControlConfig;
import com.atsuishio.superbwarfare.config.client.DisplayConfig;
import com.atsuishio.superbwarfare.data.vehicle.VehicleData;
import com.atsuishio.superbwarfare.data.vehicle.subdata.VehicleType;
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.atsuishio.superbwarfare.event.ClientEventHandler;
import com.atsuishio.superbwarfare.init.ModMobEffects;
import com.atsuishio.superbwarfare.init.ModTags;
import com.atsuishio.superbwarfare.item.gun.GunItem;
import com.atsuishio.superbwarfare.physics.air.AttitudeIndicators;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.Camera;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GameRenderer.class)
public class GameRendererMixin {

    @Inject(method = "renderLevel", at = @At("HEAD"))
    private void superbWarfare$beginScopeFrame(float partialTicks, long finishTime, PoseStack poseStack, CallbackInfo ci) {
        GravityBeam.beginFrame();
        SwordWaveRenderer.beginFrame();
        BladeTrailRenderer.beginFrame();
        ExplosionParticleRenderer.beginFrame();
        GunMuzzleLightRenderer.beginFrame();
        ScopeLensPostProcessor.beginFrame();
        ScopeThermalRenderer.beginFrame();
        VehicleBoneCamera.clearFrame();
    }

    // Iris has completed its composite at this point; its final colour-space conversion is later.
    @Inject(method = "renderLevel", at = @At(value = "INVOKE", target = "Lnet/minecraft/util/profiling/ProfilerFiller;popPush(Ljava/lang/String;)V", ordinal = 2))
    private void superbWarfare$renderScopeLenses(float partialTicks, long finishTime, PoseStack poseStack, CallbackInfo ci) {
        SwordWaveRenderer.renderAfterComposite();
        ExplosionParticleRenderer.renderAfterComposite();
        NuclearExplosionRenderer.render(partialTicks);
        GravityBeam.renderAfterComposite();
        ScopeThermalRenderer.captureWorldDepth();
        if (ShaderCompat.isShaderPackActive()) ScopeThermalRenderer.renderFullScreen();
        ScopeLensPostProcessor.render();
        BladeTrailRenderer.renderAfterComposite();
    }

    // Vanilla renders hands after the world; Iris renders them before its composite.
    @Inject(method = "renderLevel", at = @At("RETURN"))
    private void superbWarfare$renderVanillaThermalScopes(float partialTicks, long finishTime, PoseStack poseStack, CallbackInfo ci) {
        if (!ShaderCompat.isShaderPackActive()) ScopeThermalRenderer.renderFullScreen();
        ScopeLensPostProcessor.render();
        FlashbangOverlay.finishWorldFrame(partialTicks);
    }

    @Inject(method = "bobView(Lcom/mojang/blaze3d/vertex/PoseStack;F)V", at = @At("HEAD"), cancellable = true)
    public void bobView(PoseStack p_109139_, float p_109140_, CallbackInfo ci) {
        Minecraft mc = Minecraft.getInstance();
        Player player = mc.player;
        if (player != null) {
            ItemStack stack = player.getMainHandItem();
            if (GunItem.isHeldWeapon(stack) && Minecraft.getInstance().options.getCameraType() == CameraType.FIRST_PERSON) {
                ci.cancel();
            }
        }
    }

    // From Immersive_Aircraft
    @Shadow
    @Final
    private Camera mainCamera;

    @Unique
    private float superbWarfare$lastScreenRoll = 0f;

    @SuppressWarnings("ConstantValue")
    @Inject(method = "renderLevel", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Camera;setup(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/world/entity/Entity;ZZF)V", shift = At.Shift.AFTER))
    public void superbWarfare$renderWorld(float tickDelta, long limitTime, PoseStack matrices, CallbackInfo ci) {
        Entity entity = mainCamera.getEntity();
        // Only a successfully resolved bone camera suppresses the ordinary eye correction.
        if (VehicleBoneCamera.activeThisFrame) {
            return;
        }

        matrices.mulPose(Axis.ZP.rotationDegrees(ClientEventHandler.cameraRoll));

        if (entity instanceof Player player && !player.isSpectator() && player.hasEffect(ModMobEffects.SHOCK.get())) {
            float shakeStrength = (float) DisplayConfig.SHOCK_SCREEN_SHAKE.get() / 100.0f;
            if (shakeStrength <= 0.0f) return;
            matrices.mulPose(Axis.ZP.rotationDegrees((float) Mth.nextDouble(RandomSource.create(), 8, 12) * shakeStrength));
        }

        if (entity != null && entity.getRootVehicle() instanceof VehicleEntity vehicle) {
            var seats = VehicleData.compute(vehicle).seats();
            int index = vehicle.getSeatIndex(entity);
            if (index < 0 || index >= seats.size()) {
                superbWarfare$lastScreenRoll = 0f;
                return;
            }
            var seat = seats.get(index);

            boolean isAirVehicle = vehicle.getVehicleType() == VehicleType.AIRPLANE
                    || vehicle.getVehicleType() == VehicleType.HELICOPTER;
            boolean firstOrZoom = !mainCamera.isDetached() || ClientEventHandler.zoomVehicle;
            boolean allow1pRoll = !isAirVehicle || ControlConfig.AIRCRAFT_CAMERA_ROLL_1P.get();
            boolean allow3pRoll = isAirVehicle
                    && mainCamera.isDetached()
                    && !ClientEventHandler.zoomVehicle
                    && vehicle.useAircraftCamera(index)
                    && ControlConfig.AIRCRAFT_CAMERA_ROLL_3P.get()
                    && !(entity instanceof Player player && ClientEventHandler.isNacelleCam(player));

            if ((firstOrZoom && allow1pRoll) || allow3pRoll) {
                Quaternionf physicsQ = vehicle.getPhysicsQuaternion(tickDelta);
                if (physicsQ != null) {
                    Vector3f look = mainCamera.getLookVector();
                    float screenRoll = AttitudeIndicators.INSTANCE.cameraScreenRollDegrees(
                            physicsQ,
                            new Vec3(look.x(), look.y(), look.z()),
                            superbWarfare$lastScreenRoll
                    );
                    superbWarfare$lastScreenRoll = screenRoll;
                    matrices.mulPose(Axis.ZP.rotationDegrees(screenRoll));
                } else {
                    // rotate camera
                    float a = Mth.wrapDegrees(mainCamera.getYRot() - Mth.lerp(tickDelta, vehicle.yRotO, vehicle.getYRot()));

                    float r = (Mth.abs(a) - 90f) / 90f;
                    float r2;
                    if (Mth.abs(a) <= 90f) {
                        r2 = a / 90f;
                    } else {
                        if (a < 0) {
                            r2 = -(180f + a) / 90f;
                        } else {
                            r2 = (180f - a) / 90f;
                        }
                    }

                    float legacyRoll = -r * vehicle.getRoll(tickDelta) - r2 * vehicle.getViewXRot(tickDelta);
                    superbWarfare$lastScreenRoll = legacyRoll;
                    matrices.mulPose(Axis.ZP.rotationDegrees(legacyRoll));
                }
            } else {
                superbWarfare$lastScreenRoll = 0f;
            }

            if (firstOrZoom) {
                // fetch eye offset (the actual bone-camera path returned above)
                float eye = entity.getEyeHeight();

                // transform eye offset to match aircraft rotation
                Vector3f offset = new Vector3f(0, -eye, 0);
                Quaternionf quaternion = Axis.XP.rotationDegrees(0.0f);
                quaternion.mul(Axis.YP.rotationDegrees(-vehicle.getViewYRot(tickDelta)));
                quaternion.mul(Axis.XP.rotationDegrees(vehicle.getViewXRot(tickDelta)));
                quaternion.mul(Axis.ZP.rotationDegrees(vehicle.getRoll(tickDelta)));
                offset.rotate(quaternion);

                // apply camera offset
                matrices.mulPose(Axis.XP.rotationDegrees(mainCamera.getXRot()));
                matrices.mulPose(Axis.YP.rotationDegrees(mainCamera.getYRot() + 180.0f));
                matrices.translate(offset.x(), offset.y() + eye, offset.z());
                matrices.mulPose(Axis.YP.rotationDegrees(-mainCamera.getYRot() - 180.0f));
                matrices.mulPose(Axis.XP.rotationDegrees(-mainCamera.getXRot()));
            }
        } else {
            superbWarfare$lastScreenRoll = 0f;
        }
    }

    @Inject(method = "renderLevel",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/LevelRenderer;prepareCullFrustum(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/world/phys/Vec3;Lorg/joml/Matrix4f;)V",
                    shift = At.Shift.BEFORE))
    private void superbWarfare$applyBoneCameraOrientation(float partialTicks, long finishTime, PoseStack poseStack, CallbackInfo ci) {
        VehicleBoneCamera.applyViewCorrection(poseStack, mainCamera);
    }

    @Inject(method = "renderLevel",
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/client/renderer/LevelRenderer;prepareCullFrustum(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/world/phys/Vec3;Lorg/joml/Matrix4f;)V",
                    shift = At.Shift.BEFORE))
    private void superbWarfare$applyGunCameraAnimation(float partialTicks, long finishTime, PoseStack poseStack, CallbackInfo ci) {
        if (VehicleBoneCamera.activeThisFrame) {
            return;
        }

        Quaternionf rotation = ClientEventHandler.firstPersonCameraRotation();
        if (rotation == null) {
            return;
        }

        poseStack.mulPose(rotation);
        RenderSystem.setInverseViewRotationMatrix(new Matrix3f(poseStack.last().normal()).invert());
    }

    @Inject(method = "bobHurt", at = @At("HEAD"), cancellable = true)
    private void bobHurt(PoseStack pMatrixStack, float pPartialTicks, CallbackInfo ci) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.getCameraEntity() instanceof LivingEntity living) {
            var source = living.getLastDamageSource();
            if (source != null && source.is(ModTags.DamageTypes.NO_HURT_EFFECT)) {
                ci.cancel();
            }
        }
    }
}
