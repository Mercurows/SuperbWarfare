package com.atsuishio.superbwarfare.mixins;

import com.atsuishio.superbwarfare.client.camera.VehicleBoneCamera;
import com.atsuishio.superbwarfare.entity.vehicle.base.VehicleEntity;
import com.atsuishio.superbwarfare.entity.vehicle.utils.DeckPresentation;
import com.atsuishio.superbwarfare.event.ClientEventHandler;
import com.atsuishio.superbwarfare.item.gun.GunItem;
import net.minecraft.client.Camera;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.BlockGetter;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import static com.atsuishio.superbwarfare.event.ClientEventHandler.zoomTime;

@Mixin(Camera.class)
public abstract class CameraMixin {

    @Shadow
    private float roll;

    @Shadow
    protected abstract void setRotation(float yaw, float pitch, float roll);

    @Shadow(aliases = "Lnet/minecraft/client/Camera;setPosition(DDD)V")
    protected abstract void setPosition(double p_90585_, double p_90586_, double p_90587_);

    @Shadow
    @Final
    private Quaternionf rotation;

    @Shadow
    @Final
    private Vector3f forwards;

    @Shadow
    @Final
    private Vector3f up;

    @Shadow
    @Final
    private Vector3f left;

    @Shadow
    private float xRot;

    @Shadow
    private float yRot;

    @Inject(at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Camera;setRotation(FFF)V", ordinal = 0),
            method = "setup(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/world/entity/Entity;ZZF)V",
            cancellable = true)
    private void onSetup(BlockGetter level, Entity entity, boolean detached, boolean mirrored, float partialTicks, CallbackInfo info) {
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer player = mc.player;

        if (player != null) {
            if (player.getVehicle() instanceof VehicleEntity vehicle) {
                boolean zoom = ClientEventHandler.zoomVehicle;
                boolean firstPerson = mc.options.getCameraType() == CameraType.FIRST_PERSON;

                if (VehicleBoneCamera.shouldNailThirdPersonCamera(vehicle, player)) {
                    VehicleBoneCamera.RigidView view =
                            VehicleBoneCamera.resolveThirdPerson(vehicle, vehicle.getSeatIndex(player), partialTicks);
                    if (view != null) {
                        setPosition(view.getPosition().x, view.getPosition().y, view.getPosition().z);
                        superbWarfare$applyRigidOrientation(view);
                        VehicleBoneCamera.markActive();
                        info.cancel();
                        return;
                    }
                }

                if (VehicleBoneCamera.shouldNailCamera(vehicle, player)) {
                    VehicleBoneCamera.RigidView view =
                            VehicleBoneCamera.resolve(vehicle, vehicle.getSeatIndex(player), partialTicks, zoom);
                    if (view != null) {
                        setPosition(view.getPosition().x, view.getPosition().y, view.getPosition().z);
                        superbWarfare$applyRigidOrientation(view);
                        VehicleBoneCamera.markActive();
                        info.cancel();
                        return;
                    }
                }

                var rotation = vehicle.getCameraRotation(partialTicks, player, zoom, firstPerson);
                if (rotation != null) {
                    setRotation(rotation.x, rotation.y, 0F);
                }
                var position = vehicle.getCameraPosition(partialTicks, player, zoom, firstPerson);
                if (position != null) {
                    setPosition(position.x, position.y, position.z);
                } else if (rotation != null) {
                    // 未配骨骼相机的固定翼/载具第三人称：不能跳过基准位置更新，否则相机原点滞留在上一帧导致错位。
                    var smoothPos = com.atsuishio.superbwarfare.physics.VehiclePhysics.interpolatedWorldPosition(vehicle, partialTicks);
                    double eyeY = Mth.lerp(partialTicks, entity.yo, entity.getY()) + entity.getEyeHeight();
                    double vehicleY = Mth.lerp(partialTicks, vehicle.yo, vehicle.getY());
                    double baseY = vehicle.level().isClientSide ? smoothPos.y + Math.max(0.0, eyeY - vehicleY) : eyeY;
                    setPosition(smoothPos.x, baseY, smoothPos.z);
                    // 只接管了朝向，下面的 cancel 会跳过原版第三人称处理和 TAIL 偏移。
                    if (detached && !firstPerson && !zoom) {
                        if (mirrored) setRotation(rotation.x + 180.0F, -rotation.y, 0F);
                        superbWarfare$applySeatOffset(vehicle, player);
                    }
                }

                if (rotation != null || position != null) {
                    info.cancel();
                }
            }
        }
    }

