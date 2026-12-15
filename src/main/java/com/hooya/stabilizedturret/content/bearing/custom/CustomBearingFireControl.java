package com.hooya.stabilizedturret.content.bearing.custom;

import com.hooya.stabilizedturret.content.bearing.BearingStabilizer;
import com.hooya.stabilizedturret.content.bearing.FiniteAimTarget;
import com.hooya.stabilizedturret.content.bearing.StabilizerAxis;
import com.hooya.stabilizedturret.content.bearing.YawLimits;
import com.hooya.stabilizedturret.content.controller.BindingRef;
import com.hooya.stabilizedturret.content.controller.BindingSlot;
import com.hooya.stabilizedturret.content.controller.StabilizerControllerBlockEntity;
import com.hooya.stabilizedturret.content.display.ConnectedDisplayBlockEntity;
import dev.ryanhcode.sable.api.physics.constraint.RotaryConstraintHandle;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.SubLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaterniond;
import org.joml.Vector3d;

import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static com.hooya.stabilizedturret.content.bearing.custom.CustomBearingSettings.vec;
import static com.hooya.stabilizedturret.content.bearing.custom.CustomBearingSettings.vector;

/** Adapts an attachment to the same stabilizers used by the Simulated bearing. */
public final class CustomBearingFireControl implements StabilizerAxis {
    private static final int OWNER_TICKS = 3;
    private final CustomBearingEntity bearing;
    private final Set<BindingRef> owners = new LinkedHashSet<>();
    private final Map<BindingRef, Control> controls = new HashMap<>();
    private @Nullable RotaryConstraintHandle joint;
    private boolean legacyOwnsJoint;
    private boolean pending;
    private @Nullable BindingRef appliedOwner;

    public record Settings(boolean yaw, boolean stabilizeWorld, boolean reaction, double speed,
                           double depression, double elevation, YawLimits limits) {}

    private record Aim(DirectionSample measured, Vec3 requested, double sign, List<FiniteAimTarget> targets,
                       @Nullable Vec3 operatorDirection, boolean automaticTraverse) {}

    private record DirectionSample(UUID bodyId, Vec3 localDirection) {
        @Nullable Vec3 worldDirection(@Nullable SubLevelContainer container) {
            var body = loadedBody(container, bodyId);
            return body == null ? null : vec(body.logicalPose().orientation().transform(vector(localDirection)));
        }
    }

    private static final class Control {
        final boolean controller;
        Settings settings;
        long heartbeat;
        @Nullable Aim aim;
        long aimTick = Long.MIN_VALUE;
        long consumedAim = Long.MIN_VALUE;
        double neutral = Double.NaN;
        long neutralTick = Long.MIN_VALUE;
        long consumedNeutral = Long.MIN_VALUE;
        @Nullable DirectionSample measured;
        @Nullable UUID source;
        List<BearingStabilizer.LocalAzimuthObservation> observations = List.of();

        Control(boolean controller) {
            this.controller = controller;
        }

        int priority(long tick) {
            if (aimTick >= tick - OWNER_TICKS) return controller ? 4 : 3;
            if (controller && settings.stabilizeWorld()) return 2;
            if (neutralTick >= tick - OWNER_TICKS) return 1;
            return controller ? 0 : -1;
        }
    }

    CustomBearingFireControl(CustomBearingEntity bearing) {
        this.bearing = bearing;
    }

    public BindingSlot defaultRole() {
        Vec3 axis = bearing.settings().axis(bearing.facing());
        return Math.abs(axis.y) >= Math.max(Math.abs(axis.x), Math.abs(axis.z))
                ? BindingSlot.YAW : BindingSlot.PITCH;
    }

    public boolean canBind() {
        return !bearing.assembled() || bearing.settings().mode() == CustomBearingSettings.Mode.PHYSICAL;
    }

