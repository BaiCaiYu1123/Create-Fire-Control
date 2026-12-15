// SPDX-License-Identifier: MIT
package com.hooya.stabilizedturret.copypoly.client;

import com.hooya.stabilizedturret.copypoly.api.PolyShape;
import com.hooya.stabilizedturret.copypoly.geometry.Polyhedron;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The incident surface limits a cut endpoint to a plane or a shared edge. */
final class EditorLineEndpoint {
    private static final double EPS = 1e-8;
    private static final double POINT_TOLERANCE = 2.0 / (16 * Polyhedron.PIXEL_SCALE);

    private record FanEdge(int a, int b, Vec3 normal) {}
    private record GuideRun(Vec3 end, List<EditorLineEndpoint> samples) {}
    private record Corner(List<Integer> boundary,List<Polyhedron.Triangle> faces) {}
    record CornerMove(PolyShape shape,int vertex) {}

    private final PolyEditorTopology topology;
    private final EditorLineCut.Anchor anchor;
    private final Vec3 origin;
    private final Vec3 normal;
    private final Vec3 axis;
    private final List<FanEdge> fan;
    private final Corner corner;
    private final List<GuideRun> runs = new ArrayList<>();

    private EditorLineEndpoint(PolyEditorTopology topology, EditorLineCut.Anchor anchor, Vec3 normal, Vec3 axis,
                               List<FanEdge> fan, Corner corner) {
        this.topology = topology;
        this.anchor = anchor;
        this.origin = topology.point(anchor.vertex());
        this.normal = normal;
        this.axis = axis;
        this.fan = fan;
        this.corner = corner;
    }

    int vertex() { return anchor.vertex(); }
    EditorLineCut.Anchor anchor() { return anchor; }
    boolean slidesCorner() { return corner!=null; }

    static List<EditorLineEndpoint> find(PolyShape shape, PolyEditorTopology top) {
        if (!shape.manualMesh() || shape.connections().isEmpty()) return List.of();
        Map<Integer, List<PolyShape.Connection>> guides = new LinkedHashMap<>();
        Set<PolyShape.Connection> drawn = new LinkedHashSet<>();
        for (var link : shape.connections()) {
            var connection=PolyEditorTopology.edge(link.source(),link.target());
            drawn.add(connection);
            guides.computeIfAbsent(connection.source(), key -> new ArrayList<>()).add(connection);
            guides.computeIfAbsent(connection.target(), key -> new ArrayList<>()).add(connection);
        }
        Map<Integer, List<Polyhedron.Triangle>> candidates = new LinkedHashMap<>();
        for (var vertex : shape.vertices()) {
            if (guides.containsKey(vertex.id())) candidates.put(vertex.id(),new ArrayList<>());
        }
        for (var face : top.faces) for (int id : face.indices()) {
            var fan = candidates.get(id);
            if (fan != null) fan.add(face);
        }
        Map<Integer, EditorLineEndpoint> controls = new LinkedHashMap<>();
        for (var candidate : candidates.entrySet()) {
            int id=candidate.getKey();
            if (!shape.vertex(id).type().editable()) {
                var endpoint=create(top,atVertex(guides.get(id).getFirst(),id),candidate.getValue());
                if (endpoint!=null) { controls.put(id,endpoint); continue; }
            }
            for (var guide : guides.get(id)) {
                var fan=top.planarCutFan(guide,id,drawn);
                if (fan.isEmpty()) continue;
                var anchor=atVertex(guide,id);
                var movable=create(top,anchor,candidate.getValue());
                if (movable!=null) { controls.put(id,movable); break; }
                var boundary=neighborCounts(fan,id).entrySet().stream().filter(entry -> entry.getValue()==1)
                    .map(Map.Entry::getKey).toList();
                if (boundary.size()==2) {
                    controls.put(id,new EditorLineEndpoint(top,anchor,Vec3.ZERO,null,
                        fanEdges(top,fan,id),new Corner(boundary,fan)));
                    break;
                }
            }
        }
        // Keep a straight cut straight through its implicit triangulation nodes.
        List<EditorLineEndpoint> handles = new ArrayList<>();
        for (var endpoint : controls.values()) {
            if (!endpoint.slidesCorner() && straight(top,endpoint.vertex(),guides.get(endpoint.vertex()))) continue;
            endpoint.collectRuns(shape,top,guides,controls);
            handles.add(endpoint);
        }
        return List.copyOf(handles);
    }

