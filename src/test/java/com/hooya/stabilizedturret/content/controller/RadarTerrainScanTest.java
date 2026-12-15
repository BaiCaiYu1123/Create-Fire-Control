package com.hooya.stabilizedturret.content.controller;

import com.hooya.stabilizedturret.config.FireControlSettings;
import dev.ryanhcode.sable.api.sublevel.ServerSubLevelContainer;
import dev.ryanhcode.sable.mixinterface.plot.SubLevelContainerHolder;
import net.minecraft.SharedConstants;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.util.flag.FeatureFlagLoader;
import net.neoforged.neoforge.event.level.ChunkEvent;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** Real traversal and header I/O, simulated chunk storage and game clock. */
class RadarTerrainScanTest {
    @BeforeAll static void bootstrap() {
        try (var flags = mockStatic(FeatureFlagLoader.class)) {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
        }
    }

    @Test void longPathsAndLiveWall(@TempDir Path folder) throws Exception {
        var level = mock(ServerLevel.class, withSettings().extraInterfaces(SubLevelContainerHolder.class).stubOnly());
        var container = mock(ServerSubLevelContainer.class);
        when(((SubLevelContainerHolder) level).sable$getPlotContainer()).thenReturn(container);
        when(container.getLevel()).thenReturn(level);
        when(container.queryIntersecting(any())).thenReturn(List.of());
        AtomicLong tick = new AtomicLong();
        when(level.getGameTime()).thenAnswer(call -> tick.get());
        when(level.dimension()).thenReturn(Level.OVERWORLD);
        when(level.getMinBuildHeight()).thenReturn(-64);
        when(level.getMaxBuildHeight()).thenReturn(2032);
        when(level.getMinSection()).thenReturn(-4);
        when(level.getMaxSection()).thenReturn(127);
        var server = mock(MinecraftServer.class);
        when(level.getServer()).thenReturn(server);
        when(server.getWorldPath(LevelResource.ROOT)).thenReturn(folder);
        doAnswer(call -> { call.<Runnable>getArgument(0).run(); return null; }).when(server).execute(any());
        var source = mock(ServerChunkCache.class, withSettings().stubOnly());
        var storage = mock(ChunkMap.class, withSettings().stubOnly());
        var field = ServerChunkCache.class.getDeclaredField("chunkMap");
        field.setAccessible(true);
        field.set(source, storage);
        when(level.getChunkSource()).thenReturn(source);

        var region = Files.createDirectory(folder.resolve("region"));
        byte[] locations = new byte[4096];
        Arrays.fill(locations, (byte) 1);
        for (int i = 0; i <= 37; i++) Files.write(region.resolve("r.0." + i + ".mca"), locations);
        var tag = new CompoundTag();
        tag.putString("Status", "minecraft:full");
        tag.putInt("yPos", -4);
        tag.put("sections", new ListTag());
        var heights = new CompoundTag();
        heights.putLongArray("WORLD_SURFACE", new long[52]);
        tag.put("Heightmaps", heights);
        when(storage.read(any())).thenReturn(CompletableFuture.completedFuture(Optional.of(tag)));
        try (var config = mockStatic(FireControlSettings.class)) {
            config.when(FireControlSettings::radarRaycastEnabled).thenReturn(true);
            var scanner = new RadarVisibility();
            var id = UUID.randomUUID();
            int first = 0;
            for (int i = 0; i < 35; i++) {
                Vec3 from = new Vec3(.5 + i * 9.75, 200.75, .5);
                boolean seen = scan(level, scanner, id, from, 19_000, tick);
                if (seen && first == 0) first = i + 1;
                if (first > 0) assertTrue(seen, "lost confirmed moving contact on scan " + (i + 1));
            }
            assertTrue(first > 0 && first <= 14, "moving saved-terrain path cannot restart indefinitely");
            for (int length : new int[]{74_000, 148_000}) {
                scanner.clear();
                Vec3 from = new Vec3(-800.5, 200.75, -120.5);
                boolean visible = false;
                for (int i = 0; i < 12 && !visible; i++) visible = scan(level, scanner, id, from, length, tick);
                assertTrue(visible, "cached empty prefix exhausted the next scan at " + length);
            }

            // The same previously empty region receives a live chunk. A new
            // wall must override any cached absence. Clearing the wall must undo it.
            var chunk = mock(LevelChunk.class);
            var section = mock(LevelChunkSection.class);
            var blocks = new PalettedContainer<>(Block.BLOCK_STATE_REGISTRY,
                    Blocks.AIR.defaultBlockState(), PalettedContainer.Strategy.SECTION_STATES);
            when(section.getStates()).thenReturn(blocks);
            when(chunk.getSection(anyInt())).thenReturn(section);
            when(chunk.getPos()).thenReturn(new ChunkPos(-51, 250));
            when(chunk.getLevel()).thenReturn(level);
            when(source.getChunkNow(-51, 250)).thenReturn(chunk);
            RadarVisibility.chunkLoaded(new ChunkEvent.Load(chunk, false));
            Vec3 from = new Vec3(-800.5, 200.75, -120.5);
            blocks.set(15, 8, 0, Blocks.STONE.defaultBlockState());
            tick.addAndGet(6);
            assertFalse(scan(level, scanner, id, from, 148_000, tick));
            assertFalse(scanner.isPending(id), "requires a real collision, not a deferred scan");
            blocks.set(15, 8, 0, Blocks.AIR.defaultBlockState());
            tick.addAndGet(6);
            assertTrue(scan(level, scanner, id, from, 148_000, tick));
            when(source.getChunkNow(-51, 250)).thenReturn(null);
            when(chunk.getMinBuildHeight()).thenReturn(-64);
            when(chunk.getHighestFilledSectionIndex()).thenReturn(4);
            RadarVisibility.chunkUnloaded(new ChunkEvent.Unload(chunk));
            tick.addAndGet(6);
            assertTrue(scan(level, scanner, id, from, 148_000, tick));
        }
    }

    private static boolean scan(ServerLevel level, RadarVisibility scanner, UUID id, Vec3 from,
                                int distance, AtomicLong tick) throws Exception {
        Vec3 point = from.add(0, 0, distance);
        var target = new RadarVisibility.Target(id, point, new AABB(point, point).inflate(.5), Set.of());
        tick.addAndGet(2);
        boolean result = scanner.scan(level, from, Set.of(), List.of(target)).contains(id);
        var worlds = RadarVisibility.class.getDeclaredField("WORLDS");
        worlds.setAccessible(true);
        Object terrain = ((Map<?, ?>) worlds.get(null)).get(level);
        var inFlight = terrain.getClass().getDeclaredField("inFlight");
        inFlight.setAccessible(true);
        var pending = (AtomicInteger) inFlight.get(terrain);
        long limit = System.nanoTime() + 5_000_000_000L;
        while (pending.get() > 0 && System.nanoTime() < limit) Thread.sleep(1);
        assertEquals(0, pending.get());
        return result;
    }
}
