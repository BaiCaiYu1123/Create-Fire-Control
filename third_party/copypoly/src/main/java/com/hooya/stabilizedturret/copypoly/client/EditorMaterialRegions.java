// SPDX-License-Identifier: MIT
package com.hooya.stabilizedturret.copypoly.client;

import com.hooya.stabilizedturret.copypoly.api.FaceAppearance;
import com.hooya.stabilizedturret.copypoly.api.MaterialPartitions;
import com.hooya.stabilizedturret.copypoly.api.PolyShape;
import com.hooya.stabilizedturret.copypoly.api.SurfaceMaterials;
import com.hooya.stabilizedturret.copypoly.api.SurfaceMaterials.Paint;
import com.hooya.stabilizedturret.copypoly.api.SurfaceMaterials.Point;
import com.hooya.stabilizedturret.copypoly.api.SurfaceMaterials.Tile;
import com.hooya.stabilizedturret.copypoly.geometry.Polyhedron.Triangle;
import com.hooya.stabilizedturret.copypoly.geometry.SurfacePlane;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.function.UnaryOperator;

/** Selection polygons on the original triangles. Only the finite strokes block a paint region. */
final class EditorMaterialRegions {
    private static final double EPS=1e-9;
    private static final double JOIN_EPS=2.0/Point.UNIT;
    private static final List<Vec3> CORNERS=List.of(Point.A.coordinates(),Point.B.coordinates(),Point.C.coordinates());
    private static final Vec3 UV_NORMAL=new Vec3(0,0,1);
    record UvRegion(List<Paint> controls,List<Paint> visible,List<Paint> stored,FaceAppearance fallback,List<Point> boundary) {
        boolean hasMaterial(ResourceLocation id) {
            return visible.stream().allMatch(paint -> Objects.equals(paint.appearance().material(),id));
        }

        Paint defaultUv(Paint paint) {
            var tile=paint.tile();
            return mapTile(tile,new Paint(Tile.full(tile.face()),fallback),paint.appearance().material());
        }

        List<Paint> transformUv(UnaryOperator<FaceAppearance.Uv> command) {
            // Keep a full base and its overpaint intact instead of accumulating clipped
            // fragments on every rotation. A partial selection must stay clipped.
            var layers=visible;
            if (!stored.isEmpty() && boundary.size()==3 && boundary.containsAll(List.of(Point.A,Point.B,Point.C))) {
                int cover=SurfaceMaterials.lastPaintCovering(Tile.full(stored.getFirst().tile().face()),stored);
                if (cover>=0) layers=stored.subList(cover,stored.size());
            }
            return layers.stream().map(p -> new Paint(p.tile(),p.appearance().map(command))).toList();
        }

        List<Paint> remap(List<Paint> edited) {
            if (visible.isEmpty()) return edited;
            var material=visible.getFirst().appearance().material();
            if (hasMaterial(material)) return edited.stream()
                .map(paint -> new Paint(paint.tile(),paint.appearance().withMaterial(material))).toList();
            return SurfaceMaterials.remapUv(edited,stored,fallback.material());
        }

        Set<Tile> containedTiles() {
            var result=new LinkedHashSet<Tile>();
            for (var paint : stored)
                if (paint.tile().corners().stream().allMatch(this::contains)) result.add(paint.tile());
            return result;
        }

        private boolean contains(Point point) {
            for (int i=0;i<boundary.size();i++)
                if (SurfaceMaterials.cross(boundary.get(i),boundary.get((i+1)%boundary.size()),point)<0) return false;
            return true;
        }
    }

    private record Piece(int face,List<Vec3> polygon) {}
    private record Range(double start,double end) {
        static Range between(double first,double last) { return new Range(Math.min(first,last),Math.max(first,last)); }
    }
    private record Contact(int piece,Range span) {}
    private record Boundary(int face,Contact contact) {}
    private record Line(Vec3 start,Vec3 unit) {
        double depth(Vec3 point) {
            var delta=point.subtract(start);
            return unit.x*delta.y-unit.y*delta.x;
        }
        double along(Vec3 point) { return point.subtract(start).dot(unit); }
        Vec3 point(double distance) { return start.add(unit.scale(distance)); }
    }
    private record Divider(Line line,double length,double rounding) {
        boolean reaches(double distance) { return distance>=-rounding && distance<=length+rounding; }
    }

