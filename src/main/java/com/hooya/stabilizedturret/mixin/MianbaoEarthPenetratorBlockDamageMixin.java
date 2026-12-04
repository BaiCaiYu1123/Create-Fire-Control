package com.hooya.stabilizedturret.mixin;

import com.hooya.stabilizedturret.config.FireControlSettings;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;

/** The native drill writes blocks directly, including when invoked by virtual bomb flight. */
@Pseudo
@Mixin(targets = "net.mcreator.myfirstmod.procedures.EarthpenetratorbombtrailProcedure", remap = false)
public abstract class MianbaoEarthPenetratorBlockDamageMixin {
    @WrapOperation(method = "execute", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/world/level/LevelAccessor;setBlock"
                    + "(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;I)Z"), require = 0)
    private static boolean fireControl$protectDrilledBlocks(LevelAccessor level, BlockPos pos, BlockState state,
                                                           int flags, Operation<Boolean> original) {
        return FireControlSettings.weaponBlockDamageEnabled() && original.call(level, pos, state, flags);
    }
}
