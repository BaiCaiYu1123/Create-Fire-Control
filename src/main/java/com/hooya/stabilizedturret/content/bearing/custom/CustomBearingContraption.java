package com.hooya.stabilizedturret.content.bearing.custom;

import com.mojang.blaze3d.vertex.PoseStack;
import com.simibubi.create.content.contraptions.Contraption;
import com.simibubi.create.content.contraptions.ControlledContraptionEntity;
import com.simibubi.create.content.contraptions.IControlContraption;
import com.simibubi.create.content.contraptions.StructureTransform;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaterniond;
import org.joml.Quaternionf;

/** A Create controlled contraption with a freely placed, arbitrarily oriented axis. */
public final class CustomBearingContraption extends ControlledContraptionEntity {
    private static final String CONTROLLER_OFFSET = "BearingControllerOffset";
    private static final Vec3 HALF_BLOCK = new Vec3(.5, .5, .5);
    private static final EntityDataAccessor<CompoundTag> LAYOUT = SynchedEntityData.defineId(
            CustomBearingContraption.class, EntityDataSerializers.COMPOUND_TAG);
    private static final EntityDataAccessor<Float> ANGLE = SynchedEntityData.defineId(
            CustomBearingContraption.class, EntityDataSerializers.FLOAT);

    private CustomBearingSettings settings = CustomBearingSettings.DEFAULT;
    private Direction face = Direction.UP;
    @Nullable private volatile CustomBearingSettings renderOverride;

    public CustomBearingContraption(EntityType<?> type, Level level) {
        super(type, level);
    }

    static CustomBearingContraption create(CustomBearingEntity bearing, Contraption blocks, double initialAngle) {
        var entity = new CustomBearingContraption(CustomBearings.CONTRAPTION.get(), bearing.level());
        entity.controllerPos = bearing.cell();
        entity.setContraption(blocks);
        var settings = bearing.settings();
        entity.drive(settings, bearing.facing(), Double.isFinite(initialAngle) ? Mth.wrapDegrees(initialAngle) : 0);
        entity.prevAngle = entity.angle;
        entity.setOldPosAndRot();
        return entity;
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(LAYOUT, new CompoundTag()).define(ANGLE, 0f);
    }

    void drive(CustomBearingSettings layout, Direction facing, double target) {
        if (!layout.equals(settings) || face != facing) {
            settings = layout;
            face = facing;
            var tag = layout.save();
            tag.putByte("Face", (byte) facing.get3DDataValue());
            entityData.set(LAYOUT, tag);
        }
        entityData.set(ANGLE, (float) target);
        applyPose((float) target);
    }

    private void applyPose(float nextAngle) {
        if (contraption == null || controllerPos == null) return;
        if (angle != nextAngle) {
            prevAngle = angle;
            setAngle(nextAngle);
        }
        Vec3 root = rootPosition(settings, settings.structureRotation(face, angle));
        setPos(root.x, root.y, root.z);
    }

    private Vec3 rootPosition(CustomBearingSettings layout, Quaterniond rotation) {
        Vec3 center = Vec3.atCenterOf(controllerPos);
        return layout.transform(Vec3.atCenterOf(contraption.anchor).subtract(center), face, rotation)
                .add(center).subtract(HALF_BLOCK);
    }

    @Override
    public void setPos(double x, double y, double z) {
        super.setPos(x, y, z);
        if (contraption == null || contraption.bounds == null || settings == null) return;
        AABB bounds = contraption.bounds;
        Quaterniond rotation = settings.structureRotation(face, angle);
        AABB rotated = new AABB(x + .5, y + .5, z + .5, x + .5, y + .5, z + .5);
        for (int corner = 0; corner < 8; corner++) {
            Vec3 point = new Vec3((corner & 1) == 0 ? bounds.minX : bounds.maxX,
                    (corner & 2) == 0 ? bounds.minY : bounds.maxY, (corner & 4) == 0 ? bounds.minZ : bounds.maxZ);
            point = CustomBearingSettings.rotate(point.subtract(HALF_BLOCK), rotation).add(x + .5, y + .5, z + .5);
            rotated = rotated.minmax(new AABB(point, point));
        }
        setBoundingBox(rotated);
    }

