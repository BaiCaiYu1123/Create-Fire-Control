package com.hooya.stabilizedturret.content.bearing.custom;

import com.hooya.stabilizedturret.mixin.bearing.custom.RotationPropagatorAccessor;
import com.simibubi.create.content.contraptions.AbstractContraptionEntity;
import com.simibubi.create.content.contraptions.ControlledContraptionEntity;
import com.simibubi.create.content.contraptions.IControlContraption;
import com.simibubi.create.content.kinetics.base.IRotate;
import com.simibubi.create.content.kinetics.base.KineticBlockEntity;
import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.sublevel.SubLevel;
import dev.simulated_team.simulated.service.SimConfigService;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.Optional;

/** Gives the attachment its motor and Create contraption control. */
class CustomBearingController extends BlockEntity implements IControlContraption, CustomBearingControl {
    private static final int NO_REDSTONE = 16;
    CustomBearingEntity bearing;
    private volatile int redstoneInput = NO_REDSTONE;
    private double kineticRpm = Double.NaN;
    private double decorativeSpeedRpm = Double.POSITIVE_INFINITY;
    private double target;
    private boolean controlActive;
    private volatile double externalTarget = Double.NaN;

    CustomBearingController(BlockPos pos, BlockState state) {
        super(CustomBearings.CONTROLLER.get(), pos, state);
    }

    public boolean isFCCFlapBearingSupported() { return isValid(); }
    public boolean supportsFCCFlapAngleControl() { return true; }
    public boolean isFCCFlapControlAvailable() {
        return isValid() && !hasRedstoneInput() && !bearing.isFireControlBound()
                && (bearing.dynamic() != null || bearing.physical() != null);
    }

    public boolean predictsFCCFlapWhenUnavailable() { return !bearing.isFireControlBound() && hasRedstoneInput(); }
    public boolean isFCCFlapBearingAssembled() { return isValid() && bearing.assembled(); }
    public boolean isFCCFlapBearingLinked() { return getFCCFlapBearingLinkedComputerPos() != null; }

    public void setFCCFlapBearingLinked(BlockPos pos, BlockPos computer) {
        if (isValid()) bearing.setOwnerOffset(computer.subtract(pos));
    }

    public void clearFCCFlapBearingLinked() {
        setFCCFlapControlActive(false);
        if (isValid()) bearing.setOwnerOffset(null);
    }

    public @Nullable BlockPos getFCCFlapBearingLinkedComputerPos() {
        return isValid() ? bearing.ownerOffset().map(worldPosition::offset).orElse(null) : null;
    }

    public AABB getFCCFlapBearingSelectionBounds(BlockPos anchor) {
        Vec3 center = anchor.getCenter().add(CustomBearingSettings.mountPoint(bearing.facing()));
        double extent = .16;
        var f = bearing.facing().getAxis();
        return new AABB(center, center).inflate(f == Direction.Axis.X ? .032 : extent,
                f == Direction.Axis.Y ? .032 : extent, f == Direction.Axis.Z ? .032 : extent);
    }

    public Vec3 getFCCFlapRotationAxis() { return bearing.settings().axis(bearing.facing()); }
    public Vec3 getFCCFlapRotationAnchor() { return worldPosition.getCenter().add(bearing.settings().pivot(bearing.facing())); }
    public double getFCCFlapCurrentAngleDeg() { return bearing.currentAngle(); }
    public double getFCCFlapNativeTargetAngleDeg() {
        var settings = bearing.settings();
        if (!settings.drive().wingBearingMode()) return bearing.currentAngle();
        if (redstoneInput != NO_REDSTONE) return settings.drive().redstoneTarget(redstoneInput);
        if (!shaftDrivesAngle() || kineticRpm == 0) return settings.angle();
        return kineticRpm > 0 ? settings.drive().positiveLimit() : settings.drive().negativeLimit();
    }

    // The flight allocator uses a finite signed turn for its angle coordinates.
    public double getFCCFlapMinTargetAngleDeg() { return -180; }
    public double getFCCFlapMaxTargetAngleDeg() { return 180; }
    public double getFCCFlapMaxAngularSpeedDegPerSecond() {
        double rpm = Double.isNaN(kineticRpm) || (kineticRpm == 0 && motorInput() == Input.REST_ANGLE)
                ? bearing.settings().drive().rpm() : Math.abs(kineticRpm);
        rpm = Math.min(rpm, physicalRpmLimit());
        return 6 * (isFCCFlapControlActive() ? Math.min(rpm, decorativeSpeedRpm) : rpm);
    }

