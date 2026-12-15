// SPDX-License-Identifier: MIT
package com.hooya.stabilizedturret.copypoly.api;

import com.hooya.stabilizedturret.copypoly.geometry.Polyhedron.Triangle;
import com.hooya.stabilizedturret.copypoly.geometry.ShapeBounds;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.IntSupplier;

/** Material dividers and paint anchored to existing triangles, independently of the mesh graph. */
public record SurfaceMaterials(List<Stroke> strokes, List<Paint> paints) {
    public static final SurfaceMaterials EMPTY=new SurfaceMaterials(List.of(),List.of());
    private static final int MAX_STROKES=512, MAX_SECTIONS=4096;
    private static final int MAX_CELL_PAINTS=4096, MAX_GROUP_PAINTS=32768;
    private static final double PLANE_EPS=1e-4;
    private static final double SAVED_STROKE_GAP=.01/16;

    public static int maxPacked(ShapeBounds bounds) {
        return 2+5*MAX_STROKES+7*MAX_SECTIONS+(16+(FaceAppearance.MAX_MATERIAL_LENGTH+3)/4)*maxPaints(bounds);
    }

    private static int maxPaints(ShapeBounds bounds) {
        return bounds.multiBlock() ? MAX_GROUP_PAINTS : MAX_CELL_PAINTS;
    }

    public void requireFits(ShapeBounds bounds) {
        if (paints.size()>maxPaints(bounds)) throw new IllegalArgumentException("multi_complex");
    }

    public SurfaceMaterials {
        strokes=List.copyOf(strokes);
        paints=List.copyOf(paints);
        if (strokes.size()>MAX_STROKES || strokes.stream().mapToInt(stroke -> stroke.sections.size()).sum()>MAX_SECTIONS
                || paints.size()>MAX_GROUP_PAINTS) throw new IllegalArgumentException("multi_complex");
        if (strokes.stream().map(Stroke::id).distinct().count()!=strokes.size()) throw invalid();
    }

    public boolean empty() { return strokes.isEmpty() && paints.isEmpty(); }

    /** Two barycentric weights in the face's canonical vertex order. */
    public record Point(int u, int v) {
        public static final int UNIT=16_000_000;
        public static final Point A=new Point(0,0), B=new Point(UNIT,0), C=new Point(0,UNIT);

        public Point {
            if (u<0 || v<0 || u>UNIT || v>UNIT-u) throw invalid();
        }

        public static Point of(double u, double v) {
            int b=(int)Math.round(Math.clamp(u,0,1)*UNIT);
            int c=(int)Math.round(Math.clamp(v,0,1)*UNIT);
            if (Math.abs(1-u-v)<1e-9) c=UNIT-b;
            return new Point(b,Math.min(c,UNIT-b));
        }

        public static Point onEdge(Triangle face, int start, int end, double fraction) {
            int second=start==face.b() ? UNIT : 0;
            int third=start==face.c() ? UNIT : 0;
            int t=(int)Math.round(fraction*UNIT);
            if (end==face.b()) second+=t;
            if (start==face.b()) second-=t;
            if (end==face.c()) third+=t;
            if (start==face.c()) third-=t;
            return new Point(second,third);
        }

        public Vec3 coordinates() { return new Vec3(u/(double)UNIT,v/(double)UNIT,0); }

        public Vec3 position(Triangle face, Function<Integer,Vec3> points) {
            int a=UNIT-u-v;
            if (a==UNIT) return points.apply(face.a());
            if (u==UNIT) return points.apply(face.b());
            if (v==UNIT) return points.apply(face.c());
            Vec3 p=a==0 ? Vec3.ZERO : points.apply(face.a()).scale(a/(double)UNIT);
            if (u!=0) p=p.add(points.apply(face.b()).scale(u/(double)UNIT));
            if (v!=0) p=p.add(points.apply(face.c()).scale(v/(double)UNIT));
            return p;
        }

