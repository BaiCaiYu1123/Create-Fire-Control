package com.hooya.stabilizedturret.content.magazine;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

/** The local model axes, where positive Y points away from the clicked face. */
public record FoldingMagazineOrientation(Direction mount, Direction facing) {
    public static final FoldingMagazineOrientation FLOOR_NORTH =
            new FoldingMagazineOrientation(Direction.UP, Direction.NORTH);

    public static FoldingMagazineOrientation of(BlockState state) {
        return new FoldingMagazineOrientation(state.getValue(FoldingMagazineBlock.MOUNT),
                state.getValue(FoldingMagazineBlock.FACING));
    }

    public Direction forward() {
        if (mount.getAxis() == Direction.Axis.Y) return facing;
        if (facing == mount) return mount.getClockWise();
        if (facing == mount.getOpposite()) return mount.getCounterClockWise();
        return facing == mount.getClockWise() ? Direction.UP : Direction.DOWN;
    }

    public Direction right() {
        Direction forward = forward();
        if (mount == Direction.UP) return forward.getClockWise();
        if (mount == Direction.DOWN) return forward.getCounterClockWise();
        if (forward == Direction.UP) return mount.getCounterClockWise();
        if (forward == Direction.DOWN) return mount.getClockWise();
        return forward == mount.getClockWise() ? Direction.UP : Direction.DOWN;
    }

    BlockPos offset(BlockPos origin, int x, int y, int z) {
        return origin.relative(right(), x).relative(mount, y).relative(forward(), -z);
    }

    BlockPos localCell(BlockPos origin, BlockPos pos) {
        int x = pos.getX() - origin.getX(), y = pos.getY() - origin.getY(), z = pos.getZ() - origin.getZ();
        return new BlockPos(component(right(), x, y, z), component(mount, x, y, z),
                component(forward().getOpposite(), x, y, z));
    }

    public Vec3 point(Vec3 local) {
        return vector(local.add(-.5, -.5, -.5)).add(.5, .5, .5);
    }

    public Vec3 vector(Vec3 local) {
        Direction right = right(), back = forward().getOpposite();
        return new Vec3(right.getStepX() * local.x + mount.getStepX() * local.y + back.getStepX() * local.z,
                right.getStepY() * local.x + mount.getStepY() * local.y + back.getStepY() * local.z,
                right.getStepZ() * local.x + mount.getStepZ() * local.y + back.getStepZ() * local.z);
    }

    Vec3 localPoint(Vec3 world) {
        return localVector(world.add(-.5, -.5, -.5)).add(.5, .5, .5);
    }

    public Vec3 localVector(Vec3 centered) {
        return new Vec3(component(right(), centered.x, centered.y, centered.z),
                component(mount, centered.x, centered.y, centered.z),
                component(forward().getOpposite(), centered.x, centered.y, centered.z));
    }

    private static int component(Direction axis, int x, int y, int z) {
        return axis.getStepX() * x + axis.getStepY() * y + axis.getStepZ() * z;
    }

    private static double component(Direction axis, double x, double y, double z) {
        return axis.getStepX() * x + axis.getStepY() * y + axis.getStepZ() * z;
    }
}
