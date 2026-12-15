package com.hooya.stabilizedturret.content.controller;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.config.FireControlSettings;
import com.hooya.stabilizedturret.content.missile.impact.BallisticImpact;
import com.hooya.stabilizedturret.content.missile.impact.ImpactAreaManager;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.TicketType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.level.ChunkEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.ArrayList;
import java.util.UUID;

/** Real native entity ticks thousands of blocks from spawn, with no connected player. */
@EventBusSubscriber(modid = StabilizedTurret.MOD_ID)
public final class MissileTicketIntegration {
    private static final TicketType<UUID> TYPE = TicketType.create("missile_ticket_check", UUID::compareTo);
    private static final Vec3 REMOTE_IMPACT = new Vec3(8192.5, 120, 8192.5);
    private static final boolean REMOTE_IMPACT_ONLY = Boolean.getBoolean("create_fire_control.remoteImpactChecks");
    private static MissileChunkTickets tickets = new MissileChunkTickets(TYPE);
    private static Entity missile;
    private static ServerLevel level;
    private static int age;
    private static int ticksAtUpgrade;
    private static double startX;
    private static final List<Entity> flares = new ArrayList<>();
    private static boolean finished;
    private static int phase;
    private static int steps;
    private static boolean checkImpactChunks;
    private static boolean impactChunkLoaded;

    @SubscribeEvent
    public static void onChunkLoad(ChunkEvent.Load event) {
        var pos = event.getChunk().getPos();
        if (checkImpactChunks && event.getLevel() == level
                && Math.abs(pos.x - 512) <= 6 && Math.abs(pos.z - 512) <= 6) {
            impactChunkLoaded = true;
        }
    }

    @SubscribeEvent
    public static void start(ServerStartedEvent event) {
        try {
            level = event.getServer().overworld();
            require(level.players().isEmpty(), "test requires no nearby players");
            checkRemoteImpacts();
            if (REMOTE_IMPACT_ONLY) return;
            level.getChunk(256, 256); // Initial fixture only; flight loading uses production tickets.
            LowAltitudeCruiseIntegration.check(level);
            missile = BuiltInRegistries.ENTITY_TYPE.get(ResourceLocation.parse(
                    "mianbaos_modernwarfare:ballistic_missile_entity")).create(level);
            require(missile != null, "Mianbao ballistic entity missing");
            CompoundTag data = missile.saveWithoutId(new CompoundTag());
            data.putBoolean("Docked", false);
            data.putInt("LaunchAge", 160);
            data.putFloat("RotationW", 1.0F);
            data.putDouble("LaunchDistance", 6.0);
            missile.load(data);
            missile.setPos(4096.5, 1000, 4096.5);
            startX = missile.getX();
            require(MianbaoBallisticMissileCompat.setUnrestrictedFlightControl(
                    missile, new Vec3(1, 0, 0), 4), "native control failed");
            tickets.update(missile, missile.getDeltaMovement(), 384);
            require(level.addFreshEntity(missile), "native entity spawn failed");
            StabilizedTurret.LOGGER.info("TICKET CHECK: baseline FULL-only ticket at {}", missile.position());
        } catch (Throwable failure) { finish(failure); }
    }

    private static void checkRemoteImpacts() {
        checkImpactChunks = true;
        boolean enabled = FireControlSettings.weaponBlockDamageEnabled();
        try (var area = new ImpactAreaManager(level)) {
            UUID id = UUID.randomUUID();
            require(FireControlSettings.setWeaponBlockDamage(true), "failed to enable block damage");
            area.prepare(id, REMOTE_IMPACT, 6);
            require(area.contains(id, REMOTE_IMPACT), "enabled mode did not plan the blast area");
            require(FireControlSettings.setWeaponBlockDamage(false), "failed to disable block damage");
            area.tick();
            require(!area.contains(id, REMOTE_IMPACT), "disabling block damage left a planned impact area");
            area.prepare(id, REMOTE_IMPACT, 6);
            area.tick();
            require(!area.contains(id, REMOTE_IMPACT), "visual-only impact reserved a blast area");
            require(MianbaoMissileCompat.visualOnlyImpact(level, REMOTE_IMPACT), "untracked impact is not visual-only");
            require(BallisticImpact.detonate(level, id, REMOTE_IMPACT), "virtual ballistic effects were rejected");
            var nativeMissile = BuiltInRegistries.ENTITY_TYPE.get(ResourceLocation.parse(
                    "mianbaos_modernwarfare:ballistic_missile_entity")).create(level);
            require(nativeMissile != null, "native ballistic impact fixture is unavailable");
            nativeMissile.getPersistentData().putBoolean("CreateFireControlBallisticOwner", true);
            MianbaoBallisticMissileCompat.detonateAt(nativeMissile, REMOTE_IMPACT);
            require(nativeMissile.isRemoved()
                    && nativeMissile.getPersistentData().getBoolean("CreateFireControlBallisticDetonationVisualSent"),
                    "native ballistic impact did not relay its detached effects");
            var cruiseMissile = BuiltInRegistries.ENTITY_TYPE.get(ResourceLocation.parse(
                    "mianbaos_modernwarfare:nuclearcruisemissiletanshe")).create(level);
            require(cruiseMissile != null && MianbaoDeferredDetonation.intercept(
                            cruiseMissile, REMOTE_IMPACT, MianbaoDeferredDetonation.PROFILE_NUCLEAR)
                    && cruiseMissile.isRemoved(), "nuclear cruise did not complete its remote detonation");
            MianbaoDeferredDetonation.detonateVirtualRocket(level, UUID.randomUUID(), REMOTE_IMPACT,
                    MianbaoDeferredDetonation.PROFILE_ROCKET);
            require(level.getChunkSource().getChunkNow(512, 512) == null, "remote detonation loaded its center chunk");
        } finally {
            FireControlSettings.setWeaponBlockDamage(enabled);
        }
    }

