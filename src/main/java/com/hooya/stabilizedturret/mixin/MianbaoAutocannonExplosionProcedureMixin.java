package com.hooya.stabilizedturret.mixin;

import com.hooya.stabilizedturret.compat.mianbao.MianbaoNativeGunfire;
import com.hooya.stabilizedturret.content.controller.MianbaoCannonTurretPodCompat;
import com.hooya.stabilizedturret.content.controller.MianbaoMissileCompat;
import com.hooya.stabilizedturret.content.controller.MianbaoMissileEffects;
import com.hooya.stabilizedturret.content.controller.MianbaoRemoteWeaponStationCompat;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Weakens only autocannon shells spawned by a bound remote weapon station. */
@Pseudo
@Mixin(targets = "net.mcreator.myfirstmod.procedures.AutocannonexplodeProcedure",
        remap = false, priority = 2100)
public abstract class MianbaoAutocannonExplosionProcedureMixin {
    @Inject(method = "execute", at = @At("HEAD"), cancellable = true, require = 0)
    private static void createFireControl$weakenRemoteStationRound(
            LevelAccessor world, double x, double y, double z,
            Entity source, CallbackInfo ci
    ) {
        if (MianbaoRemoteWeaponStationCompat.detonateReducedAutocannon(
                world, x, y, z, source)) {
            ci.cancel();
            return;
        }
        if (source == null || source.level().isClientSide()) return;
        var data = source.getPersistentData();
        if (!data.getBoolean(MianbaoCannonTurretPodCompat.PROJECTILE_TAG)
                && !data.getBoolean(MianbaoNativeGunfire.CONTROLLED_STATION_ROUND)) return;
        var level = MianbaoMissileCompat.getRootServerLevel(source);
        if (level == null) return;
        var impact = MianbaoMissileCompat.getWorldPosition(source, new Vec3(x + 0.5, y + 0.5, z + 0.5));
        if (MianbaoMissileCompat.visualOnlyImpact(level, impact)) {
            MianbaoMissileEffects.broadcastVirtualRocketExplosion(level, impact, 1.5F);
            source.discard();
            ci.cancel();
        }
    }
}
