package com.hooya.stabilizedturret.content.bearing.custom;

import com.hooya.stabilizedturret.content.bearing.BearingHinge;
import com.simibubi.create.content.contraptions.AssemblyException;
import com.simibubi.create.content.contraptions.bearing.BearingContraption;
import com.simibubi.create.content.contraptions.glue.SuperGlueEntity;
import com.simibubi.create.infrastructure.config.AllConfigs;
import dev.ryanhcode.sable.Sable;
import dev.ryanhcode.sable.api.SubLevelAssemblyHelper;
import dev.ryanhcode.sable.api.SubLevelAssemblyHelper.AssemblyTransform;
import dev.ryanhcode.sable.api.physics.constraint.GenericConstraintHandle;
import dev.ryanhcode.sable.api.physics.constraint.PhysicsConstraintHandle;
import dev.ryanhcode.sable.api.physics.constraint.RotaryConstraintConfiguration;
import dev.ryanhcode.sable.api.physics.constraint.RotaryConstraintHandle;
import dev.ryanhcode.sable.api.physics.mass.MassData;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.companion.math.BoundingBox3i;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.SubLevel;
import dev.ryanhcode.sable.sublevel.plot.LevelPlot;
import dev.ryanhcode.sable.sublevel.storage.SubLevelRemovalReason;
import dev.ryanhcode.sable.sublevel.system.SubLevelPhysicsSystem;
import dev.simulated_team.simulated.service.SimConfigService;
import net.createmod.catnip.math.AngleHelper;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;
import org.joml.Quaterniond;
import org.joml.Vector3d;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static com.hooya.stabilizedturret.content.bearing.custom.CustomBearingSettings.vec;
import static com.hooya.stabilizedturret.content.bearing.custom.CustomBearingSettings.vector;

final class CustomBearingAssembly {
    enum Result { NONE, NO_BLOCKS, TOO_LARGE, PROTECTED, BLOCKED, NOT_LOADED, FAILED }

    private static final Direction[] POSITIVE_FACES = {Direction.UP, Direction.SOUTH, Direction.EAST};

    private final CustomBearingEntity bearing;
    private PhysicsConstraintHandle hinge;
    private ServerSubLevel jointChild;
    private ServerSubLevel jointParent;
    private final Vector3d jointParentAxis = new Vector3d();
    private final Vector3d jointChildAxis = new Vector3d();
    private CustomBearingSettings jointSettings;
    private double drivenAngle = Double.NaN;
    private double previousDrivenAngle;
    private boolean relocate;
    private boolean jointLimitsEnabled;
    private @Nullable AnchorTransition transition;

    private record AnchorTransition(Vector3d current, Vector3d target, Quaterniond frame) {}

    CustomBearingAssembly(CustomBearingEntity bearing) {
        this.bearing = bearing;
    }

    Result assemble(ServerLevel level, ServerPlayer player) throws AssemblyException {
        if (bearing.assembled()) return Result.NONE;
        BlockPos root = level.getBlockState(bearing.cell()).isAir() ? bearing.cell().relative(bearing.facing()) : bearing.cell();
        SubLevel parent = bearing.parent();
        if (Sable.HELPER.getContaining(level, root) != parent || level.getBlockState(root).isAir()) return Result.NO_BLOCKS;

        var settings = bearing.settings();
        double initialAngle = !bearing.isFireControlBound() && settings.drive().wingBearingMode() ? settings.angle() : 0;
        if (!bearing.isFireControlBound() && settings.mode() == CustomBearingSettings.Mode.DYNAMIC) {
            return assembleDynamic(level, player, root, parent, initialAngle);
        }

        var container = SubLevelContainer.getContainer(level);
        if (container == null || container.physicsSystem() == null) return Result.NOT_LOADED;
        if (level.getBlockState(root).getDestroySpeed(level, root) < 0) return Result.NO_BLOCKS;
        var glue = new HashSet<SuperGlueEntity>();
        var result = SubLevelAssemblyHelper.gatherConnectedBlocks(root, level,
                AllConfigs.server().kinetics.maxBlocksMoved.get(), (from, fromState, to, toState, face) ->
                        face != null && !to.equals(bearing.support()) && Sable.HELPER.getContaining(level, to) == parent
                                && toState.getDestroySpeed(level, to) >= 0
                                && SuperGlueEntity.isGlued(level, from, face, glue));
        if (result.assemblyState() == SubLevelAssemblyHelper.GatherResult.State.TOO_MANY_BLOCKS) return Result.TOO_LARGE;
        if (result.blocks().isEmpty()) return Result.NO_BLOCKS;
        if (!canMove(level, player, result.blocks())) return Result.PROTECTED;

        List<GlueFace> glued = glueFaces(level, result.blocks(), glue);
        ServerSubLevel child = SubLevelAssemblyHelper.assembleBlocks(level, root, result.blocks(), result.boundingBox());
        bearing.setAssembly(child.getUniqueId(), root, 0);
        bearing.rememberPhysicalPlot(child.getPlot().plotPos);
        drivenAngle = initialAngle;
        previousDrivenAngle = drivenAngle;
        relocate = true;
        copyGlue(level, glued, child.getPlot().getCenterBlock().subtract(root));
        return tickPhysical(level, child, drivenAngle) ? Result.NONE : Result.FAILED;
    }