    @Override
    public void onSyncedDataUpdated(EntityDataAccessor<?> key) {
        super.onSyncedDataUpdated(key);
        if (level().isClientSide && (key == LAYOUT || key == ANGLE)) {
            readLayout(entityData.get(LAYOUT));
            applyPose(entityData.get(ANGLE));
        }
    }

    private void readLayout(CompoundTag tag) {
        settings = CustomBearingSettings.load(tag);
        face = tag.contains("Face") ? Direction.from3DDataValue(tag.getByte("Face")) : Direction.UP;
    }

    @Override
    protected void readAdditional(CompoundTag tag, boolean spawn) {
        super.readAdditional(tag, spawn);
        // The moving entity can cross a block edge. Its controller stays relative to the fixed assembly root.
        NbtUtils.readBlockPos(tag, CONTROLLER_OFFSET).ifPresent(offset -> controllerPos = contraption.anchor.offset(offset));
        float savedAngle = angle;
        if (tag.contains("BearingLayout")) {
            CompoundTag layout = tag.getCompound("BearingLayout");
            readLayout(layout);
            entityData.set(LAYOUT, layout);
        }
        entityData.set(ANGLE, savedAngle);
        applyPose(savedAngle);
        prevAngle = savedAngle;
        setOldPosAndRot();
    }

    @Override
    protected void writeAdditional(CompoundTag tag, HolderLookup.Provider registries, boolean spawn) {
        super.writeAdditional(tag, registries, spawn);
        tag.put("BearingLayout", entityData.get(LAYOUT).copy());
        tag.put(CONTROLLER_OFFSET, NbtUtils.writeBlockPos(controllerPos.subtract(contraption.anchor)));
    }

    @Override
    protected void tickContraption() {
        angleDelta = Mth.wrapDegrees(angle - prevAngle);
        prevAngle = angle;
        tickActors();
        // The entity and its bearing can load in either order across chunk boundaries.
        IControlContraption controller = getController();
        if (controller != null && !controller.isAttachedTo(this)) controller.attach(this);
    }

    @Override
    protected IControlContraption getController() {
        if (controllerPos == null) return null;
        CustomBearingEntity bearing = CustomBearings.at(level(), controllerPos);
        return bearing == null ? null : bearing.controller();
    }

    @Override
    protected StructureTransform makeStructureTransform() {
        return new StructureTransform(contraption.anchor, 0, 0, 0);
    }

    @Override
    public Vec3 applyRotation(Vec3 vector, float partialTick) {
        return CustomBearingSettings.rotate(vector, settings.structureRotation(face, getAngle(partialTick)));
    }

    @Override
    public Vec3 reverseRotation(Vec3 vector, float partialTick) {
        return CustomBearingSettings.rotate(vector, settings.structureRotation(face, getAngle(partialTick)).conjugate());
    }

    @Override
    public ContraptionRotationState getRotationState() {
        Vec3 inverseEuler = CustomBearingSettings.eulerAngles(settings.structureRotation(face, angle).conjugate());
        var state = new ContraptionRotationState();
        state.xRotation = (float) -inverseEuler.x;
        state.yRotation = (float) -inverseEuler.y;
        state.zRotation = (float) -inverseEuler.z;
        return state;
    }

    @Override
    public void applyLocalTransforms(PoseStack pose, float partialTick) {
        var preview = renderOverride;
        double motorAngle = getAngle(partialTick);
        if (preview != null && controllerPos != null && contraption != null) {
            if (preview.angle() != settings.angle()) motorAngle = preview.angle();
            var rotation = preview.structureRotation(face, motorAngle);
            Vec3 origin = new Vec3(xOld, yOld, zOld).lerp(position(), partialTick);
            Vec3 delta = rootPosition(preview, rotation).subtract(origin);
            pose.translate(delta.x, delta.y, delta.z);
            pose.rotateAround(new Quaternionf(rotation), .5f, .5f, .5f);
        } else {
            pose.rotateAround(new Quaternionf(settings.structureRotation(face, motorAngle)), .5f, .5f, .5f);
        }
    }

    public void setRenderOverride(@Nullable CustomBearingSettings preview) { renderOverride = preview; }

    void moveOrigin(BlockPos cell, BlockPos root) {
        controllerPos = cell;
        contraption.anchor = root;
    }
}
