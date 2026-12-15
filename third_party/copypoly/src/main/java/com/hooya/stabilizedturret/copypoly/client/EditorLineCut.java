// SPDX-License-Identifier: MIT
package com.hooya.stabilizedturret.copypoly.client;

import com.hooya.stabilizedturret.copypoly.api.PolyShape;
import com.hooya.stabilizedturret.copypoly.api.FaceAppearance;
import com.hooya.stabilizedturret.copypoly.api.SurfaceMaterials;
import com.hooya.stabilizedturret.copypoly.geometry.Polyhedron;
import com.hooya.stabilizedturret.copypoly.geometry.SurfacePlane;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.function.ToDoubleFunction;

final class EditorLineCut {
    private static final double EPS = 1e-7;
    private EditorLineCut() {}

    record Anchor(PolyShape.Connection edge, double fraction) {
        int vertex() { return fraction <= EPS ? edge.source() : fraction >= 1-EPS ? edge.target() : -1; }
        Vec3 position(PolyEditorTopology topology) {
            return topology.point(edge.source()).lerp(topology.point(edge.target()),fraction);
        }
        double lengthPixels(PolyEditorTopology topology) {
            var run = topology.edgeRun(edge);
            return topology.point(run == null ? edge.source() : run.start())
                .distanceTo(topology.point(run == null ? edge.target() : run.end()))*16;
        }
        double distancePixels(PolyEditorTopology topology) {
            var run = topology.edgeRun(edge);
            if (run == null || run.edges().size() == 1) return fraction*lengthPixels(topology);
            var start = topology.point(run.start());
            var direction = topology.point(run.end()).subtract(start).normalize();
            return position(topology).subtract(start).dot(direction)*16;
        }
        PolyShape.EdgePoint edgePoint() { return new PolyShape.EdgePoint(edge,fraction); }
    }

    record CutPoint(Anchor edge, int triangle, SurfaceMaterials.Point local) {
        static CutPoint onEdge(Anchor edge) { return new CutPoint(edge,-1,null); }

        static CutPoint onFace(PolyEditorTopology top,int triangle,SurfaceMaterials.Point local) {
            var face=FaceAppearance.key(top.faces.get(triangle));
            var ids=java.util.Arrays.stream(face.indices()).filter(id -> local.weight(face,id)!=0).toArray();
            if (ids.length==3) return new CutPoint(null,triangle,local);
            if (ids.length==2) return onEdge(new Anchor(PolyEditorTopology.edge(ids[0],ids[1]),
                local.weight(face,ids[1])/(double)SurfaceMaterials.Point.UNIT));
            int other=ids[0]==face.a() ? face.b() : face.a();
            var edge=PolyEditorTopology.edge(ids[0],other);
            return onEdge(new Anchor(edge,edge.source()==ids[0] ? 0 : 1));
        }

        Vec3 position(PolyEditorTopology top) {
            return edge!=null ? edge.position(top) : local.position(FaceAppearance.key(top.faces.get(triangle)),top::point);
        }

        List<Integer> incident(PolyEditorTopology top) {
            return edge==null ? List.of(triangle) : top.incidentFaces(edge);
        }

        SurfaceMaterials.Point on(Polyhedron.Triangle face) {
            if (edge==null) return local;
            int vertex=edge.vertex();
            if (vertex>=0) return vertex==face.a() ? SurfaceMaterials.Point.A
                : vertex==face.b() ? SurfaceMaterials.Point.B : SurfaceMaterials.Point.C;
            return SurfaceMaterials.Point.onEdge(face,edge.edge.source(),edge.edge.target(),edge.fraction);
        }
    }

    record SnappedPoint(CutPoint point,double distancePixels,double lengthPixels) {
        static SnappedPoint onEdge(PolyEditorTopology top,Anchor anchor) {
            return new SnappedPoint(CutPoint.onEdge(anchor),anchor.distancePixels(top),anchor.lengthPixels(top));
        }
    }

