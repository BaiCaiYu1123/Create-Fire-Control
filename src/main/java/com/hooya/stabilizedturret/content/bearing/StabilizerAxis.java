package com.hooya.stabilizedturret.content.bearing;

import com.hooya.stabilizedturret.mixin.SwivelBearingBlockEntityAccessor;
import com.simibubi.create.content.kinetics.base.KineticBlockEntity;
import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.api.physics.constraint.RotaryConstraintHandle;
import dev.ryanhcode.sable.sublevel.SubLevel;
import dev.simulated_team.simulated.content.blocks.swivel_bearing.SwivelBearingBlock;
import dev.simulated_team.simulated.content.blocks.swivel_bearing.SwivelBearingBlockEntity;
import dev.simulated_team.simulated.content.blocks.swivel_bearing.link_block.SwivelBearingPlateBlock;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaterniond;
import org.joml.Quaterniondc;
import org.joml.Vector3d;

import java.util.UUID;

/** A physical bearing's two local frames and ownership of its rotary drive. */
public interface StabilizerAxis {
    static StabilizerAxis of(SwivelBearingBlockEntity bearing) {
        return (StabilizerAxis) (Object) bearing;
    }

    Level getLevel();
    BlockPos getBlockPos();
    @Nullable UUID getSubLevelID();
    boolean isAssembled();
    boolean isRemoved();

    default @Nullable SwivelBearingBlockEntity swivel() { return null; }

    default @Nullable SubLevel parentBody() {
        return Sable.HELPER.getContaining(swivel());
    }

    default Direction mountFacing() {
        return swivel().getBlockState().getValue(SwivelBearingBlock.FACING);
    }

    default @Nullable Direction plateFacing() {
        BlockPos pos = swivel().getPlatePos();
        if (pos == null || getLevel() == null) return null;
        var state = getLevel().getBlockState(pos);
        return state.hasProperty(SwivelBearingPlateBlock.FACING) ? state.getValue(SwivelBearingPlateBlock.FACING) : null;
    }

    default Quaterniond parentFrame() {
        return new Quaterniond(mountFacing().getRotation());
    }

    default @Nullable Quaterniond childFrame() {
        var face = plateFacing();
        return face == null ? null : new Quaterniond(face.getRotation());
    }

    default Vector3d localAxis() {
        var face = mountFacing();
        return new Vector3d(face.getStepX(), face.getStepY(), face.getStepZ());
    }

    default boolean uprightAxis() {
        return Math.abs(localAxis().y) > .999999;
    }

    default double yawSign() {
        return localAxis().y < 0 ? -1 : 1;
    }

    default Vector3d parentAnchor() {
        var center = getBlockPos().relative(mountFacing()).getCenter();
        return new Vector3d(center.x, center.y, center.z);
    }

    default boolean childAnchor(Vector3d destination) {
        var face = plateFacing();
        if (face == null) return false;
        BearingAssemblyPosition.childConstraintPivot(swivel().getPlatePos(), face, destination);
        return true;
    }

    default double jointAngle(Quaterniondc parent, Quaterniondc child) {
        var load = childFrame();
        if (load == null) return Double.NaN;
        var relative = new Quaterniond(parent).mul(parentFrame()).normalize().conjugate()
                .mul(new Quaterniond(child).mul(load).normalize()).normalize();
        return Mth.wrapDegrees(-2 * Math.toDegrees(Math.atan2(-relative.y, relative.w)));
    }

    default Quaterniond orientation(Quaterniondc parent, double degrees) {
        return new Quaterniond(parent).mul(parentFrame()).normalize()
                .rotateY(Math.toRadians(degrees)).mul(childFrame().conjugate()).normalize();
    }

    default double mechanicalStep() {
        double step = KineticBlockEntity.convertToAngular(swivel().getExtraKinetics().getSpeed());
        return mountFacing().getAxisDirection() == Direction.AxisDirection.NEGATIVE ? -step : step;
    }

    default @Nullable RotaryConstraintHandle stabilizerJoint() {
        return ((SwivelBearingBlockEntityAccessor) swivel()).stabilizedTurret$getConstraintHandle();
    }

    default void stabilizerJoint(@Nullable RotaryConstraintHandle joint) {
        var slot = (SwivelBearingBlockEntityAccessor) swivel();
        if (joint != null) slot.stabilizedTurret$removeConstraintHandle();
        slot.stabilizedTurret$setConstraintHandle(joint);
    }

    default void takeLegacyControl() {
        ((SwivelBearingBlockEntityAccessor) swivel()).stabilizedTurret$removeConstraintHandle();
    }

    default void releaseLegacyControl() {}

    default void publishTarget(double angle) {
        var nativeBearing = swivel();
        var accessor = (SwivelBearingBlockEntityAccessor) nativeBearing;
        accessor.stabilizedTurret$setLastTargetAngleDegrees(nativeBearing.getTargetAngleDegrees());
        accessor.stabilizedTurret$setTargetAngleDegrees(angle);
    }

}