    public boolean bind(BlockEntity host) {
        if (!(bearing.level() instanceof ServerLevel level) || host.getLevel() != level || host.isRemoved()
                || !(host instanceof StabilizerControllerBlockEntity || host instanceof ConnectedDisplayBlockEntity)
                || !canBind()) return false;
        if (owners.add(BindingRef.capture(level, host.getBlockPos()))) {
            if (!bearing.assembled()) bearing.setSettings(bearing.settings().withMode(CustomBearingSettings.Mode.PHYSICAL));
            bearing.setFireControlBound(true);
            bearing.controller().resetAssemblyControl();
        }
        return true;
    }

    public void unbind(BlockEntity host) {
        if (!(bearing.level() instanceof ServerLevel level) || host.getLevel() != level) return;
        var ref = BindingRef.capture(level, host.getBlockPos());
        if (owners.remove(ref)) {
            controls.remove(ref);
            if (ref.equals(appliedOwner)) resetStabilizer();
            bearing.setFireControlBound(!owners.isEmpty());
        }
    }

    void verifyOwners(ServerLevel level) {
        if (owners.isEmpty() || bearing.tickCount % 20 != 0) return;
        var target = BindingRef.capture(bearing);
        owners.removeIf(ref -> {
            if (!level.hasChunkAt(ref.pos())) return false;
            var host = ref.resolve(level);
            boolean linked = host instanceof StabilizerControllerBlockEntity controller && controller.hasBearingBinding(target)
                    || host instanceof ConnectedDisplayBlockEntity display && display.isBound(target);
            if (!linked) controls.remove(ref);
            return !linked;
        });
        if (appliedOwner != null && !owners.contains(appliedOwner)) resetStabilizer();
        bearing.setFireControlBound(!owners.isEmpty());
    }

    ListTag saveOwners() {
        var result = new ListTag();
        owners.forEach(ref -> result.add(ref.save()));
        return result;
    }

    void loadOwners(CompoundTag tag) {
        owners.clear();
        for (var entry : tag.getList("FireControlOwners", Tag.TAG_COMPOUND)) {
            owners.add(BindingRef.loadTag((CompoundTag) entry));
        }
        clearControl();
        if (!canBind()) owners.clear();
        bearing.setFireControlBound(!owners.isEmpty());
        if (bearing.isFireControlBound() && !bearing.assembled()) {
            bearing.setSettings(bearing.settings().withMode(CustomBearingSettings.Mode.PHYSICAL));
        }
    }

    public void setOffsets(Vec3 offset, @Nullable Vec3 pivotOffset) {
        if (!(bearing.level() instanceof ServerLevel)) return;
        var settings = bearing.settings();
        bearing.setSettings(settings.withPosition(offset, pivotOffset == null ? settings.pivotOffset() : pivotOffset));
    }

    public Vec3 worldPivot() {
        var point = vector(bearing.cell().getCenter().add(bearing.settings().pivot(bearing.facing())));
        var parent = bearing.parent();
        return vec(parent == null ? point : parent.logicalPose().transformPosition(point));
    }

    public Vector3d worldAxis() {
        var axis = vector(bearing.settings().axis(bearing.facing()));
        var parent = bearing.parent();
        return (parent == null ? axis : parent.logicalPose().transformNormal(axis)).normalize();
    }

    public double currentAngle() {
        var body = bearing.physical();
        return body == null ? Double.NaN : bearing.assembly.physicalAngle(body);
    }

    public void maintain(BlockEntity host, Settings settings) {
        if (!bind(host)) return;
        var ref = BindingRef.capture(bearing.level(), host.getBlockPos());
        Control control = controls.computeIfAbsent(ref, ignored -> new Control(host instanceof StabilizerControllerBlockEntity));
        control.settings = settings;
        pending = true;
        long now = bearing.level().getGameTime();
        if (control.heartbeat != now) {
            control.heartbeat = now;
            control.measured = null;
            control.source = null;
            control.observations = List.of();
        }
    }

    public void observe(BlockEntity host, Vec3 measured, @Nullable UUID source,
                        List<BearingStabilizer.AzimuthObservation> observations) {
        Control control = controls.get(BindingRef.capture(bearing.level(), host.getBlockPos()));
        if (control == null) return;
        control.measured = sampleDirection(measured, source);
        control.source = source;
        control.observations = BearingStabilizer.captureAzimuthObservations(bearing.level(), observations);
    }

