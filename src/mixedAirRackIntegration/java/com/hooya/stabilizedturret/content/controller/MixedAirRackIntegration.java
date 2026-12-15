package com.hooya.stabilizedturret.content.controller;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.content.controller.MianbaoAircraftCompat.WeaponType;
import com.hooya.stabilizedturret.mixin.MathematicalMissileImpactAccess;
import com.hooya.stabilizedturret.registry.ModBlocks;
import com.mojang.authlib.GameProfile;
import dev.ryanhcode.sable.api.physics.handle.RigidBodyHandle;
import dev.ryanhcode.sable.sublevel.ServerSubLevel;
import dev.ryanhcode.sable.sublevel.system.SubLevelPhysicsSystem;
import dev.simulated_team.simulated.util.SimAssemblyHelper;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.entity.EntityJoinLevelEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import org.joml.Quaterniond;
import org.joml.Vector3d;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Native four-slot inventories and the controller's real firing path. Test-only radar/IR observations. */
@EventBusSubscriber(modid = StabilizedTurret.MOD_ID)
public final class MixedAirRackIntegration {
    private record Round(String item, WeaponType type, String entity) { }
    private static final List<Round> ROUNDS = List.of(
            new Round("far_missile_1", WeaponType.FAR, "farmissile_1tanshe"),
            new Round("far_missile_2", WeaponType.FAR, "farmissile_2tanshe"),
            new Round("medium_missile", WeaponType.MEDIUM, "missile_2tanshe"),
            new Round("medium_ai_mmissile_2", WeaponType.MEDIUM, "medium_aim_missile_2tanshe"),
            new Round("closemissile_1", WeaponType.CLOSE, "closemissile_1tanshe"),
            new Round("closemissile_2", WeaponType.CLOSE, "closemissile_2tanshe"),
            new Round("mica_em", WeaponType.MICA_EM, "mica_em_tanshe"),
            new Round("aim_120", WeaponType.AIM_120D, "aim_120_tanshe"));
    private record Fixture(StabilizerControllerBlockEntity computer, StabilizerControllerBlockEntity competitor,
                           BlockEntity rack, BindingRef ref, UUID radarTarget) { }
    private record LaunchSound(CustomPacketPayload payload, long tick) { }
    private static final class LaunchSoundProbe extends ServerGamePacketListenerImpl {
        private final List<LaunchSound> sounds = new ArrayList<>();

        LaunchSoundProbe(ServerPlayer player, GameProfile profile) {
            super(level.getServer(), new Connection(PacketFlow.SERVERBOUND), player, CommonListenerCookie.createInitial(profile, false));
        }

        @Override public boolean hasChannel(CustomPacketPayload.Type<?> type) {
            return type.id().equals(id("structure_launch_sound"));
        }

        @Override public void send(Packet<?> packet) {
            if (packet instanceof ClientboundCustomPayloadPacket custom && hasChannel(custom.payload().type())) {
                sounds.add(new LaunchSound(custom.payload(), level.getGameTime()));
            }
        }
    }
    private static ServerLevel level;
    private static dev.ryanhcode.sable.sublevel.ServerSubLevel target;
    private static final List<String> REPORT = new ArrayList<>();
    private static final List<Entity> CAPTURED = new ArrayList<>();
    private static boolean capturing;
    private static boolean rejectLaunch;
    private static Vec3 opticalVelocityAtSpawn;
    private static int nextFixture, launches;

    @SubscribeEvent(priority = EventPriority.LOWEST, receiveCanceled = true)
    public static void join(EntityJoinLevelEvent event) {
        if (capturing && MianbaoAircraftCompat.isMissile(event.getEntity()))
            CAPTURED.add(event.getEntity());
    }

    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void reject(EntityJoinLevelEvent event) {
        if (rejectLaunch && MianbaoAircraftCompat.isAirToAir(MianbaoAircraftCompat.typeOf(event.getEntity()))) event.setCanceled(true);
        if (capturing && MianbaoAircraftCompat.typeOf(event.getEntity()) == WeaponType.OPTICAL_GUIDED) {
            opticalVelocityAtSpawn = MianbaoMissileCompat.getWorldVelocity(event.getEntity());
        }
    }

    @SubscribeEvent
    public static void start(ServerStartedEvent event) {
        level = event.getServer().overworld();
        long originalTime = level.getGameTime();
        Throwable failure = null;
        try {
            Vec3 quadAimSlot = new Vec3(0.5625, 0.1875, -0.384678125);
            checkPosedCarrierLaunch("quad_air_to_air_rack", false, quadAimSlot, 80);
            checkPosedCarrierLaunch("quad_air_to_air_rack", true, quadAimSlot, 144);
            if (BuiltInRegistries.BLOCK.containsKey(id("stacked_double_rack"))) {
                checkPosedCarrierLaunch("stacked_double_rack", false, new Vec3(-0.249999995, 0, -0.384678125), 208);
                checkPosedCarrierLaunch("stacked_triple_rack", true, new Vec3(0.000000005, 0, -0.884678125), 272);
                checkStackedBindingUpgrade();
            }
            checkMovingCarrierLaunch(160, new Vector3d(30, 9, 0), false);
            checkMovingCarrierLaunch(176, new Vector3d(34.03 * 20, 0, 0), false);
            checkMovingCarrierLaunch(192, new Vector3d(34.03 * 20, 0, 0), true);
            createTarget();
            for (boolean math : new boolean[]{false, true}) {
                level.getServer().getCommands().performPrefixedCommand(level.getServer().createCommandSourceStack(),
                        "cfc missile mode " + (math ? "math" : "entity"));
                selectionRegression(math);
                for (Round round : ROUNDS) run(List.of(round, round, round, round), math, false);
                run(List.of(ROUNDS.get(0), ROUNDS.get(4), ROUNDS.get(6), ROUNDS.get(7)), math, true);
                run(List.of(ROUNDS.get(2), ROUNDS.get(1), ROUNDS.get(5), ROUNDS.get(3)), math, true);
                run(List.of(ROUNDS.get(0), ROUNDS.get(2), ROUNDS.get(1), ROUNDS.get(7)), math, true);
                run(List.of(ROUNDS.get(7)), math, false);
                run(List.of(ROUNDS.get(6), ROUNDS.get(7)), math, false);
                run(List.of(ROUNDS.get(0), ROUNDS.get(1), ROUNDS.get(7)), math, false);
            }
            gapsAndInvalidItems();
            legacyRack();
            REPORT.add("PASS " + launches + " genuine quad-rack releases; all eight ammo items; both routes; actual next/previous/direct selection and fire inputs; non-next selected slots; complete mixed-family counts; input UI actions; partial loads; selection and lock gates; exact computer ownership; unchanged other slots/components; failed-launch rollback; empty/reload/stale bindings; far-drop heading and ignition safety; legacy single rack");
        } catch (Throwable error) {
            failure = error;
            StabilizedTurret.LOGGER.error("MIXED AIR RACK CHECK FAILED", error);
        } finally {
            for (Entity missile : CAPTURED) missile.discard();
            level.getServer().getWorldData().overworldData().setGameTime(originalTime);
            try {
                Files.write(Path.of("mixed-air-rack-details.txt"), REPORT);
                Files.writeString(Path.of("mixed-air-rack-result.txt"), failure == null ? "PASS" : "FAIL: " + failure);
            } catch (Exception error) { throw new RuntimeException(error); }
            level.getServer().halt(false);
        }
    }

