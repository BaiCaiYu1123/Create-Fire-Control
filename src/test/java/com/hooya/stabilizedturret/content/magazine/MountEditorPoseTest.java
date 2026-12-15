package com.hooya.stabilizedturret.content.magazine;

import io.netty.buffer.Unpooled;
import com.hooya.stabilizedturret.network.MountEditorPayload;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class MountEditorPoseTest {
    @Test void axesAndMirrorsUseTheBuildGridOnEveryMountingFace() {
        for (var mount : Direction.values()) for (var facing : Direction.Plane.HORIZONTAL) {
            var basis = new FoldingMagazineOrientation(mount, facing);
            for (var normal : new Direction[]{Direction.EAST, Direction.UP, Direction.SOUTH}) {
                var axis = Vec3.atLowerCornerOf(normal.getNormal());
                var pose = FoldingMagazineAdjustment.DEFAULT.translate(axis, basis, 17)
                    .rotateAroundFace(normal, basis, 900);
                assertEquals(17, pose.offsetAlong(axis, basis));
                var v = new Vec3(1, 2, 3);
                var expected = v.cross(axis).add(axis.scale(v.dot(axis)));
                var actual = basis.vector(pose.transform(basis.localVector(v)));
                assertEquals(0, actual.distanceTo(expected), 1e-9);
                var reflected = pose.mirrorAcross(normal, basis);
                assertTrue(reflected.reversesWinding());
                assertEquals(-17, reflected.offsetAlong(axis, basis));
                assertEquals(pose, reflected.mirrorAcross(normal, basis));
                assertEquals(reflected, FoldingMagazineAdjustment.read(reflected.write()));
            }
        }
    }

    @Test void eulerSingularitiesAndWireFormatPreserveTheRotation() {
        var basis = new FoldingMagazineOrientation(Direction.WEST, Direction.NORTH);
        for (var angle : new Vec3[]{new Vec3(10.3, 90, -25), new Vec3(30, -90, 170), new Vec3(-11, 160, 75)}) {
            var pose = new FoldingMagazineAdjustment(10, -11, 31, 0, 22)
                .withGridAngles(basis, angle).mirrorAcross(Direction.EAST, basis);
            var again = pose.withGridAngles(basis, pose.gridAngles(basis));
            var v = new Vec3(1, 2, 3);
            assertEquals(0, pose.transform(v).distanceTo(again.transform(v)), 1e-9);
            var message = new MountEditorPayload(BlockPos.ZERO, 45L, pose, new FoldingMagazineGeometry.Dimensions(37, 40));
            var buffer = new FriendlyByteBuf(Unpooled.buffer());
            try {
                MountEditorPayload.CODEC.encode(buffer, message);
                assertEquals(message, MountEditorPayload.CODEC.decode(buffer));
                assertFalse(buffer.isReadable());
            } finally {
                buffer.release();
            }
        }
    }

    @Test void rotationAfterReflectionStillFollowsTheSelectedGridAxis() {
        var basis = new FoldingMagazineOrientation(Direction.SOUTH, Direction.EAST);
        var point = new Vec3(.2, -.6, .4);
        for (int mask = 0; mask < 8; mask++) {
            var pose = new FoldingMagazineAdjustment(1, 2, 3, FoldingMagazineAdjustment.DEFAULT.rotation(), 20, mask)
                .withGridAngles(basis, new Vec3(20, 5, -45));
            var before = basis.vector(pose.transform(point));
            for (var face : new Direction[]{Direction.EAST, Direction.UP, Direction.SOUTH}) {
                var axis = Vec3.atLowerCornerOf(face.getNormal());
                var after = basis.vector(pose.rotateAroundFace(face, basis, 900).transform(point));
                var expected = before.cross(axis).add(axis.scale(before.dot(axis)));
                assertEquals(0, after.distanceTo(expected), 1e-9);
            }
        }
    }

    @Test void mirroredMagazineKeepsItsFoldAndCorrectFaceNormals() {
        var basis = FoldingMagazineOrientation.FLOOR_NORTH;
        var size = new FoldingMagazineGeometry.Dimensions(41, 50);
        var part = FoldingMagazineGeometry.Part.FRONT;
        var pose = new FoldingMagazineAdjustment(11, -5, -23, 0, 22).withGridAngles(basis, new Vec3(15, 20, 0));
        var mirror = pose.mirrorAcross(Direction.EAST, basis);
        for (double progress : new double[]{0, .5, 1}) {
            var original = new FoldingMagazineGeometry.Transform(part, size, progress, pose);
            var reflected = new FoldingMagazineGeometry.Transform(part, size, progress, mirror);
            for (var face : FoldingMagazineGeometry.faces(part, size)) {
                var vertex = face.vertices().getFirst().position();
                var point = original.point(face.bone(), vertex);
                var normal = original.normal(face.bone(), face.normal());
                assertEquals(0, reflected.point(face.bone(), vertex).distanceTo(new Vec3(1 - point.x, point.y, point.z)), 1e-9);
                assertEquals(0, reflected.normal(face.bone(), face.normal()).distanceTo(new Vec3(-normal.x, normal.y, normal.z)), 1e-9);
            }
        }
    }

    @Test void connectedSectionsStayJoinedWhenScaledRotatedAndMirrored() {
        var size = new FoldingMagazineGeometry.Dimensions(41, 50);
        var facing = FoldingMagazineOrientation.FLOOR_NORTH;
        for (int count : new int[]{2, 3, 10}) for (int mask = 0; mask < 8; mask++) {
            var pose = new FoldingMagazineAdjustment(17, -12, 42, FoldingMagazineAdjustment.DEFAULT.rotation(), 31, mask)
                .withGridAngles(facing, new Vec3(15, 20, -10));
            for (int i = 0; i < count - 1; i++) {
                int position = 2 * i + 1 - count;
                var left = new FoldingMagazineGeometry.Transform(FoldingMagazineGeometry.Part.MIDDLE, size, 0,
                    FoldingMagazineGeometry.Placement.of(pose, position));
                var right = new FoldingMagazineGeometry.Transform(FoldingMagazineGeometry.Part.MIDDLE, size, 0,
                    FoldingMagazineGeometry.Placement.of(pose, position + 2));
                var edge = left.point(0, new Vec3(-1, .1, 1));
                var next = right.point(0, new Vec3(-1, .1, 0)).add(0, 0, 1);
                assertEquals(0, edge.distanceTo(next), 1e-9);
            }
        }
    }

    @Test void legacyDrillAndWidthLimits() {
        var tag = new CompoundTag();
        tag.putInt("Roll", 4);
        tag.putInt("Forward", -3);
        var pose = FoldingMagazineAdjustment.read(tag);
        assertEquals(900, pose.rollTenths());
        assertEquals(-30, pose.forwardTenths());
        assertEquals(0, pose.transform(new Vec3(1, 0, 0)).distanceTo(new Vec3(0, -1, 0)), 1e-9);
        var size = new FoldingMagazineGeometry.Dimensions(40, 360);
        assertEquals(size, size.resizeFixed(1));
        assertEquals(size, size.resizeTotal(-1));
        assertEquals(41, size.resizeTotal(1).width());
        assertEquals(350, size.resizeFixed(-1).fixedTenths());
    }
}
