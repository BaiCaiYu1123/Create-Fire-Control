package com.hooya.stabilizedturret.client.renderer;

import com.hooya.stabilizedturret.content.magazine.FoldingMagazineGeometry.Face;
import com.hooya.stabilizedturret.content.magazine.FoldingMagazineGeometry.Vertex;
import com.hooya.stabilizedturret.content.magazine.FoldingMagazineOrientation;
import net.minecraft.client.renderer.block.model.BakedQuad;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;

import java.util.List;

final class FoldingMagazineTexture {
    private FoldingMagazineTexture() {}

    static List<Vertex> project(Face face, FoldingMagazineOrientation orientation) {
        Vec3 normal = orientation.vector(face.normal());
        Direction side = Direction.getNearest(normal.x, normal.y, normal.z);
        var axes = Axes.of(side);
        Vec3 flatNormal = Vec3.atLowerCornerOf(side.getNormal());
        Vec3 axis = flatNormal.cross(normal);
        double scale = 1 / (1 + flatNormal.dot(normal));
        Vec3 uAxis = tilt(axes.u, axis, scale), vAxis = tilt(axes.v, axis, scale);
        Vec3 planeOrigin = normal.scale(orientation.point(face.vertices().getFirst().position()).dot(normal));
        return face.vertices().stream().map(vertex -> {
            Vec3 inPlane = orientation.point(vertex.position()).subtract(planeOrigin);
            double u = axes.uOffset + planeOrigin.dot(axes.u) + inPlane.dot(uAxis);
            double v = axes.vOffset + planeOrigin.dot(axes.v) + inPlane.dot(vAxis);
            return new Vertex(vertex.position(), u * 16, v * 16);
        }).toList();
    }

    private static Vec3 tilt(Vec3 tangent, Vec3 axis, double scale) {
        Vec3 cross = axis.cross(tangent);
        return tangent.add(cross).add(axis.cross(cross).scale(scale));
    }

    // Vanilla's default cube face axes. Adjacent block cells repeat the same texture grid.
    private record Axes(Vec3 u, Vec3 v, int uOffset, int vOffset) {
        private static final Vec3 X = new Vec3(1, 0, 0), Y = new Vec3(0, 1, 0), Z = new Vec3(0, 0, 1);

        static Axes of(Direction side) {
            return switch (side) {
                case UP -> new Axes(X, Z, 0, 0);
                case DOWN -> new Axes(X, Z.reverse(), 0, 1);
                case NORTH -> new Axes(X.reverse(), Y.reverse(), 1, 1);
                case SOUTH -> new Axes(X, Y.reverse(), 0, 1);
                case WEST -> new Axes(Z, Y.reverse(), 0, 1);
                case EAST -> new Axes(Z.reverse(), Y.reverse(), 1, 1);
            };
        }
    }

    record Uv(float u, float v) {
        Uv rotate(int turns) {
            return switch (turns) {
                case 1 -> new Uv(16 - v, u);
                case 2 -> new Uv(16 - u, 16 - v);
                case 3 -> new Uv(v, 16 - u);
                default -> this;
            };
        }
    }

    record Tile(boolean swap, boolean flipU, boolean flipV) {
        static final Tile DEFAULT = new Tile(false, false, false);

        static Tile fromQuad(Direction side, BakedQuad quad) {
            var axes = Axes.of(side);
            int[] data = quad.getVertices();
            int stride = data.length / 4;
            Vec3 origin = position(data, 0);
            Vec3 a = position(data, stride).subtract(origin);
            Vec3 b = position(data, 2 * stride).subtract(origin);
            double as = a.dot(axes.u), at = a.dot(axes.v), bs = b.dot(axes.u), bt = b.dot(axes.v);
            double determinant = as * bt - bs * at;
            if (Math.abs(determinant) < 1e-8) return DEFAULT;
            double au = uv(data, stride + 4) - uv(data, 4), bu = uv(data, 2 * stride + 4) - uv(data, 4);
            double av = uv(data, stride + 5) - uv(data, 5), bv = uv(data, 2 * stride + 5) - uv(data, 5);
            double us = (au * bt - bu * at) / determinant, ut = (bu * as - au * bs) / determinant;
            double vs = (av * bt - bv * at) / determinant, vt = (bv * as - av * bs) / determinant;
            boolean swap = Math.abs(ut) > Math.abs(us);
            return new Tile(swap, (swap ? ut : us) < 0, (swap ? vs : vt) < 0);
        }

        Uv map(double s, double t, int turns) {
            float u = (float) (swap ? t : s), v = (float) (swap ? s : t);
            return new Uv(flipU ? 16 - u : u, flipV ? 16 - v : v).rotate(turns);
        }

        private static Vec3 position(int[] data, int offset) {
            return new Vec3(uv(data, offset), uv(data, offset + 1), uv(data, offset + 2));
        }

        private static float uv(int[] data, int offset) {
            return Float.intBitsToFloat(data[offset]);
        }
    }
}