    private Result assembleDynamic(ServerLevel level, ServerPlayer player, BlockPos root, @Nullable SubLevel parent,
                                   double initialAngle) throws AssemblyException {
        Direction face = bearing.facing();
        var contraption = new BearingContraption(false, face) {
            @Override
            protected boolean isAnchoringBlockAt(BlockPos pos) {
                return pos.equals(bearing.support()) || Sable.HELPER.getContaining(level, pos) != parent;
            }
        };
        if (!contraption.searchMovedStructure(level, root, null) || contraption.getBlocks().isEmpty()) return Result.NO_BLOCKS;
        var positions = contraption.getBlocks().keySet().stream().map(root::offset).toList();
        if (!canMove(level, player, positions)) return Result.PROTECTED;
        if (positions.contains(bearing.support())) return Result.PROTECTED;
        contraption.startMoving(level);
        AABB bounds = new AABB(BlockPos.ZERO);
        for (var pos : contraption.getBlocks().keySet()) bounds = bounds.minmax(new AABB(pos));
        contraption.bounds = bounds;

        contraption.removeBlocksFromWorld(level, BlockPos.ZERO);
        var entity = CustomBearingContraption.create(bearing, contraption, initialAngle);
        if (!level.addFreshEntity(entity)) {
            // Create has already captured blocks and glue. Return them if another mod rejects the entity.
            contraption.stop(level);
            contraption.addBlocksToWorld(level, entity.makeStructureTransform());
            return Result.FAILED;
        }
        bearing.setAssembly(entity.getUUID(), root, entity.getId());
        drivenAngle = initialAngle;
        return Result.NONE;
    }

    private static boolean canMove(ServerLevel level, ServerPlayer player, Iterable<BlockPos> blocks) {
        for (BlockPos pos : blocks) if (!level.mayInteract(player, pos)) return false;
        return true;
    }

    Result disassemble(ServerLevel level, @Nullable ServerPlayer player) {
        reconcilePhysical(level);
        if (!bearing.assembled()) return Result.NONE;
        BlockPos root = bearing.assemblyRoot();
        if (bearing.settings().mode() == CustomBearingSettings.Mode.DYNAMIC) {
            var moved = bearing.dynamic();
            if (moved == null || moved.getContraption() == null) return Result.NOT_LOADED;
            var positions = moved.getContraption().getBlocks().keySet().stream().map(root::offset).toList();
            var check = checkDestination(level, player, positions);
            if (check != Result.NONE) return check;
            moved.disassemble();
        } else {
            if (!(bearing.physical() instanceof ServerSubLevel child)) {
                if (!canClearMissingLegacy(level)) return Result.NOT_LOADED;
                bearing.clearAssembly();
                return Result.NONE;
            }
            BlockPos childRoot = bearing.physicalRoot(child);
            BlockPos shift = root.subtract(childRoot);
            Set<BlockPos> blocks = plotBlocks(child.getPlot());
            var check = checkDestination(level, player, blocks.stream().map(shift::offset).toList());
            if (check != Result.NONE) return check;

            List<GlueFace> glued = glueFaces(level, blocks, new HashSet<>());
            removeHinge();
            if (!blocks.isEmpty()) {
                var transform = new AssemblyTransform(childRoot, root, 0, Rotation.NONE, level);
                SubLevelAssemblyHelper.moveOtherStuff(level, transform, blocks, BoundingBox3i.from(blocks));
                SubLevelAssemblyHelper.moveBlocks(level, transform, blocks);
                copyGlue(level, glued, shift);
            }
            SubLevelContainer.getContainer(level).removeSubLevel(child, SubLevelRemovalReason.REMOVED);
        }
        bearing.clearAssembly();
        return Result.NONE;
    }