    /**
     * 未显式接管旋转/位置的常规第三人称自由视角：将乘客基准眼位与 60 Hz 物理快照时间轴同源对齐，
     * 消除原版 20 Hz `player.xo -> player.x` 线性插值与车体渲染模型之间的相位错位和闪回。
     */
    @Inject(
            method = "setup(Lnet/minecraft/world/level/BlockGetter;Lnet/minecraft/world/entity/Entity;ZZF)V",
            at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Camera;setPosition(DDD)V", ordinal = 0, shift = At.Shift.AFTER)
    )
    private void superbWarfare$alignManagedVehiclePassengerEye(BlockGetter level, Entity entity, boolean detached, boolean mirrored, float partialTicks, CallbackInfo ci) {
        if (entity instanceof LocalPlayer player && !player.isPassenger()) {
            var view = DeckPresentation.localView(player, partialTicks);
            if (view != null) {
                double eyeHeight = ((Camera) (Object) this).getPosition().y - Mth.lerp((double) partialTicks, player.yo, player.getY());
                var feet = view.getFeet();
                setRotation(view.getYaw(), xRot, roll);
                setPosition(feet.x, feet.y + eyeHeight, feet.z);
            }
            return;
        }
        if (entity != null && entity.getVehicle() instanceof VehicleEntity vehicle) {
            var smoothEye = vehicle.getInterpolatedPassengerEyePosition(entity, partialTicks);
            if (smoothEye != null) {
                setPosition(smoothEye.x, smoothEye.y, smoothEye.z);
            }
        }
    }

    @Unique
    private void superbWarfare$applyRigidOrientation(VehicleBoneCamera.RigidView view) {
        view.writeCameraRotation(this.rotation);
        this.forwards.set(0.0f, 0.0f, -1.0f).rotate(this.rotation);
        this.up.set(0.0f, 1.0f, 0.0f).rotate(this.rotation);
        this.left.set(-1.0f, 0.0f, 0.0f).rotate(this.rotation);

        // 兼容仍然读取 xRot/yRot 的旧代码：只由前向量反推 pitch/yaw（无滚转分量），不参与真实渲染朝向
        float fx = this.forwards.x();
        float fy = this.forwards.y();
        float fz = this.forwards.z();
        this.yRot = (float) Math.toDegrees(Math.atan2(-fx, fz));
        this.xRot = (float) Math.toDegrees(-Math.asin(Mth.clamp(fy, -1.0f, 1.0f)));
    }

    @Inject(method = "setup", at = @At("TAIL"))
    public void superbWarfare$setup(BlockGetter area, Entity entity, boolean thirdPerson, boolean inverseView,
                                    float tickDelta, CallbackInfo ci) {
        if (Minecraft.getInstance().options.getCameraType() == CameraType.THIRD_PERSON_BACK
                && entity instanceof Player player
                && GunItem.isHeldWeapon(player.getMainHandItem())
                && zoomTime > 0
        ) {
            double zoom = ClientEventHandler.aimingProgress(zoomTime);
            superbWarfare$move(-superbWarfare$getMaxZoom(-2.9 * zoom), 0, -ClientEventHandler.cameraLocation * zoom);
            return;
        }

        if (!thirdPerson || !(entity.getVehicle() instanceof VehicleEntity vehicle)) return;
        if (VehicleBoneCamera.activeThisFrame) return;

        superbWarfare$applySeatOffset(vehicle, entity);
    }

    @Unique
    private void superbWarfare$applySeatOffset(VehicleEntity vehicle, Entity entity) {
        var cameraPosition = vehicle.getThirdPersonCameraPosition(vehicle.getSeatIndex(entity));
        superbWarfare$move(-superbWarfare$getMaxZoom(cameraPosition.x()), cameraPosition.y(), cameraPosition.z());
    }

    @Shadow
    protected abstract void move(float x, float y, float z);

    @Unique
    private void superbWarfare$move(double x, double y, double z) {
        move((float) x, (float) y, (float) z);
    }

    @Shadow
    protected abstract float getMaxZoom(float desiredCameraDistance);

    @Unique
    private double superbWarfare$getMaxZoom(double desiredCameraDistance) {
        return getMaxZoom((float) desiredCameraDistance);
    }
}
