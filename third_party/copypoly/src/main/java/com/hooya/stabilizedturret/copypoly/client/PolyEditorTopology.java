// SPDX-License-Identifier: MIT
// Copyright (c) 2026 caca
// Copyright (c) 2026 BaiCaiYu
package com.hooya.stabilizedturret.copypoly.client;

import com.hooya.stabilizedturret.copypoly.api.PolyShape;
import com.hooya.stabilizedturret.copypoly.api.FaceAppearance;
import com.hooya.stabilizedturret.copypoly.geometry.Polyhedron;
import com.hooya.stabilizedturret.copypoly.geometry.SurfacePlane;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import java.util.*;
import java.util.function.Function;
import java.util.function.Predicate;

/** Stable-ID element topology and projection-only marquee selection, including hidden elements. */
final class PolyEditorTopology {
    private static final double MIN_FOLD_COSINE=Math.cos(Math.toRadians(30));
    private static final double CELL_SEAM_EPS=1e-7;
    private static final double WIRE_EPS=1e-9;
    private final PolyShape shape;
    private final Map<Integer,Integer> indices = new HashMap<>();
    private final Map<PolyShape.Connection,List<Integer>> incident=new LinkedHashMap<>();
    private final Map<Integer,List<Integer>> incidentAtVertex=new HashMap<>();
    final List<Polyhedron.Triangle> faces;
    private final Map<Polyhedron.Triangle,Integer> faceIndices=new HashMap<>();
    private final List<SurfacePlane> planes;
    final List<PolyShape.Connection> edges;
    private final Set<PolyShape.Connection> guides;
    private final Set<PolyShape.Connection> wires;
    private final Map<PolyShape.Connection,List<WireSpan>> spans;
    private final Map<PolyShape.Connection,List<PolyShape.Connection>> coveredEdges=new HashMap<>();
    private final Map<PolyShape.Connection,EdgeRun> runs=new LinkedHashMap<>();
    final List<EdgeRun> edgeRuns;
    private final List<Set<Integer>> patches;
    private final List<Set<Integer>> cutPatches;
    private List<EditorLineEndpoint> lineEndpoints;
    static PolyShape.Connection edge(int a,int b){return new PolyShape.Connection(Math.min(a,b),Math.max(a,b));}
    record EdgeRun(List<Integer> vertices,List<PolyShape.Connection> edges) {
        int start() { return vertices.getFirst(); }
        int end() { return vertices.getLast(); }
    }
    record WireSpan(PolyShape.Connection edge,double from,double to) {
        boolean full() { return from==0 && to==1; }
    }
    private record Guide(PolyShape.Connection edge,Vec3 start,Vec3 end,AABB bounds) {}

    PolyEditorTopology(PolyShape shape) {
        this.shape=shape;List<Polyhedron.Triangle> surface;
        for (int i=0;i<shape.vertices().size();i++) indices.put(shape.vertices().get(i).id(),i);
        try{surface=shape.surfaceTriangles();}catch(IllegalArgumentException invalid){surface=List.of();}faces=surface;
        planes=faces.stream().map(face -> SurfacePlane.of(List.of(point(face.a()),point(face.b()),point(face.c())))).toList();
        for (int i=0;i<faces.size();i++) {
            var face=faces.get(i);
            faceIndices.put(FaceAppearance.key(face),i);
            int[] ids=face.indices();
            for (int j=0;j<3;j++) {
                incident.computeIfAbsent(edge(ids[j],ids[(j+1)%3]),key -> new ArrayList<>()).add(i);
                incidentAtVertex.computeIfAbsent(ids[j],key -> new ArrayList<>()).add(i);
            }
        }
        Set<PolyShape.Connection> wires=new LinkedHashSet<>();for(var c:shape.connections())wires.add(edge(c.source(),c.target()));
        guides=Set.copyOf(wires);
        List<List<Integer>> adjacent=new ArrayList<>();
        List<List<Integer>> cutAdjacent=new ArrayList<>();
        for (int i=0;i<faces.size();i++) {
            adjacent.add(new ArrayList<>());
            cutAdjacent.add(new ArrayList<>());
        }
        incident.forEach((e,sides)->{
            if (sides.size()!=2 || !coplanar(sides.getFirst(),sides.getLast())
                    || (shape.lineMesh() ? shape.isDrawnEdge(e.source(),e.target()) : guides.contains(e))) {
                wires.add(e);
                return;
            }
            int first=sides.getFirst(), second=sides.getLast();
            cutAdjacent.get(first).add(second);
            cutAdjacent.get(second).add(first);
            if (!textureSeam(e,first,second)) {
                adjacent.get(first).add(second);
                adjacent.get(second).add(first);
            }
        });
        this.wires=Collections.unmodifiableSet(wires);
        spans=buildWireSpans();
        edges=List.copyOf(spans.keySet());
        edgeRuns=buildEdgeRuns();
        patches=buildPatches(adjacent);
        cutPatches=buildPatches(cutAdjacent);
    }

