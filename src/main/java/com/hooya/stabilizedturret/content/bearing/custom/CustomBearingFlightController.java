package com.hooya.stabilizedturret.content.bearing.custom;

import ace.flight.api.IFCCFlapBearing;
import ace.flight.block.IntegratedSailBlock;
import ace.flight.block.IntegratedSailBlockEntity;
import ace.flight.neoforge.compat.ContraptionFlapSurfaces;
import ace.flight.physics.AssembledSailCommand;
import ace.flight.physics.IntegratedFlapAerodynamics;
import ace.flight.physics.IntegratedSailMode;
import ace.flight.physics.MountedFlapGeometry;
import ace.flight.compat.ActuatorLinkOwner;
import ace.flight.compat.FlapBearingLinks;
import ace.flight.item.FlightControlToolGunItem;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.context.UseOnContext;
import dev.ryanhcode.sable.api.block.BlockSubLevelLiftProvider;
import dev.ryanhcode.sable.companion.math.Pose3d;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.SubLevel;
import dev.ryanhcode.sable.sublevel.system.SubLevelPhysicsSystem;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Adapts the bearing to ordinary and creative flight computers when Create: Flight Control is present. */
final class CustomBearingFlightController extends CustomBearingController implements IFCCFlapBearing {
    private final AssembledSailCommand coefficients = new AssembledSailCommand();

    private CustomBearingFlightController(BlockPos pos, BlockState state) {
        super(pos, state);
    }

    static void install() throws NoSuchMethodException, IllegalAccessException {
        // Flight Control builds with the same version may expose different external bearing APIs.
        MethodHandles.lookup().findVirtual(FlightControlToolGunItem.class, "useOnBearing",
                MethodType.methodType(InteractionResult.class, UseOnContext.class, BlockEntity.class));
        FlapBearingLinks.setOverlayLookup((level, pos) -> {
            var bearing = CustomBearings.at(level, pos);
            return bearing == null ? null : bearing.controller();
        });
        CustomBearings.installFlightControl(CustomBearingFlightController::new);
    }

    static InteractionResult useToolGun(UseOnContext context, CustomBearingController clicked) {
        return context.getItemInHand().getItem() instanceof FlightControlToolGunItem gun
                ? gun.useOnBearing(context, clicked) : InteractionResult.PASS;
    }

    @Override void maintainOwner() { ActuatorLinkOwner.maintain(this); }

    @Override void detach() { FlapBearingLinks.detach(level, worldPosition, this); }

    @Override void controlReleased() { coefficients.clear(); }

    @Override
    public boolean setFCCAssembledSailCoefficients(Map<Long, Double> settings) {
        return coefficients.publish(bearing.dynamic(), AssembledSailCommand.step(SubLevelPhysicsSystem.get(level)), settings);
    }

    @Override
    public double getFCCAssembledSailCoefficient(long pos) {
        return coefficients.coefficient(bearing.dynamic(), AssembledSailCommand.step(SubLevelPhysicsSystem.get(level)), pos, isFCCFlapControlActive());
    }

    @Override
    public List<FlapSurface> getFCCFlapSurfaces() {
        FlapGeometry geometry = sampleFCCFlapGeometry(1);
        return geometry == null ? List.of() : geometry.surfaces();
    }

    @Override
    public FlapGeometry sampleFCCFlapGeometry(double partial) {
        if (!isFCCFlapBearingAssembled()) return null;
        var dynamic = bearing.dynamic();
        if (dynamic != null && dynamic.getContraption() != null) {
            double angle = dynamic.getAngle((float) partial);
            var layout = bearing.settings();
            var orientation = layout.structureRotation(bearing.facing(), angle);
            Vec3 origin = Vec3.atCenterOf(worldPosition);
            Vec3 root = Vec3.atLowerCornerOf(bearing.assemblyRoot());
            List<FlapSurface> surfaces = new ArrayList<>();
            for (var surface : ContraptionFlapSurfaces.collect(dynamic.getContraption(), true)) {
                Vec3 point = Vec3.atCenterOf(surface.localPos()).add(root).subtract(origin);
                surfaces.add(new FlapSurface(surface.localPos(), surface.blockId(),
                        layout.transform(point, bearing.facing(), orientation).add(origin),
                        CustomBearingSettings.rotate(surface.localNormal(), orientation), surface.parallelDragScalar(),
                        surface.directionlessDragScalar(), null, surface.integrated()));
            }
            return new FlapGeometry(angle, getFCCFlapRotationAxis(), getFCCFlapRotationAnchor(), surfaces);
        }
        if (bearing.physical() instanceof SubLevel child) return samplePhysical(child);
        return null;
    }

    private FlapGeometry samplePhysical(SubLevel child) {
        if (bearing.hasParent() && bearing.parent() == null) return null;
        double angle = bearing.assembly.physicalAngle(child);
        List<FlapSurface> surfaces = new ArrayList<>();
        if (child instanceof ServerSubLevel server) {
            for (var surface : server.getPlot().getLiftProviders()) {
                var block = surface.state().getBlock();
                if (!(block instanceof BlockSubLevelLiftProvider sail)) continue;
                surfaces.add(new FlapSurface(surface.pos(), BuiltInRegistries.BLOCK.getKey(block),
                        Vec3.atCenterOf(surface.pos()), surface.dir(),
                        sail.sable$getParallelDragScalar(), sail.sable$getDirectionlessDragScalar()));
            }
        }
        for (var actor : child.getPlot().getBlockEntityActors()) {
            if (!(actor instanceof IntegratedSailBlockEntity sail) || sail.isRemoved() || !sail.getDefaultEnabled()) continue;
            if (sail.getMode() != IntegratedSailMode.SYMMETRIC) continue;
            var state = sail.getBlockState();
            surfaces.add(new FlapSurface(sail.getBlockPos(), BuiltInRegistries.BLOCK.getKey(state.getBlock()),
                    Vec3.atCenterOf(sail.getBlockPos()), Vec3.atLowerCornerOf(state.getValue(IntegratedSailBlock.FACING).getNormal()),
                    0, 0, null, new IntegratedFlapAerodynamics(sail.tier())));
        }
        try {
            var parent = bearing.parent();
            var local = new FlapGeometry(angle, new Vec3(1, 0, 0), Vec3.ZERO, surfaces);
            var projected = MountedFlapGeometry.toParent(local, child.logicalPose(), parent == null ? new Pose3d() : parent.logicalPose());
            return new FlapGeometry(angle, getFCCFlapRotationAxis(), getFCCFlapRotationAnchor(), projected.surfaces());
        } catch (IllegalArgumentException invalidPose) {
            return null;
        }
    }

}
