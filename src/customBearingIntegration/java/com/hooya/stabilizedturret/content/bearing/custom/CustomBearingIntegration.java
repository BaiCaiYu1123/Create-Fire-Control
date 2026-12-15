package com.hooya.stabilizedturret.content.bearing.custom;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.compat.synaxis.SynaxisNoContactCompat;
import com.hooya.stabilizedturret.content.bearing.BearingStabilizer;
import com.hooya.stabilizedturret.content.bearing.PitchStructureCollision;
import com.hooya.stabilizedturret.content.bearing.StabilizerAxis;
import com.hooya.stabilizedturret.content.bearing.YawLimits;
import com.hooya.stabilizedturret.content.controller.BindingRef;
import com.hooya.stabilizedturret.content.controller.BindingSlot;
import com.hooya.stabilizedturret.content.controller.StabilizerControllerBlockEntity;
import com.hooya.stabilizedturret.registry.ModBlocks;
import dev.ryanhcode.sable.api.SubLevelAssemblyHelper;
import dev.ryanhcode.sable.api.sublevel.ServerSubLevelContainer;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.api.sublevel.ticket.SubLevelLoadingTicketType;
import dev.ryanhcode.sable.companion.math.BoundingBox3i;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.system.SubLevelPhysicsSystem;
import dev.simulated_team.simulated.content.blocks.swivel_bearing.SwivelBearingBlock;
import dev.simulated_team.simulated.content.blocks.swivel_bearing.SwivelBearingBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Unit;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.common.util.FakePlayerFactory;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.joml.Vector3d;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** Two stacked joints on a free, grounded base. Exercise entity and block-entity tick ordering. */
@EventBusSubscriber(modid = StabilizedTurret.MOD_ID)
public final class CustomBearingIntegration {
    private static ServerLevel level;
    private static int age;
    private static boolean done;
    private static final List<Rig> rigs = new ArrayList<>();

    @SubscribeEvent public static void start(ServerStartedEvent event) {
        level = event.getServer().overworld();
        try {
            for (int i = 0; i < 4; i++) rigs.add(new Rig(i));
        } catch (Throwable error) { finish(error); }
    }

    @SubscribeEvent public static void tick(ServerTickEvent.Pre event) {
        if (level == null || done) return;
        try {
            age++;
            for (Rig rig : rigs) rig.tick();
            if (age == 100) finish(null);
        } catch (Throwable error) { finish(error); }
    }

    private record Joint(BindingRef ref, StabilizerAxis axis, ServerSubLevel body) {}

    private static class Rig {
        final int index;
        final ServerSubLevel base;
        final StabilizerControllerBlockEntity controller;
        Joint yaw, pitch;
        double maxRise, maxSpeed, startY;

        Rig(int index) {
            this.index = index;
            BlockPos root = new BlockPos(8 + index * 16, 161, 8);
            level.setChunkForced(root.getX() >> 4, 0, true);
            level.getChunk(root);
            for (BlockPos pos : BlockPos.betweenClosed(root.offset(-6, -1, -6), root.offset(6, -1, 6)))
                level.setBlockAndUpdate(pos, Blocks.STONE.defaultBlockState());
            var cells = BlockPos.betweenClosedStream(root.offset(-2, 0, -2), root.offset(2, 0, 2))
                    .map(BlockPos::immutable).toList();
            for (BlockPos cell : cells) level.setBlockAndUpdate(cell, Blocks.STONE.defaultBlockState());
            base = force(SubLevelAssemblyHelper.assembleBlocks(level, root, cells, BoundingBox3i.from(cells)));
            var pos = root.south(5);
            level.setBlockAndUpdate(pos, ModBlocks.STABILIZER_CONTROLLER.get().defaultBlockState());
            controller = (StabilizerControllerBlockEntity) level.getBlockEntity(pos);
        }

