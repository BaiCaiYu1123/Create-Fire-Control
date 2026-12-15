package com.hooya.stabilizedturret.content.armor;

import com.hooya.stabilizedturret.copypoly.geometry.SurfacePlane;
import it.unimi.dsi.fastutil.doubles.DoubleArrayList;
import it.unimi.dsi.fastutil.doubles.DoubleList;
import it.unimi.dsi.fastutil.doubles.DoubleLists;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.BitSetDiscreteVoxelShape;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.List;

/** Selection rays and outlines use the surface directly, independent of contact voxels. */
final class ArmorSelectionShape extends VoxelShape {
    private static final int INDEX_MIN_FACES = 96;
    private static final int MAX_INPUT_EDGES = 32_768;
    private static final int MAX_OUTLINE_LINES = 2_048;
    private static final double MIN_SPAN = 1e-6;

    private final ArmorMesh mesh;
    private final DoubleList[] coordinates;
    private volatile ArmorMeshRayIndex rayIndex;
    private volatile List<ArmorMeshOutline.Line> outline;

    static VoxelShape create(ArmorMesh mesh) {
        if (mesh.faces().isEmpty()) return Shapes.empty();
        AABB bounds = bounds(mesh.faces().getFirst().vertices());
        for (int i = 1; i < mesh.faces().size(); i++) bounds = bounds.minmax(bounds(mesh.faces().get(i).vertices()));
        return new ArmorSelectionShape(mesh, bounds);
    }

    private ArmorSelectionShape(ArmorMesh mesh, AABB bounds) {
        super(BitSetDiscreteVoxelShape.withFilledBounds(1, 1, 1, 0, 0, 0, 1, 1, 1));
        this.mesh = mesh;
        coordinates = new DoubleList[]{
            axis(bounds.minX, bounds.maxX),
            axis(bounds.minY, bounds.maxY),
            axis(bounds.minZ, bounds.maxZ)
        };
    }

    private static DoubleList axis(double min, double max) {
        if (max - min < MIN_SPAN) {
            min = Math.max(0, min - MIN_SPAN * .5);
            max = Math.min(1, max + MIN_SPAN * .5);
        }
        return DoubleLists.unmodifiable(DoubleArrayList.wrap(new double[]{min, max}));
    }

    static AABB bounds(List<Vec3> vertices) {
        Vec3 first = vertices.getFirst();
        double minX = first.x, minY = first.y, minZ = first.z;
        double maxX = first.x, maxY = first.y, maxZ = first.z;
        for (Vec3 p : vertices) {
            minX = Math.min(minX, p.x);
            minY = Math.min(minY, p.y);
            minZ = Math.min(minZ, p.z);
            maxX = Math.max(maxX, p.x);
            maxY = Math.max(maxY, p.y);
            maxZ = Math.max(maxZ, p.z);
        }
        return new AABB(minX, minY, minZ, maxX, maxY, maxZ);
    }

    @Override public DoubleList getCoords(Direction.Axis axis) {
        return coordinates[axis.ordinal()];
    }

    @Override public BlockHitResult clip(Vec3 from, Vec3 to, BlockPos pos) {
        Vec3 offset = Vec3.atLowerCornerOf(pos);
        Vec3 start = from.subtract(offset), end = to.subtract(offset);
        ArmorMesh.Hit hit;
        if (mesh.faces().size() < INDEX_MIN_FACES) {
            hit = mesh.clip(start, end);
        } else {
            var index = rayIndex;
            if (index == null) rayIndex = index = new ArmorMeshRayIndex(mesh);
            hit = index.clip(start, end);
        }
        return hit == null ? null : new ArmorHitResult(from.lerp(to, hit.fraction()),
                Direction.getNearest(hit.normal().x, hit.normal().y, hit.normal().z), pos, false, hit.normal());
    }

    @Override public void forAllEdges(Shapes.DoubleLineConsumer consumer) {
        var lines = outline;
        if (lines == null) outline = lines = buildOutline();
        if (lines.isEmpty()) {
            super.forAllEdges(consumer);
        } else {
            for (var edge : lines) {
                var a = edge.a();
                var b = edge.b();
                consumer.consume(a.x, a.y, a.z, b.x, b.y, b.z);
            }
        }
    }

    private List<ArmorMeshOutline.Line> buildOutline() {
        int remaining = MAX_INPUT_EDGES;
        for (var face : mesh.faces()) {
            remaining -= face.vertices().size();
            if (remaining < 0) return List.of();
        }
        var lines = ArmorMeshOutline.build(mesh,SurfacePlane.PIXEL_ROUNDING);
        return lines.size() > MAX_OUTLINE_LINES ? List.of() : lines;
    }
}