    private static EditorLineCut.Anchor atVertex(PolyShape.Connection edge,int id) {
        return new EditorLineCut.Anchor(edge,edge.source()==id?0:1);
    }

    private static boolean straight(PolyEditorTopology top, int id, List<PolyShape.Connection> links) {
        if (links.size() != 2) return false;
        var origin = top.point(id);
        var a = top.point(other(links.getFirst(), id)).subtract(origin);
        var b = top.point(other(links.getLast(), id)).subtract(origin);
        return a.dot(b) < 0 && a.cross(b).lengthSqr() <= POINT_TOLERANCE * POINT_TOLERANCE * a.lengthSqr();
    }

    private void collectRuns(PolyShape shape,PolyEditorTopology top,Map<Integer,List<PolyShape.Connection>> guides,Map<Integer,EditorLineEndpoint> controls) {
        for (var first : slidesCorner() ? List.of(anchor.edge()) : guides.get(vertex())) {
            List<EditorLineEndpoint> samples = new ArrayList<>();
            var edge = first;
            int id = other(edge,vertex());
            while (true) {
                var sample = controls.get(id);
                if (sample==null || shape.vertex(id).type().editable() || sample.axis!=null || sample.slidesCorner()
                        || !straight(top,id,guides.get(id))) break;
                samples.add(sample);
                var links = guides.get(id);
                edge = links.getFirst().equals(edge) ? links.getLast() : links.getFirst();
                id = other(edge,id);
            }
            if (!samples.isEmpty()) runs.add(new GuideRun(top.point(id),List.copyOf(samples)));
        }
    }

    private static int other(PolyShape.Connection edge, int vertex) {
        return edge.source() == vertex ? edge.target() : edge.source();
    }

    private static EditorLineEndpoint create(PolyEditorTopology top, EditorLineCut.Anchor anchor, List<Polyhedron.Triangle> faces) {
        if (faces.isEmpty()) return null;
        int id = anchor.vertex();
        var fan=fanEdges(top,faces,id);
        Vec3 normal = fan.getFirst().normal;
        if (normal.lengthSqr() == 0) return null;
        Vec3 axis = null;
        for (var edge : fan) {
            Vec3 direction = normal.cross(edge.normal);
            if (direction.lengthSqr() > 1e-6 && axis == null) axis = direction.normalize();
        }
        for (var neighbor : neighborCounts(faces,id).entrySet()) if (neighbor.getValue() == 1) {
            Vec3 border = top.point(neighbor.getKey()).subtract(top.point(id)).normalize();
            if (axis == null) axis = border;
            if (axis.cross(border).lengthSqr() > 1e-6) return null;
        }
        if (axis != null) for (var edge : fan) if (Math.abs(axis.dot(edge.normal)) > 1e-3) return null;
        return new EditorLineEndpoint(top,anchor,normal,axis,fan,null);
    }

    private static Map<Integer,Integer> neighborCounts(List<Polyhedron.Triangle> faces,int id) {
        Map<Integer,Integer> neighbors=new LinkedHashMap<>();
        for (var face : faces) for (int vertex : face.indices()) if (vertex!=id) neighbors.merge(vertex,1,Integer::sum);
        return neighbors;
    }

    private static List<FanEdge> fanEdges(PolyEditorTopology top,List<Polyhedron.Triangle> faces,int id) {
        Vec3 origin=top.point(id);
        List<FanEdge> fan=new ArrayList<>(faces.size());
        for (var face : faces) {
            int[] ids=face.indices();
            int i=ids[0]==id ? 0 : ids[1]==id ? 1 : 2;
            int a=ids[(i+1)%3],b=ids[(i+2)%3];
            fan.add(new FanEdge(a,b,top.point(a).subtract(origin).cross(top.point(b).subtract(origin)).normalize()));
        }
        return fan;
    }

