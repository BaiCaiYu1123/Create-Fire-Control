// SPDX-License-Identifier: MIT
package com.hooya.stabilizedturret.copypoly.geometry;

import com.hooya.stabilizedturret.copypoly.api.FaceAppearance;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/** The face patches and border segments used to select a material's connected tiles. */
public final class TextureSurface {
    private static final double EPS = 1e-8;
    private static final Direction[] DIRECTIONS = Direction.values();
    public static final TextureSurface EMPTY = new TextureSurface(List.of());

    public record FaceTexture(ResourceLocation material, List<FaceAppearance.Uv> vertices) {}
    public record Face(Direction direction, Vec3 normal, List<Vec3> vertices, FaceTexture texture) {
        public Face(Direction direction, Vec3 normal, List<Vec3> vertices) { this(direction,normal,vertices,null); }
    }

    public static FaceTexture texture(List<FaceAppearance.Surface> styles, List<Vec3> points, Vec3 normal) {
        for (var style : styles) {
            if (Math.abs(normal.dot(style.normal())) < .999) continue;
            var uv = points.stream().map(style::uv).toList();
            if (!uv.contains(null)) return new FaceTexture(style.appearance().material(),uv);
        }
        return null;
    }

    public static List<Face> paintedFaces(Face face, List<FaceAppearance.Surface> styles, Vec3 origin) {
        if (styles.isEmpty() && origin.equals(Vec3.ZERO)) return List.of(face);
        return FaceAppearance.partition(face.vertices(),face.normal(),styles).stream().map(fragment -> {
            var vertices=fragment.vertices();
            var paint=fragment.paint();
            var texture=paint==null ? face.texture() : new FaceTexture(paint.appearance().material(),
                vertices.stream().map(paint::projectedUv).toList());
            return new Face(face.direction(),face.normal(),vertices.stream().map(point -> point.subtract(origin)).toList(),texture);
        }).toList();
    }

    /** Clip a render polygon at a cell or texture boundary, sharing the same intersection in either winding. */
    public static List<Vec3> clip(List<Vec3> polygon, Direction.Axis axis, double boundary, boolean greater) {
        if (polygon.isEmpty()) return polygon;
        var result=new ArrayList<Vec3>(polygon.size()+1);
        Vec3 previous=polygon.getLast();
        double before=previous.get(axis)-boundary;
        for (var point : polygon) {
            double after=point.get(axis)-boundary;
            if (before<0 && after>0 || before>0 && after<0) {
                boolean ascending=before<0;
                var low=ascending ? previous : point;
                var high=ascending ? point : previous;
                double below=ascending ? before : after;
                double above=ascending ? after : before;
                result.add(low.lerp(high,-below/(above-below)).with(axis,boundary));
            }
            if (greater ? after>=0 : after<=0) result.add(point);
            previous=point;
            before=after;
        }
        return result;
    }

    public record Range(double start, double end) {
        public static final Range UNIT = new Range(0,1);
        public double midpoint() { return (start+end)*.5; }
        boolean includes(double position) { return position>=start && position<=end; }
    }

    private record Contact(Patch patch, Range range) {}

    public static final class Join {
        private static final Join EMPTY = new Join(List.of(),List.of(),false);
        private final List<Contact> contacts;
        private final List<Range> coverage;
        private final boolean complete;

        private Join(List<Contact> contacts, List<Range> coverage, boolean complete) {
            this.contacts = contacts;
            this.coverage = coverage;
            this.complete = complete;
        }

        public List<Range> coverage() { return coverage; }
        public boolean complete() { return complete; }
        public boolean connectsAt(double position) {
            return complete || coverage.stream().anyMatch(range -> range.includes(position));
        }
        public Patch atCorner(Direction towardCorner) {
            for (var contact : contacts) {
                var range = contact.range();
                if (boundary(towardCorner)==0 ? near(range.start(),0) : near(range.end(),1)) return contact.patch();
            }
            return null;
        }
        public boolean outerAt(double position) {
            for (var contact : contacts) if (contact.range().includes(position)) return contact.patch().outerFace();
            return complete && contacts.stream().allMatch(contact -> contact.patch().outerFace());
        }
    }