    public void aim(BlockEntity host, Settings settings, Vec3 measured, Vec3 requested, double sign,
                    List<FiniteAimTarget> targets, @Nullable Vec3 operatorDirection) {
        aim(host, settings, measured, requested, sign, targets, operatorDirection, false);
    }

    public void aim(BlockEntity host, Settings settings, Vec3 measured, Vec3 requested, double sign,
                    List<FiniteAimTarget> targets, @Nullable Vec3 operatorDirection, boolean automaticTraverse) {
        if (!isAssembled() || measured == null || requested == null
                || measured.lengthSqr() < 1e-8 || requested.lengthSqr() < 1e-8) return;
        maintain(host, settings);
        Control control = controls.get(BindingRef.capture(bearing.level(), host.getBlockPos()));
        if (control == null) return;
        DirectionSample sample = sampleDirection(measured, control.source);
        if (sample == null) return;
        control.aim = new Aim(sample, requested, sign, targets, operatorDirection, automaticTraverse);
        control.aimTick = bearing.level().getGameTime();
    }

    private @Nullable DirectionSample sampleDirection(Vec3 measured, @Nullable UUID source) {
        var body = loadedBody(SubLevelContainer.getContainer(bearing.level()), source);
        if (body == null) body = bearing.physical();
        if (body == null || body.isRemoved()) return null;
        // The controller and attachment tick separately. Capture the direction in
        // the body pose used for measurement before passing it to the attachment.
        var direction = body.logicalPose().orientation().transformInverse(vector(measured));
        return direction.isFinite() && direction.lengthSquared() > 1e-8
                ? new DirectionSample(body.getUniqueId(), vec(direction)) : null;
    }

    private static @Nullable SubLevel loadedBody(@Nullable SubLevelContainer container, @Nullable UUID id) {
        if (container == null || id == null) return null;
        var body = container.getSubLevel(id);
        return body == null || body.isRemoved() ? null : body;
    }

    public void neutral(BlockEntity host, double angle) {
        Control control = controls.get(BindingRef.capture(bearing.level(), host.getBlockPos()));
        if (control == null || !Double.isFinite(angle)) return;
        control.neutral = angle;
        control.neutralTick = bearing.level().getGameTime();
    }

    // Block entities can publish after the attachment's entity tick. Consume those
    // inputs before the same physics step that takes over a native swivel bearing.
    void applyPending(ServerLevel level) {
        if (pending) tick(level);
    }

    void tick(ServerLevel level) {
        pending = false;
        long now = level.getGameTime();
        Control selected = null;
        BindingRef source = null;
        for (var owner : owners) {
            var control = controls.get(owner);
            if (control != null && now - control.heartbeat <= OWNER_TICKS
                    && (selected == null || control.priority(now) > selected.priority(now))) {
                selected = control;
                source = owner;
            }
        }
        if (selected == null || !isAssembled()) {
            resetStabilizer();
            return;
        }
        if (!source.equals(appliedOwner)) {
            resetStabilizer();
            appliedOwner = source;
        }
        var options = selected.settings;
        BearingStabilizer.setImplementation(this, options.reaction());
        BearingStabilizer.setYawLimits(this, options.yaw() ? options.limits() : YawLimits.UNLIMITED);
        BearingStabilizer.maintainBinding(this, options.yaw(), true, options.stabilizeWorld(), false,
                options.speed(), options.depression(), options.elevation(), Vec3.ZERO);
        var container = SubLevelContainer.getContainer(level);
        Vec3 measured = selected.measured == null ? null : selected.measured.worldDirection(container);
        if (measured != null) {
            if (options.yaw()) {
                BearingStabilizer.calibrateYawDirection(this, measured);
            } else {
                BearingStabilizer.maintainDirectionReference(this, measured, selected.source);
                BearingStabilizer.calibrateElevationDirection(this, measured);
            }
        }
        BearingStabilizer.maintainLocalAzimuthObservations(this, selected.observations);
        if (selected.aimTick >= now - OWNER_TICKS && selected.consumedAim != selected.aimTick) {
            selected.consumedAim = selected.aimTick;
            Aim aim = selected.aim;
            Vec3 currentDirection = aim.measured().worldDirection(container);
            if (currentDirection == null) return;
            Vec3 target = BearingStabilizer.scaleAimDirection(worldAxis(), currentDirection, aim.requested(), aim.sign());
            if (aim.automaticTraverse()) {
                BearingStabilizer.commandAutomaticAim(this, currentDirection, target, options.yaw(), options.speed(),
                        options.depression(), options.elevation(), Vec3.ZERO);
                return;
            }
            BearingStabilizer.commandFiniteAim(this, currentDirection, target, options.yaw(), options.speed(),
                    options.depression(), options.elevation(), Vec3.ZERO,
                    Math.abs(aim.sign() - 1) < 1e-9 ? aim.targets() : List.of(),
                    aim.operatorDirection(), options.stabilizeWorld());
        } else if (selected.neutralTick >= now - OWNER_TICKS && selected.consumedNeutral != selected.neutralTick
                && selected.aimTick < now - OWNER_TICKS) {
            selected.consumedNeutral = selected.neutralTick;
            BearingStabilizer.commandPhysicalNeutral(this, options.yaw(), options.speed(),
                    options.depression(), options.elevation(), Vec3.ZERO, selected.neutral);
        }
    }