    private boolean canClearMissingLegacy(ServerLevel level) {
        var container = SubLevelContainer.getContainer(level);
        var id = bearing.assemblyId();
        if (id == null || bearing.physicalPlot() != null || container == null) return false;
        var holding = container.getHoldingChunkMap();
        return holding != null && holding.getHoldingSubLevel(id) == null && holding.getStorage() != null
                && LegacyPhysicalAssembly.isMissing(holding.getStorage().getFolder(), id);
    }

    void reconcilePhysical(ServerLevel level) {
        var id = bearing.assemblyId();
        if (id == null || bearing.settings().mode() != CustomBearingSettings.Mode.PHYSICAL) return;
        var container = SubLevelContainer.getContainer(level);
        if (container == null || container.getHoldingChunkMap() == null) return;
        if (container.getSubLevel(id) instanceof ServerSubLevel child) {
            if (child.isRemoved()) bearing.clearAssembly();
            else bearing.rememberPhysicalPlot(child.getPlot().plotPos);
            return;
        }
        var plot = bearing.physicalPlot();
        if (plot == null) return;
        var origin = container.getOrigin();
        int x = plot.x - origin.x;
        int z = plot.z - origin.y;
        int side = 1 << container.getLogSideLength();
        if (x < 0 || z < 0 || x >= side || z >= side) return;
        // An unloaded Sable plot keeps its occupied slot until it is permanently removed.
        if (!container.getOccupancy().get(container.getIndex(x, z)) || container.getSubLevel(x, z) != null) {
            bearing.clearAssembly();
        }
    }

    private Result checkDestination(ServerLevel level, @Nullable ServerPlayer player, Iterable<BlockPos> positions) {
        for (BlockPos pos : positions) {
            if (!level.hasChunkAt(pos) || Sable.HELPER.getContaining(level, pos) != bearing.parent()) return Result.NOT_LOADED;
            if (player != null && !level.mayInteract(player, pos)) return Result.PROTECTED;
            var state = level.getBlockState(pos);
            if (level.isOutsideBuildHeight(pos) || (!state.isAir() && !state.liquid())) return Result.BLOCKED;
        }
        return Result.NONE;
    }

