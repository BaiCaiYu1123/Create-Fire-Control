package com.hooya.stabilizedturret.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.llamalad7.mixinextras.sugar.Share;
import com.llamalad7.mixinextras.sugar.ref.LocalRef;
import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.api.SubLevelHelper;
import dev.ryanhcode.sable.sublevel.SubLevel;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import rbasamoyai.createbigcannons.cannon_control.contraption.PitchOrientedContraptionEntity;
import rbasamoyai.createbigcannons.effects.particles.explosions.CannonBlastWaveEffectParticleData;

@Mixin(targets = "riftyboi.cbcmodernwarfare.cannon_control.contraption.MountedMediumcannonContraption",
        remap = false)
public abstract class LetItWalkMediumCannonSoundMixin {
    @Unique
    private static final ResourceLocation createFireControl$WALKER_CORE =
            ResourceLocation.fromNamespaceAndPath("let_it_walk", "walker_core");

    @WrapOperation(method = "fireShot", at = @At(value = "NEW", target =
            "(Lnet/minecraft/core/particles/ParticleOptions;ZDDDFFFFI)Lnet/minecraft/network/protocol/game/ClientboundLevelParticlesPacket;"))
    private ClientboundLevelParticlesPacket createFireControl$projectWalkerBlast(
            ParticleOptions particle, boolean overrideLimiter, double x, double y, double z,
            float xOffset, float yOffset, float zOffset, float speed, int count,
            Operation<ClientboundLevelParticlesPacket> original,
            @Local(argsOnly = true) PitchOrientedContraptionEntity cannon,
            @Share("walkerBlastOrigin") LocalRef<Vec3> worldOrigin) {
        if (particle instanceof CannonBlastWaveEffectParticleData) {
            // The muzzle can extend beyond its plot's chunks. Resolve the pose from the cannon anchor.
            SubLevel body = Sable.HELPER.getContaining(cannon);
            if (body != null && createFireControl$isWalkerAssembly(body)) {
                Vec3 projected = body.logicalPose().transformPosition(new Vec3(x, y, z));
                worldOrigin.set(projected);
                return original.call(particle, overrideLimiter, projected.x, projected.y, projected.z,
                        xOffset, yOffset, zOffset, speed, count);
            }
        }
        return original.call(particle, overrideLimiter, x, y, z, xOffset, yOffset, zOffset, speed, count);
    }

    @WrapOperation(method = "fireShot", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/server/level/ServerPlayer;distanceToSqr(DDD)D"))
    private double createFireControl$walkerBlastDistance(
            ServerPlayer player, double x, double y, double z, Operation<Double> original,
            @Share("walkerBlastOrigin") LocalRef<Vec3> worldOrigin) {
        Vec3 projected = worldOrigin.get();
        if (projected == null) return original.call(player, x, y, z);
        return original.call(player, projected.x, projected.y, projected.z);
    }

    @Unique
    private static boolean createFireControl$isWalkerAssembly(SubLevel cannonBody) {
        // A turret on a bearing can occupy a different plot from the walker core.
        for (SubLevel body : SubLevelHelper.getConnectedChain(cannonBody)) {
            if (body.isRemoved()) continue;
            for (var actor : body.getPlot().getBlockEntityActors()) {
                if (actor instanceof BlockEntity blockEntity && createFireControl$WALKER_CORE.equals(
                        BuiltInRegistries.BLOCK.getKey(blockEntity.getBlockState().getBlock()))) {
                    return true;
                }
            }
        }
        return false;
    }
}
