package com.hooya.stabilizedturret.content.cannon;

import com.hooya.stabilizedturret.registry.ModCbcContent;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;

public final class AzCannonBreechBlockEntity extends RecoilingBreechBlockEntity {
    public AzCannonBreechBlockEntity(BlockPos pos, BlockState state) {
        super(ModCbcContent.AZ_CANNON_BREECH_BLOCK_ENTITY.get(), pos, state);
    }
}