    private record StrokeSpan(SurfaceMaterials.Section section,int order,double from,double to) {
        double low() { return Math.min(from,to); }
        double high() { return Math.max(from,to); }
        double distance(double along) { return Math.abs(along-Math.clamp(along,low(),high())); }
    }

    private record Section(CutPoint from,CutPoint to,int triangle) {}

    static double snap(double along, double length, double step) {
        double snapped = Math.clamp(Math.round(along/step)*step,0,length);
        if (length-along < Math.abs(snapped-along)) snapped=length;
        return snapped/length;
    }

    static Anchor anchor(PolyEditorTopology top, PolyShape.Connection edge, EditorWorldProjection.Ray ray, boolean fine) {
        var start = top.point(edge.source());
        var vector = top.point(edge.target()).subtract(start);
        double length = vector.length();
        if (length < EPS) return new Anchor(edge,0);
        var direction = vector.scale(1/length);
        double slope = direction.dot(ray.direction());
        if (1-slope*slope < EPS) return new Anchor(edge,0);
        var delta = ray.origin().subtract(start);
        double nearest = (direction.dot(delta)-slope*ray.direction().dot(delta))/(1-slope*slope);
        return new Anchor(edge,snap(Math.clamp(nearest,0,length)*16,length*16,fine ? .1 : 1));
    }

    static Anchor anchorRun(PolyEditorTopology top, PolyShape.Connection edge, EditorWorldProjection.Ray ray, boolean fine) {
        var run = top.edgeRun(edge);
        if (run == null || run.edges().size() == 1) return anchor(top,edge,ray,fine);
        var start = top.point(run.start());
        var direction = top.point(run.end()).subtract(start).normalize();
        double along = anchor(top,PolyEditorTopology.edge(run.start(),run.end()),ray,fine).position(top)
            .subtract(start).dot(direction);
        double previous = 0;
        for (int i = 0; i < run.edges().size(); i++) {
            int from = run.vertices().get(i);
            double end = top.point(run.vertices().get(i+1)).subtract(start).dot(direction);
            if (end>previous && (along<=end+EPS || i==run.edges().size()-1)) {
                var segment = run.edges().get(i);
                double fraction = Math.clamp((along-previous)/(end-previous),0,1);
                return new Anchor(segment,from==segment.source() ? fraction : 1-fraction);
            }
            previous = end;
        }
        return anchor(top,edge,ray,fine);
    }

    static Anchor anchorWire(PolyEditorTopology top,PolyEditorTopology.WireSpan wire,EditorWorldProjection.Ray ray,boolean fine) {
        var snapped=anchorRun(top,wire.edge(),ray,fine);
        if (wire.full() && top.wireSpans(snapped.edge()).stream()
                .anyMatch(span -> span.from()<=snapped.fraction() && snapped.fraction()<=span.to())) return snapped;
        var start=top.point(wire.edge().source());
        var delta=top.point(wire.edge().target()).subtract(start);
        double fraction=snapped.position(top).subtract(start).dot(delta)/delta.lengthSqr();
        return new Anchor(wire.edge(),Math.clamp(fraction,wire.from(),wire.to()));
    }