    private final List<Piece> pieces=new ArrayList<>();
    private final List<List<Integer>> piecesByFace=new ArrayList<>();
    private final List<Set<Integer>> patches;
    private final PolyEditorTopology topology;
    private final List<SurfaceMaterials.Stroke> strokes;

    EditorMaterialRegions(PolyEditorTopology topology,List<SurfaceMaterials.Stroke> strokes) {
        this.topology=topology;
        this.strokes=strokes;
        var sections=MaterialPartitions.sections(strokes,topology::point);
        for (int face=0; face<topology.faces.size(); face++) {
            var key=FaceAppearance.key(topology.faces.get(face));
            List<List<Vec3>> polygons;
            try {
                polygons=MaterialPartitions.polygons(sections.getOrDefault(key,List.of()),pieces.size());
            } catch (IllegalArgumentException limit) {
                // Older drafts can exceed the limit. Leave line deletion available, but
                // never treat a partial region as a whole face for paint or deletion.
                pieces.clear();
                piecesByFace.clear();
                patches=List.of();
                return;
            }
            var indices=new ArrayList<Integer>();
            for (var polygon : polygons) {
                indices.add(pieces.size());
                pieces.add(new Piece(face,polygon));
            }
            piecesByFace.add(indices);
        }
        patches=strokes.isEmpty() ? pieces.stream().map(piece -> topology.patch(piece.face)).toList()
            : connect(sections);
    }

    boolean matches(PolyEditorTopology top,List<SurfaceMaterials.Stroke> paths) {
        return topology==top && strokes.equals(paths);
    }

    int size() { return pieces.size(); }
    boolean overLimit() { return piecesByFace.size()!=topology.faces.size(); }

    Set<Integer> remapSelection(Set<Integer> selection,EditorMaterialRegions next) {
        if (next.overLimit()) return Set.of();
        var result=new LinkedHashSet<Integer>();
        for (int id : selection) {
            if (id<0 || id>=pieces.size()) return Set.of();
            var piece=pieces.get(id);
            int face=next.topology.faceIndex(FaceAppearance.key(topology.faces.get(piece.face)));
            if (face<0) return Set.of();
            // The polygon is in canonical barycentric coordinates, independent of winding and position.
            var match=next.piecesByFace.get(face).stream()
                .filter(i -> next.pieces.get(i).polygon.equals(piece.polygon)).findFirst();
            if (match.isEmpty() || !result.add(match.get())) return Set.of();
        }
        return result;
    }
    int sourceFace(int piece) { return pieces.get(piece).face; }
    Set<Integer> patch(int piece) { return patches.get(piece); }

    Set<Integer> wholeFaces(Set<Integer> selected) {
        var result=fullySelectedFaces(selected);
        if (result.stream().mapToInt(face -> piecesByFace.get(face).size()).sum()==selected.size()) return result;
        return Set.of();
    }

    Set<Integer> fullySelectedFaces(Set<Integer> selected) {
        var result=new LinkedHashSet<Integer>();
        for (int face=0; face<piecesByFace.size(); face++) if (selected.containsAll(piecesByFace.get(face))) result.add(face);
        return result;
    }

    List<Vec3> vertices(int index,Function<Integer,Vec3> points) {
        var piece=pieces.get(index);
        var face=FaceAppearance.key(topology.faces.get(piece.face));
        var a=points.apply(face.a());
        var ab=points.apply(face.b()).subtract(a);
        var ac=points.apply(face.c()).subtract(a);
        return piece.polygon.stream().map(p -> a.add(ab.scale(p.x)).add(ac.scale(p.y))).toList();
    }

    int hit(int index,Vec3 point) {
        if (overLimit()) return -1;
        var face=FaceAppearance.key(topology.faces.get(index));
        var origin=topology.point(face.a());
        var ab=topology.point(face.b()).subtract(origin);
        var ac=topology.point(face.c()).subtract(origin);
        var normal=ab.cross(ac);
        double area=normal.lengthSqr();
        if (area==0) return -1;
        var delta=point.subtract(origin);
        var local=new Vec3(delta.cross(ac).dot(normal)/area,ab.cross(delta).dot(normal)/area,0);
        for (int id : piecesByFace.get(index)) {
            var polygon=pieces.get(id).polygon;
            boolean inside=true;
            for (int i=0; i<polygon.size(); i++) {
                var start=polygon.get(i);
                var vector=polygon.get((i+1)%polygon.size()).subtract(start);
                if (new Line(start,vector).depth(local)<-EPS) {inside=false;break;}
            }
            if (inside) return id;
        }
        return -1;
    }