    private record Segment(Vec3 from, Vec3 to) {
        Span project(Direction.Axis depth, Direction.Axis along, boolean flipped) {
            double a = from.get(along), b = to.get(along);
            if (near(a,b)) return null;
            return a<b ? new Span(new Range(a,b),from.get(depth),to.get(depth),!flipped)
                : new Span(new Range(b,a),to.get(depth),from.get(depth),flipped);
        }
    }

    private record Span(Range range, double startDepth, double endDepth, boolean forward) {
        private double depthAt(double position) {
            double t = (position-range.start())/(range.end()-range.start());
            return startDepth+t*(endDepth-startDepth);
        }

        Range sharedRange(Span other) {
            double start = Math.max(range.start(),other.range.start());
            double end = Math.min(range.end(),other.range.end());
            if (end-start<=EPS || !near(depthAt(start),other.depthAt(start)) || !near(depthAt(end),other.depthAt(end))) return null;
            return new Range(start,end);
        }
    }

    public static final class Patch {
        private final Direction direction;
        private final Vec3 normal;
        private final List<Face> faces;
        private final Map<Direction,List<Segment>> seams;
        private final boolean outerFace;
        private final boolean hasBaseFaces;

        private Patch(List<Face> faces) {
            this.faces = List.copyOf(faces);
            hasBaseFaces = faces.stream().anyMatch(face -> face.texture()==null);
            direction = faces.getFirst().direction();
            normal = faces.getFirst().normal();
            var axis = direction.getAxis();
            outerFace = faces.stream().flatMap(face -> face.vertices().stream())
                .allMatch(p -> near(p.get(axis),boundary(direction)));
            var segments = new EnumMap<Direction,List<Segment>>(Direction.class);
            for (var face : faces) {
                var points = face.vertices();
                for (int i=0;i<points.size();i++) {
                    Vec3 a = points.get(i), b = points.get((i+1)%points.size());
                    if (a.distanceToSqr(b)<=EPS*EPS) continue;
                    for (var side : DIRECTIONS) if (near(a.get(side.getAxis()),boundary(side)) && near(b.get(side.getAxis()),boundary(side)))
                        segments.computeIfAbsent(side, ignored -> new ArrayList<>()).add(new Segment(a,b));
                }
            }
            segments.replaceAll((side, edges) -> List.copyOf(edges));
            seams = Map.copyOf(segments);
        }

        public Direction direction() { return direction; }
        public List<Face> faces() { return faces; }
        public boolean hasBaseFaces() { return hasBaseFaces; }
        public boolean outerFace() { return outerFace; }
        public boolean touches(Direction side) { return seams.containsKey(side); }

        private List<Span> spans(Direction side, Direction projection, boolean allowFlipped) {
            var axis = projection.getAxis();
            double facing = normal.get(axis)*projection.getAxisDirection().getStep();
            if (Math.abs(facing)<=EPS || facing<0 && !allowFlipped) return List.of();
            var along = remaining(axis,side.getAxis());
            var spans = new ArrayList<Span>();
            for (var segment : seams.getOrDefault(side,List.of())) {
                var span = segment.project(axis,along,facing<0);
                if (span!=null) spans.add(span);
            }
            return spans;
        }
    }

    private record Vertex(long x, long y, long z) implements Comparable<Vertex> {
        Vertex(Vec3 p) { this(snap(p.x),snap(p.y),snap(p.z)); }
        @Override public int compareTo(Vertex other) {
            int xOrder = Long.compare(x,other.x);
            if (xOrder!=0) return xOrder;
            int yOrder = Long.compare(y,other.y);
            return yOrder!=0 ? yOrder : Long.compare(z,other.z);
        }
    }

    private record Edge(Vertex first, Vertex last) {}
    private record Use(int face, boolean forward) {}

    private final List<Patch> patches;
    private final Map<Direction,List<Patch>> borderPatches;
    private final boolean twoSided;