    void clearControl() {
        resetStabilizer();
        pending = false;
        controls.clear();
    }

    void resetStabilizer() {
        if (appliedOwner != null) {
            BearingStabilizer.disable(this);
            appliedOwner = null;
        }
    }

    public boolean ownsPhysicalJoint() {
        return legacyOwnsJoint || joint != null && joint.isValid();
    }

    @Override public Level getLevel() { return bearing.level(); }
    @Override public BlockPos getBlockPos() { return bearing.cell(); }
    @Override public @Nullable UUID getSubLevelID() { return isAssembled() ? bearing.assemblyId() : null; }
    @Override public boolean isRemoved() { return bearing.isRemoved(); }
    @Override public boolean isAssembled() {
        return bearing.isFireControlBound() && (!bearing.hasParent() || bearing.parent() != null)
                && bearing.physical() instanceof ServerSubLevel;
    }
    @Override public @Nullable SubLevel parentBody() { return bearing.parent(); }
    @Override public Direction mountFacing() { return bearing.facing(); }
    @Override public @Nullable Direction plateFacing() { return null; }
    @Override public Vector3d localAxis() { return vector(bearing.settings().axis(bearing.facing())); }
    @Override public Quaterniond parentFrame() { return bearing.settings().axisRotation(bearing.facing()); }
    @Override public Quaterniond childFrame() {
        return bearing.settings().restRotation().conjugate().mul(parentFrame());
    }
    @Override public Vector3d parentAnchor() {
        return vector(bearing.cell().getCenter().add(bearing.settings().pivot(bearing.facing())));
    }
    @Override public boolean childAnchor(Vector3d destination) {
        var child = bearing.physical();
        if (child == null) return false;
        var shift = Vec3.atLowerCornerOf(bearing.physicalRoot(child).subtract(bearing.assemblyRoot()));
        destination.set(vector(bearing.cell().getCenter().add(bearing.settings().childJointOffset(bearing.facing())).add(shift)));
        return true;
    }

    @Override public double mechanicalStep() { return 0; }
    @Override public @Nullable RotaryConstraintHandle stabilizerJoint() { return joint; }
    @Override public void stabilizerJoint(@Nullable RotaryConstraintHandle joint) {
        this.joint = joint;
        if (joint != null) bearing.assembly.removeHinge();
    }
    @Override public void takeLegacyControl() {
        if (legacyOwnsJoint) return;
        legacyOwnsJoint = true;
        bearing.assembly.removeHinge();
    }

    @Override public void releaseLegacyControl() { legacyOwnsJoint = false; }
    @Override public void publishTarget(double angle) { bearing.setTargetAngle(angle); }
}