    private static void checkPosedCarrierLaunch(String blockId, boolean math, Vec3 aimSlot, int anchorX) throws Exception {
        level.getServer().getCommands().performPrefixedCommand(level.getServer().createCommandSourceStack(),
                "cfc missile mode " + (math ? "math" : "entity"));
        BlockPos anchor = new BlockPos(anchorX, 200, 160);
        level.getChunkAt(anchor);
        level.setBlockAndUpdate(anchor, Blocks.IRON_BLOCK.defaultBlockState());
        var assembly = SimAssemblyHelper.assembleFromSingleBlock(level, anchor.below(), anchor, false, false);
        require(assembly != null, "posed carrier assembly");
        var carrier = (ServerSubLevel) assembly.subLevel();
        BlockPos rackPos = anchor.offset(assembly.offset()).above(2);
        BlockState state = BuiltInRegistries.BLOCK.get(id(blockId)).defaultBlockState()
                .setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.SOUTH);
        IntegerProperty height = (IntegerProperty) state.getBlock().getStateDefinition().getProperty("rack_height");
        level.setBlockAndUpdate(rackPos, state.setValue(height, 23));
        BindingRef ref = BindingRef.capture(level, rackPos);
        BlockEntity rack = ref.resolve(level);
        require(rack != null && ref.subLevelId() != null, "posed rack resolved on carrier");
        require(StabilizerBindingHandler.detectBindingSlot(level, rackPos) == BindingSlot.AIRCRAFT_MISSILE_RACK,
                "the binder detects " + blockId);
        writeRackPose(rack, 5, -9, 3);

        boolean stacked = !blockId.equals("quad_air_to_air_rack");
        boolean triple = blockId.equals("stacked_triple_rack");
        List<String> ammoItems = triple ? List.of("aim_120", "opticalguidedmissile", "laserguidedmissilesecond")
                : List.of("aim_120", stacked ? "opticalguidedmissile" : "mica_em");
        var load = rack.getClass().getMethod("loadMissile", ItemStack.class, Player.class);
        for (String ammo : ammoItems) {
            require((boolean) load.invoke(rack, new ItemStack(BuiltInRegistries.ITEM.get(id(ammo))), null),
                    "load posed rack with " + ammo);
        }
        var computer = computer(anchor.west(4), ref);
        if (stacked) {
            var expected = EnumSet.of(WeaponType.AIM_120D, WeaponType.OPTICAL_GUIDED);
            if (triple) expected.add(WeaponType.LASER_GUIDED);
            require(MianbaoAircraftRackCompat.weaponsAt(level, ref).equals(expected), "installed stacked missile families");
            require(computer.getAircraftAmmoCount(WeaponType.AIM_120D) == 1, "buried stacked missile counted");
        }
        feed(computer, UUID.randomUUID());
        set(computer, "selectedAircraftWeapon", WeaponType.AIM_120D);
        Quaterniond orientation = new Quaterniond().rotationXYZ(0.25, 0.4, -0.3);
        RigidBodyHandle.of(carrier).teleport(carrier.logicalPose().position(), orientation);
        carrier.logicalPose().orientation().set(orientation);
        SubLevelPhysicsSystem.require(level).getPipeline().addLinearAndAngularVelocity(carrier,
                new Vector3d(23, 7, 0), new Vector3d(0.6, -0.2, 0.4));
        // Slot zero's center relative to the block pivot, before installation roll or block facing.
        Vector3d rolled = new Quaterniond().rotationY(Math.PI).rotateZ(-3 * Math.PI / 8)
                .transform(new Vector3d(aimSlot.x, aimSlot.y, aimSlot.z));
        Vec3 localCenter = Vec3.atCenterOf(rackPos).add(rolled.x, rolled.y, rolled.z)
                .add(9 / 16.0, 7 / 16.0, 5 / 16.0);
        Vec3 expectedCenter = carrier.logicalPose().transformPosition(localCenter);
        Vec3 axis = MianbaoAircraftCompat.launchDirection(level, ref);
        require(axis != null && axis.distanceToSqr(new Vec3(0, 0, 1)) > 0.01, "carrier rotation changes the rack axis");

