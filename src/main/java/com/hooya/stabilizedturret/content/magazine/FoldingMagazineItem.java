package com.hooya.stabilizedturret.content.magazine;

import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;

public final class FoldingMagazineItem extends BlockItem {
    public FoldingMagazineItem(Block block, Properties properties) { super(block, properties); }

    @Override
    protected boolean canPlace(BlockPlaceContext context, BlockState state) {
        // BlockItem has already checked that the anchor cell is replaceable.
        return true;
    }
}