    private static List<Set<Integer>> buildPatches(List<List<Integer>> adjacent) {
        var patches=new ArrayList<Set<Integer>>(Collections.nCopies(adjacent.size(),null));
        for (int i=0;i<adjacent.size();i++) {
            if (patches.get(i)!=null) continue;
            Set<Integer> group=new LinkedHashSet<>();
            var pending=new ArrayDeque<Integer>();
            pending.add(i);
            while (!pending.isEmpty()) {
                int face=pending.removeFirst();
                if (group.add(face)) pending.addAll(adjacent.get(face));
            }
            var immutable=Collections.unmodifiableSet(group);
            for (int face : group) patches.set(face,immutable);
        }
        return patches;
    }
    boolean matches(PolyShape document){return shape==document;}
    EdgeRun edgeRun(PolyShape.Connection segment) { return runs.get(segment); }
    boolean isGuide(PolyShape.Connection edge) { return guides.contains(edge); }
    List<WireSpan> wireSpans(PolyShape.Connection edge) { return spans.getOrDefault(edge,List.of()); }
    int faceIndex(Polyhedron.Triangle face) { return faceIndices.getOrDefault(face,-1); }

    private Map<PolyShape.Connection,List<WireSpan>> buildWireSpans() {
        var drawn=wires.stream().filter(guides::contains).map(edge -> {
            var start=point(edge.source());
            var end=point(edge.target());
            return new Guide(edge,start,end,new AABB(start,end).inflate(SurfacePlane.PIXEL_ROUNDING));
        }).toList();
        Map<PolyShape.Connection,List<WireSpan>> visible=new LinkedHashMap<>();
        for (var edge : wires) visible.put(edge,List.of(new WireSpan(edge,0,1)));
        if (drawn.isEmpty()) return visible;

        for (var edge : incident.keySet()) {
            if (guides.contains(edge)) continue;
            var start=point(edge.source());
            var end=point(edge.target());
            var delta=end.subtract(start);
            double length=delta.length();
            if (length<=WIRE_EPS) continue;
            var bounds=new AABB(start,end);
            var direction=delta.scale(1/length);
            boolean displayed=wires.contains(edge);
            var overlaps=new ArrayList<WireSpan>();
            for (var guide : drawn) {
                if (!bounds.intersects(guide.bounds) || !displayed && incident.containsKey(guide.edge)) continue;
                var overlap=overlap(edge,start,direction,length,guide);
                if (overlap==null) continue;
                coveredEdges.computeIfAbsent(guide.edge,key -> new ArrayList<>()).add(edge);
                if (displayed) overlaps.add(overlap);
            }
            if (overlaps.isEmpty()) continue;

            // Keep the guide and remove only the covered intervals from the blue wire.
            overlaps.sort(Comparator.comparingDouble(WireSpan::from));
            var remaining=new ArrayList<WireSpan>();
            double endOfCoverage=0;
            for (var overlap : overlaps) {
                if (overlap.from>endOfCoverage) remaining.add(new WireSpan(edge,endOfCoverage,overlap.from));
                endOfCoverage=Math.max(endOfCoverage,overlap.to);
            }
            if (endOfCoverage<1) remaining.add(new WireSpan(edge,endOfCoverage,1));
            if (remaining.isEmpty()) visible.remove(edge);
            else visible.put(edge,List.copyOf(remaining));
        }
        return visible;
    }

