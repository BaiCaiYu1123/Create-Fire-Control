package com.hooya.stabilizedturret.content.controller;

import com.hooya.stabilizedturret.StabilizedTurret;
import com.hooya.stabilizedturret.config.FireControlSettings;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.ArrayList;
import java.util.Arrays;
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
            checkLongPath(level);
            if (Boolean.getBoolean("create_fire_control.radarProfile")) profileMovingContacts(level);
        } finally {
            terrainByLevel.remove(level);
            FireControlSettings.RADAR_RAYCAST.set(originalSetting);
            level.getServer().getWorldData().overworldData().setGameTime(gameTime);
        }
    }

    private static void checkLongPath(ServerLevel level) throws Exception {
        Vec3 from = new Vec3(-1_230_002.5, 220.75, -1_820_000.5);
        var scanner = new RadarVisibility();
        UUID id = UUID.randomUUID();
        var targets = List.of(target(id, from.add(0, 0, 148_000)));
        int loaded = level.getChunkSource().getLoadedChunksCount();
        int first = -1;
        for (int i = 1; i <= 32; i++) {
            advance(level);
            if (scanner.scan(level, from, Set.of(), targets).contains(id)) { first = i; break; }
            Thread.sleep(40);
        }
        require(first > 0, "a 148 km empty path must advance past the original 4096-step prefix");
        require(level.getChunkSource().getLoadedChunksCount() == loaded, "long path installed no terrain chunks");
        // Only the fixture loads a chunk. The scanner has already cached this
        // region as empty, so this also checks the NeoForge load event hook.
        BlockPos wall = BlockPos.containing(from.add(0, 0, 123_456));
        level.getChunk(wall);
        var old = level.getBlockState(wall);
        try {
            require(level.setBlockAndUpdate(wall, Blocks.STONE.defaultBlockState()), "place test wall");
            advance(level); advance(level); advance(level);
            require(!scanner.scan(level, from, Set.of(), targets).contains(id) && !scanner.isPending(id),
                    "a newly loaded real stone wall invalidates the distant clear path");
        } finally {
            level.setBlockAndUpdate(wall, old);
        }
        advance(level); advance(level); advance(level);
        require(scanner.scan(level, from, Set.of(), targets).contains(id), "contact returns after wall removal");
        StabilizedTurret.LOGGER.info("RADAR TERRAIN PASS: 148 km discovered on scan {}, zero scan loads, live wall blocked and removal restored", first);
    }

    /** Isolate scan time. Candidate enumeration and allocations outside scan are deliberately excluded. */
    private static void profileMovingContacts(ServerLevel level) throws Exception {
        int loaded = level.getChunkSource().getLoadedChunksCount();
        var raycast = FireControlSettings.RADAR_RAYCAST;
        int rounds = 1200;
        try {
            for (boolean on : new boolean[]{false, true}) {
                raycast.set(on);
                var scanner = new RadarVisibility();
                var times = new long[rounds];
                int full = 0, min = 20;
                for (int i = -400; i < rounds; i++) {
                    advance(level);
                    double offset = Math.sin(i * .045) * 216;
                    Vec3 from = new Vec3(1_500_000.5 + offset, 200.75, 2_100_000.5);
                    List<RadarVisibility.Target> points = new ArrayList<>(20);
                    for (int t = 0; t < 20; t++) {
                        Vec3 center = from.add((t - 10) * 65 - offset * 1.5, 0, 18_950 - t * 10);
                        points.add(target(new UUID(70, t + 1), center));
                    }
                    long start = System.nanoTime();
                    int count = scanner.scan(level, from, Set.of(), points).size();
                    long elapsed = System.nanoTime() - start;
                    if (i >= 0) {
                        times[i] = elapsed;
                        if (count == 20) full++;
                        min = Math.min(min, count);
                    }
                    // Let cold reads complete during warm-up. Timers never include this wait.
                    if (on && (i < -370 || i % 10 == 0)) Thread.sleep(5);
                }
                Arrays.sort(times);
                StabilizedTurret.LOGGER.info("RADAR PROFILE: enabled={} 20 moving 19km, rounds={} allVisible={} minVisible={} meanUs={} p50Us={} p95Us={} p99Us={}",
                        on, rounds, full, min, Arrays.stream(times).average().orElseThrow() / 1000.,
                        times[rounds / 2] / 1000., times[rounds * 95 / 100] / 1000., times[rounds * 99 / 100] / 1000.);
                require(full == rounds, "all 20 contacts remain visible on known empty paths");
            }
            require(level.getChunkSource().getLoadedChunksCount() == loaded, "profile cannot install terrain chunks");
        } finally { raycast.set(true); }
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
