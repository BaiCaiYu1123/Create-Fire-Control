// SPDX-License-Identifier: MIT
package com.hooya.stabilizedturret.copypoly.api;

import com.hooya.stabilizedturret.copypoly.api.SurfaceMaterials.Point;
import com.hooya.stabilizedturret.copypoly.api.SurfaceMaterials.Section;
import com.hooya.stabilizedturret.copypoly.geometry.Polyhedron.Triangle;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** The editor and topology changes must use the same rounded dividers and region limits. */
public final class MaterialPartitions {
    private static final double EPS=1e-9;
    private static final List<Vec3> CORNERS=List.of(Point.A.coordinates(),Point.B.coordinates(),Point.C.coordinates());

    private MaterialPartitions() {}

    public static Map<Triangle,List<Section>> sections(List<SurfaceMaterials.Stroke> strokes,Function<Integer,Vec3> points) {
        var result=new HashMap<Triangle,List<Section>>();
        for (var stroke : strokes) for (var section : stroke.joinedSections(points))
            result.computeIfAbsent(section.face(),key -> new ArrayList<>()).add(section);
        return result;
    }

    public static void requireEditable(List<Triangle> faces,List<SurfaceMaterials.Stroke> strokes,Function<Integer,Vec3> points) {
        if (strokes.isEmpty()) return;
        var sections=sections(strokes,points);
        int total=0;
        for (var face : faces)
            total+=polygons(sections.getOrDefault(FaceAppearance.key(face),List.of()),total).size();
    }

    public static List<List<Vec3>> polygons(List<Section> sections,int priorCount) {
        List<List<Vec3>> polygons=List.of(CORNERS);
        for (var section : sections) {
            var start=section.start().coordinates();
            var delta=section.end().coordinates().subtract(start);
            var line=new Line(start,delta.scale(1/delta.length()));
            var clipped=new ArrayList<List<Vec3>>();
            for (var polygon : polygons) split(polygon,line,clipped);
            polygons=clipped;
            if (polygons.size()>512 || priorCount+polygons.size()>16384)
                throw new IllegalArgumentException("multi_complex");
        }
        return polygons;
    }

    private record Line(Vec3 start,Vec3 unit) {
        double depth(Vec3 point) {
            return unit.x*(point.y-start.y)-unit.y*(point.x-start.x);
        }
    }

    private static void split(List<Vec3> polygon,Line line,List<List<Vec3>> output) {
        var left=new ArrayList<Vec3>();
        var right=new ArrayList<Vec3>();
        var prior=polygon.getLast();
        double before=line.depth(prior);
        for (var point : polygon) {
            double after=line.depth(point);
            if (before< -EPS && after>EPS || before>EPS && after< -EPS) {
                var shared=before<0 ? prior.lerp(point,before/(before-after)) : point.lerp(prior,after/(after-before));
                left.add(shared);
                right.add(shared);
            }
            if (after>=-EPS) left.add(point);
            if (after<=EPS) right.add(point);
            prior=point;
            before=after;
        }
        if (left.size()>=3 && right.size()>=3 && !left.equals(right)) {
            output.add(left);
            output.add(right);
        } else {
            output.add(polygon);
        }
    }
}