    Set<Integer> in(PolyEditorTopology.Box box,Function<Vec3,Vec3> project) {
        var result=new LinkedHashSet<Integer>();
        for (int id=0; id<pieces.size(); id++) {
            if (result.contains(id)) continue;
            var vertices=vertices(id,topology::point).stream().map(project).toList();
            for (int i=1; i+1<vertices.size(); i++) {
                if (!box.triangle(vertices.getFirst(),vertices.get(i),vertices.get(i+1))) continue;
                result.addAll(patch(id));
                break;
            }
        }
        return result;
    }

    UvRegion uvRegion(int index,FaceAppearance fallback,List<Paint> paint) {
        var piece=pieces.get(index);
        var face=FaceAppearance.key(topology.faces.get(piece.face));
        var stored=paint.stream().filter(p -> p.tile().face().equals(face)).toList();
        var visible=paintTiles(piece,face,fallback,stored);
        var coverage=new LinkedHashMap<ResourceLocation,Long>();
        for (var p : visible) {
            var tile=p.tile();
            coverage.merge(p.appearance().material(),Math.abs(SurfaceMaterials.cross(tile.a(),tile.b(),tile.c())),Long::sum);
        }
        var dominant=coverage.entrySet().stream().max(Map.Entry.comparingByValue()).orElse(null);
        var preview=dominant==null ? fallback.material() : dominant.getKey();
        var base=new FaceAppearance.Surface(CORNERS.get(0),CORNERS.get(1),CORNERS.get(2),fallback);
        var defaults=new ArrayList<Paint>();
        appendTiles(defaults,face,piece.polygon,base,preview);
        var boundary=piece.polygon.stream().map(EditorMaterialRegions::fixed).toList();
        var controls=new ArrayList<Paint>();
        List<FaceAppearance.Surface> surfaces=null;
        for (var p : defaults) {
            var tile=p.tile();
            var mapping=coveringMapping(tile,stored);
            if (mapping!=null) {
                controls.add(mapTile(tile,mapping,preview));
                continue;
            }
            if (surfaces==null)
                surfaces=visible.stream().map(visiblePaint -> new Paint(visiblePaint.tile(),
                    visiblePaint.appearance().withMaterial(preview)).surface(Point::coordinates)).toList();
            var style=FaceAppearance.sample(surfaces,tile.a().coordinates(),tile.b().coordinates(),tile.c().coordinates());
            if (style==null) {
                // A simplified face can contain multiple UV islands of the same block.
                // Mixed overpaint still uses the existing single editable chart.
                return new UvRegion(coverage.size()==1 ? visible : defaults,visible,stored,fallback,boundary);
            }
            controls.add(new Paint(tile,style));
        }
        return new UvRegion(controls,visible,stored,fallback,boundary);
    }

    private static Paint coveringMapping(Tile tile,List<Paint> stored) {
        int covered=SurfaceMaterials.lastPaintCovering(tile,stored);
        if (covered<0) return null;
        var mapping=stored.get(covered);
        for (int i=covered+1;i<stored.size();i++) {
            var layer=stored.get(i);
            if (tile.overlaps(layer.tile()) && !sameUvs(layer,mapping)) return null;
        }
        return mapping;
    }

    List<Paint> paintTiles(int index,FaceAppearance fallback,List<Paint> paint) {
        var piece=pieces.get(index);
        var face=FaceAppearance.key(topology.faces.get(piece.face));
        return paintTiles(piece,face,fallback,paint.stream().filter(p -> p.tile().face().equals(face)).toList());
    }

    private static List<Paint> paintTiles(Piece piece,Triangle face,FaceAppearance fallback,List<Paint> paint) {
        var base=new FaceAppearance.Surface(CORNERS.get(0),CORNERS.get(1),CORNERS.get(2),fallback);
        var styles=paint.stream().map(p -> p.surface(Point::coordinates)).toList();
        var result=new ArrayList<Paint>();
        for (var fragment : FaceAppearance.partition(piece.polygon,UV_NORMAL,styles)) {
            var mapping=fragment.paint()==null ? base : fragment.paint();
            appendTiles(result,face,fragment.vertices(),mapping,mapping.appearance().material());
        }
        return result;
    }