    public boolean isFCCFlapControlActive() { return controlActive && !bearing.isFireControlBound() && !hasRedstoneInput(); }
    public @Nullable SubLevel getFCCFlapPhysicalBody() { return isValid() ? bearing.physical() : null; }

    public double getFCCFlapTargetAngleDeg() {
        if (level != null && level.isClientSide) return bearing.syncedTargetAngle();
        return switch (motorInput()) {
            case FIRE_CONTROL, HOLD -> bearing.syncedTargetAngle();
            case FLIGHT_COMPUTER -> target;
            case EXTERNAL -> bearing.settings().drive().limit(externalTarget);
            case REDSTONE, KINETIC, REST_ANGLE -> getFCCFlapNativeTargetAngleDeg();
        };
    }

    public void setFCCFlapTargetAngleDeg(double angle) {
        if (Double.isFinite(angle)) target = Mth.wrapDegrees(angle);
    }

    public void setFCCDecorativeSpeedRpm(double rpm) {
        decorativeSpeedRpm = Double.isFinite(rpm) && rpm >= 0 ? rpm : Double.POSITIVE_INFINITY;
    }

    public void setFCCFlapControlActive(boolean active) {
        controlActive = active && !bearing.isFireControlBound() && !hasRedstoneInput()
                && isFCCFlapBearingAssembled() && isFCCFlapBearingLinked();
        if (controlActive) {
            externalTarget = Double.NaN;
        } else {
            decorativeSpeedRpm = Double.POSITIVE_INFINITY;
            controlReleased();
        }
    }

    @Override
    public Optional<State> state() {
        if (controlLevel() == null) return Optional.empty();
        var drive = bearing.settings().drive();
        boolean limited = hasLocalAngleLimits();
        return Optional.of(new State(bearing.assembled(), structureLoaded(), bearing.currentAngle(),
                getFCCFlapTargetAngleDeg(), limited ? drive.negativeLimit() : Double.NEGATIVE_INFINITY,
                limited ? drive.positiveLimit() : Double.POSITIVE_INFINITY, drive.rpm(), motorInput()));
    }

    @Override
    public CommandResult setTargetAngleDegrees(double degrees) {
        var server = controlLevel();
        if (server == null) return CommandResult.UNAVAILABLE;
        if (!Double.isFinite(degrees)) return CommandResult.INVALID_ANGLE;
        if (bearing.isFireControlBound()) return CommandResult.FIRE_CONTROL_ACTIVE;
        if (!bearing.assembled()) return CommandResult.NOT_ASSEMBLED;
        if (!structureLoaded()) return CommandResult.UNAVAILABLE;
        sampleRedstone(server);
        sampleKineticInput(server);
        if (hasRedstoneInput()) return CommandResult.REDSTONE_ACTIVE;
        if (isFCCFlapControlActive()) return CommandResult.FLIGHT_COMPUTER_ACTIVE;
        externalTarget = degrees;
        return CommandResult.ACCEPTED;
    }

    @Override
    public void releaseTarget() {
        if (controlLevel() != null) externalTarget = Double.NaN;
    }

    void resetAssemblyControl() {
        externalTarget = Double.NaN;
        kineticRpm = Double.NaN;
        setFCCFlapControlActive(false);
    }

    private @Nullable ServerLevel controlLevel() {
        if (!(level instanceof ServerLevel server) || !isValid()) return null;
        if (!server.getServer().isSameThread()) throw new IllegalStateException("Bearing control requires the server thread");
        return server;
    }

    private boolean structureLoaded() {
        return (!bearing.hasParent() || bearing.parent() != null) && (bearing.dynamic() != null || bearing.physical() != null);
    }

