package com.hooya.stabilizedturret.content.armor;

import net.minecraft.core.Direction.Axis;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/** Cached broad phase for exact selection rays against a large damaged mesh. */
final class ArmorMeshRayIndex {
    private static final int LEAF_SIZE = 12;
    private static final int MAX_DEPTH = 24;
    private static final double EPS = 1e-8;
    private static final Axis[] AXES = Axis.values();

    private record Entry(ArmorMesh.Face face, int ordinal, AABB bounds, Vec3 center) {}
    private record Node(AABB bounds, int start, int end, Node left, Node right) {}

    private final Entry[] entries;
    private final Node root;

    ArmorMeshRayIndex(ArmorMesh mesh) {
        entries = new Entry[mesh.faces().size()];
        for (int i = 0; i < entries.length; i++) entries[i] = entry(mesh.faces().get(i), i);
        root = build(0, entries.length, 0);
    }

    private static Entry entry(ArmorMesh.Face face, int ordinal) {
        AABB bounds = ArmorSelectionShape.bounds(face.vertices());
        Vec3 center = bounds.getCenter();
        double x = 0, y = 0, z = 0;
        for (Vec3 point : face.vertices()) {
            x += point.x;
            y += point.y;
            z += point.z;
        }
        Vec3 average = new Vec3(x, y, z).scale(1.0 / face.vertices().size());
        double margin = Double.POSITIVE_INFINITY;
        for (int i = 0; i < face.vertices().size(); i++) {
            Vec3 a = face.vertices().get(i), b = face.vertices().get((i + 1) % face.vertices().size());
            if (!a.equals(b)) margin = Math.min(margin, ArmorMesh.edgeSide(a, b, average, face.normal()));
        }
        // Scaling around an interior point encloses the relaxed half-planes used by hitFraction.
        // Nearly degenerate faces are kept as candidates even when their bounds cannot cull them.
        double padding = margin > 0 ? EPS * (1 + bounds.getSize() * 3 / margin) : Double.POSITIVE_INFINITY;
        return new Entry(face, ordinal, bounds.inflate(padding), center);
    }

    private Node build(int start, int end, int depth) {
        AABB bounds = entries[start].bounds;
        Vec3 first = entries[start].center;
        double minX = first.x, minY = first.y, minZ = first.z;
        double maxX = first.x, maxY = first.y, maxZ = first.z;
        for (int i = start + 1; i < end; i++) {
            var entry = entries[i];
            bounds = bounds.minmax(entry.bounds);
            Vec3 center = entry.center;
            minX = Math.min(minX, center.x);
            minY = Math.min(minY, center.y);
            minZ = Math.min(minZ, center.z);
            maxX = Math.max(maxX, center.x);
            maxY = Math.max(maxY, center.y);
            maxZ = Math.max(maxZ, center.z);
        }
        if (end - start <= LEAF_SIZE || depth == MAX_DEPTH) return new Node(bounds, start, end, null, null);
        double dx = maxX - minX, dy = maxY - minY, dz = maxZ - minZ;
        Axis axis = dx >= dy && dx >= dz ? Axis.X : dy >= dz ? Axis.Y : Axis.Z;
        double center = axis.choose(minX + maxX, minY + maxY, minZ + maxZ) * .5;
        int middle = start;
        for (int i = start; i < end; i++) {
            if (entries[i].center.get(axis) < center) {
                var swap = entries[middle];
                entries[middle++] = entries[i];
                entries[i] = swap;
            }
        }
        if (middle == start || middle == end) return new Node(bounds, start, end, null, null);
        return new Node(bounds, start, end, build(start, middle, depth + 1), build(middle, end, depth + 1));
    }

    ArmorMesh.Hit clip(Vec3 start, Vec3 end) {
        var ray = new Ray(start, end.subtract(start));
        visit(root, ray);
        return ray.nearest == null ? null : new ArmorMesh.Hit(ray.fraction, ray.nearest.face.normal());
    }

    private void visit(Node node, Ray ray) {
        if (!ray.intersects(node.bounds)) return;
        if (node.left != null) {
            visit(node.left, ray);
            visit(node.right, ray);
            return;
        }
        for (int i = node.start; i < node.end; i++) {
            var entry = entries[i];
            double fraction = ArmorMesh.hitFraction(entry.face, ray.start, ray.delta, ray.fraction);
            if (Double.isFinite(fraction) && (fraction < ray.fraction || ray.nearest == null || entry.ordinal < ray.nearest.ordinal)) {
                ray.fraction = fraction;
                ray.nearest = entry;
            }
        }
    }

    private static final class Ray {
        final Vec3 start, delta;
        double fraction = 1 + EPS;
        Entry nearest;

        Ray(Vec3 start, Vec3 delta) {
            this.start = start;
            this.delta = delta;
        }

        boolean intersects(AABB bounds) {
            double enter = 0, exit = fraction;
            for (Axis axis : AXES) {
                double origin = start.get(axis), step = delta.get(axis);
                double min = bounds.min(axis), max = bounds.max(axis);
                if (step == 0) {
                    if (origin < min || origin > max) return false;
                } else {
                    double near = (min - origin) / step, far = (max - origin) / step;
                    enter = Math.max(enter, Math.min(near, far));
                    exit = Math.min(exit, Math.max(near, far));
                    if (exit < enter) return false;
                }
            }
            return true;
        }
    }
}