        public int weight(Triangle face, int vertex) {
            if (vertex==face.a()) return UNIT-u-v;
            if (vertex==face.b()) return u;
            return vertex==face.c() ? v : 0;
        }
    }

    public record Section(Triangle face, Point start, Point end) {
        public Section {
            requireFace(face);
            if (start.equals(end)) throw invalid();
        }
    }

    public record Stroke(UUID id, List<Section> sections) {
        public Stroke {
            sections=List.copyOf(sections);
            if (id==null || sections.isEmpty() || sections.size()>MAX_SECTIONS) throw invalid();
        }

        /** Recover the continuous span of a divider across old projection fragments on each face. */
        public List<Section> joinedSections(Function<Integer,Vec3> points) {
            var byFace=new LinkedHashMap<Triangle,List<Section>>();
            var frames=new HashMap<Triangle,Frame>();
            for (var section : sections) {
                var frame=frames.computeIfAbsent(section.face,face -> Frame.of(face,points));
                addSection(byFace.computeIfAbsent(section.face,face -> new ArrayList<>()),section,frame,SAVED_STROKE_GAP);
            }
            return byFace.entrySet().stream().flatMap(entry -> {
                var frame=frames.get(entry.getKey());
                return entry.getValue().stream().map(frame::closeBoundary);
            }).toList();
        }
    }

    public record Tile(Triangle face, Point a, Point b, Point c) {
        public Tile {
            requireFace(face);
            if (cross(a,b,c)==0) throw invalid();
        }

        public static Tile full(Triangle face) { return new Tile(FaceAppearance.key(face),Point.A,Point.B,Point.C); }
        public List<Point> corners() { return List.of(a,b,c); }
        public boolean full() { return Math.abs(cross(a,b,c))==(long)Point.UNIT*Point.UNIT; }
        public boolean covers(Tile other) {
            return covers(other,false);
        }

        private boolean covers(Tile other,boolean rounded) {
            long direction=Long.signum(cross(a,b,c));
            long ab=rounded ? roundingCross(a,b) : 0;
            long bc=rounded ? roundingCross(b,c) : 0;
            long ca=rounded ? roundingCross(c,a) : 0;
            return face.equals(other.face) && other.corners().stream().allMatch(p -> direction*cross(a,b,p)>=-ab
                && direction*cross(b,c,p)>=-bc && direction*cross(c,a,p)>=-ca);
        }

        public boolean overlaps(Tile other) {
            return face.equals(other.face) && !separates(other) && !other.separates(this);
        }

        private boolean separates(Tile other) {
            long direction=Long.signum(cross(a,b,c));
            return separates(a,b,other,direction) || separates(b,c,other,direction) || separates(c,a,other,direction);
        }

        private static boolean separates(Point start,Point end,Tile other,long direction) {
            // Rounding an intersection can put it one tick beyond the chart boundary.
            long tolerance=roundingCross(start,end);
            return other.corners().stream().allMatch(p -> direction*cross(start,end,p)<=tolerance);
        }
    }

    public record Paint(Tile tile, FaceAppearance appearance) {
        public FaceAppearance.Surface surface(Function<Point,Vec3> coordinates) {
            return new FaceAppearance.Surface(coordinates.apply(tile.a),coordinates.apply(tile.b),
                coordinates.apply(tile.c),appearance);
        }
    }

    public record WorldSection(Vec3 start, Vec3 end, Vec3 normal) {}
    public record WorldStroke(UUID id, List<WorldSection> sections) {}

    public SurfaceMaterials withPaint(List<Paint> edits) {
        return withPaint(edits,Set.of());
    }

    /** Replace the old layers on fully edited faces, including faces painted in several pieces. */
    public SurfaceMaterials withPaint(List<Paint> edits,Set<Triangle> replacedFaces) {
        return withPaint(edits,replacedFaces,Set.of());
    }