    private Input motorInput() {
        if (bearing.isFireControlBound()) return Input.FIRE_CONTROL;
        if (hasRedstoneInput()) return Input.REDSTONE;
        if (isFCCFlapControlActive()) return Input.FLIGHT_COMPUTER;
        if (Double.isFinite(externalTarget)) return Input.EXTERNAL;
        boolean wingBearingMode = bearing.settings().drive().wingBearingMode();
        if (shaftDrivesAngle() && (kineticRpm != 0 || !wingBearingMode)) return Input.KINETIC;
        return wingBearingMode ? Input.REST_ANGLE : Input.HOLD;
    }

    private boolean shaftDrivesAngle() {
        return Double.isFinite(kineticRpm) && !isFCCFlapBearingLinked();
    }

    private boolean hasRedstoneInput() {
        return redstoneInput != NO_REDSTONE && bearing.settings().drive().wingBearingMode();
    }

    boolean hasLocalAngleLimits() {
        return bearing.settings().drive().wingBearingMode() && !bearing.isFireControlBound() && !isFCCFlapControlActive();
    }

    double directDriveStep() {
        return switch (motorInput()) {
            case HOLD -> 0;
            case KINETIC -> bearing.settings().drive().wingBearingMode() ? Double.NaN : kineticRpm * 0.3;
            default -> Double.NaN;
        };
    }

    void sampleKineticInput(ServerLevel level) {
        kineticRpm = Double.NaN;
        BlockPos pos = bearing.support();
        if (!level.hasChunkAt(pos) || Sable.HELPER.getContaining(level, pos) != bearing.parent()) return;
        Direction face = bearing.facing();
        BlockState state = level.getBlockState(pos);
        if (!(state.getBlock() instanceof IRotate rotary) || !rotary.hasShaftTowards(level, pos, state, face)
                || !(level.getBlockEntity(pos) instanceof KineticBlockEntity source) || source.isRemoved()) return;
        double rpm = source.getSpeed() * RotationPropagatorAccessor.createFireControl$getAxisModifier(source, face);
        double rpmLimit = physicalRpmLimit();
        // Create stores signed RPM in the positive direction of each coordinate axis.
        kineticRpm = Double.isFinite(rpm) ? Mth.clamp(rpm, -rpmLimit, rpmLimit) * face.getAxisDirection().getStep() : 0;
    }

    private double physicalRpmLimit() {
        if (bearing.settings().mode() != CustomBearingSettings.Mode.PHYSICAL
                || !SimConfigService.INSTANCE.serverLoaded()) return Double.POSITIVE_INFINITY;
        return SimConfigService.INSTANCE.server().blocks.maxSwivelBearingSpeed.getF();
    }

    void sampleRedstone(Level level) {
        if (!bearing.settings().drive().wingBearingMode()) {
            redstoneInput = NO_REDSTONE;
            return;
        }
        SubLevel parent = bearing.parent();
        BlockPos cell = bearing.cell();
        Direction positive = CustomBearingSettings.positiveRedstoneSide(bearing.facing());
        int positiveSignal = signal(level, parent, cell, positive);
        int negativeSignal = signal(level, parent, cell, positive.getOpposite());
        redstoneInput = positiveSignal == 0 && negativeSignal == 0
                ? NO_REDSTONE : positiveSignal - negativeSignal;
        if (redstoneInput != NO_REDSTONE) {
            externalTarget = Double.NaN;
            if (controlActive) setFCCFlapControlActive(false);
        }
    }

    private static int signal(Level level, @Nullable SubLevel parent, BlockPos cell, Direction side) {
        BlockPos source = cell.relative(side);
        return level.hasChunkAt(source) && Sable.HELPER.getContaining(level, source) == parent
                ? level.getSignal(source, side) : 0;
    }

    void maintainOwner() {}

    void detach() { clearFCCFlapBearingLinked(); }

    void controlReleased() {}

    @Override public boolean isAttachedTo(AbstractContraptionEntity entity) { return isValid() && bearing.dynamic() == entity; }
    @Override public void attach(ControlledContraptionEntity entity) { /* The bearing resolves the assembly by UUID. */ }
    @Override public void onStall() { /* Create owns actor stalls on the moving structure. */ }
    @Override public boolean isValid() { return bearing != null && !isRemoved() && !bearing.isRemoved(); }
    @Override public BlockPos getBlockPosition() { return worldPosition; }
}
