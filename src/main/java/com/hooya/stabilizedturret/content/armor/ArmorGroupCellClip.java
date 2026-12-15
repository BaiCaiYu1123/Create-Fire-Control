package com.hooya.stabilizedturret.content.armor;

import com.hooya.stabilizedturret.copypoly.api.FaceAppearance;
import com.hooya.stabilizedturret.copypoly.api.PolyShape;
import com.hooya.stabilizedturret.copypoly.geometry.MeshOpenings;
import com.hooya.stabilizedturret.copypoly.geometry.Polyhedron;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;

import static com.hooya.stabilizedturret.content.armor.ArmorGroupGridClip.*;

/** Intersects a closed surface with one grid cell using the boundary of each cut plane. */
final class ArmorGroupCellClip {
    private record Polygon(int[] corners, FaceAppearance.Surface paint) {}
    private record Surface(List<Corner> points, List<Polygon> faces) {}

    private final Surface solid;

    ArmorGroupCellClip(PolyShape document, Polyhedron geometry) {
        var points = geometry.points().stream().map(Corner::new).toList();
        var faces = geometry.triangles().stream().map(face -> new Polygon(face.indices(),
            ArmorGroupSurface.sourcePaint(document,face,ArmorGroupSurface.corners(points,face)))).toList();
        solid = new Surface(points,faces);
    }

    EditableArmorMesh clip(BlockPos offset) {
        var surface = solid;
        for (int axis = 0; axis < 3; axis++) {
            int low = plane(offset,axis);
            surface = clipPlane(surface,axis,low,true);
            surface = clipPlane(surface,axis,low+BLOCK_TICKS,false);
        }
        var snapped = surface.points.stream().map(p -> p.inCell(offset)).toList();
        var index = new LinkedHashMap<Polyhedron.Point,Integer>();
        var triangles = new ArrayList<EditableArmorMesh.Triangle>();
        var appearances = new HashMap<Polyhedron.Triangle,FaceAppearance>();
        for (var face : surface.faces) {
            var original = new LinkedHashMap<Polyhedron.Point,Corner>();
            for (int id : face.corners) original.putIfAbsent(snapped.get(id),surface.points.get(id));
            var corners = new ArrayList<>(original.keySet());
            for (int i=1; i+1<corners.size(); i++) {
                var a = corners.getFirst();
                var b = corners.get(i);
                var c = corners.get(i+1);
                try {
                    Polyhedron.trianglePlane(a,b,c);
                } catch (IllegalArgumentException collapsed) {
                    continue;
                }
                var triangle = new EditableArmorMesh.Triangle(index.computeIfAbsent(a,p -> index.size()),
                    index.computeIfAbsent(b,p -> index.size()),index.computeIfAbsent(c,p -> index.size()));
                triangles.add(triangle);
                if (face.paint!=null) EditableArmorMesh.putAppearance(appearances,triangle.face(),
                    ArmorGroupSurface.clippedPaint(face.paint,original.get(a),original.get(b),original.get(c)));
            }
        }
        var points = index.keySet().stream().map(p -> new Vec3(p.x()/16,p.y()/16,p.z()/16)).toList();
        return new EditableArmorMesh(points,triangles,Collections.nCopies(points.size(),0),List.of(),appearances);
    }

    private static Surface clipPlane(Surface source, int axis, int plane, boolean lower) {
        if (source.points.stream().allMatch(p -> lower ? p.distance(axis,plane).signum()>=0 : p.distance(axis,plane).signum()<=0))
            return source;

        var index = new LinkedHashMap<Corner,Integer>();
        var faces = new ArrayList<Polygon>();
        for (var face : source.faces) {
            var polygon = Arrays.stream(face.corners).mapToObj(source.points::get).toList();
            if (polygon.stream().allMatch(p -> p.distance(axis,plane).signum()==0)
                    && (winding(polygon,axis)>0)==lower) continue;
            var corners = ArmorGroupGridClip.clipPlane(polygon,axis,plane,lower);
            if (corners.size()<3 || winding(corners,0)==0 && winding(corners,1)==0 && winding(corners,2)==0) continue;
            faces.add(new Polygon(corners.stream().mapToInt(p -> index.computeIfAbsent(p,key -> index.size())).toArray(),face.paint));
        }
        var points = List.copyOf(index.keySet());
        var rim = MeshOpenings.polygonBoundaryLoops(faces.stream().map(Polygon::corners).toList());
        for (var loop : rim)
            if (loop.stream().anyMatch(id -> points.get(id).distance(axis,plane).signum()!=0))
                throw new IllegalArgumentException("open_mesh");
        for (var face : MeshOpenings.triangulateLoops(points,rim)) {
            int winding = edgeSide(points.get(face.a()),points.get(face.b()),points.get(face.c()),axis).signum();
            faces.add(new Polygon(((winding>0)==lower ? face.reversed() : face).indices(),null));
        }
        return new Surface(points,faces);
    }
}