    static SnappedPoint snapStroke(PolyEditorTopology top,SurfaceMaterials.Stroke stroke,SurfaceMaterials.Section hit,
                                   double fraction,boolean fine) {
        var origin=hit.start().position(hit.face(),top::point);
        var vector=hit.end().position(hit.face(),top::point).subtract(origin);
        double length=vector.length();
        if (length<=EPS) return strokePoint(top,hit,0,0,length*16);
        var direction=vector.scale(1/length);

        // A saved stroke can contain reordered sections from multiple cells or a bend at a fold.
        // Measure over the contiguous straight part containing the hit.
        double tolerance=SurfacePlane.PIXEL_ROUNDING;
        var spans=new ArrayList<StrokeSpan>();
        for (int i=0;i<stroke.sections().size();i++) {
            var section=stroke.sections().get(i);
            var a=section.start().position(section.face(),top::point).subtract(origin);
            var b=section.end().position(section.face(),top::point).subtract(origin);
            double from=a.dot(direction),to=b.dot(direction);
            if (Math.abs(to-from)<=EPS || Math.abs(to-from)<.995*a.distanceTo(b)
                    || direction.cross(a).lengthSqr()>tolerance*tolerance || direction.cross(b).lengthSqr()>tolerance*tolerance)
                continue;
            spans.add(new StrokeSpan(section,i,from,to));
        }
        spans.sort(Comparator.comparingDouble(StrokeSpan::low));
        int first=0,last=0;
        boolean containsHit=false;
        double high=Double.NEGATIVE_INFINITY;
        for (;last<spans.size();last++) {
            var span=spans.get(last);
            if (span.low()>high+tolerance) {
                if (containsHit) break;
                first=last;
            }
            high=Math.max(high,span.high());
            containsHit |= span.section.equals(hit);
        }
        var run=spans.subList(first,last);
        double low=run.getFirst().low(), runLength=(high-low)*16;
        var earliest=run.stream().min(Comparator.comparingInt(StrokeSpan::order)).orElseThrow();
        boolean forward=earliest.from<earliest.to;
        double nearest=fraction*length;
        double distance=snap((forward ? nearest-low : high-nearest)*16,runLength,fine ? .1 : 1)*runLength;
        double along=forward ? low+distance/16 : high-distance/16;
        var anchor=run.stream().min(Comparator.comparingDouble((StrokeSpan span) -> span.distance(along))
            .thenComparing(span -> !span.section.equals(hit))).orElseThrow();
        double onSection=Math.clamp((along-anchor.from)/(anchor.to-anchor.from),0,1);
        return strokePoint(top,anchor.section,onSection,distance,runLength);
    }

    private static SnappedPoint strokePoint(PolyEditorTopology top,SurfaceMaterials.Section section,double fraction,
                                            double distance,double length) {
        int triangle=top.faceIndex(section.face());
        if (triangle<0) return null;
        var location=section.start().coordinates().lerp(section.end().coordinates(),fraction);
        return new SnappedPoint(CutPoint.onFace(top,triangle,SurfaceMaterials.Point.of(location.x,location.y)),distance,length);
    }

    static PolyShape cut(PolyShape shape, PolyEditorTopology top, Anchor first, Anchor last) {
        return cut(shape,top,first,last,List.of());
    }

    static PolyShape cut(PolyShape shape, PolyEditorTopology top, Anchor first, Anchor last, List<PolyShape.FaceCut> route) {
        int from=first.vertex(),to=last.vertex();
        var start=first.position(top);
        var direction=last.position(top).subtract(start);
        if (direction.lengthSqr()<EPS*EPS) return shape;
        for (var patch : commonPatches(top,first,last)) {
            if (from>=0 && to>=0) {
                try { return shape.splitFace(patch,from,to); }
                catch (IllegalArgumentException rejected) {
                    if (!"line_crossing".equals(rejected.getMessage()) && !"line_boundary".equals(rejected.getMessage())) throw rejected;
                }
            }
            try { return shape.splitFaceAlongEdges(patch,cutChain(top,patch,first,last,start,direction)); }
            catch (IllegalArgumentException rejected) {
                if (!"line_crossing".equals(rejected.getMessage()) && !"line_boundary".equals(rejected.getMessage())) throw rejected;
            }
        }
        if (!route.isEmpty()) return shape.splitFacesAlongEdges(route);
        throw new IllegalArgumentException("line_crossing");
    }

    /** Trace the drag through the surface along the plane seen edge-on by the editor camera. */
    static List<PolyShape.FaceCut> route(PolyEditorTopology top,Anchor first,Anchor last,Vec3 viewDirection,
                                        Function<Vec3,Vec3> project) {
        return groupByFace(top,viewSections(top,CutPoint.onEdge(first),CutPoint.onEdge(last),viewDirection,project,false));
    }

