package com.hooya.stabilizedturret.content.controller;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.config.FireControlSettings;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** A second clear target must be discoverable while a different ray needs continuous terrain reads. */
public final class RadarDiscoverySchedulingChecks {
    public static void check(ServerLevel level) throws Exception {
        var worlds = RadarVisibility.class.getDeclaredField("WORLDS");
        worlds.setAccessible(true);
        var terrainByLevel = (Map<?, ?>) worlds.get(null);
        terrainByLevel.remove(level);
        boolean originalSetting = FireControlSettings.RADAR_RAYCAST.get();
        long gameTime = level.getGameTime();
        try {
            FireControlSettings.RADAR_RAYCAST.set(true);
            Vec3 start = new Vec3(1_040_000.5, 200.75, 1_040_000.5);
            Vec3 trackedStart = start.add(0, 0, 1_760);
            Vec3 coldPosition = start.add(2_760, 0, 3_000);
            UUID trackedId = new UUID(10, 1);
            UUID coldId = new UUID(10, 2);
            RadarVisibility radar = new RadarVisibility();
            var priority = Set.of(trackedId);
            int loaded = level.getChunkSource().getLoadedChunksCount();
            boolean warmed = false;
            for (int i = 0; i < 16; i++) {
                advance(level);
                if (radar.scan(level, start, Set.of(), List.of(target(trackedId, trackedStart)), priority).contains(trackedId)) {
                    warmed = true;
                    break;
                }
                Thread.sleep(45);
            }
            require(warmed, "initial private ray must be confirmed");

            int firstCold = -1;
            int trackedObservations = 0;
            int maxReads = 0;
            for (int scan = 1; scan <= 32; scan++) {
                Vec3 motion = new Vec3(scan * 9.75, 0, 0);
                advance(level);
                Set<UUID> visible = radar.scan(level, start.add(motion), Set.of(),
                        List.of(target(trackedId, trackedStart.add(motion)), target(coldId, coldPosition)), priority);
                if (visible.contains(coldId) && firstCold < 0) firstCold = scan;
                if (visible.contains(trackedId)) trackedObservations++;
                Object terrain = terrainByLevel.get(level);
                var reads = terrain.getClass().getDeclaredField("reads");
                reads.setAccessible(true);
                maxReads = Math.max(maxReads, reads.getInt(terrain));
                Thread.sleep(45);
            }
            require(level.getChunkSource().getLoadedChunksCount() == loaded, "discovery never loads chunks");
            require(maxReads <= 128, "discovery shares the original read cap");
            StabilizedTurret.LOGGER.info("RADAR DISCOVERY contention: initial target kept {}/32 scans, second 4km target first seen on scan {}, max reads {}",
                    trackedObservations, firstCold, maxReads);
            require(firstCold > 0 && firstCold <= 8, "a clear 4km contact must acquire before its second moving ray expires");
            require(trackedObservations >= 28, "acquisition must leave work for the locked track");
        } finally {
            terrainByLevel.remove(level);
            FireControlSettings.RADAR_RAYCAST.set(originalSetting);
            level.getServer().getWorldData().overworldData().setGameTime(gameTime);
        }
    }

    private static RadarVisibility.Target target(UUID id, Vec3 position) {
        return new RadarVisibility.Target(id, position, new AABB(position, position).inflate(.5), Set.of());
    }

    private static void advance(ServerLevel level) {
        level.getServer().getWorldData().overworldData().setGameTime(level.getGameTime() + 2);
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private RadarDiscoverySchedulingChecks() {}
}
