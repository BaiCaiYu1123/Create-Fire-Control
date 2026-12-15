package com.hooya.stabilizedturret.content.armor;

import com.hooya.stabilizedturret.copypoly.geometry.MeshOpenings;
import com.hooya.stabilizedturret.copypoly.geometry.Polyhedron;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.hooya.stabilizedturret.content.armor.ArmorGroupGridClip.*;

/** Section faces for confirmed open surfaces. A section can close even if the outer shell has an opening. */
final class ArmorGroupBoundary {
    private record Plane(int axis, int tick) {}
    private record Segment(Corner first, Corner second) {
        Segment {
            if (first.compareTo(second) > 0) {
                var swap = first;
                first = second;
                second = swap;
            }
        }
    }

    private final Polyhedron geometry;
    private final List<Corner> points;
    private final Map<Plane, List<List<Corner>>> sections = new HashMap<>();

    ArmorGroupBoundary(Polyhedron geometry, List<Corner> points) {
        this.geometry = geometry;
        this.points = points;
    }

    List<List<Corner>> forCell(BlockPos offset, Set<BlockPos> cells) {
        var faces = new ArrayList<List<Corner>>();
        for (Direction side : Direction.values()) {
            if (!cells.contains(offset.relative(side))) continue;
            int axis = side.getAxis().ordinal();
            boolean positive = side.getAxisDirection() == Direction.AxisDirection.POSITIVE;
            int plane = plane(offset,axis)+(positive ? BLOCK_TICKS : 0);
            for (var polygon : sections.computeIfAbsent(new Plane(axis,plane), this::section)) {
                faces.add((winding(polygon,axis)>0)==positive ? polygon : polygon.reversed());
            }
        }
        return faces;
    }

    private List<List<Corner>> section(Plane plane) {
        var crossing = new LinkedHashSet<Segment>();
        var gridEdges = new LinkedHashMap<Segment, Integer>();
        var existing = new ArrayList<List<Corner>>();
        for (var triangle : geometry.triangles()) {
            var corners = List.of(points.get(triangle.a()),points.get(triangle.b()),points.get(triangle.c()));
            var distances = corners.stream().map(p -> p.distance(plane.axis,plane.tick)).toList();
            boolean above = distances.stream().anyMatch(d -> d.signum()>0);
            boolean below = distances.stream().anyMatch(d -> d.signum()<0);
            if (!above && !below) {
                existing.add(corners);
                continue;
            }
            var intersections = new ArrayList<Corner>(2);
            for (int i = 0; i < 3; i++) {
                int next = (i+1)%3;
                var before = distances.get(i);
                var after = distances.get(next);
                if (before.signum()==0) intersections.add(corners.get(i));
                if (before.signum()*after.signum()<0)
                    intersections.add(intersection(corners.get(i),corners.get(next),before,after));
            }
            if (intersections.size() != 2) continue;
            var edge = new Segment(intersections.getFirst(), intersections.getLast());
            if (above && below) crossing.add(edge);
            else gridEdges.merge(edge, above ? 1 : 2, (a,b) -> a|b);
        }
        // An original open edge on the grid plane has a face on only one side.
        gridEdges.forEach((edge, sides) -> { if (sides == 3) crossing.add(edge); });
        var caps = MeshOpenings.triangulateSection(List.copyOf(crossing),Segment::first,Segment::second);
        for (var panel : existing) {
            if (caps.isEmpty()) break;
            var remaining = new ArrayList<List<Corner>>();
            for (var cap : caps) subtractPanel(cap,panel,plane.axis,remaining);
            if (remaining.size() > geometry.editBounds().maxTriangles()) throw new IllegalArgumentException("multi_complex");
            caps = remaining;
        }
        return caps;
    }

    /** Makes an existing divider take precedence when the section crosses the same area. */
    private static void subtractPanel(List<Corner> cap, List<Corner> panel, int axis, List<List<Corner>> remaining) {
        boolean positive = winding(panel,axis)>0;
        var inside = cap;
        var outsideParts = new ArrayList<List<Corner>>();
        for (int i = 0; i < panel.size(); i++) {
            var start = panel.get(i);
            var end = panel.get((i+1)%panel.size());
            var outside = clip(inside,p -> edgeSide(start,end,p,axis),!positive);
            if (winding(outside,axis)!=0) outsideParts.add(outside);
            inside = clip(inside,p -> edgeSide(start,end,p,axis),positive);
        }
        if (winding(inside,axis)==0) remaining.add(cap);
        else remaining.addAll(outsideParts);
    }
}
