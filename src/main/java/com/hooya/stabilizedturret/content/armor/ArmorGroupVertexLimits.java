package com.hooya.stabilizedturret.content.armor;

import com.hooya.stabilizedturret.copypoly.api.PolyShape;
import com.hooya.stabilizedturret.copypoly.geometry.Polyhedron;
import com.hooya.stabilizedturret.copypoly.geometry.ShapeBounds;
import net.minecraft.core.BlockPos;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;

final class ArmorGroupVertexLimits {
    private ArmorGroupVertexLimits() {}

    static boolean fitsCells(PolyShape shape) {
        int limit = ShapeBounds.BLOCK.maxPoints();
        if (shape.editableVertexCount() <= limit) return true;

        var bounds = shape.bounds();
        Map<Long, Integer> counts = new HashMap<>();
        var positions = new HashSet<Polyhedron.Point>();
        for (var vertex : shape.vertices()) {
            if (!vertex.type().editable()) continue;
            var point = vertex.position();
            if (!positions.add(point)) continue;
            int x = cell(point.x(), bounds.x());
            int y = cell(point.y(), bounds.y());
            int z = cell(point.z(), bounds.z());
            // A point on an internal grid plane belongs to each cell that can retain it when cut.
            int minX = firstCell(point.x(), x);
            int minY = firstCell(point.y(), y);
            int minZ = firstCell(point.z(), z);
            for (int cx = minX; cx <= x; cx++) {
                for (int cy = minY; cy <= y; cy++) {
                    for (int cz = minZ; cz <= z; cz++) {
                        if (counts.merge(BlockPos.asLong(cx, cy, cz), 1, Integer::sum) > limit) return false;
                    }
                }
            }
        }
        return true;
    }

    private static int cell(double coordinate, int extent) {
        return Math.min((int) (coordinate / 16), extent / 16 - 1);
    }

    private static int firstCell(double coordinate, int cell) {
        return cell > 0 && coordinate == cell * 16 ? cell - 1 : cell;
    }
}
