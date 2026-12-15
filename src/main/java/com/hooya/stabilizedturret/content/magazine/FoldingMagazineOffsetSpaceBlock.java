package com.hooya.stabilizedturret.content.magazine;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.StateDefinition;
import net.minecraft.world.level.block.state.properties.IntegerProperty;

/** Stores the anchor offset for transformed cells outside the legacy proxy's two-dimensional range. */
public final class FoldingMagazineOffsetSpaceBlock extends FoldingMagazineSpaceBlock {
    static final int RANGE = 9;
    private static final IntegerProperty X = IntegerProperty.create("anchor_x", 0, 2 * RANGE);
    private static final IntegerProperty Y = IntegerProperty.create("anchor_y", 0, 2 * RANGE);
    private static final IntegerProperty Z = IntegerProperty.create("anchor_z", 0, 2 * RANGE);

    public FoldingMagazineOffsetSpaceBlock(Properties properties) {
        super(properties);
        registerDefaultState(withOffset(defaultBlockState(), BlockPos.ZERO));
    }

    @Override
    protected void createBlockStateDefinition(StateDefinition.Builder<Block, BlockState> builder) {
        builder.add(X, Y, Z);
    }

    static BlockPos ownerOffset(BlockState state) {
        return new BlockPos(state.getValue(X) - RANGE, state.getValue(Y) - RANGE, state.getValue(Z) - RANGE);
    }

    static BlockState withOffset(BlockState state, BlockPos offset) {
        return state.setValue(X, offset.getX() + RANGE).setValue(Y, offset.getY() + RANGE).setValue(Z, offset.getZ() + RANGE);
    }

    @Override
    protected BlockState rotate(BlockState state, Rotation rotation) {
        BlockPos offset = ownerOffset(state);
        return withOffset(state, BlockPos.ZERO.relative(rotation.rotate(Direction.EAST), offset.getX())
                .above(offset.getY()).relative(rotation.rotate(Direction.SOUTH), offset.getZ()));
    }
}