    public SurfaceMaterials withPaint(List<Paint> edits,Set<Triangle> replacedFaces,Set<Tile> replacedTiles) {
        if (edits.isEmpty()) return this;
        var updated=new ArrayList<Paint>();
        var wholeFaces=new HashSet<>(replacedFaces);
        var regions=new HashMap<Triangle,Set<Set<Point>>>();
        for (var edit : edits) {
            var tile=edit.tile;
            if (tile.full()) wholeFaces.add(tile.face);
            regions.computeIfAbsent(tile.face,key -> new HashSet<>()).add(Set.copyOf(tile.corners()));
        }
        for (var paint : paints) {
            var tile=paint.tile;
            if (wholeFaces.contains(tile.face) || replacedTiles.contains(tile)) continue;
            if (!regions.getOrDefault(tile.face,Set.of()).contains(Set.copyOf(tile.corners()))) updated.add(paint);
        }
        updated.addAll(edits);
        return new SurfaceMaterials(strokes,updated);
    }

    public Set<Triangle> faces() {
        var faces=new HashSet<Triangle>();
        for (var stroke : strokes) for (var section : stroke.sections) faces.add(section.face);
        for (var paint : paints) faces.add(paint.tile.face);
        return faces;
    }

    public SurfaceMaterials retaining(Set<Triangle> faces) {
        if (faces.containsAll(faces())) return this;
        var kept=new ArrayList<Stroke>();
        for (var stroke : strokes) {
            var sections=stroke.sections.stream().filter(section -> faces.contains(section.face)).toList();
            if (!sections.isEmpty()) kept.add(new Stroke(stroke.id,sections));
        }
        return new SurfaceMaterials(kept,paints.stream().filter(paint -> faces.contains(paint.tile.face)).toList());
    }

    /** Keep surviving anchors exact. Reproject only detached layers onto newly formed triangles. */
    public SurfaceMaterials transfer(ShapeBounds bounds,Set<Triangle> oldFaces,Set<Triangle> newFaces,
                                     Function<Integer,Vec3> source,Function<Integer,Vec3> target) {
        var kept=retaining(newFaces);
        if (kept==this) return this;
        var added=newFaces.stream().filter(face -> !oldFaces.contains(face)).toList();
        if (added.isEmpty()) return kept;
        var detached=faces();
        detached.removeAll(kept.faces());
        var lost=retaining(detached);
        var projected=project(bounds,added,target,lost.worldStrokes(source),lost.worldPaint(source));
        if (kept.empty()) return projected;
        if (projected.empty()) return kept;
        var sections=new LinkedHashMap<UUID,List<Section>>();
        for (var layer : List.of(kept,projected)) for (var stroke : layer.strokes)
            sections.computeIfAbsent(stroke.id,id -> new ArrayList<>()).addAll(stroke.sections);
        var lines=sections.entrySet().stream().map(entry -> new Stroke(entry.getKey(),entry.getValue())).toList();
        var tiles=new ArrayList<>(kept.paints);
        tiles.addAll(projected.paints);
        return new SurfaceMaterials(lines,tiles);
    }