    public TextureSurface(List<Face> source) { this(source,false); }

    public TextureSurface(List<Face> source, boolean twoSided) {
        this.twoSided = twoSided;
        var faces = source.stream().filter(TextureSurface::drawable).toList();
        int[] parents = new int[faces.size()];
        var edges = new HashMap<Edge,List<Use>>();
        for (int i=0;i<parents.length;i++) {
            parents[i] = i;
            var vertices = faces.get(i).vertices().stream().map(Vertex::new).toList();
            for (int j=0;j<vertices.size();j++) {
                var a = vertices.get(j);
                var b = vertices.get((j+1)%vertices.size());
                int order = a.compareTo(b);
                if (order==0) continue;
                var edge = order<0 ? new Edge(a,b) : new Edge(b,a);
                edges.computeIfAbsent(edge, ignored -> new ArrayList<>(2)).add(new Use(i,order<0));
            }
        }
        for (var uses : edges.values()) {
            if (uses.size()!=2) continue;
            var a = uses.getFirst();
            var b = uses.getLast();
            if (a.forward()!=b.forward() && coplanar(faces.get(a.face()),faces.get(b.face())))
                parents[root(parents,b.face())] = root(parents,a.face());
        }
        var grouped = new LinkedHashMap<Integer,List<Face>>();
        for (int i=0;i<parents.length;i++) grouped.computeIfAbsent(root(parents,i), ignored -> new ArrayList<>()).add(faces.get(i));
        patches = grouped.values().stream().map(Patch::new).toList();
        var border = new EnumMap<Direction,List<Patch>>(Direction.class);
        for (var side : DIRECTIONS) border.put(side,patches.stream().filter(patch -> patch.touches(side)).toList());
        borderPatches = Map.copyOf(border);
    }

    public List<Patch> patches() { return patches; }

    /** Find shared edge intervals in the requesting material face's projection. */
    public Join join(Patch patch, Direction side, Direction projection, TextureSurface neighbor) {
        if (side.getAxis()==projection.getAxis() || !patch.touches(side)) return Join.EMPTY;
        // The visible side of an open sheet can be the back of a saved triangle.
        boolean allowFlipped = twoSided || neighbor.twoSided;
        var local = patch.spans(side,projection,allowFlipped);
        if (local.isEmpty()) return Join.EMPTY;
        var opposite = side.getOpposite();
        var contacts = new ArrayList<Contact>();
        for (var span : local) {
            var across = neighbor.overlaps(span,opposite,projection,null,true,allowFlipped);
            if (across.isEmpty()) continue;
            var competing = overlaps(span,side,projection,patch,false,twoSided);
            addUnambiguousContacts(contacts,across,competing);
        }
        if (contacts.isEmpty()) return Join.EMPTY;
        var coverage = merge(contacts.stream().map(Contact::range).toList());
        var boundary = merge(local.stream().map(Span::range).toList());
        boolean complete = coverage.size()==boundary.size();
        for (int i=0; complete && i<boundary.size(); i++) {
            var expected = boundary.get(i);
            var covered = coverage.get(i);
            complete = near(expected.start(),covered.start()) && near(expected.end(),covered.end());
        }
        return new Join(List.copyOf(contacts),coverage,complete);
    }

    private List<Contact> overlaps(Span span, Direction side, Direction projection, Patch except,
                                   boolean oppositeWinding, boolean allowFlipped) {
        var result = new ArrayList<Contact>();
        for (var candidate : borderPatches.get(side)) {
            if (candidate==except) continue;
            for (var edge : candidate.spans(side,projection,allowFlipped)) {
                if ((edge.forward()!=span.forward())!=oppositeWinding) continue;
                var overlap = span.sharedRange(edge);
                if (overlap!=null) result.add(new Contact(candidate,overlap));
            }
        }
        return result;
    }