    @SubscribeEvent
    public static void tick(ServerTickEvent.Post event) {
        if (level == null || finished) return;
        try {
            if (REMOTE_IMPACT_ONLY) {
                if (++age < 60) return;
                verifyNoImpactChunkLoads();
                finish(null);
                return;
            }
            if (missile == null) return;
            // An empty dedicated level suspends all entities after 300 ticks.
            // Keep the test world awake like a world with a distant player;
            // this does not load chunks or bypass entity-ticking ticket checks.
            level.resetEmptyTime();
            age++;
            require(age < 1800, "integration test timed out");
            if (phase == 0) {
                if (age < 60) return;
                verifyNoImpactChunkLoads();
                require(level.getChunkSource().getChunkNow(256, 256) != null, "baseline terrain absent");
                require(!level.isPositionEntityTicking(missile.blockPosition()), "baseline unexpectedly ticks");
                require(missile.getX() == startX && missile.tickCount == 0,
                        "baseline must reproduce stationary native entity despite loaded terrain");
                StabilizedTurret.LOGGER.info("TICKET CHECK: reproduced loaded terrain with nativeTickCount=0");
                tickets.release();
                tickets = new MissileChunkTickets(TYPE, true);
                ticksAtUpgrade = age;
                phase = 1;
            }
            if (phase == 1) {
                require(!missile.isRemoved(), "native missile removed during flight");
                double speed = missile.tickCount < 80 ? 4.0 : missile.tickCount < 120 ? 34.03 : 51.045;
                Vec3 command = new Vec3(speed, 0, 0);
                tickets.update(missile, command, 384);
                MianbaoBallisticMissileCompat.setUnrestrictedFlightControl(missile,
                        new Vec3(1, 0, 0), tickets.movementPathLoaded(missile, command) ? speed : 0);
                require(missile.tickCount <= age - ticksAtUpgrade, "entity ticked twice in one server tick");
                if (missile.tickCount < 160) return;
                require(missile.getX() - startX > 512, "missile failed to cross multiple remote chunk borders");
                StabilizedTurret.LOGGER.info("TICKET CHECK: PASS native flight ticks={} distance={} finalSpeed={}",
                        missile.tickCount, missile.getX() - startX, speed);
                tickets.release();
                missile.discard();
                phase = 2;
                steps = 0;
                Vec3 flarePosition = new Vec3(4096.5, 300, 4096.5);
                require(MianbaoCountermeasureCompat.spawnBurst(level, flarePosition, 5) == 5,
                        "five detached flares must spawn");
                MianbaoCountermeasureManager.snapshotTracked().stream()
                        .filter(shot -> !shot.chaff() && shot.entity().position().equals(flarePosition))
                        .forEach(shot -> flares.add(shot.entity()));
                require(flares.size() == 5, "flare fixture count mismatch");
            } else if (phase == 2) {
                steps++;
                if (steps == 60 || steps == 300) {
                    for (Entity flare : flares) {
                        StabilizedTurret.LOGGER.info(
                                "TICKET CHECK: flare step={} ticks={} nativeAge={} removed={} position={} entityTicking={}",
                                steps, flare.tickCount, flare.getPersistentData().getDouble("jilu1"),
                                flare.isRemoved(), flare.position(), level.isPositionEntityTicking(flare.blockPosition()));
                    }
                }
                if (steps == 60) {
                    require(flares.stream().allMatch(f -> f.tickCount > 0), "remote flares did not tick");
                    require(level.getChunkSource().getChunkNow(256, 256) == null, "flare flight loaded the remote launch chunk");
                }
                if (steps < 300) return;
                require(flares.stream().allMatch(Entity::isRemoved), "flare lifetime did not release entities");
                require(!level.isPositionEntityTicking(missile.blockPosition()), "missile ticket leaked after release");
                require(flares.stream().noneMatch(f -> level.isPositionEntityTicking(f.blockPosition())),
                        "detached flare caused remote entity ticking");
                StabilizedTurret.LOGGER.info("TICKET CHECK: PASS five remote flares expired without loading chunks");
                finish(null);
            }
        } catch (Throwable failure) { finish(failure); }
    }

    private static void verifyNoImpactChunkLoads() {
        require(!impactChunkLoaded, "visual-only detonation caused a blast-area chunk to load");
        checkImpactChunks = false;
        StabilizedTurret.LOGGER.info("TICKET CHECK: visual-only ballistic, cruise and rocket impacts loaded no blast chunks");
    }

    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private static void finish(Throwable failure) {
        finished = true;
        if (failure != null) StabilizedTurret.LOGGER.error("TICKET CHECK FAILED", failure);
        try { Files.writeString(Path.of("ticket-integration-result.txt"), failure == null ? "PASS" : "FAIL: " + failure); }
        catch (Exception error) { throw new RuntimeException(error); }
        finally {
            tickets.release();
            if (missile != null) missile.discard();
            for (Entity flare : flares) flare.discard();
            if (level != null) level.getServer().halt(false);
        }
    }
}