    Vec3 position(EditorWorldProjection.Ray ray, boolean fine) {
        Vec3 offset = ray.origin().subtract(origin);
        Vec3 direction = ray.direction();
        if (axis != null) {
            double slope = axis.dot(direction);
            double scale = 1 - slope * slope;
            if (scale < EPS) return null;
            double along = (axis.dot(offset) - slope * direction.dot(offset)) / scale;
            double step = (fine ? .1 : 1) / 16;
            return origin.add(axis.scale(Math.round(along / step) * step));
        }
        double slope = normal.dot(direction);
        if (Math.abs(slope) < EPS) return null;
        double distance = -normal.dot(offset) / slope;
        return distance < 0 ? null : ray.origin().add(direction.scale(distance));
    }

    private boolean preservesSurface(Map<Integer,Polyhedron.Point> points) {
        Vec3 position=at(points,vertex());
        for (var edge : fan) {
            if (Math.abs(position.subtract(origin).dot(edge.normal)) > POINT_TOLERANCE
                    || at(points,edge.a).subtract(position).cross(at(points,edge.b).subtract(position)).dot(edge.normal) <= EPS) return false;
        }
        return true;
    }

    private Vec3 at(Map<Integer,Polyhedron.Point> points,int id) {
        var point=points.get(id);
        return point==null ? topology.point(id) : PolyGizmo.position(point);
    }

    Map<Integer, Polyhedron.Point> move(PolyShape shape, Vec3 position) {
        Map<Integer, Polyhedron.Point> points = new LinkedHashMap<>();
        try {
            points.put(vertex(),point(shape,position));
            if (!moveSamples(shape,position,points) || !preservesSurface(points)) return Map.of();
            return points;
        } catch (IllegalArgumentException outside) {
            return Map.of();
        }
    }

    private boolean moveSamples(PolyShape shape,Vec3 position,Map<Integer,Polyhedron.Point> points) {
        for (var run : runs) for (var sample : run.samples) {
            double fraction=origin.distanceTo(sample.origin)/origin.distanceTo(run.end);
            points.put(sample.vertex(),point(shape,position.lerp(run.end,fraction)));
        }
        return runs.stream().flatMap(run -> run.samples.stream()).allMatch(sample -> sample.preservesSurface(points));
    }

    private static Polyhedron.Point point(PolyShape shape,Vec3 position) {
        return shape.bounds().point(position.x*16,position.y*16,position.z*16);
    }

    CornerMove moveCorner(PolyShape shape,EditorWorldProjection.Ray ray,boolean fine) {
        double best=Double.POSITIVE_INFINITY;
        CornerMove chosen=null;
        for (int i=0;i<corner.boundary.size();i++) {
            int along=corner.boundary.get(i), far=corner.boundary.get(1-i);
            var edge=PolyEditorTopology.edge(vertex(),along);
            var target=EditorLineCut.anchor(topology,edge,ray,fine);
            var position=target.position(topology);
            var delta=position.subtract(ray.origin());
            double distance=delta.subtract(ray.direction().scale(delta.dot(ray.direction()))).lengthSqr();
            if (distance>=best) continue;
            if (target.vertex()==vertex()) {
                chosen=new CornerMove(shape,vertex());
                best=distance;
                continue;
            }
            if (target.vertex()>=0) continue;
            try {
                var next=point(shape,position);
                Map<Integer,Polyhedron.Point> moved=new LinkedHashMap<>();
                moved.put(vertex(),next);
                if (!moveSamples(shape,position,moved) || !preservesSurface(moved)) continue;
                var boundary=fan.stream().filter(face -> face.a==far || face.b==far).findFirst().orElseThrow();
                Vec3 bridge=poseNormal(boundary,far,position);
                if (bridge.dot(boundary.normal)<=EPS) continue;
                moved.remove(vertex());
                var builder=shape.toBuilder();
                int inserted=builder.slideCutCorner(vertex(),along,far,other(anchor.edge(),vertex()),
                    edge.source()==vertex() ? target.fraction() : 1-target.fraction(),next,corner.faces);
                moved.forEach(builder::moveVertex);
                chosen=new CornerMove(builder.build(),inserted);
                best=distance;
            } catch (IllegalArgumentException invalid) {
                // This side cannot be used at this distance.
            }
        }
        return chosen;
    }

    private Vec3 poseNormal(FanEdge boundary,int far,Vec3 position) {
        return boundary.a==far ? topology.point(far).subtract(origin).cross(position.subtract(origin))
            : position.subtract(origin).cross(topology.point(far).subtract(origin));
    }
}