    /** Reorder anchors exactly when stable document IDs become dense mesh indices or vice versa. */
    public SurfaceMaterials reindex(java.util.function.IntUnaryOperator index) {
        if (empty()) return this;
        var remap=new HashMap<Triangle,Triangle>();
        for (var face : faces()) {
            var mapped=new Triangle(index.applyAsInt(face.a()),index.applyAsInt(face.b()),index.applyAsInt(face.c()));
            if (mapped.a()>=0 && mapped.b()>=0 && mapped.c()>=0 && mapped.a()!=mapped.b()
                    && mapped.a()!=mapped.c() && mapped.b()!=mapped.c()) remap.put(face,mapped);
        }
        var lines=new ArrayList<Stroke>();
        for (var stroke : strokes) {
            var sections=new ArrayList<Section>();
            for (var section : stroke.sections) {
                var face=remap.get(section.face);
                if (face==null) continue;
                var key=FaceAppearance.key(face);
                sections.add(new Section(key,reorder(section.start,face,key),reorder(section.end,face,key)));
            }
            if (!sections.isEmpty()) lines.add(new Stroke(stroke.id,sections));
        }
        var tiles=new ArrayList<Paint>();
        for (var paint : paints) {
            var tile=paint.tile;
            var face=remap.get(tile.face);
            if (face==null) continue;
            var key=FaceAppearance.key(face);
            tiles.add(new Paint(new Tile(key,reorder(tile.a,face,key),reorder(tile.b,face,key),
                reorder(tile.c,face,key)),paint.appearance));
        }
        return new SurfaceMaterials(lines,tiles);
    }

    private static Point reorder(Point point,Triangle face,Triangle key) {
        return face.equals(key) ? point : new Point(point.weight(face,key.b()),point.weight(face,key.c()));
    }

    public List<FaceAppearance.Surface> worldPaint(Function<Integer,Vec3> points) {
        return paints.stream().map(paint -> paint.surface(point -> point.position(paint.tile.face,points))).toList();
    }

    public List<WorldStroke> worldStrokes(Function<Integer,Vec3> points) {
        return strokes.stream().map(stroke -> new WorldStroke(stroke.id,stroke.sections.stream().map(section -> {
            var frame=Frame.of(section.face,points);
            return new WorldSection(section.start.position(section.face,points),section.end.position(section.face,points),frame.normal);
        }).toList())).toList();
    }

    /** Re-anchor decoration when the same surface is clipped or triangulated differently. */
    public static SurfaceMaterials project(List<Triangle> faces, Function<Integer,Vec3> points,
                                    List<WorldStroke> strokes, List<FaceAppearance.Surface> paints) {
        return project(ShapeBounds.BLOCK,faces,points,strokes,paints);
    }

    static SurfaceMaterials project(ShapeBounds bounds,List<Triangle> faces,Function<Integer,Vec3> points,
                                    List<WorldStroke> strokes,List<FaceAppearance.Surface> paints) {
        if (strokes.isEmpty() && paints.isEmpty()) return EMPTY;
        var frames=faces.stream().map(FaceAppearance::key).distinct().map(face -> Frame.of(face,points))
            .filter(frame -> frame.area>0).toList();
        var projectedStrokes=new ArrayList<Stroke>();
        for (var stroke : strokes) {
            var sections=new LinkedHashMap<Triangle,List<Section>>();
            for (var line : stroke.sections) for (var frame : frames) {
                var section=frame.clip(line);
                if (section!=null) addSection(sections.computeIfAbsent(section.face,key -> new ArrayList<>()),section,frame,PLANE_EPS);
            }
            if (!sections.isEmpty()) projectedStrokes.add(new Stroke(stroke.id,sections.values().stream().flatMap(List::stream).toList()));
        }
        var projectedPaint=new ArrayList<Paint>();
        if (!paints.isEmpty()) for (var frame : frames) {
            var target=new PaintTarget(Tile.full(frame.face),List.of(frame.a,frame.a.add(frame.ab),frame.a.add(frame.ac)),
                frame.normal,frame::point);
            var footprint=FaceAppearance.paintBounds(target.corners);
            int start=projectedPaint.size();
            for (var paint : paints)
                if (paint.intersects(footprint)) target.clipLayer(projectedPaint,start,paint,null);
        }
        var result=new SurfaceMaterials(projectedStrokes,projectedPaint);
        result.requireFits(bounds);
        return result;
    }

