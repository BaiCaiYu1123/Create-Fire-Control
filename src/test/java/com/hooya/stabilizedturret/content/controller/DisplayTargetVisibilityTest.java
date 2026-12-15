package com.hooya.stabilizedturret.content.controller;

import dev.ryanhcode.sable.api.sublevel.ServerSubLevelContainer;
import dev.ryanhcode.sable.companion.math.BoundingBox3i;
import dev.ryanhcode.sable.companion.math.Pose3d;
import dev.ryanhcode.sable.mixinterface.plot.SubLevelContainerHolder;
import dev.ryanhcode.sable.sublevel.SubLevel;
import dev.ryanhcode.sable.sublevel.plot.LevelPlot;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.util.flag.FeatureFlagLoader;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.*;

class DisplayTargetVisibilityTest {
    private static final Vec3 START = new Vec3(14.5, 80.75, 15.25);
    private static final Vec3 END = new Vec3(19.5, 80.75, 20.25);
    private static final AABB TARGET = new AABB(END, END).inflate(0.5);
    private static final BlockPos CORNER_BLOCK = new BlockPos(15, 80, 16);

    private ServerLevel level;
    private ServerSubLevelContainer container;
    private ServerChunkCache chunks;
    private LevelChunk corner;

    @BeforeAll
    static void bootstrap() {
        try (var flags = mockStatic(FeatureFlagLoader.class)) {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
        }
    }

    @BeforeEach
    void setupTerrain() {
        level = mock(ServerLevel.class, withSettings().extraInterfaces(SubLevelContainerHolder.class));
        container = mock(ServerSubLevelContainer.class);
        when(((SubLevelContainerHolder) level).sable$getPlotContainer()).thenReturn(container);
        when(container.queryIntersecting(any())).thenReturn(List.of());
        when(level.getMinBuildHeight()).thenReturn(-64);
        when(level.getHeight()).thenReturn(384);
        chunks = mock(ServerChunkCache.class);
        when(level.getChunkSource()).thenReturn(chunks);
        LevelChunk air = airChunk();
        when(chunks.getChunkNow(0, 0)).thenReturn(air);
        when(chunks.getChunkNow(1, 1)).thenReturn(air);
        corner = airChunk();
    }

    @Test
    void refusesUnloadedCornerInEitherDirectionWithoutRequestingChunks() {
        // The old samples at fractions 0, 0.5 and 1 all miss chunk (0, 1).
        assertFalse(clear(Set.of()));
        assertFalse(OpticalVisibilityRaycast.isDisplayTargetClear(level, END, START,
                new AABB(START, START).inflate(0.5), Set.of()));
        verify(chunks, times(2)).getChunkNow(0, 1);
        verify(chunks, atLeastOnce()).getChunkNow(0, 0);
        verify(chunks, atLeastOnce()).getChunkNow(1, 1);
        verifyNoMoreInteractions(chunks);
        verify(level, never()).clip(any());

        when(chunks.getChunkNow(0, 1)).thenReturn(corner);
        assertTrue(clear(Set.of()));
    }

    @Test
    void usesLoadedBlockCollisionShapes() {
        when(chunks.getChunkNow(0, 1)).thenReturn(corner);
        when(corner.getBlockState(CORNER_BLOCK)).thenReturn(Blocks.STONE.defaultBlockState());
        assertFalse(clear(Set.of()));
        when(corner.getBlockState(CORNER_BLOCK)).thenReturn(Blocks.OAK_SLAB.defaultBlockState());
        assertTrue(clear(Set.of()));
        when(corner.getBlockState(CORNER_BLOCK)).thenReturn(Blocks.WATER.defaultBlockState());
        assertTrue(clear(Set.of()));
    }

    @Test
    void distinguishesRotatedPlotCoverFromTheTargetItself() {
        when(chunks.getChunkNow(0, 1)).thenReturn(corner);
        SubLevel body = mock(SubLevel.class);
        UUID bodyId = UUID.randomUUID();
        when(body.getUniqueId()).thenReturn(bodyId);
        when(container.queryIntersecting(any())).thenReturn(List.of(body));
        LevelPlot plot = mock(LevelPlot.class);
        when(body.getPlot()).thenReturn(plot);
        BlockPos cover = new BlockPos(1000, 80, 1000);
        when(plot.getBoundingBox()).thenReturn(new BoundingBox3i(1000, 80, 1000, 1000, 80, 1000));
        ChunkPos coverChunk = new ChunkPos(cover);
        when(plot.toLocal(coverChunk)).thenReturn(coverChunk);
        LevelChunk plotBlocks = airChunk();
        when(plotBlocks.getBlockState(cover)).thenReturn(Blocks.STONE.defaultBlockState());
        when(plot.getChunk(coverChunk)).thenReturn(plotBlocks);
        Pose3d pose = new Pose3d();
        pose.rotationPoint().set(1000.5, 80.5, 1000.5);
        Vec3 center = START.lerp(END, 0.4);
        pose.position().set(center.x, center.y, center.z);
        pose.orientation().rotationY(0.65);
        when(body.logicalPose()).thenReturn(pose);

        assertFalse(clear(Set.of()));
        assertTrue(clear(Set.of(bodyId)));
        assertFalse(OpticalVisibilityRaycast.isStructureClear(level, body, START, END));
        assertTrue(OpticalVisibilityRaycast.isStructureClear(level, body,
                START.add(0, 1, 0), END.add(0, 1, 0)));
    }

    private boolean clear(Set<UUID> targetMembers) {
        return OpticalVisibilityRaycast.isDisplayTargetClear(level, START, END, TARGET, targetMembers);
    }

    private static LevelChunk airChunk() {
        LevelChunk chunk = mock(LevelChunk.class);
        when(chunk.getBlockState(any())).thenReturn(Blocks.AIR.defaultBlockState());
        return chunk;
    }
}