    private static void appendTiles(List<Paint> result,Triangle face,List<Vec3> vertices,
                                    FaceAppearance.Surface mapping,ResourceLocation material) {
        var a=fixed(vertices.getFirst());
        for (int i=1; i+1<vertices.size(); i++) {
            var b=fixed(vertices.get(i));
            var c=fixed(vertices.get(i+1));
            if (SurfaceMaterials.cross(a,b,c)==0) continue;
            var style=new FaceAppearance(material,mapping.projectedUv(vertices.getFirst()),
                mapping.projectedUv(vertices.get(i)),mapping.projectedUv(vertices.get(i+1)));
            result.add(new Paint(new Tile(face,a,b,c),style));
        }
    }

    private static Paint mapTile(Tile target,Paint mapping,ResourceLocation material) {
        var surface=mapping.surface(Point::coordinates);
        return new Paint(target,new FaceAppearance(material,surface.projectedUv(target.a().coordinates()),
            surface.projectedUv(target.b().coordinates()),surface.projectedUv(target.c().coordinates())));
    }

    private static boolean sameUvs(Paint paint,Paint mapping) {
        var actual=paint.appearance();
        var expected=mapTile(paint.tile(),mapping,actual.material()).appearance();
        return nearUv(actual.first(),expected.first()) && nearUv(actual.second(),expected.second())
            && nearUv(actual.third(),expected.third());
    }

    private static boolean nearUv(FaceAppearance.Uv a,FaceAppearance.Uv b) {
        return Math.abs(a.u()-b.u())<=.0011 && Math.abs(a.v()-b.v())<=.0011;
    }

    private static Point fixed(Vec3 point) { return Point.of(point.x,point.y); }

    private List<Set<Integer>> connect(Map<Triangle,List<SurfaceMaterials.Section>> sections) {
        int[] roots=new int[pieces.size()];
        for (int i=0; i<roots.length; i++) roots[i]=i;
        var contacts=new LinkedHashMap<PolyShape.Connection,List<Boundary>>();
        var edgeBarriers=new HashMap<PolyShape.Connection,List<Range>>();
        for (int i=0; i<piecesByFace.size(); i++) {
            var face=FaceAppearance.key(topology.faces.get(i));
            var paths=sections.getOrDefault(face,List.of());
            var spansByLine=dividerSpans(face,paths);
            for (var line : spansByLine.keySet()) {
                var barriers=spansByLine.entrySet().stream()
                    .map(entry -> List.of(entry.getKey().point(entry.getValue().start),entry.getKey().point(entry.getValue().end)))
                    .filter(ends -> on(line,ends.getFirst(),ends.getLast()))
                    .map(ends -> Range.between(line.along(ends.getFirst()),line.along(ends.getLast())))
                    .sorted(Comparator.comparingDouble(Range::start)).toList();
                var spans=contacts(piecesByFace.get(i),line);
                for (int a=0; a<spans.size(); a++) for (int b=a+1; b<spans.size(); b++) {
                    var first=spans.get(a);
                    var second=spans.get(b);
                    if (open(first.span,second.span,barriers)) join(roots,first.piece,second.piece);
                }
            }
            var corners=face.indices();
            for (int edge=0; edge<3; edge++) {
                var connection=PolyEditorTopology.edge(corners[edge],corners[(edge+1)%3]);
                var a=Point.onEdge(face,connection.source(),connection.target(),0).coordinates();
                var b=Point.onEdge(face,connection.source(),connection.target(),1).coordinates();
                var line=new Line(a,b.subtract(a).scale(1/a.distanceTo(b)));
                double length=a.distanceTo(b);
                var entries=contacts.computeIfAbsent(connection,key -> new ArrayList<>());
                for (var span : contacts(piecesByFace.get(i),line))
                    entries.add(new Boundary(i,new Contact(span.piece,new Range(span.span.start/length,span.span.end/length))));
                for (var path : paths) {
                    var start=path.start().coordinates();
                    var end=path.end().coordinates();
                    boolean firstOn=Math.abs(line.depth(start))<=EPS;
                    boolean lastOn=Math.abs(line.depth(end))<=EPS;
                    if (!firstOn && !lastOn) continue;
                    var barriers=edgeBarriers.computeIfAbsent(connection,key -> new ArrayList<>());
                    var first=line.along(start)/length;
                    var last=line.along(end)/length;
                    if (firstOn && lastOn) {
                        barriers.add(Range.between(first,last));
                    } else {
                        // The crossing can move by a mesh rounding tick on either side of a seam.
                        double size=topology.point(connection.source()).distanceTo(topology.point(connection.target()));
                        double tolerance=Math.min(.01,SurfacePlane.PIXEL_ROUNDING/size);
                        double crossing=firstOn ? first : last;
                        barriers.add(new Range(crossing-tolerance,crossing+tolerance));
                    }
                }
            }
        }
        contacts.forEach((edge,parts) -> {
            var barriers=edgeBarriers.getOrDefault(edge,List.of()).stream().sorted(Comparator.comparingDouble(Range::start)).toList();
            for (int i=0; i<parts.size(); i++) for (int j=i+1; j<parts.size(); j++) {
                var first=parts.get(i);
                var second=parts.get(j);
                if (!topology.joinsForPaint(edge,first.face,second.face)) continue;
                if (open(first.contact.span,second.contact.span,barriers)) join(roots,first.contact.piece,second.contact.piece);
            }
        });
        var groups=new HashMap<Integer,Set<Integer>>();
        for (int i=0; i<roots.length; i++) groups.computeIfAbsent(root(roots,i),key -> new LinkedHashSet<>()).add(i);
        groups.replaceAll((id,patch) -> Collections.unmodifiableSet(patch));
        var result=new ArrayList<Set<Integer>>();
        for (int i=0; i<roots.length; i++) result.add(groups.get(root(roots,i)));
        return result;
    }