    static List<SurfaceMaterials.Section> materialRoute(PolyEditorTopology top,CutPoint first,CutPoint last,
                                                        Vec3 viewDirection,Function<Vec3,Vec3> project) {
        var targets=surfacePoints(top,last);
        for (var source : surfacePoints(top,first)) for (var target : targets) {
            var route=materialRouteBetween(top,source,target,viewDirection,project);
            if (!route.isEmpty()) return route;
        }
        return List.of();
    }

    private static List<CutPoint> surfacePoints(PolyEditorTopology top,CutPoint point) {
        if (point.edge==null) return List.of(point);
        var points=new ArrayList<CutPoint>();
        if (!point.incident(top).isEmpty()) points.add(point);
        for (var alternative : top.coveredAnchors(point.edge)) points.add(CutPoint.onEdge(alternative));
        return points;
    }

    private static List<SurfaceMaterials.Section> materialRouteBetween(PolyEditorTopology top,CutPoint first,CutPoint last,
                                                                       Vec3 viewDirection,Function<Vec3,Vec3> project) {
        var start=first.position(top);
        var line=last.position(top).subtract(start);
        if (line.lengthSqr()<EPS*EPS) return List.of();
        Set<Set<Integer>> patches=new LinkedHashSet<>();
        for (int face : first.incident(top)) patches.add(top.cutPatch(face));
        var endFaces=last.incident(top);
        for (var patch : patches) {
            if (endFaces.stream().noneMatch(patch::contains)) continue;
            var face=top.faces.get(patch.iterator().next());
            var a=top.point(face.a());
            var surfaceNormal=top.point(face.b()).subtract(a).cross(top.point(face.c()).subtract(a));
            var plane=line.cross(surfaceNormal);
            if (plane.lengthSqr()<1e-24) continue;
            var route=sections(top,first,last,plane.scale(1/plane.length()),
                p -> p.subtract(start).dot(line)/line.lengthSqr(),patch,true);
            if (!route.isEmpty()) return materialSections(top,route);
        }
        return materialSections(top,viewSections(top,first,last,viewDirection,project,true));
    }

    private static List<SurfaceMaterials.Section> materialSections(PolyEditorTopology top,List<Section> route) {
        var result=new ArrayList<SurfaceMaterials.Section>();
        for (var section : route) {
            var face=FaceAppearance.key(top.faces.get(section.triangle));
            var from=section.from.on(face);
            var to=section.to.on(face);
            if (!from.equals(to)) result.add(new SurfaceMaterials.Section(face,from,to));
        }
        return List.copyOf(result);
    }

    private static List<Section> viewSections(PolyEditorTopology top,CutPoint first,CutPoint last,Vec3 viewDirection,
                                              Function<Vec3,Vec3> project,boolean material) {
        var origin=first.position(top);
        var end=last.position(top);
        var normal=end.subtract(origin).cross(viewDirection);
        if (normal.lengthSqr()<EPS*EPS) return List.of();
        normal=normal.scale(1/normal.length());
        var screenStart=project.apply(origin);
        var screenEnd=project.apply(end);
        if (screenStart==null || screenEnd==null) return List.of();
        double dx=screenEnd.x-screenStart.x,dy=screenEnd.y-screenStart.y;
        double span=dx*dx+dy*dy;
        if (span<EPS*EPS) return List.of();
        return sections(top,first,last,normal,point -> {
            var screen=project.apply(point);
            return screen==null ? Double.NaN : ((screen.x-screenStart.x)*dx+(screen.y-screenStart.y)*dy)/span;
        },null,material);
    }

