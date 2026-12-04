package com.hooya.stabilizedturret.content.armor;

import com.hooya.stabilizedturret.copypoly.PolyBlockEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/** Entry contacts for cannon rounds against a closed armor mesh. */
final class ArmorProjectileContact {
    private static final double EPS = 1e-8;

    static ArmorHitResult clip(ArmorMesh mesh, BlockGetter level, BlockPos pos, Vec3 start, Vec3 delta) {
        double reach = delta.length();
        if (reach < EPS) return null;
        Vec3 ray = delta.scale(1 / reach);
        double nearest = reach;
        Vec3 normal = null;
        for (var face : mesh.faces()) {
            Vec3 candidate = face.normal();
            if (candidate.dot(ray) >= -EPS) continue;
            double distance = ArmorMesh.hitFraction(face, start, ray, -EPS, nearest + EPS);
            if (!Double.isFinite(distance)) continue;
            Vec3 point = start.add(ray.scale(distance));
            // At a cell edge the grid traversal can visit the cell the ray is
            // leaving first. Touching this cell at a single point is not entry.
            if (leavesCell(point.x, ray.x) || leavesCell(point.y, ray.y) || leavesCell(point.z, ray.z)) continue;
            if (normal != null && distance >= nearest - EPS
                    && !prefer(candidate, normal, ray, point, level, pos)) continue;
            nearest = distance;
            normal = candidate;
        }
        if (normal == null) return null;
        Vec3 point = Vec3.atLowerCornerOf(pos).add(start).add(ray.scale(Math.clamp(nearest, 0, reach)));
        return new ArmorHitResult(point, Direction.getNearest(normal.x, normal.y, normal.z), pos, false, normal);
    }

    private static boolean leavesCell(double coordinate, double step) {
        return (coordinate <= EPS && step < -EPS) || (coordinate >= 1 - EPS && step > EPS);
    }

    private static boolean prefer(Vec3 candidate, Vec3 current, Vec3 ray, Vec3 point, BlockGetter level, BlockPos pos) {
        if (candidate.distanceToSqr(current) < EPS * EPS) return false;
        // At a shared edge the exterior face wins. A shared face can still
        // charge armor resistance when the shot enters it from another cell.
        boolean candidateCovered = covered(candidate, point, level, pos);
        boolean currentCovered = covered(current, point, level, pos);
        return candidateCovered != currentCovered ? !candidateCovered : candidate.dot(ray) < current.dot(ray);
    }

    private static boolean covered(Vec3 normal, Vec3 point, BlockGetter level, BlockPos pos) {
        var side = Direction.getNearest(normal.x, normal.y, normal.z);
        Vec3 step = Vec3.atLowerCornerOf(side.getNormal());
        if (normal.distanceToSqr(step) > EPS * EPS
                || Math.abs(point.dot(step) - (side.getAxisDirection() == Direction.AxisDirection.POSITIVE ? 1 : 0)) > EPS)
            return false;
        var adjacent = pos.relative(side);
        if (level instanceof Level world && !world.hasChunkAt(adjacent)) return false;
        if (!(level.getBlockEntity(adjacent) instanceof PolyBlockEntity be) || !(be instanceof PolyArmorAccess access))
            return false;
        var damage = access.fireControl$armorDamage();
        if (!damage.closedSolid(be.poly())) return false;
        Vec3 neighborPoint = point.subtract(step);
        for (var face : damage.mesh(be.poly()).faces()) {
            if (face.normal().dot(normal) < EPS - 1
                    && Math.abs(face.normal().dot(neighborPoint.subtract(face.vertices().getFirst()))) <= EPS
                    && ArmorMesh.containsOnFace(face, neighborPoint)) return true;
        }
        return false;
    }

    private ArmorProjectileContact() {}
}