    private Map<Line,Range> dividerSpans(Triangle face,List<SurfaceMaterials.Section> paths) {
        if (paths.isEmpty()) return Map.of();
        var a=topology.point(face.a());
        var ab=topology.point(face.b()).subtract(a);
        var ac=topology.point(face.c()).subtract(a);
        var dividers=new ArrayList<Divider>(paths.size());
        for (var path : paths) {
            var line=line(path);
            double length=line.along(path.end().coordinates());
            double worldUnits=ab.scale(line.unit.x).add(ac.scale(line.unit.y)).length();
            dividers.add(new Divider(line,length,Math.min(length*.05,SurfacePlane.PIXEL_ROUNDING/worldUnits)));
        }
        var spans=new LinkedHashMap<Line,Range>();
        for (var divider : dividers) {
            var line=divider.line;
            double start=0,end=divider.length;
            for (var other : dividers) {
                var target=other.line;
                double cross=line.unit.x*target.unit.y-line.unit.y*target.unit.x;
                if (Math.abs(cross)<=EPS) continue;
                // Independently rounded anchors can leave the end of a T-junction short of the other stroke.
                double distance=target.depth(line.start)/cross;
                if (!divider.reaches(distance) || !other.reaches(target.along(line.point(distance)))) continue;
                start=Math.min(start,distance);
                end=Math.max(end,distance);
            }
            spans.merge(line,new Range(start,end),(first,second) -> new Range(Math.min(first.start,second.start),Math.max(first.end,second.end)));
        }
        return spans;
    }

    private List<Contact> contacts(List<Integer> indices,Line line) {
        var contacts=new ArrayList<Contact>();
        for (int id : indices) {
            var polygon=pieces.get(id).polygon;
            for (int i=0; i<polygon.size(); i++) {
                var a=polygon.get(i);
                var b=polygon.get((i+1)%polygon.size());
                if (on(line,a,b)) contacts.add(new Contact(id,Range.between(line.along(a),line.along(b))));
            }
        }
        return contacts;
    }

    private static boolean on(Line line,Vec3 a,Vec3 b) {
        return Math.abs(line.depth(a))<=EPS && Math.abs(line.depth(b))<=EPS;
    }

    private static boolean open(Range first,Range second,List<Range> barriers) {
        double at=Math.max(first.start,second.start);
        double end=Math.min(first.end,second.end);
        for (var barrier : barriers) {
            if (end-at<=JOIN_EPS) return false;
            if (barrier.start>at+JOIN_EPS) break;
            at=Math.max(at,barrier.end);
        }
        return end-at>JOIN_EPS;
    }

    private static void join(int[] parents,int first,int second) { parents[root(parents,first)]=root(parents,second); }
    private static int root(int[] parents,int id) {
        while (parents[id]!=id) {
            parents[id]=parents[parents[id]];
            id=parents[id];
        }
        return id;
    }

    private static Line line(SurfaceMaterials.Section section) {
        var start=section.start().coordinates();
        var direction=section.end().coordinates().subtract(start);
        return new Line(start,direction.scale(1/direction.length()));
    }

}