    private static List<Section> sections(PolyEditorTopology top,CutPoint first,CutPoint last,Vec3 normal,
                                          ToDoubleFunction<Vec3> project,Set<Integer> patch,boolean material) {
        var origin=first.position(top);
        Map<Integer,Double> depths=new HashMap<>();
        Map<Integer,CutPoint> corners=new HashMap<>();
        Map<PolyShape.Connection,CutPoint> crossings=new HashMap<>();
        Map<CutPoint,Double> progress=new HashMap<>();
        for (var anchor : List.of(first,last)) {
            if (anchor.edge==null) continue;
            if (anchor.edge.vertex()>=0) corners.put(anchor.edge.vertex(),anchor);
            else crossings.put(anchor.edge.edge(),anchor);
        }
        var starts=Set.copyOf(first.incident(top));
        var ends=Set.copyOf(last.incident(top));
        Map<CutPoint,List<Section>> sections=new LinkedHashMap<>();
        for (int index=0;index<top.faces.size();index++) {
            if (patch!=null && !patch.contains(index)) continue;
            int[] ids=top.faces.get(index).indices();
            Set<CutPoint> hits=new LinkedHashSet<>();
            for (int i=0;i<3;i++) {
                var edge=PolyEditorTopology.edge(ids[i],ids[(i+1)%3]);
                double a=planeDepth(depths,top,edge.source(),origin,normal);
                double b=planeDepth(depths,top,edge.target(),origin,normal);
                if (Math.abs(a)<=EPS) hits.add(corners.computeIfAbsent(edge.source(),id -> CutPoint.onEdge(new Anchor(edge,0))));
                if (Math.abs(b)<=EPS) hits.add(corners.computeIfAbsent(edge.target(),id -> CutPoint.onEdge(new Anchor(edge,1))));
                if (a>EPS && b< -EPS || a< -EPS && b>EPS)
                    hits.add(crossings.computeIfAbsent(edge,key -> CutPoint.onEdge(new Anchor(key,a/(a-b)))));
            }
            if (hits.size()!=2) continue;
            var points=hits.iterator();
            var a=points.next();
            var b=points.next();
            for (var hit : hits) progress.computeIfAbsent(hit,key -> project.applyAsDouble(key.position(top)));
            double t=progress.get(a),u=progress.get(b);
            if (!Double.isFinite(t) || !Double.isFinite(u) || Math.abs(t-u)<=EPS
                    || Math.max(t,u)<=EPS || Math.min(t,u)>=1-EPS) continue;
            var from=t<u ? a : b;
            var to=t<u ? b : a;
            if (Math.min(t,u)<=EPS && starts.contains(index)) from=first;
            else if (Math.min(t,u)<-EPS) continue;
            if (Math.max(t,u)>=1-EPS && ends.contains(index)) to=last;
            else if (Math.max(t,u)>1+EPS) continue;
            if (from.equals(to)) continue;
            var section=new Section(from,to,index);
            sections.computeIfAbsent(section.from,key -> new ArrayList<>()).add(section);
        }
        return trace(top,sections,first,last,material);
    }

    private static double planeDepth(Map<Integer,Double> depths,PolyEditorTopology top,int id,Vec3 origin,Vec3 normal) {
        return depths.computeIfAbsent(id,key -> top.point(key).subtract(origin).dot(normal));
    }

    private static List<Section> trace(PolyEditorTopology top,Map<CutPoint,List<Section>> sections,CutPoint first,CutPoint last,
                                       boolean material) {
        var queue=new ArrayDeque<Section>();
        Map<Section,Section> previous=new HashMap<>();
        for (var start : sections.getOrDefault(first,List.of())) {
            queue.add(start);
            previous.put(start,null);
        }
        while (!queue.isEmpty()) {
            var section=queue.removeFirst();
            if (section.to.equals(last)) {
                var chain=new ArrayDeque<Section>();
                for (var at=section;at!=null;at=previous.get(at)) chain.addFirst(at);
                return List.copyOf(chain);
            }
            for (var next : sections.getOrDefault(section.to,List.of())) {
                if (previous.containsKey(next) || section.to.edge==null
                        || !top.allowsCutAcross(section.triangle,next.triangle,section.to.edge,material)) continue;
                previous.put(next,section);
                queue.add(next);
            }
        }
        return List.of();
    }

