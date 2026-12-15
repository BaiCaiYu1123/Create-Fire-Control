package com.hooya.stabilizedturret.content.cannon;

import com.hooya.stabilizedturret.registry.ModCbcContent;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;

public final class MzCannonBreechBlockEntity extends RecoilingBreechBlockEntity {
    public MzCannonBreechBlockEntity(BlockPos pos, BlockState state) {
        super(ModCbcContent.MZ_CANNON_BREECH_BLOCK_ENTITY.get(), pos, state);
    }
}
