package com.hooya.stabilizedturret.content.controller;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.config.FireControlSettings;
import com.hooya.stabilizedturret.network.RadarSessionPayload;
import com.hooya.stabilizedturret.registry.ModBlocks;
import dev.ryanhcode.sable.api.sublevel.SubLevelContainer;
import dev.ryanhcode.sable.companion.math.Pose3d;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.storage.SubLevelRemovalReason;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.entity.ProjectileImpactEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.joml.Vector3d;

import java.util.ArrayList;
import java.util.Set;
import java.util.UUID;

@EventBusSubscriber(modid = StabilizedTurret.MOD_ID)
public final class RadarChaffIntegrationChecks {
    private static MianbaoAircraftCompat.WeaponType expected;
    private static Entity captured;

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public static void capture(EntityJoinLevelEvent event) {
        if (expected != null && !event.getLevel().isClientSide()
                && MianbaoAircraftCompat.typeOf(event.getEntity()) == expected) captured = event.getEntity();
    }

    static void verify(ServerLevel level) throws Exception {
        long start = level.getGameTime();
        boolean raycast = FireControlSettings.RADAR_RAYCAST.get();
        FireControlSettings.RADAR_RAYCAST.set(false);
        BlockPos station = new BlockPos(560, 230, 560);
        var trackRadar = installRadar(level, station);
        var twsRadar = installRadar(level, station.south(36));
        ServerSubLevel target = aircraft(level, trackRadar.getRadarOrigin().add(3_400, 0, 0));
        ServerSubLevel other = aircraft(level, twsRadar.getRadarOrigin().add(3_400, 0, 0));
        UUID targetId = target.getUniqueId(), otherId = other.getUniqueId();
        var scan = StabilizerControllerBlockEntity.class.getDeclaredMethod("updateRadarScan", boolean.class);
        var cycle = StabilizerControllerBlockEntity.class.getDeclaredMethod("cycleAircraftRadarTarget");
        var lock = StabilizerControllerBlockEntity.class.getDeclaredMethod("toggleAircraftTrack");
        scan.setAccessible(true);
        cycle.setAccessible(true);
        lock.setAccessible(true);
        var shots = new ArrayList<Entity>();
        try {
            scan.invoke(trackRadar, true);
            scan.invoke(twsRadar, true);
            cycle.invoke(trackRadar);
            cycle.invoke(twsRadar);
            require(targetId.equals(trackRadar.getAircraftSelectedTargetId())
                            && otherId.equals(twsRadar.getAircraftSelectedTargetId()), "fixture radar selections");

            var pipeline = SubLevelContainer.getContainer(level).physicsSystem().getPipeline();
            pipeline.addLinearAndAngularVelocity(target, new Vector3d(-15, 0, 0), new Vector3d());
            trackRadar.tryChaffInterference(Set.of(targetId), () -> {
                throw new AssertionError("a closing rate of exactly 15 m/s entered the roll");
            });
            pipeline.resetVelocity(target);

            lock.invoke(trackRadar);
            scan.invoke(trackRadar, true);
            var original = trackRadar.getRadarContact(targetId);
            require(trackRadar.getAircraftRadarMode() == AircraftRadarMode.TRACK && original != null,
                    "fixture hard lock");
            var aim9x = MianbaoAircraftCompat.WeaponType.AIM_9X;
            Entity airborneAim9x = launch(trackRadar, "aim_9x_rack", aim9x, false);
            shots.add(airborneAim9x);
            require(!airborneAim9x.getPersistentData().contains(InfraredSeeker.TAG), "fixture AIM-9X is on datalink");

            releaseChaff(level, targetId, original.center());
            require(trackRadar.getRadarContact(targetId) == null && trackRadar.getRadarLockedSubLevelId() == null
                            && trackRadar.getAircraftDatalinkContact(targetId) == null,
                    "jammed contact leaked into hard track or datalink");
            require(targetId.equals(RadarLockMemory.displayLock(trackRadar))
                            && original.center().equals(trackRadar.getAircraftChaffLaunchContact().center())
                            && trackRadar.getAircraftChaffLaunchContact().velocity().equals(Vec3.ZERO),
                    "hard lock did not freeze its last sample");
            require(otherId.equals(twsRadar.getAircraftSelectedTargetId()) && twsRadar.getRadarContact(targetId) == null
                            && chaffContact(twsRadar, targetId).marker() != null,
                    "unselected TWS target did not start its HUD coast");
            requireFrozen(airborneAim9x, original.center());

            Entity radarShot = launch(trackRadar, "medium_missile_rack", MianbaoAircraftCompat.WeaponType.MEDIUM, true);
            shots.add(radarShot);
            Entity aim9xShot = launch(trackRadar, "aim_9x_rack", aim9x, false);
            shots.add(aim9xShot);
            requireFrozen(radarShot, original.center());
            requireFrozen(aim9xShot, original.center());

            target.logicalPose().position().add(5, 0, 0);
            target.updateBoundingBox();
            target.forceUpdateGlobalBounds();
            pipeline.addLinearAndAngularVelocity(target, new Vector3d(-15, 0, 0), new Vector3d());
            time(level, start + 1);
            scan.invoke(trackRadar, true);
            require(trackRadar.getRadarContact(targetId) == null
                            && original.center().equals(trackRadar.getAircraftChaffLaunchContact().center()),
                    "a closing rate of exactly 15 m/s moved or recovered the frame");
            pipeline.addLinearAndAngularVelocity(target, new Vector3d(-1, 0, 0), new Vector3d());
            time(level, start + 2);
            scan.invoke(trackRadar, false);
            require(targetId.equals(trackRadar.getRadarLockedSubLevelId()) && trackRadar.getRadarContact(targetId) != null,
                    "early hard-lock recovery waited for the regular scan");
            requireFrozen(radarShot, original.center());
            var restore = MianbaoAircraftGuidanceHandler.class.getDeclaredMethod("restoreGuidance",
                    Entity.class, StabilizerControllerBlockEntity.class, MianbaoAircraftCompat.WeaponType.class);
            restore.setAccessible(true);
            restore.invoke(null, aim9xShot, trackRadar, aim9x);
            requireFrozen(aim9xShot, original.center());
            pipeline.resetVelocity(target);

            trackRadar.tryChaffInterference(Set.of(targetId), () -> true);
            cycle.invoke(trackRadar);
            require(otherId.equals(trackRadar.getAircraftSelectedTargetId()) && trackRadar.getRadarContact(targetId) == null
                            && chaffContact(trackRadar, targetId).marker() == null,
                    "switching away from a jammed hard lock kept its old marker or chose a hidden contact");
            time(level, start + 60);
            scan.invoke(twsRadar, false);
            require(chaffContact(twsRadar, targetId).marker() == null && twsRadar.getRadarContact(targetId) == null,
                    "TWS marker did not disappear while suppression remained");
            time(level, start + 99);
            scan.invoke(twsRadar, false);
            require(twsRadar.getRadarContact(targetId) == null, "radar suppression ended before five seconds");
            time(level, start + 100);
            scan.invoke(twsRadar, false);
            require(twsRadar.getRadarContact(targetId) != null && otherId.equals(twsRadar.getAircraftSelectedTargetId())
                            && RadarSessionPayload.from(twsRadar).chaffContacts().isEmpty(),
                    "five-second recovery did not immediately restore the unselected contact");
            twsRadar.tryChaffInterference(Set.of(otherId), () -> true);
            require(otherId.equals(twsRadar.getAircraftSelectedTargetId())
                            && chaffContact(twsRadar, otherId).marker() != null,
                    "selected TWS target lost its frozen frame");
            lock.invoke(twsRadar);
            scan.invoke(twsRadar, true);
            require(twsRadar.getAircraftRadarMode() == AircraftRadarMode.SEARCH
                            && twsRadar.getRadarContact(otherId) == null,
                    "TWS freeze could be locked as a live contact");
            StabilizedTurret.LOGGER.info("RADAR CHAFF CHECK: PASS hard track, TWS, 15 m/s boundaries, switching, early and timed recovery, fixed radar/AIM-9X cues");
        } finally {
            shots.forEach(Entity::discard);
            ControllerTracker.remove(trackRadar);
            ControllerTracker.remove(twsRadar);
            SubLevelContainer.getContainer(level).removeSubLevel(target, SubLevelRemovalReason.REMOVED);
            SubLevelContainer.getContainer(level).removeSubLevel(other, SubLevelRemovalReason.REMOVED);
            time(level, start);
            FireControlSettings.RADAR_RAYCAST.set(raycast);
        }
    }