    /** Lay the new UV chart over the original material layers, in their original order. */
    public static List<Paint> remapUv(List<Paint> charts,List<Paint> stored,ResourceLocation baseMaterial) {
        var result=new ArrayList<Paint>();
        for (var chart : charts) {
            var tile=chart.tile;
            var mapping=chart.surface(Point::coordinates);
            var target=new PaintTarget(tile,mapping.corners(),mapping.normal(),p -> Point.of(p.x,p.y));
            int start=result.size();
            int covered=lastPaintCovering(tile,stored);
            var material=covered<0 ? baseMaterial : stored.get(covered).appearance.material();
            result.add(new Paint(tile,chart.appearance.withMaterial(material)));
            for (int i=covered+1;i<stored.size();i++) {
                var layer=stored.get(i);
                boolean contained=tile.covers(layer.tile);
                if (!contained && !tile.overlaps(layer.tile)) continue;
                if (contained || tile.covers(layer.tile,true)) {
                    // Keep anchors from previous edits on this chart, including rounded boundary intersections.
                    result.add(new Paint(layer.tile,paintStyle(layer.appearance.material(),mapping,
                        layer.tile.a.coordinates(),layer.tile.b.coordinates(),layer.tile.c.coordinates())));
                } else {
                    target.clipLayer(result,start,layer.surface(Point::coordinates),mapping);
                }
            }
        }
        return result;
    }

    public static int lastPaintCovering(Tile tile,List<Paint> paints) {
        for (int i=paints.size()-1;i>=0;i--) if (paints.get(i).tile.covers(tile)) return i;
        return -1;
    }

    private record PaintTarget(Tile tile,List<Vec3> corners,Vec3 normal,Function<Vec3,Point> anchor) {
        void clipLayer(List<Paint> result,int start,FaceAppearance.Surface layer,FaceAppearance.Surface mapping) {
            // Project each layer in order. Cutting around every later overlap multiplies the saved tiles.
            var polygon=layer.clipTo(corners,normal);
            if (polygon.isEmpty()) return;
            var first=polygon.getFirst();
            var a=anchor.apply(first);
            for (int i=1;i+1<polygon.size();i++) {
                var second=polygon.get(i);
                var third=polygon.get(i+1);
                var b=anchor.apply(second);
                var c=anchor.apply(third);
                if (cross(a,b,c)==0) continue;
                var footprint=new Tile(tile.face,a,b,c);
                if (footprint.covers(tile)) result.subList(start,result.size()).clear();
                var material=layer.appearance().material();
                var style=mapping==null ? paintStyle(material,layer,first,second,third)
                    : paintStyle(material,mapping,a.coordinates(),b.coordinates(),c.coordinates());
                result.add(new Paint(footprint,style));
            }
        }
    }

    private static FaceAppearance paintStyle(ResourceLocation material,FaceAppearance.Surface mapping,Vec3 a,Vec3 b,Vec3 c) {
        return new FaceAppearance(material,mapping.projectedUv(a),mapping.projectedUv(b),mapping.projectedUv(c));
    }

    private static void addSection(List<Section> sections,Section section,Frame frame,double maxGap) {
        // Joining a group can map several cell fragments back onto one triangle.
        for (int i=0;i<sections.size();) {
            var joined=joinSections(sections.get(i),section,frame,maxGap);
            if (joined==null) {
                i++;
                continue;
            }
            sections.remove(i);
            section=joined;
            i=0;
        }
        sections.add(section);
    }

    private static Section joinSections(Section first,Section second,Frame frame,double maxGap) {
        var a=first.start.coordinates();
        var along=frame.vector(first.end.coordinates().subtract(a));
        var other=frame.vector(second.end.coordinates().subtract(second.start.coordinates()));
        if (other.lengthSqr()>along.lengthSqr()) return joinSections(second,first,frame,maxGap);
        double length=along.length();
        if (length==0) return null;
        var unit=along.scale(1/length);
        var from=frame.vector(second.start.coordinates().subtract(a));
        var to=frame.vector(second.end.coordinates().subtract(a));
        // Cell clipping rounds model positions independently of the stored barycentric anchors.
        double epsilon=Math.min(PLANE_EPS,length*.05);
        if (unit.cross(from).lengthSqr()>epsilon*epsilon || unit.cross(to).lengthSqr()>epsilon*epsilon) return null;
        double low=from.dot(unit), high=to.dot(unit);
        double gap=Math.min(maxGap,length*.05);
        if (Math.min(low,high)>length+gap || Math.max(low,high)<-gap) return null;
        var start=Math.min(low,high)>=0 ? first.start : low<high ? second.start : second.end;
        var end=Math.max(low,high)<=length ? first.end : low>high ? second.start : second.end;
        return new Section(first.face,start,end);
    }

