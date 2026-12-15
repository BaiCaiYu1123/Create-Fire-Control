package com.hooya.stabilizedturret.client.renderer;

import dev.ryanhcode.sable.companion.math.Pose3d;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaterniond;
import org.joml.Vector3d;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FoldingMagazineRenderTest {
    @Test void displacedHatchUsesRenderPoseForFrustumAndAcceptsEitherCameraSpace() {
        var anchor = new BlockPos(24_000_000, 50, -24_000_000);
        var local = new AABB(anchor).move(11, -2, 1).inflate(3);
        var pose = new Pose3d(new Vector3d(12, 70, -30), new Quaterniond().rotateYXZ(.7, .3, -.5),
                new Vector3d(anchor.getX(), anchor.getY(), anchor.getZ()), new Vector3d(1));
        var world = FoldingMagazineRenderer.worldBounds(local, pose);
        assertEquals(0, world.getCenter().distanceTo(pose.transformPosition(local.getCenter())), 1e-7);
        for (double x : new double[]{local.minX, local.maxX})
            for (double y : new double[]{local.minY, local.maxY})
                for (double z : new double[]{local.minZ, local.maxZ})
                    assertTrue(world.inflate(1e-7).contains(pose.transformPosition(new Vec3(x, y, z))));

        for (double offset : new double[]{4, 52, 81, 110}) {
            var camera = local.getCenter().add(0, 2, offset);
            assertEquals(offset < 100, FoldingMagazineRenderer.inRange(local, camera, 96, pose));
            assertEquals(offset < 100, FoldingMagazineRenderer.inRange(local, pose.transformPosition(camera), 96, pose));
        }
    }

    @Test void stationaryHatchKeepsItsWorldBoundsAndDistanceLimit() {
        var bounds = new AABB(BlockPos.ZERO).inflate(3);
        assertSame(bounds, FoldingMagazineRenderer.worldBounds(bounds, null));
        assertTrue(FoldingMagazineRenderer.inRange(bounds, new Vec3(68, 0, 0), 64, null));
        assertFalse(FoldingMagazineRenderer.inRange(bounds, new Vec3(68.1, 0, 0), 64, null));
    }

    @Test void clippedFacesPreserveWindingAndDegenerateQuads() {
        for (int count = 3; count <= 10; count++) {
            for (boolean reversed : List.of(false, true)) {
                var indices = IntStream.range(0, count).boxed().toList();
                if (reversed) indices = indices.reversed();
                var expected = new ArrayList<Integer>();
                if (count == 4) expected.addAll(indices);
                else for (int i = 1; i < count - 1; i++) {
                    expected.addAll(List.of(indices.getFirst(), indices.get(i), indices.get(i+1), indices.get(i+1)));
                }
                for (int i = 0; i < expected.size(); i++) {
                    assertEquals(expected.get(i), FoldingMagazineRenderer.vertexIndex(count, i, reversed));
                }
            }
        }
    }

    @Test void touchingTileEdgesUseTheExposedCellAndKeepDifferentCornersDistinct() {
        Vec3 up = new Vec3(0, 1, 0);
        Vec3 center = new Vec3(.5, 1, .5);
        for (int x = 0; x <= 1; x++) for (int z = 0; z <= 1; z++) {
            var corner = new Vec3(x, 1, z);
            assertEquals(new BlockPos(0, 1, 0), FoldingMagazineLighting.sampleOffset(corner, center, up));
            assertEquals(BlockPos.ZERO, FoldingMagazineLighting.sampleOffset(corner, center, up.reverse()));
        }
        assertEquals(new BlockPos(-1, 1, 0), FoldingMagazineLighting.sampleOffset(new Vec3(-.3, 1, .5), center, up));
        assertEquals(new BlockPos(1, 1, 0), FoldingMagazineLighting.sampleOffset(new Vec3(1.3, 1, .5), center, up));
    }
}