        void tick() throws Exception {
            if (age == 4) yaw = assemble(base.getPlot().getCenterBlock().above(), Direction.UP, (index & 1) != 0);
            if (age == 8) pitch = assemble(yaw.body.getPlot().getCenterBlock().above(2), Direction.EAST, (index & 2) != 0);
            if (age == 16) {
                controller.bind(BindingSlot.YAW, yaw.ref);
                controller.bind(BindingSlot.PITCH, pitch.ref);
            }
            if (age == 35) controller.setBearingSettings(BindingSlot.YAW, yaw.ref.pos(),
                    0, 0, 30, false, false, new Vec3(0, 1, 0), YawLimits.UNLIMITED);
            if (age == 50) {
                check(controller.unbindDevice(BindingSlot.PITCH, 0, pitch.ref.pos()), "unbind pitch");
                check(controller.unbindDevice(BindingSlot.YAW, 0, yaw.ref.pos()), "unbind yaw");
            }
            if (age == 55) {
                controller.bind(BindingSlot.PITCH, pitch.ref);
                controller.bind(BindingSlot.YAW, yaw.ref);
            }
            if (age == 70) {
                check(controller.unbindDevice(BindingSlot.PITCH, 0, pitch.ref.pos()), "release inner bearing");
            }
            if (age == 76) {
                check(SynaxisNoContactCompat.exists(level, base.getUniqueId(), pitch.body.getUniqueId()),
                        "inner load collides with base while only outer joint is bound on rig " + index);
                controller.bind(BindingSlot.PITCH, pitch.ref);
            }
            if (age == 82) controller.setBearingSettings(BindingSlot.PITCH, pitch.ref.pos(),
                    20, 45, 30, false, false, new Vec3(0, .5, 0), YawLimits.UNLIMITED);
            if (age < 15) return;
            var pipeline = SubLevelPhysicsSystem.require(level).getPipeline();
            double speed = pipeline.getLinearVelocity(base, new Vector3d()).length();
            if (age == 15) startY = base.logicalPose().position().y();
            double rise = base.logicalPose().position().y() - startY;
            maxSpeed = Math.max(maxSpeed, speed);
            maxRise = Math.max(maxRise, rise);
            check(maxRise < .05 && maxSpeed < .5, "base lifted on rig " + index);
            if (age > 16 && age < 50 || age > 55 && age < 70 || age > 76) {
                check(BearingStabilizer.ownsJoint(yaw.axis) && BearingStabilizer.ownsJoint(pitch.axis),
                        "missing joint on rig " + index);
                check(PitchStructureCollision.isDisabled(level, pitch.body)
                        && !PitchStructureCollision.isDisabled(level, yaw.body)
                        && !PitchStructureCollision.isDisabled(level, base), "collision state on rig " + index);
            } else if (age > 50 && age < 55) {
                check(!BearingStabilizer.ownsJoint(yaw.axis) && !BearingStabilizer.ownsJoint(pitch.axis)
                        && !PitchStructureCollision.isDisabled(level, pitch.body), "release on rig " + index);
            }
            if (age == 46 || age == 49) {
                var pivot = new Vector3d();
                check(yaw.axis.childAnchor(pivot), "missing pivot");
                yaw.body.logicalPose().transformPosition(pivot);
                base.logicalPose().transformPositionInverse(pivot);
                var target = yaw.axis.parentAnchor();
                if (!yaw.ref.isCustomBearing()) target.y += 1;
                double gap = pivot.distance(target);
                check(gap > .1 && gap < .8, "offset did not advance smoothly on rig " + index + ", gap=" + gap);
            }
        }
    }

    private static Joint assemble(BlockPos cell, Direction face, boolean custom) throws Exception {
        level.setBlockAndUpdate(cell.relative(face.getOpposite()), Blocks.STONE.defaultBlockState());
        level.setBlockAndUpdate(cell.relative(face), Blocks.STONE.defaultBlockState());
        if (custom) {
            check(CustomBearings.attach(level, cell.relative(face.getOpposite()), face), "attach");
            var bearing = CustomBearings.at(level, cell);
            bearing.setSettings(bearing.settings().withMode(CustomBearingSettings.Mode.PHYSICAL));
            var result = bearing.assembly.assemble(level, FakePlayerFactory.getMinecraft(level));
            check(result == CustomBearingAssembly.Result.NONE, "custom assembly " + result);
            return new Joint(BindingRef.capture(bearing), bearing.fireControl(), force((ServerSubLevel) bearing.physical()));
        }
        var block = BuiltInRegistries.BLOCK.get(ResourceLocation.parse("simulated:swivel_bearing"));
        level.setBlockAndUpdate(cell, block.defaultBlockState().setValue(SwivelBearingBlock.FACING, face));
        var bearing = (SwivelBearingBlockEntity) level.getBlockEntity(cell);
        bearing.assemble();
        check(bearing.isAssembled(), "swivel assembly");
        return new Joint(BindingRef.capture(level, cell), StabilizerAxis.of(bearing),
                force((ServerSubLevel) SubLevelContainer.getContainer(level).getSubLevel(bearing.getSubLevelID())));
    }

    private static ServerSubLevel force(ServerSubLevel body) {
        ((ServerSubLevelContainer) SubLevelContainer.getContainer(level))
                .addForceLoadTicket(body, SubLevelLoadingTicketType.COMMAND_FORCED, Unit.INSTANCE);
        return body;
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError("tick " + age + " " + message);
    }

    private static void finish(Throwable error) {
        done = true;
        try {
            if (error != null) error.printStackTrace();
            String result = (error == null ? "PASS" : "FAIL " + error) + " " + SynaxisNoContactCompat.backendName();
            for (var rig : rigs) result += "\nrig " + rig.index + " maxRise=" + rig.maxRise + " maxSpeed=" + rig.maxSpeed;
            Files.writeString(Path.of("custom-bearing-result.txt"), result);
        } catch (Exception failure) { throw new RuntimeException(failure); }
        finally { level.getServer().halt(false); }
    }
}