    private static void addUnambiguousContacts(List<Contact> output, List<Contact> across, List<Contact> competing) {
        if (across.size()==1 && competing.isEmpty()) {
            output.add(across.getFirst());
            return;
        }
        var cuts = new TreeSet<Double>();
        for (var contact : across) {
            cuts.add(contact.range().start());
            cuts.add(contact.range().end());
        }
        for (var contact : competing) {
            cuts.add(contact.range().start());
            cuts.add(contact.range().end());
        }
        double start = cuts.getFirst();
        for (double end : cuts.tailSet(start,false)) {
            if (end-start<=EPS) continue;
            var interval = new Range(start,end);
            start = end;
            double sample = interval.midpoint();
            if (competing.stream().anyMatch(contact -> contact.range().includes(sample))) continue;
            Patch match = null;
            for (var contact : across) {
                if (!contact.range().includes(sample)) continue;
                if (match!=null) {
                    match = null;
                    break;
                }
                match = contact.patch();
            }
            if (match!=null) output.add(new Contact(match,interval));
        }
    }

    public static TextureSurface box(AABB bounds) {
        var faces = new ArrayList<Face>(6);
        for (var side : DIRECTIONS) {
            var normal = Vec3.atLowerCornerOf(side.getNormal());
            var axis = side.getAxis();
            var u = Direction.Axis.values()[(axis.ordinal()+1)%3];
            var v = remaining(axis,u);
            double plane = boundary(side)==0 ? bounds.min(axis) : bounds.max(axis);
            var base = Vec3.ZERO.with(axis,plane).with(u,bounds.min(u)).with(v,bounds.min(v));
            var across = base.with(u,bounds.max(u));
            var end = across.with(v,bounds.max(v));
            var last = base.with(v,bounds.max(v));
            var points = across.subtract(base).cross(last.subtract(base)).dot(normal)>0
                ? List.of(base,across,end,last) : List.of(base,last,end,across);
            faces.add(new Face(side,normal,points));
        }
        return new TextureSurface(faces);
    }

    private static List<Range> merge(List<Range> ranges) {
        var merged = new ArrayList<Range>();
        for (var range : ranges.stream().sorted(Comparator.comparingDouble(Range::start)).toList()) {
            if (merged.isEmpty() || range.start()>merged.getLast().end()+EPS) {
                merged.add(range);
                continue;
            }
            var previous = merged.getLast();
            if (range.end()>previous.end()) merged.set(merged.size()-1,new Range(previous.start(),range.end()));
        }
        return List.copyOf(merged);
    }

    private static boolean coplanar(Face a, Face b) {
        return a.direction()==b.direction() && sameNormal(a.normal(),b.normal())
            && Math.abs(a.normal().dot(b.vertices().getFirst().subtract(a.vertices().getFirst())))<=EPS;
    }

    private static boolean sameNormal(Vec3 a, Vec3 b) {
        return a.distanceToSqr(b)<=EPS*EPS;
    }

    private static boolean drawable(Face face) {
        var points = face.vertices();
        if (points.size()<3) return false;
        var first = points.getFirst();
        for (int i=1;i+1<points.size();i++) {
            if (points.get(i).subtract(first).cross(points.get(i+1).subtract(first)).lengthSqr()>=EPS*EPS) return true;
        }
        return false;
    }

    private static int root(int[] parents, int id) {
        while (parents[id]!=id) {
            parents[id] = parents[parents[id]];
            id = parents[id];
        }
        return id;
    }

    private static Direction.Axis remaining(Direction.Axis a, Direction.Axis b) {
        return Direction.Axis.values()[3-a.ordinal()-b.ordinal()];
    }

    public static Direction.Axis uAxis(Direction face) {
        return face.getAxis()==Direction.Axis.X ? Direction.Axis.Z : Direction.Axis.X;
    }

    public static Direction.Axis vAxis(Direction face) {
        return face.getAxis()==Direction.Axis.Y ? Direction.Axis.Z : Direction.Axis.Y;
    }

    private static int boundary(Direction side) { return side.getAxisDirection()==Direction.AxisDirection.POSITIVE ? 1 : 0; }
    private static long snap(double value) { return Math.round(value/EPS); }
    private static boolean near(double a, double b) { return Math.abs(a-b)<=EPS; }
}