    private WireSpan overlap(PolyShape.Connection edge,Vec3 start,Vec3 direction,double length,Guide guide) {
        double tolerance=generated(edge.source()) || generated(edge.target())
            || generated(guide.edge.source()) || generated(guide.edge.target()) ? SurfacePlane.PIXEL_ROUNDING : WIRE_EPS;
        var a=guide.start.subtract(start);
        var b=guide.end.subtract(start);
        double first=a.dot(direction), last=b.dot(direction);
        double along=last-first;
        var guideVector=guide.end.subtract(guide.start);
        if (Math.abs(along)<=WIRE_EPS || along*along<.995*.995*guideVector.lengthSqr()) return null;
        double from=Math.max(0,Math.min(first,last)), to=Math.min(length,Math.max(first,last));
        if (to-from<=WIRE_EPS) return null;
        var fromOffset=a.lerp(b,(from-first)/along).subtract(direction.scale(from));
        var toOffset=a.lerp(b,(to-first)/along).subtract(direction.scale(to));
        if (Math.max(fromOffset.lengthSqr(),toOffset.lengthSqr())>tolerance*tolerance) return null;
        return new WireSpan(edge,from<=tolerance ? 0 : from/length,length-to<=tolerance ? 1 : to/length);
    }

    List<EditorLineCut.Anchor> coveredAnchors(EditorLineCut.Anchor guide) {
        var covered=coveredEdges.get(guide.edge());
        if (covered==null) return List.of();
        var point=guide.position(this);
        var anchors=new ArrayList<EditorLineCut.Anchor>();
        Set<Integer> corners=new HashSet<>();
        double tolerance=SurfacePlane.PIXEL_ROUNDING*SurfacePlane.PIXEL_ROUNDING;
        if (guide.vertex()>=0) corners.add(guide.vertex());
        for (var edge : covered) {
            var start=point(edge.source());
            var end=point(edge.target());
            double from=start.distanceToSqr(point), to=end.distanceToSqr(point);
            var delta=end.subtract(start);
            double fraction=Math.min(from,to)<=tolerance ? (from<=to ? 0 : 1)
                : Math.clamp(point.subtract(start).dot(delta)/delta.lengthSqr(),0,1);
            var anchor=new EditorLineCut.Anchor(edge,fraction);
            if (start.add(delta.scale(fraction)).distanceToSqr(point)>tolerance) continue;
            if (anchor.vertex()<0 || corners.add(anchor.vertex())) anchors.add(anchor);
        }
        return anchors;
    }

    private List<EdgeRun> buildEdgeRuns() {
        Map<Integer,List<PolyShape.Connection>> at = new LinkedHashMap<>();
        for (var segment : edges) {
            at.computeIfAbsent(segment.source(),id -> new ArrayList<>(2)).add(segment);
            at.computeIfAbsent(segment.target(),id -> new ArrayList<>(2)).add(segment);
        }
        Map<Integer,List<PolyShape.Connection>> through = new HashMap<>();
        at.forEach((id,segments) -> {
            if (segments.size() != 2) return;
            var first = segments.getFirst();
            var last = segments.getLast();
            boolean drawn = guides.contains(first);
            if (drawn != guides.contains(last) || drawn && !shape.manualMesh()) return;
            var a = point(other(first,id));
            var b = point(other(last,id));
            var center = point(id);
            if (a.subtract(center).dot(b.subtract(center)) < 0 && onStraightLine(a,b,center,id)) through.put(id,segments);
        });

        Set<PolyShape.Connection> visited = new HashSet<>();
        for (var entry : at.entrySet()) {
            int start = entry.getKey();
            if (through.containsKey(start)) continue;
            for (var first : entry.getValue()) {
                if (!visited.add(first)) continue;
                List<Integer> path = new ArrayList<>(List.of(start));
                List<PolyShape.Connection> segments = new ArrayList<>();
                int vertex = start;
                var segment = first;
                while (true) {
                    segments.add(segment);
                    vertex = other(segment,vertex);
                    path.add(vertex);
                    var connected = through.get(vertex);
                    if (connected == null) break;
                    var next = connected.getFirst().equals(segment) ? connected.getLast() : connected.getFirst();
                    if (!visited.add(next)) break;
                    segment = next;
                }
                var a = point(start);
                var b = point(vertex);
                if (segments.size() > 1 && path.subList(1,path.size()-1).stream().anyMatch(id -> !onStraightLine(a,b,point(id),id))) {
                    segments.forEach(this::addSingleEdgeRun);
                } else {
                    var run = start <= vertex ? new EdgeRun(List.copyOf(path),List.copyOf(segments))
                        : new EdgeRun(List.copyOf(path.reversed()),List.copyOf(segments.reversed()));
                    segments.forEach(edge -> runs.put(edge,run));
                }
            }
        }
        for (var segment : edges) if (!visited.contains(segment)) addSingleEdgeRun(segment);
        Set<EdgeRun> unique = Collections.newSetFromMap(new IdentityHashMap<>());
        return runs.values().stream().filter(unique::add).toList();
    }