    private record Frame(Triangle face, Vec3 a, Vec3 ab, Vec3 ac, Vec3 normal, double area) {
        static Frame of(Triangle face, Function<Integer,Vec3> points) {
            var a=points.apply(face.a());
            var ab=points.apply(face.b()).subtract(a);
            var ac=points.apply(face.c()).subtract(a);
            var normal=ab.cross(ac);
            double area=normal.length();
            return new Frame(face,a,ab,ac,area==0 ? Vec3.ZERO : normal.scale(1/area),area);
        }

        Vec3 coordinates(Vec3 p) {
            var delta=p.subtract(a);
            return new Vec3(delta.cross(ac).dot(normal)/area,ab.cross(delta).dot(normal)/area,0);
        }

        Vec3 vector(Vec3 barycentric) {
            return ab.scale(barycentric.x).add(ac.scale(barycentric.y));
        }

        Section closeBoundary(Section section) {
            return new Section(face,boundaryEnd(section.start,section.end),boundaryEnd(section.end,section.start));
        }

        private Point boundaryEnd(Point endpoint,Point other) {
            if (endpoint.u==0 || endpoint.v==0 || endpoint.u+endpoint.v==Point.UNIT) return endpoint;
            var p=endpoint.coordinates();
            var outward=p.subtract(other.coordinates());
            double distance=Double.POSITIVE_INFINITY;
            if (outward.x<0) distance=Math.min(distance,-p.x/outward.x);
            if (outward.y<0) distance=Math.min(distance,-p.y/outward.y);
            double sum=outward.x+outward.y;
            if (sum>0) distance=Math.min(distance,(1-p.x-p.y)/sum);
            // The endpoint was clipped against the same boundary before the mesh was rounded.
            if (vector(outward).length()*distance>PLANE_EPS) return endpoint;
            var edge=p.add(outward.scale(distance));
            return Point.of(edge.x,edge.y);
        }

        Point point(Vec3 p) {
            var uv=coordinates(p);
            return Point.of(uv.x,uv.y);
        }

        Section clip(WorldSection line) {
            if (Math.abs(normal.dot(line.normal))<.999) return null;
            double before=line.start.subtract(a).dot(normal), after=line.end.subtract(a).dot(normal);
            if (Math.min(before,after)>FaceAppearance.PLANE_EPS || Math.max(before,after)<-FaceAppearance.PLANE_EPS) return null;
            var start=coordinates(line.start);
            var end=coordinates(line.end);
            double[] from={start.x,start.y,1-start.x-start.y}, to={end.x,end.y,1-end.x-end.y};
            double low=0, high=1;
            for (int i=0; i<3; i++) {
                double delta=to[i]-from[i];
                if (Math.abs(delta)<1e-12) {
                    if (from[i]<-1e-8) return null;
                } else if (delta>0) low=Math.max(low,-from[i]/delta);
                else high=Math.min(high,-from[i]/delta);
            }
            if (low>=high) return null;
            if (Math.abs(before+(after-before)*low)>FaceAppearance.PLANE_EPS
                    || Math.abs(before+(after-before)*high)>FaceAppearance.PLANE_EPS) return null;
            var p=start.lerp(end,low);
            var q=start.lerp(end,high);
            var first=Point.of(p.x,p.y);
            var last=Point.of(q.x,q.y);
            return first.equals(last) ? null : new Section(face,first,last);
        }
    }