        CAPTURED.clear(); capturing = true;
        try { require(MianbaoAircraftRackCompat.fireOne(computer, ref, WeaponType.AIM_120D), "fire posed lower slot"); }
        finally { capturing = false; }
        require(CAPTURED.size() == 1, "posed rack released one missile");
        Entity missile = CAPTURED.getFirst();
        require(missile.getPersistentData().getInt("MianbaoQuadRackSlot") == 0 && !item(rack, 1).isEmpty(),
                "posed rack released the selected lower slot");
        require(MathematicalMissileManager.contains(missile) == math, "posed shot uses requested route");
        Vec3 launch = MianbaoMissileCompat.getWorldPosition(missile);
        Vec3 velocity = MianbaoMissileCompat.getWorldVelocity(missile);
        require(velocity.normalize().distanceToSqr(axis) > 0.01, "fixture has sideways drift");
        Vec3 renderDirection = math ? axis : velocity.normalize();
        Vec3 renderedCenter = launch.add(renderDirection.scale(2.92720985));
        require(renderedCenter.distanceToSqr(expectedCenter) < 1e-10,
                "first frame stays on rolled and translated slot: expected " + expectedCenter + ", got " + renderedCenter);
        Vec3 previous = new Vec3(missile.xo, missile.yo, missile.zo);
        require(previous.distanceToSqr(missile.position()) < 1e-10,
                "initial interpolation starts at the corrected launch origin");
        cleanupMissile(missile);
        CAPTURED.clear();
        if (stacked) {
            set(computer, "selectedAircraftWeapon", WeaponType.OPTICAL_GUIDED);
            opticalVelocityAtSpawn = null;
            capturing = true;
            try { pulse(computer, 6); } finally { capturing = false; }
            require(CAPTURED.size() == 1, "stacked rack released one optical missile through the fire input");
            Entity optical = CAPTURED.getFirst();
            var data = optical.getPersistentData();
            require(data.getBoolean("CreateFireControlAircraftGuided") && data.getInt("MianbaoQuadRackSlot") == 1
                    && item(rack, 1).isEmpty(), "fire control adopted and consumed the exact optical slot");
            require(!triple || !item(rack, 2).isEmpty(), "third stacked slot remains loaded");
            Vec3 opticalVelocity = MianbaoMissileCompat.getWorldVelocity(optical);
            require(opticalVelocityAtSpawn != null && opticalVelocity.distanceToSqr(opticalVelocityAtSpawn) < 1e-10,
                    "optical missile retains the native motor and carrier motion");
            Vec3 opticalCenter = new Vec3(data.getDouble("MianbaoRackCenterX"), data.getDouble("MianbaoRackCenterY"),
                    data.getDouble("MianbaoRackCenterZ"));
            Vec3 offset = MianbaoAircraftRackCompat.flightModelOffset(optical, opticalVelocity);
            require(offset != null && MianbaoMissileCompat.getWorldPosition(optical).add(offset).distanceToSqr(opticalCenter) < 1e-10,
                    "optical model starts at the selected stacked mount");
            cleanupMissile(optical);
            CAPTURED.clear();
        }
        ControllerTracker.remove(computer);
        REPORT.add("PASS posed " + blockId + " launch at the selected lower slot in " + (math ? "math" : "entity") + " mode");
    }

    private static void checkStackedBindingUpgrade() {
        BlockPos pos = new BlockPos(16, 200, 96);
        level.setBlockAndUpdate(pos, BuiltInRegistries.BLOCK.get(id("littilebombrack")).defaultBlockState());
        BindingRef ref = BindingRef.capture(level, pos);
        CompoundTag legacySaved = ref.save();
        legacySaved.putBoolean("HasBlockEntity", false);
        BindingRef legacy = BindingRef.loadTag(legacySaved);
        level.setBlockAndUpdate(pos, BuiltInRegistries.BLOCK.get(id("stacked_double_rack")).defaultBlockState());
        BlockEntity doubled = ref.resolve(level);
        require(doubled != null && legacy.resolve(level) == doubled && legacy.save().getBoolean("HasBlockEntity"),
                "current and legacy bindings follow the initial stack upgrade");
        var triple = BuiltInRegistries.BLOCK.get(id("stacked_triple_rack")).defaultBlockState();
        level.setBlockAndUpdate(pos, triple);
        BlockEntity upgraded = ref.resolve(level);
        require(upgraded != null && legacy.resolve(level) == upgraded && BindingRef.loadTag(ref.save()).resolve(level) == upgraded,
                "binding follows the second upgrade and saves the upgraded target");
        level.removeBlock(pos, false);
        level.setBlockAndUpdate(pos, triple);
        require(ref.resolve(level) == null && legacy.resolve(level) == null, "a replacement stacked rack cannot inherit the binding");
        REPORT.add("PASS stacked binding follows assembly and rejects same-id replacement");
    }

    private static void checkMovingCarrierLaunch(int z, Vector3d carrierSpeed, boolean drop) throws Exception {
        level.getServer().getCommands().performPrefixedCommand(level.getServer().createCommandSourceStack(),
                "cfc missile mode math");
        BlockPos anchor = new BlockPos(48, 200, z);
        level.getChunkAt(anchor);
        level.setBlockAndUpdate(anchor, Blocks.IRON_BLOCK.defaultBlockState());
        var assembly = SimAssemblyHelper.assembleFromSingleBlock(level, anchor.below(), anchor, false, false);
        require(assembly != null, "moving carrier assembly");
        var carrier = (ServerSubLevel) assembly.subLevel();
        SubLevelPhysicsSystem.require(level).getPipeline().addLinearAndAngularVelocity(carrier,
                carrierSpeed, new Vector3d());
        BlockPos rackPos = anchor.offset(assembly.offset()).above(2);
        level.setBlockAndUpdate(rackPos, BuiltInRegistries.BLOCK.get(id("quad_air_to_air_rack"))
                .defaultBlockState().setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.SOUTH));
        BindingRef ref = BindingRef.capture(level, rackPos);
        BlockEntity rack = ref.resolve(level);
        require(rack != null && ref.subLevelId() != null, "rack mounted on moving carrier");
        configureDrop(rack, drop);
        var computer = computer(anchor.west(4), ref);
        feed(computer, UUID.randomUUID());
        WeaponType weapon = drop ? WeaponType.FAR : WeaponType.AIM_120D;
        require((boolean) rack.getClass().getMethod("loadMissile", ItemStack.class, Player.class).invoke(rack,
                new ItemStack(BuiltInRegistries.ITEM.get(id(drop ? "far_missile_1" : "aim_120"))), null), "load moving rack");
        set(computer, "selectedAircraftWeapon", weapon);
        Vec3 axis = MianbaoAircraftCompat.launchDirection(level, ref);
        Vec3 inherited = MianbaoAircraftCompat.carrierVelocityAtMuzzle(level, ref);
        Vec3 expectedVelocity = new Vec3(carrierSpeed.x, carrierSpeed.y, carrierSpeed.z).scale(1 / 20.0);
        require(axis != null && inherited.distanceToSqr(expectedVelocity) < 1e-6,
                "fixture must have the intended carrier velocity: " + inherited);
        Entity missile = fireAndCheckMovingLaunchSound(computer, ref, weapon, carrier, inherited, drop);
        if (drop) {
            cleanupMissile(missile);
            CAPTURED.clear();
            ControllerTracker.remove(computer);
            REPORT.add("PASS Mach 2 moving rack preserves native drop and transfers the launch visual to mathematical flight");
            return;
        }
        require(MathematicalMissileManager.contains(missile), "moving shot attached to math flight");
        var release = missile.getPersistentData();
        Vec3 mountedCenter = new Vec3(release.getDouble("MianbaoRackCenterX"), release.getDouble("MianbaoRackCenterY"),
                release.getDouble("MianbaoRackCenterZ"));
        Vec3 centerOffset = mountedCenter.subtract(missile.position());
        require(centerOffset.lengthSqr() > 1 && centerOffset.normalize().distanceToSqr(axis) < 1e-10,
                "AIM-120 nozzle-to-center offset follows the mounted axis during a sideways launch");
        require(missile.getDeltaMovement().distanceToSqr(axis.scale(2.5).add(inherited)) < 1e-10,
                "release velocity includes carrier motion once");
        Vec3 launch = missile.position();
        MianbaoAircraftGuidanceHandler.tick(post());
        require(missile.tickCount == 0 && missile.position().equals(launch),
                "release tick remains anchored before the first complete movement");
        boolean mach2 = carrierSpeed.x > 600;
        int clearanceTicks = MianbaoAircraftCompat.maneuverDelayTicks(WeaponType.AIM_120D) + 1;
        for (int tick = 0; tick <= clearanceTicks; tick++) {
            Vec3 nose = Vec3.directionFromRotation(-missile.getXRot(), -missile.getYRot());
            require(nose.distanceToSqr(axis) < 1e-10, "nose follows rack axis during release at tick " + tick);
            Vec3 from = missile.position();
            Vec3 incoming = missile.getDeltaMovement();
            clock(); MianbaoAircraftGuidanceHandler.tick(post());
            require(missile.position().subtract(from).distanceToSqr(incoming) < 1e-10,
                    "motion follows combined velocity at tick " + tick);
            if (!mach2 && tick < clearanceTicks - 1) {
                Vec3 accelerated = missile.getDeltaMovement();
                require(accelerated.subtract(incoming).cross(axis).lengthSqr() < 1e-12
                                && accelerated.normalize().dot(axis) > incoming.normalize().dot(axis),
                        "forward thrust reduces the initial drift without amplifying carrier motion at tick " + tick);
            }
        }
        Vec3 afterClearance = Vec3.directionFromRotation(-missile.getXRot(), -missile.getYRot());
        require(afterClearance.dot(axis) >= Math.cos(MianbaoAircraftCompat.maxTurnRadians(WeaponType.AIM_120D)),
                "nose transitions without snapping toward drift after release");
        if (!mach2) checkArmedCarrierCollision(carrier, anchor.offset(assembly.offset()), missile);
        cleanupMissile(missile);
        CAPTURED.clear();
        ControllerTracker.remove(computer);
        REPORT.add("PASS moving carrier at " + inherited.x + " blocks/tick keeps rack heading and integrates inherited velocity");
    }

    private static Entity fireAndCheckMovingLaunchSound(StabilizerControllerBlockEntity computer, BindingRef ref,
                                                         WeaponType weapon, ServerSubLevel carrier, Vec3 inherited,
                                                         boolean drop) throws Exception {
        var profile = new GameProfile(UUID.randomUUID(), "LaunchSoundProbe");
        var observer = new ServerPlayer(level.getServer(), level, profile, ClientInformation.createDefault());
        var probe = new LaunchSoundProbe(observer, profile);
        observer.connection = probe;
        Vec3 rackCenter = carrier.logicalPose().transformPosition(Vec3.atCenterOf(ref.pos()));
        observer.setPos(rackCenter);
        level.players().add(observer);
        long releaseTick = level.getGameTime();
        try {
            CAPTURED.clear(); capturing = true;
            try { require(MianbaoAircraftRackCompat.fireOne(computer, ref, weapon), "fire moving rack"); }
            finally { capturing = false; }
            require(CAPTURED.size() == 1, "moving rack launched one missile");
            Entity missile = CAPTURED.getFirst();
            if (drop) {
                require(probe.sounds.isEmpty(), "no motor sound during the unpowered drop");
                var releases = (Map<?, ?>) get(MathematicalMissileManager.class, "NATIVE_RELEASES");
                require(releases.containsKey(missile.getUUID()), "Mach 2 drop has a carrier-relative visual");
                require(Math.abs(missile.getDeltaMovement().x - inherited.x) < 1e-6, "Mach 2 drop inherits forward motion");
                // The fixture steps the missile clock without stepping the physics pipeline.
                observer.setPos(rackCenter.add(inherited.scale(10)));
                checkFar(missile, true);
                require(!releases.containsKey(missile.getUUID()), "powered flight takes over the same drop visual");
            }
            require(probe.sounds.size() == 1, "direct launch or delayed ignition must send one moving sound");
            LaunchSound sound = probe.sounds.getFirst();
            var payload = sound.payload();
            require(sound.tick() == releaseTick + (drop ? 10 : 0) && ref.pos().equals(get(payload, "anchor"))
                    && carrier.getUniqueId().equals(get(payload, "structure")), "ignition sound belongs to the launch carrier");
            require(((SoundEvent) get(payload, "sound")).getLocation().equals(id("missile_launcher"))
                    && get(payload, "source") == SoundSource.BLOCKS
                    && (float) get(payload, "volume") == 5F && (float) get(payload, "pitch") == .8F,
                    "both launch modes use the same sound, volume and pitch");
            Vec3 world = (Vec3) get(payload, "world");
            require(world.distanceToSqr(carrier.logicalPose().transformPosition((Vec3) get(payload, "local"))) < 1e-12,
                    "sound starts at the encoded world position and can follow the carrier");
            REPORT.add("PASS carrier-relative " + (drop ? "drop ignition" : "direct launch") + " sound at " + inherited.x + " blocks/tick");
            return missile;
        } finally {
            level.players().remove(observer);
        }
    }

    private static void checkArmedCarrierCollision(ServerSubLevel carrier, BlockPos hull, Entity mathematical) {
        UUID body = carrier.getUniqueId();
        Set<UUID> carrierBodies = AircraftCarrierCollision.bodies(mathematical);
        require(carrierBodies.contains(body), "captured the rack's carrier even with the controller on the ground");
        level.setBlockAndUpdate(hull, Blocks.IRON_BLOCK.defaultBlockState());
        carrier.updateBoundingBox();
        carrier.forceUpdateGlobalBounds();
        Vec3 point = carrier.logicalPose().transformPosition(Vec3.atCenterOf(hull));
        Vec3 start = point.add(-2, 0, 0);
        Vec3 through = point.add(2, 0, 0);
        var contact = SableMissileFuze.firstBlockContact(level, start, through);
        require(contact != null && body.equals(contact.subLevelId()),
                "collision fixture crosses a solid carrier block at " + point + " in " + carrier.boundingBox());
        Vec3 center = SableMissileFuze.physicalCenterOfMass(carrier);
        require(SableMissileFuze.anyCenterOfMassWithinRange(level, List.of(body), center, center, 1)
                        && !SableMissileFuze.anyCenterOfMassWithinRange(level, List.of(body), center, center, 1, carrierBodies),
                "the carrier cannot count toward the proximity fuze");
        BlockPos obstacle = BlockPos.containing(point.add(28, 0, 0));
        for (int x = BlockPos.containing(start).getX() >> 4; x <= obstacle.getX() >> 4; x++) {
            level.getChunk(x, obstacle.getZ() >> 4);
        }
        checkAgedRocketCarrierCollision(carrierBodies, start, through);

        Entity nativeMissile = mathematical.getType().create(level);
        nativeMissile.getPersistentData().merge(mathematical.getPersistentData().copy());
        Entity cannonShot = BuiltInRegistries.ENTITY_TYPE.get(id("autocannontanshe")).create(level);
        cannonShot.getPersistentData().putBoolean(MianbaoCannonTurretPodCompat.PROJECTILE_TAG, true);
        AircraftCarrierCollision.setBodies(cannonShot, carrierBodies);
        var occupant = EntityType.ARMOR_STAND.create(level);
        occupant.setPos(Vec3.atCenterOf(hull));
        for (Entity missile : List.of(mathematical, nativeMissile, cannonShot)) {
            require(missile == cannonShot || MissileFuseSafety.armed(missile, 10), "test requires an armed missile");
            require(!((MathematicalMissileImpactAccess) missile).createFireControl$canHit(occupant),
                    "the carrier's occupant is excluded from impact selection");
            moveArmedMissile(missile, start, through.subtract(start));
            require(!missile.isRemoved() && missile.position().distanceToSqr(through) < 1e-10,
                    "armed " + missile.getType() + " must pass through carrier hull");
            level.setBlockAndUpdate(obstacle, Blocks.STONE.defaultBlockState());
            moveArmedMissile(missile, start, point.add(29, 0, 0).subtract(start));
            require(missile.isRemoved(), "the next obstacle still triggers impact beyond the carrier");
        }
        REPORT.add("PASS armed math and native missiles, cannon pod rounds and aged rockets ignore the carrier; other impacts and proximity checks still work");
    }

    private static void checkAgedRocketCarrierCollision(Set<UUID> carrierBodies, Vec3 start, Vec3 through) {
        int before = MianbaoRocketPodProjectileHandler.activeRocketCount();
        Entity rocket = BuiltInRegistries.ENTITY_TYPE.get(id("rocketstanshewu")).create(level);
        rocket.setPos(start);
        rocket.setDeltaMovement(through.subtract(start));
        rocket.setNoGravity(true);
        rocket.getPersistentData().putBoolean(MianbaoRocketPodCompat.ADOPTED_TAG, true);
        rocket.getPersistentData().putInt("CreateFireControlRocketAge", MianbaoRocketFlight.LIFETIME_TICKS - 2);
        AircraftCarrierCollision.setBodies(rocket, carrierBodies);
        require(!level.addFreshEntity(rocket) && MianbaoRocketPodProjectileHandler.activeRocketCount() == before + 1,
                "aged rocket joins the virtual route with recorded carrier");
        clock(); MianbaoRocketPodProjectileHandler.onServerTickPost(post());
        require(MianbaoRocketPodProjectileHandler.activeRocketCount() == before + 1,
                "carrier cannot detonate an aged rocket");
        clock(); MianbaoRocketPodProjectileHandler.onServerTickPost(post());
        require(MianbaoRocketPodProjectileHandler.activeRocketCount() == before, "aged rocket expires at its lifetime");
    }

    private static void moveArmedMissile(Entity missile, Vec3 from, Vec3 velocity) {
        missile.setPos(from);
        missile.setDeltaMovement(velocity);
        missile.setNoGravity(true);
        clock();
        if (MathematicalMissileManager.contains(missile)) MathematicalMissileManager.advance(missile);
        else { missile.tickCount++; missile.tick(); }
    }

    private static void createTarget() throws Exception {
        BlockPos anchor = new BlockPos(1600, 200, 32);
        level.getChunkAt(anchor);
        level.setBlockAndUpdate(anchor, Blocks.IRON_BLOCK.defaultBlockState());
        var assembly = dev.simulated_team.simulated.util.SimAssemblyHelper.assembleFromSingleBlock(level, anchor.below(), anchor, false, false);
        require(assembly != null, "physical IR target assembly");
        target = (dev.ryanhcode.sable.sublevel.ServerSubLevel) assembly.subLevel();
        ((dev.ryanhcode.sable.api.sublevel.ServerSubLevelContainer)
                dev.ryanhcode.sable.api.sublevel.SubLevelContainer.getContainer(level)).addForceLoadTicket(target,
                dev.ryanhcode.sable.api.sublevel.ticket.SubLevelLoadingTicketType.COMMAND_FORCED, net.minecraft.util.Unit.INSTANCE);
        target.forceUpdateGlobalBounds();
    }

    private static Fixture fixture() throws Exception {
        BlockPos pos = new BlockPos(32 + nextFixture++ * 40, 200, 32);
        level.getChunkAt(pos); level.getChunkAt(pos.west(8));
        var state = BuiltInRegistries.BLOCK.get(id("quad_air_to_air_rack")).defaultBlockState();
        require(!state.isAir(), "new rack installed");
        state = state.setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.EAST);
        level.removeBlock(pos, false);
        level.setBlockAndUpdate(pos, state);
        var rack = level.getBlockEntity(pos);
        require(rack != null && MianbaoAircraftCompat.isRack(state), "quad recognized for binding");
        BindingRef ref = BindingRef.capture(level, pos);
        var computer = computer(pos.west(4), ref);
        var competitor = computer(pos.west(6), ref); // Same physical rack; nearest-association cannot identify the caller.
        UUID targetId = UUID.randomUUID();
        feed(computer, targetId); feed(competitor, UUID.randomUUID());
        return new Fixture(computer, competitor, rack, ref, targetId);
    }

    private static StabilizerControllerBlockEntity computer(BlockPos pos, BindingRef ref) {
        level.removeBlock(pos, false);
        level.setBlockAndUpdate(pos, ModBlocks.STABILIZER_CONTROLLER.get().defaultBlockState());
        level.setBlockAndUpdate(pos.north(), BuiltInRegistries.BLOCK.get(id("jetradar")).defaultBlockState());
        var computer = (StabilizerControllerBlockEntity) level.getBlockEntity(pos);
        computer.bind(BindingSlot.AIRCRAFT_MISSILE_RACK, ref);
        require(computer.getAircraftMissileRacks().contains(ref), "actual quad rack binding");
        computer.bind(BindingSlot.AIRCRAFT_RADAR, BindingRef.capture(level, pos.north()));
        computer.setFrequency(6, true, new ItemStack(Items.REDSTONE));
        ControllerTracker.add(computer);
        return computer;
    }

    private static void feed(StabilizerControllerBlockEntity computer, UUID id) throws Exception {
        Vec3 center = Vec3.atCenterOf(computer.getBlockPos()).add(3000, 30, 300);
        set(computer, "radarContacts", List.of(new StabilizerControllerBlockEntity.RadarContact(id, center, Vec3.ZERO,
                new AABB(center, center).inflate(2), Set.of(id))));
        set(computer, "aircraftSelectedTargetId", id);
        set(computer, "lastRadarScanTick", level.getGameTime());
        set(computer, "aircraftProximityFuseRange", 0.0);
        set(computer, "aircraftFuseSafetySeconds", .5);
    }

    private static void selectionRegression(boolean math) throws Exception {
        Fixture f = fixture();
        List<Round> mixed = List.of(ROUNDS.get(0), ROUNDS.get(2), ROUNDS.get(4), ROUNDS.get(7));
        List<ItemStack> originals = new ArrayList<>();
        f.rack().getPersistentData().putString("MixedSelectionRegression", "channel and metadata survive selected-slot consumption");
        for (Round round : mixed) {
            ItemStack stack = new ItemStack(BuiltInRegistries.ITEM.get(id(round.item())));
            stack.set(DataComponents.CUSTOM_NAME, Component.literal("retain-" + round.item()));
            originals.add(stack.copy());
            require((boolean) f.rack().getClass().getMethod("loadMissile", ItemStack.class, Player.class).invoke(f.rack(), stack, null), "regression mixed load");
        }
        f.computer().setFrequency(7, true, new ItemStack(Items.REDSTONE));
        f.computer().setFrequency(StabilizerControllerBlockEntity.INPUT_ACTION_AIRCRAFT_WEAPON_UP, true, new ItemStack(Items.REDSTONE));
        require(((Set<?>) invoke(f.computer(), "boundAircraftWeapons")).equals(Set.of(WeaponType.FAR, WeaponType.MEDIUM, WeaponType.CLOSE, WeaponType.AIM_120D)),
                "mixed selection must recognize all loaded types, including non-next slots");
        Set<Integer> uiActions = new java.util.HashSet<>();
        for (int action : f.computer().inputUiState().getIntArray("AircraftWeaponActions")) uiActions.add(action);
        require(uiActions.equals(Set.of(FireControlWeaponInputs.action(WeaponType.FAR), FireControlWeaponInputs.action(WeaponType.MEDIUM),
                FireControlWeaponInputs.action(WeaponType.CLOSE), FireControlWeaponInputs.action(WeaponType.AIM_120D))), "input configuration advertises all mixed weapon actions");
        pulse(f.computer(), 7);
        require(f.computer().getSelectedAircraftWeapon() == WeaponType.MEDIUM, "real next-weapon input selects loaded medium missile");
        pulse(f.computer(), 7);
        require(f.computer().getSelectedAircraftWeapon() == WeaponType.CLOSE, "real next-weapon input selects loaded infrared missile");
        pulse(f.computer(), StabilizerControllerBlockEntity.INPUT_ACTION_AIRCRAFT_WEAPON_UP);
        require(f.computer().getSelectedAircraftWeapon() == WeaponType.MEDIUM, "real previous-weapon input selects medium");
        for (Round round : mixed) {
            int action = FireControlWeaponInputs.action(round.type());
            f.computer().setFrequency(action, true, new ItemStack(Items.REDSTONE));
            pulse(f.computer(), action);
            require(f.computer().getSelectedAircraftWeapon() == round.type(), "direct weapon input recognizes " + round.type());
            require(f.computer().getAircraftAmmoCount(round.type()) == 1, "HUD reports loaded mixed ammo " + round.type());
        }
        BlockPos bombPos = f.rack().getBlockPos().south();
        level.setBlockAndUpdate(bombPos, BuiltInRegistries.BLOCK.get(id("bombrack")).defaultBlockState());
        f.computer().bind(BindingSlot.AIRCRAFT_MISSILE_RACK, BindingRef.capture(level, bombPos));
        require(f.computer().getAircraftAmmoCount(WeaponType.BOMB) == 1, "loaded bomb available for fallback");
        // Auto selection must work independently of the manual cycle input.
        f.computer().setFrequency(7, true, ItemStack.EMPTY);
        // Medium first reproduces firing a selected family below a different top
        // round. No test writes the caller's selectedAircraftWeapon field.
        boolean[] remaining = {true, true, true, true};
        List<WeaponType> nextWeapons = List.of(WeaponType.CLOSE, WeaponType.CLOSE, WeaponType.BOMB, WeaponType.FAR);
        for (int slot : new int[]{1, 3, 0, 2}) {
            Round round = mixed.get(slot);
            pulse(f.computer(), FireControlWeaponInputs.action(round.type()));
            require(f.computer().getSelectedAircraftWeapon() == round.type(), "selected family before firing " + round.type());
            set(f.competitor(), "selectedAircraftWeapon", round.type());
            feed(f.computer(), f.radarTarget());
            if (round.type() == WeaponType.CLOSE) seedInfrared(f.computer());
            configureDrop(f.rack(), round.type() == WeaponType.FAR);
            if (slot == 1) {
                rejectLaunch = true;
                try { pulse(f.computer(), 6); }
                finally { rejectLaunch = false; }
                require(f.computer().getSelectedAircraftWeapon() == round.type(), "failed launch preserves selection");
                for (int i = 0; i < 4; i++) require(ItemStack.matches(item(f.rack(), i), originals.get(i)), "failed launch preserves all slots");
            }
            CAPTURED.clear(); capturing = true;
            try { pulse(f.computer(), 6); } finally { capturing = false; }
            require(CAPTURED.size() == 1, "one actual fire input releases selected non-next slot " + slot);
            require(f.computer().getSelectedAircraftWeapon() == nextWeapons.get(slot), "auto selection after depleting " + round.type());
            require(f.computer().getAircraftAmmoCount(WeaponType.BOMB) == 1, "automatic selection leaves the bomb loaded");
            Entity missile = CAPTURED.getFirst(); launches++;
            require(BuiltInRegistries.ENTITY_TYPE.getKey(missile.getType()).equals(id(round.entity()))
                    && missile.getPersistentData().getInt("MianbaoQuadRackSlot") == slot, "selected family releases its actual mounting slot");
            require(missile.getPersistentData().getLong("CreateFireControlAircraftController") == f.computer().getBlockPos().asLong(), "non-next slot exact source ownership");
            require(MianbaoAircraftRackCompat.currentLaunch(missile) == null, "selected-slot context cleared after fire");
            remaining[slot] = false;
            for (int i = 0; i < 4; i++) require(ItemStack.matches(item(f.rack(), i), remaining[i] ? originals.get(i) : ItemStack.EMPTY), "only selected slot consumed; components retained " + i);
            require(f.rack().getPersistentData().getString("MixedSelectionRegression").equals("channel and metadata survive selected-slot consumption"), "rack metadata retained");
            BlockEntity packetCopy = f.rack().getType().create(f.rack().getBlockPos(), f.rack().getBlockState());
            packetCopy.loadWithComponents(f.rack().getUpdateTag(level.registryAccess()), level.registryAccess());
            for (int i = 0; i < 4; i++) require(ItemStack.matches(item(packetCopy, i), item(f.rack(), i)), "native client update reflects selected-slot removal");
            if (round.type() == WeaponType.FAR) checkFar(missile, math);
            else require(MathematicalMissileManager.contains(missile) == math, "selected-slot math/entity route");
            cleanupMissile(missile);
            REPORT.add("PASS " + (math ? "math" : "entity") + " actual selection/fire input slot=" + slot + " type=" + round.type());
        }
        require(((Set<?>) invoke(f.computer(), "boundAircraftWeapons")).equals(Set.of(WeaponType.BOMB)), "all mixed types removed after depletion");
        checkRocketAndBombAutoSelection(f, bombPos);
        ControllerTracker.remove(f.computer()); ControllerTracker.remove(f.competitor());
        REPORT.add("PASS " + (math ? "math" : "entity") + " actual manual selection and auto selection after missile, rocket and bomb depletion");
    }

    private static void checkRocketAndBombAutoSelection(Fixture fixture, BlockPos bombPos) throws Exception {
        var computer = fixture.computer();
        var rocketPod = BuiltInRegistries.BLOCK.get(id("rocketpod_1")).defaultBlockState();
        for (BlockPos pos : List.of(bombPos.south(), bombPos.east())) {
            level.setBlockAndUpdate(pos, rocketPod);
            computer.bind(BindingSlot.AIRCRAFT_ROCKET_POD, BindingRef.capture(level, pos));
        }
        int action = FireControlWeaponInputs.action(WeaponType.ROCKET_POD);
        computer.setFrequency(action, true, new ItemStack(Items.REDSTONE));
        pulse(computer, action);
        require(computer.getSelectedAircraftWeapon() == WeaponType.ROCKET_POD
                && computer.getAircraftAmmoCount(WeaponType.ROCKET_POD) == 2, "two loaded pods are available");
        pulse(computer, 6);
        require(computer.getSelectedAircraftWeapon() == WeaponType.ROCKET_POD
                && computer.getAircraftAmmoCount(WeaponType.ROCKET_POD) == 1, "second pod keeps rockets selected");
        pulse(computer, 6);
        require(computer.getSelectedAircraftWeapon() == WeaponType.BOMB
                && computer.getAircraftAmmoCount(WeaponType.ROCKET_POD) == 0
                && computer.getAircraftAmmoCount(WeaponType.BOMB) == 1, "empty pods switch to the loaded bomb");
        pulse(computer, 6);
        require(computer.getSelectedAircraftWeapon() == WeaponType.BOMB
                && computer.getAircraftAmmoCount(WeaponType.BOMB) == 0, "last bomb leaves selection when all weapons are empty");
    }

    private static void pulse(StabilizerControllerBlockEntity computer, int action) throws Exception {
        var method = StabilizerControllerBlockEntity.class.getDeclaredMethod("receiverForChannel", int.class);
        method.setAccessible(true);
        WirelessPulseReceiver receiver = (WirelessPulseReceiver) method.invoke(computer, action);
        receiver.setReceivedStrength(0); receiver.setReceivedStrength(15); receiver.setReceivedStrength(0);
    }

    private static void run(List<Round> rounds, boolean math, boolean rejectWrong) throws Exception {
        Fixture f = fixture();
        List<ItemStack> originals = new ArrayList<>();
        for (int i = 0; i < rounds.size(); i++) {
            ItemStack stack = new ItemStack(BuiltInRegistries.ITEM.get(id(rounds.get(i).item())));
            stack.set(DataComponents.CUSTOM_NAME, Component.literal("slot-" + i));
            originals.add(stack.copy());
            require((boolean) f.rack().getClass().getMethod("loadMissile", ItemStack.class, Player.class).invoke(f.rack(), stack, null), "native loading");
            require(stack.isEmpty(), "one loaded item consumed");
        }
        var saved = f.rack().saveWithoutMetadata(level.registryAccess());
        f.rack().loadWithComponents(saved, level.registryAccess());
        require(f.ref().isSameTarget(level), "save/load preserves binding");
        if (rounds.size() == 4) {
            ItemStack extra = new ItemStack(Items.DIRT);
            require(!(boolean) f.rack().getClass().getMethod("loadMissile", ItemStack.class, Player.class).invoke(f.rack(), extra, null)
                    && extra.getCount() == 1, "invalid/full load does not consume items");
        }
        for (int slot = rounds.size() - 1; slot >= 0; slot--) {
            Round expected = rounds.get(slot);
            f.computer().setFrequency(FireControlWeaponInputs.action(expected.type()), true, new ItemStack(Items.REDSTONE));
            pulse(f.computer(), FireControlWeaponInputs.action(expected.type()));
            require(f.computer().getSelectedAircraftWeapon() == expected.type(), "actual direct selection for native-order shot");
            set(f.competitor(), "selectedAircraftWeapon", expected.type());
            feed(f.computer(), f.radarTarget());
            int count = 0;
            for (int i = slot; i >= 0; i--) if (rounds.get(i).type() == expected.type()) count++;
            require(MianbaoAircraftRackCompat.weaponAt(level, f.ref()) == expected.type(), "next slot type");
            require(f.computer().getAircraftAmmoCount(expected.type()) == count, "all matching slots counted even across another family");
            var available = (Set<?>) invoke(f.computer(), "boundAircraftWeapons");
            EnumSet<WeaponType> allLoaded = EnumSet.noneOf(WeaponType.class);
            for (int i = slot; i >= 0; i--) allLoaded.add(rounds.get(i).type());
            require(available.equals(allLoaded), "every remaining mixed family is selectable");
            if (rejectWrong) {
                WeaponType wrong = expected.type() == WeaponType.FAR ? WeaponType.AIM_120D : WeaponType.FAR;
                require(!MianbaoAircraftRackCompat.fireOne(f.computer(), f.ref(), wrong), "selected type mismatch must not fire");
                require(ItemStack.matches(item(f.rack(), slot), originals.get(slot)), "wrong selection leaves next item intact");
            }
            if (expected.type() == WeaponType.CLOSE) {
                InfraredTargeting.clear(f.computer());
                CAPTURED.clear(); capturing = true;
                try { pulse(f.computer(), 6); } finally { capturing = false; }
                require(CAPTURED.isEmpty() && !item(f.rack(), slot).isEmpty(), "IR lock required, no radar fallback");
                seedInfrared(f.computer());
            }
            configureDrop(f.rack(), expected.type() == WeaponType.FAR);
            CAPTURED.clear(); capturing = true;
            try { pulse(f.computer(), 6); } finally { capturing = false; }
            require(CAPTURED.size() == 1, "one controller input releases exactly one missile: " + expected.item());
            Entity missile = CAPTURED.getFirst();
            launches++;
            require(BuiltInRegistries.ENTITY_TYPE.getKey(missile.getType()).equals(id(expected.entity())), "actual entity matches selected slot");
            require(missile.getPersistentData().getInt("MianbaoQuadRackSlot") == slot, "native 4-to-1 slot order");
            require(missile.getPersistentData().getBoolean("CreateFireControlAircraftGuided"), "missile adopted");
            require(missile.getPersistentData().getLong("CreateFireControlAircraftController") == f.computer().getBlockPos().asLong(), "exact source controller owns missile");
            require(MianbaoAircraftRackCompat.currentLaunch(missile) == null, "scoped launch context cleaned");
            if (expected.type() == WeaponType.CLOSE) {
                require(missile.getPersistentData().contains(InfraredSeeker.TAG) && !missile.getPersistentData().contains(ActiveRadarSeeker.TAG), "IR uses infrared seeker");
            } else {
                require(missile.getPersistentData().getUUID("CreateFireControlAircraftRadarTarget").equals(f.radarTarget()), "source radar target copied");
            }
            require(item(f.rack(), slot).isEmpty(), "only fired slot consumed");
            if (count > 1 || slot == 0) {
                require(f.computer().getSelectedAircraftWeapon() == expected.type(),
                        "selection stays when the fired weapon still has ammo or no alternatives remain");
            }
            for (int i = 0; i < slot; i++) require(ItemStack.matches(item(f.rack(), i), originals.get(i)), "other mixed items/components unchanged");
            require(f.ref().isSameTarget(level), "partial and empty rack binding retained");
            if (expected.type() != WeaponType.FAR) require(MathematicalMissileManager.contains(missile) == math, "instant-ignition math/entity route");
            else if (slot == 0) checkFar(missile, math);
            REPORT.add("PASS " + (math ? "math" : "entity") + " " + expected.item() + " slot=" + slot + " ready=" + count);
            cleanupMissile(missile);
        }
        require(MianbaoAircraftRackCompat.weaponAt(level, f.ref()) == null, "empty rack has no next weapon");
        require(f.computer().getAircraftAmmoCount(f.computer().getSelectedAircraftWeapon()) == 0, "empty HUD ammo count");
        require(!MianbaoAircraftRackCompat.fireOne(f.computer(), f.ref(), WeaponType.FAR), "empty cannot fire");
        var state = f.rack().getBlockState();
        level.removeBlock(f.rack().getBlockPos(), false); level.setBlockAndUpdate(f.rack().getBlockPos(), state);
        require(!f.ref().isSameTarget(level), "replacement quad invalidates stale binding");
        require(!MianbaoAircraftRackCompat.fireOne(f.computer(), f.ref(), WeaponType.AIM_120D), "stale binding cannot fire replacement");
        ControllerTracker.remove(f.computer()); ControllerTracker.remove(f.competitor());
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static void seedInfrared(StabilizerControllerBlockEntity computer) throws Exception {
        require(InfraredTargeting.selected(computer), "IR selected and ammo availability refreshed before observation");
        var track = InfraredSeeker.observe(level, target.getUniqueId(), Set.of(target.getUniqueId()), level.getGameTime());
        require(track != null, "real physical IR observation");
        Vec3 origin = computer.getInfraredAircraftOrigin();
        var frame = new InfraredTargeting.Frame(origin, new Vec3(1, 0, 0), new Vec3(0, 0, 1), new Vec3(0, 1, 0), 1, 1);
        var constructor = Class.forName(InfraredTargeting.class.getName() + "$State").getDeclaredConstructor();
        constructor.setAccessible(true); Object state = constructor.newInstance();
        set(state, "frame", frame); set(state, "receivedAt", level.getGameTime()); set(state, "evaluatedAt", level.getGameTime());
        set(state, "track", track); set(state, "lastPosition", track.center());
        ((Map) get(InfraredTargeting.class, "STATES")).put(computer, state);
        require(computer.isAircraftWeaponGuidanceReady(WeaponType.CLOSE), "IR lock seeded and ready");
    }

    private static void checkFar(Entity missile, boolean math) {
        var release = missile.getPersistentData().getCompound(FarMissileIgnitionHeading.RELEASE_TAG);
        int steps = 0;
        require(!release.isEmpty() && !MathematicalMissileManager.contains(missile), "far release begins native/unpowered");
        var data = missile.getPersistentData();
        Vec3 center = new Vec3(data.getDouble("MianbaoRackCenterX"), data.getDouble("MianbaoRackCenterY"),
                data.getDouble("MianbaoRackCenterZ"));
        require(MianbaoMissileCompat.getWorldPosition(missile).distanceToSqr(center) < 1e-10,
                "unpowered release starts at the mounting center");
        while (!release.getBoolean("SoundPlayed")) {
            require(steps++ < 15 && !MissileFuseSafety.armed(missile, 10), "far drop retains insurance");
            clock(); MianbaoAircraftGuidanceHandler.tick(post());
        }
        require(steps == 10, "new quad far missile preserves 0.5 second release");
        MianbaoAircraftGuidanceHandler.beforeTick(new ServerTickEvent.Pre(() -> true, level.getServer()));
        require(Math.abs(MianbaoAircraftGuidanceHandler.flightHeading(missile).y) < 1e-8,
                "quad far ignition heading remains level while preserving separation velocity");
        require(!MissileFuseSafety.armed(missile, 10), "far insurance starts at ignition");
        for (int powered = 1; powered <= 10; powered++) {
            clock(); MianbaoAircraftGuidanceHandler.beforeTick(new ServerTickEvent.Pre(() -> true, level.getServer()));
            if (!MathematicalMissileManager.contains(missile)) { missile.tickCount++; missile.tick(); }
            MianbaoAircraftGuidanceHandler.tick(post());
            require(!missile.isRemoved(), "quad far survives powered transition");
            require(MissileFuseSafety.armed(missile, 10) == (powered == 10), "quad far ignition safety boundary");
        }
        require(MathematicalMissileManager.contains(missile) == math, "quad far returns to requested math/entity route");
    }

    private static void configureDrop(BlockEntity rack, boolean drop) {
        BlockState state = rack.getBlockState();
        if (state.getBlock().getStateDefinition().getProperty("drop_launch") instanceof BooleanProperty mode) {
            level.setBlockAndUpdate(rack.getBlockPos(), state.setValue(mode, drop));
        }
    }

    private static void writeRackPose(BlockEntity rack, int forward, int right, int roll) {
        var pose = new CompoundTag();
        pose.putInt("Forward", forward);
        pose.putInt("Right", right);
        pose.putInt("Roll", roll);
        rack.getPersistentData().put("MianbaoRackPose", pose);
    }

    @SuppressWarnings("unchecked") private static void gapsAndInvalidItems() throws Exception {
        Fixture f = fixture();
        var field = f.rack().getClass().getDeclaredField("missiles"); field.setAccessible(true);
        List<ItemStack> slots = (List<ItemStack>) field.get(f.rack());
        slots.set(0, new ItemStack(BuiltInRegistries.ITEM.get(id("aim_120"))));
        slots.set(3, new ItemStack(BuiltInRegistries.ITEM.get(id("aim_120"))));
        require(MianbaoAircraftRackCompat.ammoCount(level, f.ref(), WeaponType.AIM_120D) == 2, "empty holes skipped in native firing order");
        slots.set(3, new ItemStack(Items.DIRT));
        require(MianbaoAircraftRackCompat.weaponAt(level, f.ref()) == null && MianbaoAircraftRackCompat.ammoCount(level, f.ref(), WeaponType.AIM_120D) == 1,
                "unknown top item ignored without hiding valid installed ammo");
        require(!MianbaoAircraftRackCompat.fireOne(f.computer(), f.ref(), WeaponType.MICA_EM), "missing ammo rejected");
        ControllerTracker.remove(f.computer()); ControllerTracker.remove(f.competitor());
    }

    private static void legacyRack() throws Exception {
        Fixture f = fixture(); BlockPos pos = f.rack().getBlockPos();
        level.removeBlock(pos, false);
        BlockState state = BuiltInRegistries.BLOCK.get(id("aim_120_rack")).defaultBlockState()
                .setValue(BlockStateProperties.HORIZONTAL_FACING, Direction.EAST);
        IntegerProperty height = (IntegerProperty) state.getBlock().getStateDefinition().getProperty("rack_height");
        level.setBlockAndUpdate(pos, state.setValue(height, 21));
        BindingRef legacy = BindingRef.capture(level, pos);
        require(MianbaoAircraftRackCompat.weaponAt(level, legacy) == WeaponType.AIM_120D
                && MianbaoAircraftRackCompat.ammoCount(level, legacy, WeaponType.AIM_120D) == 1, "legacy rack reader preserved");
        BlockEntity rack = legacy.resolve(level);
        writeRackPose(rack, -2, 4, 1);
        configureDrop(rack, true);
        var computer = computer(pos.north(4), legacy);
        feed(computer, UUID.randomUUID());
        set(computer, "selectedAircraftWeapon", WeaponType.AIM_120D);

        CAPTURED.clear(); capturing = true;
        try { pulse(computer, 6); } finally { capturing = false; }
        require(CAPTURED.size() == 1, "single rack released one missile");
        Entity missile = CAPTURED.getFirst();
        require(missile.getPersistentData().getBoolean("CreateFireControlAircraftGuided")
                && missile.getPersistentData().contains(FarMissileIgnitionHeading.RELEASE_TAG)
                && !MathematicalMissileManager.contains(missile), "single rack drop is adopted and starts unpowered");
        Vec3 expected = Vec3.atCenterOf(pos).add(0.38467824 - 2 / 16.0,
                5 / 16.0 - Math.cos(Math.PI / 8) / 16.0, 4 / 16.0 - Math.sin(Math.PI / 8) / 16.0);
        require(MianbaoMissileCompat.getWorldPosition(missile).distanceToSqr(expected) < 1e-10,
                "single rack drop stays at the rolled and translated mounting center");
        cleanupMissile(missile);
        CAPTURED.clear();
        ControllerTracker.remove(computer);
        REPORT.add("PASS rolled and translated single rack starts unpowered at the mounting center");
        ControllerTracker.remove(f.computer()); ControllerTracker.remove(f.competitor());
    }

    @SuppressWarnings("unchecked") private static void cleanupMissile(Entity missile) throws Exception {
        Object state = ((Map<Entity, Object>) get(MianbaoAircraftGuidanceHandler.class, "GUIDED")).remove(missile);
        if (state != null) invoke(state, "releaseTickets");
        missile.discard(); MathematicalMissileManager.sync(post());
    }
    private static ItemStack item(BlockEntity rack, int slot) throws Exception { return (ItemStack) rack.getClass().getMethod("missile", int.class).invoke(rack, slot); }
    private static void clock() { level.getServer().getWorldData().overworldData().setGameTime(level.getGameTime() + 1); }
    private static ServerTickEvent.Post post() { return new ServerTickEvent.Post(() -> true, level.getServer()); }
    private static Object invoke(Object receiver, String name) throws Exception { var method = receiver.getClass().getDeclaredMethod(name); method.setAccessible(true); return method.invoke(receiver); }
    private static Object get(Object receiver, String name) throws Exception { Class<?> type = receiver instanceof Class<?> c ? c : receiver.getClass(); var field = type.getDeclaredField(name); field.setAccessible(true); return field.get(receiver instanceof Class<?> ? null : receiver); }
    private static void set(Object receiver, String name, Object value) throws Exception { var field = receiver.getClass().getDeclaredField(name); field.setAccessible(true); field.set(receiver, value); }
    private static ResourceLocation id(String path) { return ResourceLocation.fromNamespaceAndPath("mianbaos_modernwarfare", path); }
    private static void require(boolean value, String message) { if (!value) throw new AssertionError(message); }
}