    private void addSingleEdgeRun(PolyShape.Connection segment) {
        runs.put(segment,new EdgeRun(List.of(segment.source(),segment.target()),List.of(segment)));
    }

    private boolean onStraightLine(Vec3 a,Vec3 b,Vec3 point,int id) {
        var line = b.subtract(a);
        var delta = point.subtract(a);
        double length = line.lengthSqr();
        double along = delta.dot(line);
        double tolerance = generated(id) ? SurfacePlane.PIXEL_ROUNDING : WIRE_EPS;
        return along > 0 && along < length && line.cross(delta).lengthSqr() <= tolerance*tolerance*length;
    }

    private static int other(PolyShape.Connection edge,int id) {
        return edge.source()==id ? edge.target() : edge.source();
    }
    List<EditorLineEndpoint> lineEndpoints() {
        if (lineEndpoints == null) lineEndpoints = EditorLineEndpoint.find(shape, this);
        return lineEndpoints;
    }

    List<Polyhedron.Triangle> planarCutFan(PolyShape.Connection guide,int vertex,Set<PolyShape.Connection> guides) {
        var starting=incident.get(guide);
        if (starting==null || starting.size()!=2 || !coplanar(starting.getFirst(),starting.getLast())) return List.of();
        Set<Integer> visited=new LinkedHashSet<>(starting);
        var pending=new ArrayDeque<>(starting);
        while (!pending.isEmpty()) {
            int index=pending.removeFirst();
            for (int id : faces.get(index).indices()) {
                if (id==vertex) continue;
                var side=edge(vertex,id);
                if (guides.contains(side)) continue;
                var neighbors=incident.get(side);
                if (neighbors.size()!=2) continue;
                for (int neighbor : neighbors) {
                    if (coplanar(index,neighbor) && visited.add(neighbor)) pending.addLast(neighbor);
                }
            }
        }
        return visited.stream().map(faces::get).toList();
    }
    List<Integer> facePerimeter(Set<PolyShape.Connection> selection) {
        if (selection.size() < 3) return List.of();
        Map<Integer,List<Integer>> neighbors = new LinkedHashMap<>();
        for (var edge : selection) {
            if (incident.getOrDefault(edge,List.of()).size() > 1) return List.of();
            neighbors.computeIfAbsent(edge.source(), id -> new ArrayList<>(2)).add(edge.target());
            neighbors.computeIfAbsent(edge.target(), id -> new ArrayList<>(2)).add(edge.source());
        }
        if (neighbors.values().stream().anyMatch(adjacent -> adjacent.size() != 2)) return List.of();

        var firstEdge = selection.iterator().next();
        int start = firstEdge.source(), previous = start, current = firstEdge.target();
        List<Integer> perimeter = new ArrayList<>(neighbors.size());
        perimeter.add(start);
        while (current != start) {
            perimeter.add(current);
            var adjacent = neighbors.get(current);
            int next = adjacent.getFirst() == previous ? adjacent.getLast() : adjacent.getFirst();
            previous = current;
            current = next;
        }
        if (perimeter.size() != neighbors.size()) return List.of();

        // The new face must traverse each shared boundary in the opposite direction.
        Boolean reverse = null;
        for (int i = 0; i < perimeter.size(); i++) {
            int from = perimeter.get(i), to = perimeter.get((i+1)%perimeter.size());
            var adjacent = incident.get(edge(from,to));
            if (adjacent == null) continue;
            int[] corners = faces.get(adjacent.getFirst()).indices();
            int corner = corners[0] == from ? 0 : corners[1] == from ? 1 : 2;
            boolean same = corners[(corner+1)%3] == to;
            if (reverse != null && reverse != same) return List.of();
            reverse = same;
        }
        if (Boolean.TRUE.equals(reverse)) Collections.reverse(perimeter);
        return perimeter;
    }
    int index(int id) { return indices.get(id); }
    List<Polyhedron.Triangle> indexedFaces() {
        return faces.stream().map(t -> new Polyhedron.Triangle(indices.get(t.a()),indices.get(t.b()),indices.get(t.c()))).toList();
    }
    Vec3 point(int id){return point(id,null);}
    Vec3 point(int id,List<Polyhedron.Point> draftPoints) {
        int index=indices.get(id);
        return PolyGizmo.position(draftPoints==null?shape.vertices().get(index).position():draftPoints.get(index));
    }
    private boolean coplanar(int a,int b){
        var first=planes.get(a);
        var second=planes.get(b);
        double tolerance=shape.manualMesh() ? SurfacePlane.PIXEL_ROUNDING : 1e-7;
        if (!shape.bounds().multiBlock() || !hasGeneratedCorner(faces.get(a)) && !hasGeneratedCorner(faces.get(b)))
            return first.coplanar(second,tolerance);
        if (!first.coplanar(second,tolerance,MIN_FOLD_COSINE)) return false;
        return first.area()>=second.area() ? coplanarAfterRounding(a,b) : coplanarAfterRounding(b,a);
    }

