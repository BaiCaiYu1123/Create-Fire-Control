package com.hooya.stabilizedturret.content.cannon;

import com.hooya.stabilizedturret.registry.ModCbcContent;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;

public final class MediumCannonBreechBlockEntity extends RecoilingBreechBlockEntity {
    public MediumCannonBreechBlockEntity(BlockPos pos, BlockState state) {
        super(ModCbcContent.MEDIUM_CANNON_BREECH_BLOCK_ENTITY.get(), pos, state);
    }
}