    void tick(ServerLevel level) {
        if (!bearing.assembled()) return;
        if (!Double.isFinite(drivenAngle)) drivenAngle = bearing.currentAngle();
        previousDrivenAngle = drivenAngle;
        if (bearing.isFireControlBound()) {
            if (!(bearing.physical() instanceof ServerSubLevel child)) {
                bearing.fireControl().resetStabilizer();
                return;
            }
            var control = bearing.fireControl();
            var settings = bearing.settings();
            // The active joint already follows its parent anchor at a bounded rate. Moving
            // just this body by teleport would stretch every joint mounted on it.
            if (!relocate && control.ownsPhysicalJoint() && !frameChanged(settings)) {
                jointSettings = settings;
            }
            if (layoutChanged(settings) || relocate) {
                control.resetStabilizer();
                previousDrivenAngle = drivenAngle = bearing.currentAngle();
                tickPhysical(level, child, drivenAngle);
            }
            control.tick(level);
            double measured = physicalAngle(child);
            if (control.ownsPhysicalJoint()) {
                previousDrivenAngle = drivenAngle = measured;
            } else if (hinge == null || !hinge.isValid() || jointLimitsEnabled) {
                previousDrivenAngle = drivenAngle = measured;
                tickPhysical(level, child, drivenAngle);
            }
            if (!control.ownsPhysicalJoint()) bearing.setTargetAngle(drivenAngle);
            bearing.setCurrentAngle(measured);
            return;
        }
        var controller = bearing.controller();
        controller.sampleRedstone(level);
        controller.sampleKineticInput(level);
        boolean physical = bearing.settings().mode() == CustomBearingSettings.Mode.PHYSICAL;
        var system = physical ? SubLevelPhysicsSystem.get(level) : null;
        if (!physical || system != null && !system.getPaused()) {
            double directStep = controller.directDriveStep();
            if (Double.isFinite(directStep)) {
                drivenAngle = Mth.wrapDegrees(drivenAngle + directStep);
                bearing.setTargetAngle(drivenAngle);
            } else {
                double target = controller.getFCCFlapTargetAngleDeg();
                double speed = controller.getFCCFlapMaxAngularSpeedDegPerSecond();
                drivenAngle = controller.hasLocalAngleLimits() ? bearing.settings().drive().advance(drivenAngle, target, speed)
                        : CustomBearingSettings.Drive.advanceUnbounded(drivenAngle, target, speed);
                bearing.setTargetAngle(target);
            }
        }

        var moved = bearing.dynamic();
        if (moved != null) {
            moved.drive(bearing.settings(), bearing.facing(), drivenAngle);
            bearing.setDynamicNetworkId(moved.getId());
            bearing.setCurrentAngle(drivenAngle);
        } else if (bearing.physical() instanceof ServerSubLevel child && tickPhysical(level, child, drivenAngle)) {
            bearing.setCurrentAngle(physicalAngle(child));
        }
    }

    double physicalAngle(SubLevel child) {
        Quaterniond relative = new Quaterniond(child.logicalPose().orientation());
        if (bearing.parent() instanceof SubLevel parent) {
            relative = new Quaterniond(parent.logicalPose().orientation()).conjugate().mul(relative);
        }
        relative.mul(bearing.settings().restRotation().conjugate());
        Vec3 axis = bearing.settings().axis(bearing.facing());
        double sine = relative.x * axis.x + relative.y * axis.y + relative.z * axis.z;
        double angle = Mth.wrapDegrees(Math.toDegrees(2 * Math.atan2(sine, relative.w)));
        if (!bearing.controller().hasLocalAngleLimits()) return angle;
        double reference = Double.isFinite(drivenAngle) ? drivenAngle : bearing.currentAngle();
        return reference + Mth.wrapDegrees(angle - reference);
    }

    private boolean layoutChanged(CustomBearingSettings settings) {
        return frameChanged(settings) || jointSettings != null && !jointSettings.offset().equals(settings.offset());
    }

    private boolean frameChanged(CustomBearingSettings settings) {
        return jointSettings != null && (!jointSettings.pivotOffset().equals(settings.pivotOffset())
                || rotationChanged(settings));
    }

    private boolean rotationChanged(CustomBearingSettings settings) {
        return !jointSettings.restAngles().equals(settings.restAngles())
                || jointSettings.yaw() != settings.yaw() || jointSettings.tilt() != settings.tilt()
                || jointSettings.axisTwist() != settings.axisTwist();
    }