    private boolean coplanarAfterRounding(int reference,int candidate) {
        var face=faces.get(reference);
        var plane=planes.get(reference);
        var normal=plane.normal();
        var origin=point(face.a());
        var ab=point(face.b()).subtract(origin);
        var ac=point(face.c()).subtract(origin);
        double tick=SurfacePlane.PIXEL_ROUNDING/2;
        double projectedTick=tick*(Math.abs(normal.x)+Math.abs(normal.y)+Math.abs(normal.z));
        for (int id : faces.get(candidate).indices()) {
            if (face.uses(id)) continue;
            var offset=point(id).subtract(origin);
            double distance=Math.abs(offset.dot(normal));
            if (distance<=WIRE_EPS) continue;
            double b=offset.cross(ac).dot(normal)/plane.area();
            double c=ab.cross(offset).dot(normal)/plane.area();
            // Only clipped vertices can have drifted during the join. The barycentric
            // weights tell how their rounding can shift the plane at this corner.
            double error=generated(id) ? 1 : 0;
            if (generated(face.a())) error+=Math.abs(1-b-c);
            if (generated(face.b())) error+=Math.abs(b);
            if (generated(face.c())) error+=Math.abs(c);
            if (distance>projectedTick*error+WIRE_EPS) return false;
        }
        return true;
    }

    private boolean hasGeneratedCorner(Polyhedron.Triangle face) {
        return generated(face.a()) || generated(face.b()) || generated(face.c());
    }
    private boolean generated(int id) { return !shape.vertices().get(index(id)).type().editable(); }
    Set<Integer> patch(int face){return patches.get(face);}
    Set<Integer> cutPatch(int face){return cutPatches.get(face);}
    boolean joinsForPaint(PolyShape.Connection edge,int first,int second) {
        return first!=second && patch(first)==patch(second) && !wires.contains(edge) && !textureSeam(edge,first,second);
    }
    List<Integer> incidentFaces(EditorLineCut.Anchor anchor) {
        int vertex=anchor.vertex();
        if (vertex>=0) return incidentAtVertex.getOrDefault(vertex,List.of());
        var edge=anchor.edge();
        return incident.getOrDefault(edge(edge.source(),edge.target()),List.of());
    }