    public static long cross(Point a, Point b, Point c) {
        return (long)(b.u-a.u)*(c.v-a.v)-(long)(b.v-a.v)*(c.u-a.u);
    }

    public static long roundingCross(Point a,Point b) {
        return Math.abs(b.u-a.u)+Math.abs(b.v-a.v);
    }

    private static void requireFace(Triangle face) {
        if (face.a()<0 || face.a()>=face.b() || face.b()>=face.c()) throw invalid();
    }

    void write(List<Integer> data) {
        data.add(strokes.size());
        for (var stroke : strokes) {
            long high=stroke.id.getMostSignificantBits(), low=stroke.id.getLeastSignificantBits();
            Collections.addAll(data,(int)(high>>>32),(int)high,(int)(low>>>32),(int)low,stroke.sections.size());
            for (var section : stroke.sections) {
                writeFace(data,section.face);
                writePoint(data,section.start);
                writePoint(data,section.end);
            }
        }
        data.add(paints.size());
        for (var paint : paints) {
            writeFace(data,paint.tile.face);
            for (var point : paint.tile.corners()) writePoint(data,point);
            FaceAppearanceCodec.writeStyle(data,paint.appearance);
        }
    }

    public int[] packed() {
        var data=new ArrayList<Integer>();
        write(data);
        return data.stream().mapToInt(Integer::intValue).toArray();
    }

    public static SurfaceMaterials fromPacked(int[] data) {
        if (data.length>maxPacked(ShapeBounds.BLOCK)) throw invalid();
        var input=java.util.Arrays.stream(data).iterator();
        var materials=read(() -> {
            if (!input.hasNext()) throw invalid();
            return input.nextInt();
        },ShapeBounds.BLOCK);
        if (input.hasNext()) throw invalid();
        return materials;
    }

    static SurfaceMaterials read(IntSupplier input,ShapeBounds bounds) {
        int count=size(input,MAX_STROKES);
        int sectionsLeft=MAX_SECTIONS;
        var strokes=new ArrayList<Stroke>(count);
        for (int i=0; i<count; i++) {
            long high=readLong(input), low=readLong(input);
            int sectionCount=size(input,sectionsLeft);
            sectionsLeft-=sectionCount;
            var sections=new ArrayList<Section>(sectionCount);
            for (int j=0; j<sectionCount; j++) sections.add(new Section(readFace(input),readPoint(input),readPoint(input)));
            strokes.add(new Stroke(new UUID(high,low),sections));
        }
        int paintCount=size(input,maxPaints(bounds));
        var paints=new ArrayList<Paint>(paintCount);
        for (int i=0; i<paintCount; i++) paints.add(new Paint(new Tile(readFace(input),readPoint(input),readPoint(input),
            readPoint(input)),FaceAppearanceCodec.readStyle(input)));
        return new SurfaceMaterials(strokes,paints);
    }

    private static int size(IntSupplier input, int max) {
        int n=input.getAsInt();
        if (n<0 || n>max) throw invalid();
        return n;
    }

    private static long readLong(IntSupplier input) { return (long)input.getAsInt()<<32 | input.getAsInt()&0xffffffffL; }
    private static void writeFace(List<Integer> data, Triangle face) { Collections.addAll(data,face.a(),face.b(),face.c()); }
    private static Triangle readFace(IntSupplier input) { return new Triangle(input.getAsInt(),input.getAsInt(),input.getAsInt()); }
    private static void writePoint(List<Integer> data, Point point) { Collections.addAll(data,point.u,point.v); }
    private static Point readPoint(IntSupplier input) { return new Point(input.getAsInt(),input.getAsInt()); }
    private static IllegalArgumentException invalid() { return new IllegalArgumentException("graph"); }
}