    private boolean tickPhysical(ServerLevel level, ServerSubLevel child, double angle) {
        var system = SubLevelPhysicsSystem.get(level);
        if (system == null || (bearing.hasParent() && bearing.parent() == null) || child.getMassTracker().isInvalid()) {
            removeHinge();
            return false;
        }
        ServerSubLevel parent = bearing.parent() instanceof ServerSubLevel value ? value : null;
        if (parent == child) {
            removeHinge();
            return false;
        }
        CustomBearingSettings settings = bearing.settings();
        var pipeline = system.getPipeline();
        Vec3 bearingCenter = Vec3.atCenterOf(bearing.cell());
        Vec3 shift = Vec3.atLowerCornerOf(bearing.physicalRoot(child).subtract(bearing.assemblyRoot()));
        Vec3 parentPivot = bearingCenter.add(settings.pivot(bearing.facing()));
        Vec3 childPivot = bearingCenter.add(settings.childJointOffset(bearing.facing())).add(shift);
        Vec3 axis = settings.axis(bearing.facing());
        var frame = new Quaterniond().rotationTo(1, 0, 0, axis.x, axis.y, axis.z);
        boolean layoutChanged = layoutChanged(settings);
        boolean limitsEnabled = bearing.controller().hasLocalAngleLimits();
        boolean limitsChanged = limitsEnabled && jointSettings != null
                && (jointSettings.drive().negativeLimit() != settings.drive().negativeLimit()
                || jointSettings.drive().positiveLimit() != settings.drive().positiveLimit());
        boolean rebuild = hinge == null || !hinge.isValid()
                || parent != jointParent || child != jointChild || layoutChanged || relocate || jointLimitsEnabled != limitsEnabled;
        var childFrame = settings.restRotation().conjugate().mul(frame);
        if (rebuild) {
            boolean reposition = relocate || layoutChanged && (rotationChanged(settings)
                    || !bearing.isFireControlBound() && hinge != null);
            removeHinge();
            var anchor = vector(parentPivot);
            if (reposition) {
                Quaterniond orientation = settings.structureRotation(bearing.facing(), angle);
                Vec3 restCenter = vec(child.logicalPose().rotationPoint()).subtract(shift).subtract(bearingCenter);
                var localDestination = vector(settings.transform(restCenter, bearing.facing(), orientation).add(bearingCenter));
                var destination = new Vector3d(localDestination);
                if (parent != null) {
                    parent.logicalPose().transformPosition(destination);
                    orientation.premul(parent.logicalPose().orientation());
                }
                pipeline.teleport(child, destination, orientation);
                pipeline.resetVelocity(child);
                if (parent != null) {
                    pipeline.addLinearAndAngularVelocity(child, Sable.HELPER.getVelocity(level, parent, localDestination),
                            pipeline.getAngularVelocity(parent, new Vector3d()));
                }
                system.updatePose(child);
            } else {
                // A saved assembly or a released servo may still be travelling to its offset.
                // Start at the solved pivot so reattaching cannot consume the whole gap at once.
                var current = child.logicalPose().transformPosition(vector(childPivot));
                if (parent != null) parent.logicalPose().transformPositionInverse(current);
                if (!current.isFinite() || parent != null && !parent.getPlot().contains(current)) return false;
                if (current.distanceSquared(anchor) > 1e-6) {
                    transition = new AnchorTransition(current, anchor, frame);
                    anchor = current;
                }
            }
            if (transition == null && !limitsEnabled && settings.restAngles().equals(Vec3.ZERO)) {
                var normal = vector(axis);
                hinge = pipeline.addConstraint(parent, child, new RotaryConstraintConfiguration(
                        vector(parentPivot), vector(childPivot), normal, normal));
            } else {
                // The same five rotary locks with explicit frames or optional angle stops.
                hinge = BearingHinge.create(pipeline, parent, child, anchor, vector(childPivot), frame, childFrame);
            }
            if (hinge == null || !hinge.isValid()) return false;
            hinge.setContactsEnabled(false);
            jointParent = parent;
            jointChild = child;
            jointParentAxis.set(axis.x, axis.y, axis.z);
            childFrame.transform(jointChildAxis.set(1, 0, 0));
            jointLimitsEnabled = limitsEnabled;
            relocate = false;
        }
        if (rebuild || angle != previousDrivenAngle || limitsChanged) {
            pipeline.wakeUp(child);
            if (parent != null) pipeline.wakeUp(parent);
        }
        jointSettings = settings;
        return true;
    }