    boolean allowsCutAcross(int from,int to,EditorLineCut.Anchor at) {
        return allowsCutAcross(from,to,at,false);
    }

    boolean allowsCutAcross(int from,int to,EditorLineCut.Anchor at,boolean material) {
        if (from==to) return true;
        int vertex=at.vertex();
        if (vertex<0) {
            var edge=at.edge();
            return connectedFold(edge,incident.get(edge),from,to,material);
        }
        // Follow the local fan through shared edges. Shells touching only at this point stay separate.
        var visited=new HashSet<Integer>();
        var pending=new ArrayDeque<Integer>();
        visited.add(from);
        pending.add(from);
        while (!pending.isEmpty()) {
            int triangle=pending.removeFirst();
            for (int id : faces.get(triangle).indices()) {
                if (id==vertex) continue;
                var edge=edge(vertex,id);
                var neighbors=incident.get(edge);
                for (int neighbor : neighbors) {
                    if (visited.contains(neighbor) || !connectedFold(edge,neighbors,triangle,neighbor,material)) continue;
                    if (neighbor==to) return true;
                    visited.add(neighbor);
                    pending.add(neighbor);
                }
            }
        }
        return false;
    }
    private boolean connectedFold(PolyShape.Connection edge,List<Integer> sides,int first,int second,boolean material) {
        if (sides==null || !sides.contains(first) || !sides.contains(second)) return false;
        if (sides.size()==2 && (material || cutPatch(first)==cutPatch(second))) return true;
        if (sides.size()>2 && !shape.bounds().multiBlock()) return false;
        var origin=point(edge.source());
        var axis=point(edge.target()).subtract(origin);
        var normal=axis.cross(point(opposite(faces.get(first),edge)).subtract(origin));
        var other=axis.cross(point(opposite(faces.get(second),edge)).subtract(origin));
        double scale=normal.length()*other.length();
        return scale>0 && -normal.dot(other)>scale*(MIN_FOLD_COSINE+1e-12)
            && (sides.size()==2 || acrossCellSeam(edge,sides,first,second));
    }
    private boolean acrossCellSeam(PolyShape.Connection edge,List<Integer> sides,int first,int second) {
        // The two surface triangles straddle a grid plane. Extra triangles can share
        // that edge when they belong to the partition between the cells.
        var origin=point(edge.source());
        var end=point(edge.target());
        var p=point(opposite(faces.get(first),edge));
        var q=point(opposite(faces.get(second),edge));
        for (var axis : Direction.Axis.values()) {
            double seam=Math.rint(origin.get(axis));
            if (seam<=0 || seam*16>=shape.bounds().axis(axis.ordinal())
                    || Math.abs(origin.get(axis)-seam)>CELL_SEAM_EPS || Math.abs(end.get(axis)-seam)>CELL_SEAM_EPS)
                continue;
            double a=p.get(axis)-seam,b=q.get(axis)-seam;
            if (!(a<-CELL_SEAM_EPS && b>CELL_SEAM_EPS || a>CELL_SEAM_EPS && b<-CELL_SEAM_EPS)) continue;
            if (sides.stream().filter(face -> face!=first && face!=second)
                    .allMatch(face -> Math.abs(point(opposite(faces.get(face),edge)).get(axis)-seam)<=CELL_SEAM_EPS))
                return true;
        }
        return false;
    }
    private static int opposite(Polyhedron.Triangle face,PolyShape.Connection edge) {
        for(int id:face.indices())if(id!=edge.source()&&id!=edge.target())return id;
        throw new IllegalArgumentException("line_crossing");
    }
    private boolean textureSeam(PolyShape.Connection edge,int a,int b) {
        var first=shape.legacyAppearance(faces.get(a));
        var second=shape.legacyAppearance(faces.get(b));
        if (first==null || second==null) return first!=second;
        var firstKey=FaceAppearance.key(faces.get(a));
        var secondKey=FaceAppearance.key(faces.get(b));
        return !Objects.equals(first.material(),second.material())
            || !first.at(firstKey,edge.source()).equals(second.at(secondKey,edge.source()))
            || !first.at(firstKey,edge.target()).equals(second.at(secondKey,edge.target()));
    }
    WireSpan pickEdge(double x,double y,Function<Vec3,Vec3> project,Predicate<Vec3> visible,double radius) {
        WireSpan best=null;
        double distance=radius,depth=Double.POSITIVE_INFINITY;
        for (var edge : edges) {
            var start=point(edge.source());
            var end=point(edge.target());
            for (var span : wireSpans(edge)) {
                var a=project.apply(start.lerp(end,span.from));
                var b=project.apply(start.lerp(end,span.to));
                if (a==null || b==null) continue;
                double dx=b.x-a.x,dy=b.y-a.y,length=dx*dx+dy*dy;
                if (length<1e-12) continue;
                double fraction=Math.clamp(((x-a.x)*dx+(y-a.y)*dy)/length,0,1);
                var p=a.lerp(b,fraction);
                double offset=Math.hypot(x-p.x,y-p.y);
                if (offset<=radius && (best==null || offset<distance-.25 || Math.abs(offset-distance)<=.25
                        && p.z<depth && !coveredEdges.getOrDefault(best.edge,List.of()).contains(edge)) && visible.test(p)) {
                    best=span;
                    distance=offset;
                    depth=p.z;
                }
            }
        }
        return best;
    }
    record Box(double minX,double minY,double maxX,double maxY) {
        boolean contains(Vec3 p){return p!=null&&p.x>=minX&&p.x<=maxX&&p.y>=minY&&p.y<=maxY;}
        boolean line(Vec3 a,Vec3 b){
            if(a==null||b==null)return false;if(contains(a)||contains(b))return true;double lo=0,hi=1,dx=b.x-a.x,dy=b.y-a.y;
            double[] p={-dx,dx,-dy,dy},q={a.x-minX,maxX-a.x,a.y-minY,maxY-a.y};
            for(int i=0;i<4;i++){if(Math.abs(p[i])<1e-12){if(q[i]<0)return false;}else if(p[i]<0)lo=Math.max(lo,q[i]/p[i]);else hi=Math.min(hi,q[i]/p[i]);}return lo<=hi;
        }
        boolean triangle(Vec3 a,Vec3 b,Vec3 c){if(a==null||b==null||c==null)return false;if(line(a,b)||line(b,c)||line(c,a))return true;if(Math.abs(cross(a,b,c))<1e-12)return false;Vec3 p=new Vec3((minX+maxX)/2,(minY+maxY)/2,0);double u=cross(a,b,p),v=cross(b,c,p),w=cross(c,a,p);return u>=0&&v>=0&&w>=0||u<=0&&v<=0&&w<=0;}
        private static double cross(Vec3 a,Vec3 b,Vec3 c){return (b.x-a.x)*(c.y-a.y)-(b.y-a.y)*(c.x-a.x);}
    }
    Set<PolyShape.Connection> edgesIn(Box box,Function<Vec3,Vec3> project) {
        Set<PolyShape.Connection> result=new LinkedHashSet<>();
        for (var run : edgeRuns) {
            if (run.edges().stream().flatMap(e -> wireSpans(e).stream()).anyMatch(span -> {
                var start=point(span.edge.source());
                var end=point(span.edge.target());
                return box.line(project.apply(start.lerp(end,span.from)),project.apply(start.lerp(end,span.to)));
            }))
                result.addAll(run.edges());
        }
        return result;
    }
    Set<Integer> facesIn(Box box,Function<Vec3,Vec3> project){Set<Integer> result=new LinkedHashSet<>();for(int i=0;i<faces.size();i++){var t=faces.get(i);if(!result.contains(i)&&box.triangle(project.apply(point(t.a())),project.apply(point(t.b())),project.apply(point(t.c()))))result.addAll(patch(i));}return result;}
}