    private static StabilizerControllerBlockEntity installRadar(ServerLevel level, BlockPos pos) {
        level.setBlockAndUpdate(pos, ModBlocks.STABILIZER_CONTROLLER.get().defaultBlockState());
        level.setBlockAndUpdate(pos.west(), east("jetradar"));
        var controller = (StabilizerControllerBlockEntity) level.getBlockEntity(pos);
        controller.bind(BindingSlot.AIRCRAFT_RADAR, BindingRef.capture(level, pos.west()));
        ControllerTracker.add(controller);
        return controller;
    }

    private static ServerSubLevel aircraft(ServerLevel level, Vec3 center) {
        var body = (ServerSubLevel) SubLevelContainer.getContainer(level).allocateNewSubLevel(new Pose3d());
        BlockPos block = body.getPlot().getCenterBlock().atY(242);
        body.getPlot().newEmptyChunk(new ChunkPos(block));
        level.setBlockAndUpdate(block, Blocks.IRON_BLOCK.defaultBlockState());
        body.getPlot().updateBoundingBox();
        Vec3 pivot = Vec3.atCenterOf(block);
        body.logicalPose().rotationPoint().set(pivot.x, pivot.y, pivot.z);
        body.logicalPose().position().set(center.x, center.y, center.z);
        body.updateBoundingBox();
        body.forceUpdateGlobalBounds();
        return body;
    }