    private static List<PolyShape.FaceCut> groupByFace(PolyEditorTopology top,List<Section> chain) {
        if (chain.isEmpty()) return List.of();
        var cuts=new ArrayList<PolyShape.FaceCut>();
        var patch=top.cutPatch(chain.getFirst().triangle);
        var points=new ArrayList<PolyShape.EdgePoint>();
        points.add(chain.getFirst().from.edge.edgePoint());
        for (var section : chain) {
            var next=top.cutPatch(section.triangle);
            if (patch!=next) {
                cuts.add(new PolyShape.FaceCut(patch,points));
                patch=next;
                points=new ArrayList<>();
                points.add(section.from.edge.edgePoint());
            }
            points.add(section.to.edge.edgePoint());
        }
        cuts.add(new PolyShape.FaceCut(patch,points));
        return cuts;
    }

    private static List<PolyShape.EdgePoint> cutChain(PolyEditorTopology top,Set<Integer> patch,Anchor first,Anchor last,
                                                     Vec3 start,Vec3 direction) {
        var base=top.faces.get(patch.iterator().next());
        var origin=top.point(base.a());
        var normal=top.point(base.b()).subtract(origin).cross(top.point(base.c()).subtract(origin)).normalize();
        Set<PolyShape.Connection> edges=new LinkedHashSet<>();
        for (int index : patch) {
            int[] ids=top.faces.get(index).indices();
            for (int i=0;i<3;i++) edges.add(PolyEditorTopology.edge(ids[i],ids[(i+1)%3]));
        }
        var crossings=new ArrayList<Anchor>();
        crossings.add(first);
        crossings.add(last);
        for (var edge : edges) {
            var a=top.point(edge.source());
            var delta=top.point(edge.target()).subtract(a);
            double det=direction.cross(delta).dot(normal);
            if (Math.abs(det)<=1e-12) {
                addCollinearVertex(top,crossings,new Anchor(edge,0),start,direction);
                addCollinearVertex(top,crossings,new Anchor(edge,1),start,direction);
                continue;
            }
            var offset=a.subtract(start);
            double along=offset.cross(delta).dot(normal)/det;
            double fraction=offset.cross(direction).dot(normal)/det;
            if (along>EPS && along<1-EPS && fraction>=-EPS && fraction<=1+EPS)
                crossings.add(new Anchor(edge,Math.clamp(fraction,0,1)));
        }
        Set<Integer> visited=new LinkedHashSet<>();
        return crossings.stream().sorted(Comparator.comparingDouble(anchor -> anchor.position(top).subtract(start).dot(direction)))
            .filter(anchor -> anchor.vertex()<0 || visited.add(anchor.vertex())).map(Anchor::edgePoint).toList();
    }

    private static void addCollinearVertex(PolyEditorTopology top,List<Anchor> crossings,Anchor anchor,Vec3 start,Vec3 direction) {
        var offset=anchor.position(top).subtract(start);
        double t=offset.dot(direction)/direction.lengthSqr();
        if (t>EPS && t<1-EPS && offset.distanceToSqr(direction.scale(t))<=EPS*EPS) crossings.add(anchor);
    }

    private static Set<Set<Integer>> commonPatches(PolyEditorTopology top, Anchor first, Anchor last) {
        Set<Set<Integer>> candidates=new LinkedHashSet<>();
        for (int face : top.incidentFaces(first)) candidates.add(top.cutPatch(face));
        Set<Set<Integer>> targets=new LinkedHashSet<>();
        for (int face : top.incidentFaces(last)) targets.add(top.cutPatch(face));
        candidates.retainAll(targets);
        return candidates;
    }

    static boolean sharesFace(PolyEditorTopology top, Anchor first, Anchor last) {
        return !commonPatches(top,first,last).isEmpty();
    }
}