    void physicsTick(SubLevelPhysicsSystem system, double timeStep) {
        if (bearing.isFireControlBound()) bearing.fireControl().applyPending(system.getLevel());
        if (hinge == null || !hinge.isValid() || jointChild == null || jointChild.isRemoved() || jointChild.getMassTracker().isInvalid()
                || jointParent != null && (jointParent.isRemoved() || jointParent.getMassTracker().isInvalid())) return;
        if (transition != null && hinge instanceof GenericConstraintHandle generic) {
            boolean reached = BearingHinge.advanceAnchor(transition.current, transition.target, timeStep);
            generic.setFrame1(transition.current, transition.frame);
            system.getPipeline().wakeUp(jointChild);
            if (reached) transition = null;
        }
        double childInertia = projectedInertia(jointChild.getMassTracker(), jointChildAxis);
        double parentInertia = jointParent == null ? 0 : projectedInertia(jointParent.getMassTracker(), jointParentAxis);
        double inertia = Math.max(10, Math.max(childInertia, parentInertia));
        var config = SimConfigService.INSTANCE.server().physics;
        float goal = AngleHelper.angleLerp(system.getPartialPhysicsTick(), previousDrivenAngle, drivenAngle);
        hinge.setMotor(RotaryConstraintHandle.DEFAULT_AXIS, AngleHelper.rad(goal),
                config.swivelBearingStiffness.getF() * inertia, config.swivelBearingDamping.getF() * inertia, false, 0);
        if (jointLimitsEnabled && hinge instanceof GenericConstraintHandle limited) {
            var drive = jointSettings.drive();
            // Allow the interpolated target to return into newly narrowed stops.
            double min = Math.min(drive.negativeLimit(), goal);
            double max = Math.max(drive.positiveLimit(), goal);
            limited.setLimit(RotaryConstraintHandle.DEFAULT_AXIS, Math.toRadians(min), Math.toRadians(max));
        }
    }

    private static double projectedInertia(MassData body, Vector3d axis) {
        return body.getInertiaTensor().transform(axis, new Vector3d()).dot(axis);
    }

    void mountMoved() {
        relocate = true;
    }

    void removeHinge() {
        if (hinge != null && hinge.isValid()) hinge.remove();
        hinge = null;
        transition = null;
        jointChild = null;
        jointParent = null;
    }

    void reset() {
        removeHinge();
        jointSettings = null;
        drivenAngle = Double.NaN;
        jointLimitsEnabled = false;
        relocate = false;
    }

    static Set<BlockPos> plotBlocks(LevelPlot plot) {
        Set<BlockPos> blocks = new LinkedHashSet<>();
        for (var holder : plot.getLoadedChunks()) {
            var chunk = holder.getChunk();
            int minX = chunk.getPos().getMinBlockX();
            int minZ = chunk.getPos().getMinBlockZ();
            var sections = chunk.getSections();
            for (int i = 0; i < sections.length; i++) {
                var section = sections[i];
                if (section.hasOnlyAir()) continue;
                int minY = chunk.getSectionYFromSectionIndex(i) << 4;
                for (int x = 0; x < 16; x++) for (int y = 0; y < 16; y++) for (int z = 0; z < 16; z++) {
                    if (section.getBlockState(x, y, z).isAir()) continue;
                    blocks.add(new BlockPos(minX + x, minY + y, minZ + z));
                }
            }
        }
        return blocks;
    }

    private record GlueFace(BlockPos pos, Direction face) {}

    private static List<GlueFace> glueFaces(Level level, Set<BlockPos> blocks, Set<SuperGlueEntity> cache) {
        var result = new ArrayList<GlueFace>();
        for (BlockPos pos : blocks) for (Direction face : POSITIVE_FACES) {
            if (blocks.contains(pos.relative(face)) && SuperGlueEntity.isGlued(level, pos, face, cache)) {
                result.add(new GlueFace(pos, face));
            }
        }
        return result;
    }

    private static void copyGlue(ServerLevel level, List<GlueFace> glue, BlockPos shift) {
        for (var edge : glue) {
            BlockPos first = edge.pos().offset(shift);
            if (!SuperGlueEntity.isGlued(level, first, edge.face(), null)) {
                level.addFreshEntity(new SuperGlueEntity(level, new AABB(first).minmax(new AABB(first.relative(edge.face())))));
            }
        }
    }
}
