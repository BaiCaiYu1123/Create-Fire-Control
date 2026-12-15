package com.hooya.stabilizedturret.mixin;

import com.hooya.stabilizedturret.content.armor.PolyArmorAccess;
import com.hooya.stabilizedturret.content.armor.ArmorGroups;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import dev.ryanhcode.sable.api.SubLevelAssemblyHelper;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.ArrayList;

@Mixin(value = SubLevelAssemblyHelper.class, remap = false)
public abstract class PolyArmorSableAssemblyMixin {
    @WrapMethod(method = "moveBlocks")
    private static void fireControl$moveArmorGroups(ServerLevel level, SubLevelAssemblyHelper.AssemblyTransform transform,
                                                    Iterable<BlockPos> positions, Operation<Void> original) {
        var blocks = new ArrayList<BlockPos>();
        positions.forEach(pos -> blocks.add(pos.immutable()));
        ArmorGroups.relocate(level, transform.getLevel(), blocks, transform::apply,
            () -> original.call(level, transform, blocks));
    }

    @WrapOperation(method = "moveBlocks", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/level/block/entity/BlockEntity;loadWithComponents(Lnet/minecraft/nbt/CompoundTag;Lnet/minecraft/core/HolderLookup$Provider;)V"))
    private static void fireControl$reuseArmorGeometry(BlockEntity target, CompoundTag data, HolderLookup.Provider registries,
            Operation<Void> original, @Local(ordinal = 0) BlockEntity source) {
        if (target != source && target instanceof PolyArmorAccess destination && source instanceof PolyArmorAccess origin
                && origin.fireControl$armorDamage().damaged()) {
            destination.fireControl$armorDamage().withAssemblySource(origin.fireControl$armorDamage(),
                    () -> original.call(target, data, registries));
        } else {
            original.call(target, data, registries);
        }
    }
}