    private static void releaseChaff(ServerLevel level, UUID target, Vec3 center) {
        Entity cloud = BuiltInRegistries.ENTITY_TYPE.get(id("countermeasure")).create(level);
        require(cloud != null, "missing chaff adapter");
        cloud.getRandom().setSeed(4102);
        require(cloud.getRandom().nextDouble() < .20 && cloud.getRandom().nextDouble() < .20, "fixture chaff rolls");
        cloud.getRandom().setSeed(4102);
        require(MianbaoCountermeasureManager.register(cloud, level, center, Vec3.ZERO, Set.of(target), true, true),
                "chaff did not enter the release queue");
        MianbaoCountermeasureManager.onServerTick(new ServerTickEvent.Post(() -> true, level.getServer()));
    }

    private static Entity launch(StabilizerControllerBlockEntity controller, String rackName,
                                 MianbaoAircraftCompat.WeaponType type, boolean math) throws Exception {
        var level = (ServerLevel) controller.getLevel();
        level.getServer().getCommands().performPrefixedCommand(level.getServer().createCommandSourceStack(),
                "cfc missile mode " + (math ? "math" : "entity"));
        BlockPos rackPos = controller.getBlockPos().east(4).south(type.ordinal());
        level.setBlockAndUpdate(rackPos, east(rackName));
        var rack = BindingRef.capture(level, rackPos);
        controller.bind(BindingSlot.AIRCRAFT_MISSILE_RACK, rack);
        var selected = StabilizerControllerBlockEntity.class.getDeclaredField("selectedAircraftWeapon");
        selected.setAccessible(true);
        selected.set(controller, type);
        captured = null;
        expected = type;
        try {
            require(controller.isAircraftWeaponGuidanceReady(type) && MianbaoAircraftCompat.fireOne(level, rack, type),
                    "aircraft missile could not launch " + type);
            require(captured != null, "native rack did not spawn " + type);
            require(captured.getPersistentData().getBoolean("CreateFireControlAircraftGuided"),
                    "fire control did not adopt " + type);
            require(MathematicalMissileManager.contains(captured) == math, "wrong flight route for " + type);
            return captured;
        } finally {
            expected = null;
            captured = null;
        }
    }

    private static void requireFrozen(Entity missile, Vec3 point) {
        var data = missile.getPersistentData();
        var cue = data.getCompound("CreateFireControlAircraftChaffCue");
        require(MianbaoAircraftGuidanceHandler.isFollowingChaffCue(missile)
                        && point.equals(new Vec3(cue.getDouble("X"), cue.getDouble("Y"), cue.getDouble("Z")))
                        && !data.contains(InfraredSeeker.TAG) && !data.contains(ActiveRadarSeeker.TAG),
                "missile did not keep the frozen point without a live seeker");
        var event = new ProjectileImpactEvent((Projectile) missile, new BlockHitResult(
                point, Direction.UP, BlockPos.containing(point), false));
        MianbaoAircraftGuidanceHandler.onProjectileImpact(event);
        require(event.isCanceled(), "jammed flight can still cause impact damage");
    }

    private static RadarSessionPayload.ChaffContact chaffContact(StabilizerControllerBlockEntity controller, UUID id) {
        return RadarSessionPayload.from(controller).chaffContacts().stream()
                .filter(contact -> id.equals(contact.id())).findFirst().orElseThrow();
    }

    private static BlockState east(String name) {
        var state = BuiltInRegistries.BLOCK.get(id(name)).defaultBlockState();
        return state.hasProperty(BlockStateProperties.FACING) ? state.setValue(BlockStateProperties.FACING, Direction.EAST)
                : state.setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.EAST);
    }

    private static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath(MianbaoAircraftCompat.MOD_ID, path);
    }

    private static void time(ServerLevel level, long time) {
        level.getServer().getWorldData().overworldData().setGameTime(time);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private RadarChaffIntegrationChecks() {}
}
