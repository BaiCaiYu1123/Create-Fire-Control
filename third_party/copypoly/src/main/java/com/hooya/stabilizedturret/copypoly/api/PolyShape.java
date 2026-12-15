// SPDX-License-Identifier: MIT
// Copyright (c) 2026 caca
// CopyPoly 1.9.1; see third_party/copypoly/LICENSE.

package com.hooya.stabilizedturret.copypoly.api;

import com.hooya.stabilizedturret.copypoly.geometry.Polyhedron;
import com.hooya.stabilizedturret.copypoly.geometry.MeshOpenings;
import com.hooya.stabilizedturret.copypoly.geometry.ShapeBounds;
import com.hooya.stabilizedturret.copypoly.geometry.RegionVertexRemoval;
import net.minecraft.world.phys.Vec3;
import java.util.*;
import java.util.function.UnaryOperator;

/**
 * Immutable editable shape document. Vertex IDs survive deletion of other vertices.
 * New connections are undirected cuts of a retained reference surface. Either vertex
 * type can participate; closed regions are triangulated automatically and retain their
 * topology while moving. Legacy directed custom-vertex documents remain readable.
 */
public final class PolyShape {
    public static final int MAX_CONNECTIONS=ShapeBounds.BLOCK.maxLinks();
    public static final int MAX_PACKED = maxPacked(ShapeBounds.BLOCK);
    public static int maxPacked(ShapeBounds bounds) {
        return 9 + 8 * bounds.maxMeshPoints() + 2 * bounds.maxLinks()
            + (13 + (FaceAppearance.MAX_MATERIAL_LENGTH + 3) / 4) * bounds.maxTriangles() + SurfaceMaterials.maxPacked(bounds);
    }
    public record Vertex(int id,Polyhedron.Point position,VertexType type) {
        public Vertex { Objects.requireNonNull(position);Objects.requireNonNull(type);if(id<0 || id>1_000_000)throw invalid(); }
    }
    public record Connection(int source,int target) {}
    public enum PendingReason { NEEDS_CONNECTIONS, TARGET_NOT_ACTIVE, INVALID_BOUNDARY, INVALID_SURFACE }
    public record Compilation(Polyhedron geometry,Set<Integer> activeCustomVertices,Map<Integer,PendingReason> pending) {}
    private final List<Vertex> vertices;
    private final int editableVertexCount;
    private final List<Connection> connections;
    private final List<Polyhedron.Triangle> baseFaces;
    private final boolean fixedBase,managed,manualMesh,lineMesh;
    private final Map<Integer,Polyhedron.Point> referencePositions;
    private final Map<Polyhedron.Triangle,FaceAppearance> appearances;
    private final SurfaceMaterials materials;
    // Only while moving controls through a hull change. Never serialize an invalid face key.
    private final PolyShape materialOrigin;
    private final int nextId;
    private final ShapeBounds bounds;
    private volatile Compilation cached;
    private volatile SurfaceNetwork.Result cachedLines;
    private volatile List<FaceAppearance.Surface> localPaint;

    private PolyShape(List<Vertex> vertices,List<Connection> connections,List<Polyhedron.Triangle> baseFaces,
                      boolean fixedBase,int nextId,boolean managed,boolean manualMesh,boolean lineMesh,
                      Map<Integer,Polyhedron.Point> referencePositions,ShapeBounds bounds) {
        this(vertices,connections,baseFaces,fixedBase,nextId,managed,manualMesh,lineMesh,referencePositions,bounds,Map.of());
    }

    private PolyShape(List<Vertex> vertices,List<Connection> connections,List<Polyhedron.Triangle> baseFaces,
                      boolean fixedBase,int nextId,boolean managed,boolean manualMesh,boolean lineMesh,
                      Map<Integer,Polyhedron.Point> referencePositions,ShapeBounds bounds,
                      Map<Polyhedron.Triangle,FaceAppearance> appearances) {
        this(vertices,connections,baseFaces,fixedBase,nextId,managed,manualMesh,lineMesh,referencePositions,bounds,
            appearances,SurfaceMaterials.EMPTY);
    }

    private PolyShape(List<Vertex> vertices,List<Connection> connections,List<Polyhedron.Triangle> baseFaces,
                      boolean fixedBase,int nextId,boolean managed,boolean manualMesh,boolean lineMesh,
                      Map<Integer,Polyhedron.Point> referencePositions,ShapeBounds bounds,
                      Map<Polyhedron.Triangle,FaceAppearance> appearances,SurfaceMaterials materials) {
        this(vertices,connections,baseFaces,fixedBase,nextId,managed,manualMesh,lineMesh,referencePositions,
            bounds,appearances,materials,null);
    }

    private PolyShape(List<Vertex> vertices,List<Connection> connections,List<Polyhedron.Triangle> baseFaces,
                      boolean fixedBase,int nextId,boolean managed,boolean manualMesh,boolean lineMesh,
                      Map<Integer,Polyhedron.Point> referencePositions,ShapeBounds bounds,
                      Map<Polyhedron.Triangle,FaceAppearance> appearances,SurfaceMaterials materials,PolyShape materialOrigin) {
        this.materialOrigin=materialOrigin;
        materials.requireFits(bounds);
        this.bounds = bounds;
        this.appearances = Map.copyOf(appearances);
        this.materials=materials;
        this.vertices=List.copyOf(vertices);this.connections=List.copyOf(connections);this.baseFaces=List.copyOf(baseFaces);
        this.fixedBase=fixedBase;this.nextId=nextId;this.managed=managed;this.manualMesh=manualMesh;this.lineMesh=lineMesh;this.referencePositions=Map.copyOf(referencePositions);
        editableVertexCount = countEditable(this.vertices);
        if(vertices.size()>bounds.maxMeshPoints() || editableVertexCount>bounds.maxPoints() || connections.size()>bounds.maxLinks() || baseFaces.size()>bounds.maxTriangles() || nextId<0 || nextId>1_000_001)throw invalid();
        vertices.forEach(v -> bounds.require(v.position));
        if (!manualMesh && vertices.stream().anyMatch(v -> !v.type.editable())) throw invalid();
        referencePositions.values().forEach(bounds::require);
        Map<Integer,Vertex> ids=new HashMap<>();
        for(Vertex vertex:vertices)if(vertex.id>=nextId || ids.put(vertex.id,vertex)!=null)throw invalid();
        Set<Connection> unique=new HashSet<>();
        for(Connection link:connections)if(!unique.add(link) || link.source==link.target || !ids.containsKey(link.source) || !ids.containsKey(link.target) || lineMesh && link.source>link.target || !lineMesh && !manualMesh && ids.get(link.source).type!=VertexType.CUSTOM)throw invalid();
        for(var face:baseFaces)for(int id:face.indices())if(!ids.containsKey(id) || !manualMesh && !lineMesh && ids.get(id).type!=VertexType.NORMAL)throw invalid();
        if(!fixedBase && !baseFaces.isEmpty())throw invalid();
        if(lineMesh && (!fixedBase || manualMesh || !referencePositions.keySet().equals(ids.keySet())))throw invalid();
        if(!lineMesh && !referencePositions.isEmpty())throw invalid();
        if (!appearances.isEmpty() && (!manualMesh || !baseFaces.stream().map(FaceAppearance::key)
                .collect(java.util.stream.Collectors.toSet()).containsAll(appearances.keySet()))) throw invalid();
    }
    private static IllegalArgumentException invalid(){return new IllegalArgumentException("graph");}
    public List<Vertex> vertices(){return vertices;}
    public int editableVertexCount(){return editableVertexCount;}
    private static int countEditable(List<Vertex> vertices){return (int)vertices.stream().filter(v -> v.type.editable()).count();}
    public List<Connection> connections(){return connections;}
    public List<Polyhedron.Triangle> baseFaces(){return baseFaces;}
    public boolean hasExplicitBaseFaces(){return fixedBase;}
    public boolean managed(){return managed;}
    public boolean manualMesh(){return manualMesh;}
    public boolean lineMesh(){return lineMesh;}
    public boolean hasFaceAppearances() { return !appearances.isEmpty() || !materials.paints().isEmpty(); }
    public FaceAppearance appearance(Polyhedron.Triangle face) {
        var key=FaceAppearance.key(face);
        for (var paint : materials.paints().reversed()) {
            var tile=paint.tile();
            if (!tile.face().equals(key)) continue;
            if (!tile.full()) break;
            var mapping=paint.surface(SurfaceMaterials.Point::coordinates);
            return new FaceAppearance(paint.appearance().material(),mapping.projectedUv(SurfaceMaterials.Point.A.coordinates()),
                mapping.projectedUv(SurfaceMaterials.Point.B.coordinates()),mapping.projectedUv(SurfaceMaterials.Point.C.coordinates()));
        }
        return appearances.get(key);
    }
    public FaceAppearance legacyAppearance(Polyhedron.Triangle face) { return appearances.get(FaceAppearance.key(face)); }
    public SurfaceMaterials materials() { return materials; }

    public List<FaceAppearance.Surface> appearanceSurfaces(Vec3 offset) {
        if (!hasFaceAppearances()) return List.of();
        if (!offset.equals(Vec3.ZERO)) return buildAppearanceSurfaces(offset);
        var known=localPaint;
        if (known!=null) return known;
        var built=buildAppearanceSurfaces(Vec3.ZERO);
        localPaint=built;
        return built;
    }

    private List<FaceAppearance.Surface> buildAppearanceSurfaces(Vec3 offset) {
        Map<Integer,Vec3> points = worldPoints(offset);
        if (materials.paints().isEmpty()) return legacyAppearanceSurfaces(points);
        var result=new ArrayList<>(legacyAppearanceSurfaces(points));
        result.addAll(materials.worldPaint(points::get));
        return List.copyOf(result);
    }

    public List<FaceAppearance.Surface> materialPaint(Vec3 offset) {
        return materials.paints().isEmpty() ? List.of() : materials.worldPaint(worldPoints(offset)::get);
    }

    private List<FaceAppearance.Surface> legacyAppearanceSurfaces(Map<Integer,Vec3> points) {
        if (appearances.isEmpty()) return List.of();
        return baseFaces.stream().map(FaceAppearance::key).filter(appearances::containsKey)
            .map(face -> new FaceAppearance.Surface(points.get(face.a()),points.get(face.b()),points.get(face.c()),appearances.get(face)))
            .toList();
    }

    public List<SurfaceMaterials.WorldStroke> materialStrokes(Vec3 offset) {
        return materials.strokes().isEmpty() ? List.of() : materials.worldStrokes(worldPoints(offset)::get);
    }

    public PolyShape withMaterials(SurfaceMaterials replacement) {
        if (materials.equals(replacement)) return this;
        if (!replacement.empty() && !surfaceKeys().containsAll(replacement.faces())) throw invalid();
        return replaceMaterials(appearances,replacement);
    }

    public PolyShape withProjectedMaterials(List<SurfaceMaterials.WorldStroke> strokes,
                                            List<FaceAppearance.Surface> paints, Vec3 offset) {
        return replaceMaterials(Map.of(),projectMaterials(strokes,paints,offset));
    }

    public PolyShape withProjectedStrokes(List<SurfaceMaterials.WorldStroke> strokes, Vec3 offset) {
        return withMaterials(new SurfaceMaterials(projectMaterials(strokes,List.of(),offset).strokes(),materials.paints()));
    }

    private SurfaceMaterials projectMaterials(List<SurfaceMaterials.WorldStroke> strokes,
                                              List<FaceAppearance.Surface> paints, Vec3 offset) {
        if (strokes.isEmpty() && paints.isEmpty()) return SurfaceMaterials.EMPTY;
        return SurfaceMaterials.project(bounds,surfaceTriangles(),worldPoints(offset)::get,strokes,paints);
    }

    private PolyShape replaceMaterials(Map<Polyhedron.Triangle,FaceAppearance> styles,SurfaceMaterials replacement) {
        return replaceMaterials(styles,replacement,null);
    }

    private PolyShape replaceMaterials(Map<Polyhedron.Triangle,FaceAppearance> styles,SurfaceMaterials replacement,PolyShape origin) {
        if (appearances.equals(styles) && materials.equals(replacement) && materialOrigin==origin) return this;
        var result=new PolyShape(vertices,connections,baseFaces,fixedBase,nextId,true,manualMesh,lineMesh,
            referencePositions,bounds,styles,replacement,origin);
        result.cached=cached;
        result.cachedLines=cachedLines;
        if (localPaint!=null && samePaint(result)) result.localPaint=localPaint;
        return result;
    }

    private Set<Polyhedron.Triangle> surfaceKeys() {
        return surfaceTriangles().stream().map(FaceAppearance::key).collect(java.util.stream.Collectors.toSet());
    }

    private PolyShape carryMaterialsTo(PolyShape next) {
        return carryMaterialsTo(next,false);
    }

    private PolyShape carryMaterialsTo(PolyShape next,boolean moving) {
        if (moving && materialOrigin!=null) return materialOrigin.carryMaterialsTo(next,true);
        if (materials.empty()) return next;
        var origin=moving ? this : null;
        Set<Polyhedron.Triangle> keys;
        try {
            keys=next.surfaceKeys();
        } catch (IllegalArgumentException unfinished) {
            return next.replaceMaterials(next.appearances,SurfaceMaterials.EMPTY,origin);
        }
        if (keys.containsAll(materials.faces())) return next.replaceMaterials(next.appearances,materials);
        var before=worldPoints(Vec3.ZERO);
        // When a diagonal flips, clip on the original flat patch first. The new
        // barycentric coordinates then follow the moved vertices even on a folded patch.
        var after=moving ? before : next.worldPoints(Vec3.ZERO);
        var transferred=materials.transfer(bounds,surfaceKeys(),keys,id -> after.getOrDefault(id,before.get(id)),after::get);
        return next.replaceMaterials(next.appearances,transferred,origin);
    }

    public PolyShape withFaceAppearances(List<FaceAppearance.Surface> source, Vec3 offset) {
        if (source.isEmpty()) return this;
        var mesh = editableMesh();
        var builder = mesh.toBuilder();
        Map<Integer,Vec3> points = mesh.worldPoints(offset);
        Set<FaceAppearance.Surface> seams = new LinkedHashSet<>();
        for (var face : mesh.baseFaces) {
            var a=points.get(face.a());var b=points.get(face.b());var c=points.get(face.c());
            if (FaceAppearance.sample(source,a,b,c)!=null) continue;
            for (var painted : source) if (painted.overlaps(a,b,c)) seams.add(painted);
        }
        if (!seams.isEmpty()) {
            var edges = new LinkedHashMap<Set<Vec3>,List<TextureEdge>>();
            for (var paint : source) {
                var corners = paint.corners();
                for (int i=0;i<3;i++) {
                    var a=corners.get(i);var b=corners.get((i+1)%3);
                    if (a.equals(b)) continue;
                    var edge=new TextureEdge(paint,a,b,corners.get((i+2)%3));
                    edges.computeIfAbsent(Set.of(a,b),key -> new ArrayList<>()).add(edge);
                }
            }
            for (var members : edges.values()) {
                var edge=members.stream().filter(e -> seams.contains(e.paint)).findFirst().orElse(null);
                if (edge==null) continue;
                if (members.size()==2 && members.get(0).continuousWith(members.get(1))) continue;
                builder.splitTextureBoundary(edge.start,edge.end,edge.paint.normal(),points,offset);
            }
        }
        boolean changed = false;
        for (var face : builder.faces) {
            var style = FaceAppearance.sample(source, points.get(face.a()), points.get(face.b()), points.get(face.c()));
            if (style == null) continue;
            builder.paint(face, style);
            changed = true;
        }
        return changed ? builder.build() : this;
    }

    private record TextureEdge(FaceAppearance.Surface paint,Vec3 start,Vec3 end,Vec3 opposite) {
        boolean continuousWith(TextureEdge other) {
            var across=paint.normal().cross(end.subtract(start));
            return across.dot(opposite.subtract(start))*across.dot(other.opposite.subtract(start))<0
                && paint.sameMapping(other.paint);
        }
    }

    private Map<Integer,Vec3> worldPoints(Vec3 offset) {
        Map<Integer,Vec3> points = new HashMap<>();
        for (var vertex : vertices) {
            var p = vertex.position;
            points.put(vertex.id, new Vec3(p.x()/16, p.y()/16, p.z()/16).add(offset));
        }
        return points;
    }
    public Vertex vertex(int id){return vertices.stream().filter(v->v.id==id).findFirst().orElseThrow(PolyShape::invalid);}
    public List<Integer> targets(int id){return lineMesh || manualMesh?connections.stream().filter(c->c.source==id || c.target==id).map(c->c.source==id?c.target:c.source).toList():connections.stream().filter(c->c.source==id).map(Connection::target).toList();}
    public boolean isDrawnEdge(int a,int b){return lineMesh?lines().cutSegments().contains(edge(a,b)):connections.stream().anyMatch(c->edge(c.source,c.target)==edge(a,b));}
    public Set<Connection> pendingConnections(){return lineMesh?lines().pendingLinks():Set.of();}
    public Map<Integer,PendingReason> pendingVertices(){return lineMesh?lines().pending():compile().pending();}
    private SurfaceNetwork.Result lines(){var value=cachedLines;if(value==null)cachedLines=value=SurfaceNetwork.compile(vertices,baseFaces,referencePositions,connections);return value;}
    public Builder toBuilder(){return new Builder(this);}
    public ShapeBounds bounds(){return bounds;}
    /** Render a saved, unfinished surface while keeping normal compile() strict for callers that need a solid. */
    public Polyhedron previewGeometry() {
        try{return compile().geometry();}
        catch(IllegalArgumentException unfinished){return draftSurface();}
    }
    /** Repair only connectivity errors that can be fixed without changing the visible surface. */
    public PolyShape repairForApply() {
        try { compile(); return this; }
        catch(IllegalArgumentException unfinished) {
            try {
                var source=editableMesh();
                var index=new HashMap<Integer,Integer>();
                for(int i=0;i<vertices.size();i++)index.put(vertices.get(i).id,i);
                var points=vertices.stream().map(Vertex::position).toList();
                var faces=source.baseFaces.stream().map(t->new Polyhedron.Triangle(index.get(t.a()),index.get(t.b()),index.get(t.c()))).toList();
                var repaired=com.hooya.stabilizedturret.copypoly.geometry.MeshRepair.repair(points,faces);
                var builder=source.toBuilder().meshFaces(repaired.stream().map(t->new Polyhedron.Triangle(
                    vertices.get(t.a()).id,vertices.get(t.b()).id,vertices.get(t.c()).id)).toList());
                for(var link:source.connections)builder.guide(link.source,link.target);
                var candidate=builder.build().withFaceAppearances(source.legacyAppearanceSurfaces(source.worldPoints(Vec3.ZERO)),Vec3.ZERO);
                candidate.compile();
                return candidate;
            } catch(IllegalArgumentException ambiguous) { return this; }
        }
    }
    public Polyhedron uncheckedGeometry() {
        var surface=draftSurface();
        return Polyhedron.uncheckedMesh(surface.points(),surface.triangles(),bounds);
    }
    public static Builder builder(){return builder(ShapeBounds.BLOCK);}
    public static Builder builder(ShapeBounds bounds){return new Builder(bounds);}
    public static PolyShape fromGeometry(Polyhedron geometry) {
        List<Vertex> vertices=new ArrayList<>();
        for(int i=0;i<geometry.points().size();i++)vertices.add(new Vertex(i,geometry.points().get(i),VertexType.NORMAL));
        var shape=new PolyShape(vertices,List.of(),geometry.freeform()?geometry.triangles():List.of(),geometry.freeform(),vertices.size(),false,false,false,Map.of(),geometry.editBounds());
        shape.cached=new Compilation(geometry,Set.of(),Map.of());return shape;
    }
    public PolyShape withPositions(Map<Integer,Polyhedron.Point> positions) {
        var builder=toBuilder();for(var entry:positions.entrySet())if(!vertex(entry.getKey()).position.equals(entry.getValue()))builder.moveVertex(entry.getKey(),entry.getValue());return builder.build();
    }
    public PolyShape transformPositions(UnaryOperator<Polyhedron.Point> transform) {
        var builder=toBuilder();for(var vertex:vertices)builder.moveVertex(vertex.id,transform.apply(vertex.position));
        if(lineMesh)referencePositions.forEach((id,p)->builder.reference.put(id,transform.apply(p)));
        if(fixedBase) {
            double volume=0;
            for(var t:baseFaces) {
                var a=builder.get(t.a()).position;var b=builder.get(t.b()).position;var c=builder.get(t.c()).position;
                volume+=a.x()*(b.y()*c.z()-b.z()*c.y())+a.y()*(b.z()*c.x()-b.x()*c.z())+a.z()*(b.x()*c.y()-b.y()*c.x());
            }
            if(volume<0)builder.faces.replaceAll(Polyhedron.Triangle::reversed);
        }
        return builder.build();
    }
    public Compilation compile() {
        Compilation result=cached;if(result!=null)return result;
        Map<Integer,Integer> index=new HashMap<>();for(int i=0;i<vertices.size();i++)index.put(vertices.get(i).id,i);
        List<Polyhedron.Point> points=vertices.stream().map(Vertex::position).toList();
        if(lineMesh) {
            var lines=lines();var geometry=orientSurface(points,lines.triangles().stream().map(t->new Polyhedron.Triangle(index.get(t.a()),index.get(t.b()),index.get(t.c()))).toList());
            Set<Integer> active=new LinkedHashSet<>();for(var v:vertices)if(v.type==VertexType.CUSTOM && lines.active().contains(v.id))active.add(v.id);
            return cached=new Compilation(geometry,Set.copyOf(active),lines.pending());
        }
        if(manualMesh) {
            var triangles=baseFaces.stream().map(t->new Polyhedron.Triangle(index.get(t.a()),index.get(t.b()),index.get(t.c()))).toList();
            var geometry=orientSurface(points,triangles);
            Set<Integer> used=new HashSet<>();for(var t:baseFaces)for(int id:t.indices())used.add(id);
            Set<Integer> active=new LinkedHashSet<>();Map<Integer,PendingReason> pending=new LinkedHashMap<>();
            for(var v:vertices)if(v.type==VertexType.CUSTOM){if(used.contains(v.id))active.add(v.id);else pending.put(v.id,PendingReason.NEEDS_CONNECTIONS);}
            return cached=new Compilation(geometry,Set.copyOf(active),Map.copyOf(pending));
        }
        List<Polyhedron.Triangle> surface;
        Polyhedron hull=null;
        if(fixedBase)surface=new ArrayList<>(baseFaces);
        else {
            var normal=vertices.stream().filter(v->v.type==VertexType.NORMAL).toList();
            hull=Polyhedron.of(normal.stream().map(Vertex::position).toList(),bounds);
            List<Integer> ids=hull.points().stream().map(p->normal.stream().filter(v->v.position.equals(p)).findFirst().orElseThrow().id).toList();
            surface=new ArrayList<>(hull.triangles().stream().map(t->new Polyhedron.Triangle(ids.get(t.a()),ids.get(t.b()),ids.get(t.c()))).toList());
        }
        Polyhedron geometry=(!fixedBase && vertices.stream().allMatch(v->v.type==VertexType.NORMAL))?hull:geometry(points,index,surface);
        // Validate a fixed base even with no custom vertices; explicit mesh API must be safe.
        if(fixedBase)geometry=geometry(points,index,surface);
        Set<Integer> active=new LinkedHashSet<>();Map<Integer,PendingReason> pending=new LinkedHashMap<>();
        List<Vertex> remaining=new ArrayList<>(vertices.stream().filter(v->v.type==VertexType.CUSTOM).toList());
        for(int pass=0;pass<vertices.size() && !remaining.isEmpty();pass++) {
            boolean progress=false;
            for(var custom:new ArrayList<>(remaining)) {
                var targets=targets(custom.id);
                if(targets.size()<2){pending.put(custom.id,PendingReason.NEEDS_CONNECTIONS);remaining.remove(custom);continue;}
                Set<Integer> used=new HashSet<>();for(var t:surface)for(int id:t.indices())used.add(id);
                if(!used.containsAll(targets)){pending.put(custom.id,PendingReason.TARGET_NOT_ACTIVE);continue;}
                var candidate=split(surface,custom.id,new LinkedHashSet<>(targets));
                if(candidate==null){pending.put(custom.id,PendingReason.INVALID_BOUNDARY);continue;}
                try {
                    var compiled=geometry(points,index,candidate);surface=candidate;geometry=compiled;
                    active.add(custom.id);pending.remove(custom.id);remaining.remove(custom);progress=true;
                }catch(IllegalArgumentException bad){pending.put(custom.id,PendingReason.INVALID_SURFACE);}
            }
            if(!progress)break;
        }
        return cached=new Compilation(geometry,Set.copyOf(active),Map.copyOf(pending));
    }
    private Polyhedron orientSurface(List<Polyhedron.Point> points,List<Polyhedron.Triangle> triangles) {
        if (bounds.multiBlock()) {
            // A ramp tip can meet its bottom edge. Weld those coincident controls only in the solid.
            var indices = new HashMap<Polyhedron.Point,Integer>();
            int[] welded = new int[points.size()];
            for (int i = 0; i < points.size(); i++) {
                Integer first = indices.putIfAbsent(points.get(i),i);
                welded[i] = first == null ? i : first;
            }
            triangles = triangles.stream().map(t -> new Polyhedron.Triangle(welded[t.a()],welded[t.b()],welded[t.c()]))
                .filter(t -> t.a() != t.b() && t.b() != t.c() && t.a() != t.c()).toList();
        }
        return Polyhedron.orientedMesh(points,triangles,bounds);
    }

    /** Actual triangulated surface with stable vertex IDs. Also works for an open manual draft. */
    public List<Polyhedron.Triangle> surfaceTriangles() {
        if(lineMesh)return lines().triangles();
        if(manualMesh)return baseFaces;
        var geometry=compile().geometry();
        if(geometry.freeform())return geometry.triangles().stream().map(t->new Polyhedron.Triangle(vertices.get(t.a()).id,vertices.get(t.b()).id,vertices.get(t.c()).id)).toList();
        var ids=geometry.points().stream().map(p->vertices.stream().filter(v->v.type==VertexType.NORMAL && v.position.equals(p)).findFirst().orElseThrow().id).toList();
        return geometry.triangles().stream().map(t->new Polyhedron.Triangle(ids.get(t.a()),ids.get(t.b()),ids.get(t.c()))).toList();
    }
    /** Simplify without discarding the saved cuts or changing the solid they define. */
    public PolyShape simplifyVertices() {
        var geometry = previewGeometry();
        Map<Integer,Integer> indices = new HashMap<>();
        for (int i = 0; i < vertices.size(); i++) indices.put(vertices.get(i).id,i);
        Set<Integer> keep = new HashSet<>();
        for (var c : connections) {
            keep.add(indices.get(c.source));
            keep.add(indices.get(c.target));
        }
        if (lineMesh) for (long e : lines().cutSegments()) {
            keep.add(indices.get((int)(e >> 32)));
            keep.add(indices.get((int)e));
        }

        if (!fixedBase) {
            if (!geometry.closed()) {
                for (int i = 0; i < vertices.size(); i++) {
                    if (vertices.get(i).type == VertexType.NORMAL) keep.add(i);
                }
                return simplifiedKeeping(keep,List.of(),geometry,Map.of());
            }
            // The convex hull already omits interior, coplanar and collinear controls.
            var normal = vertices.stream().filter(v -> v.type == VertexType.NORMAL).map(Vertex::position).toList();
            var hull = geometry.freeform() ? Polyhedron.of(normal,bounds) : geometry;
            Set<Polyhedron.Point> corners = new HashSet<>();
            for (var f : hull.faces()) corners.addAll(f.vertices());
            for (int i = 0; i < vertices.size(); i++) {
                if (vertices.get(i).type == VertexType.NORMAL && corners.remove(vertices.get(i).position)) keep.add(i);
            }
            return simplifiedKeeping(keep,List.of(),geometry,Map.of());
        }

        var points = vertices.stream().map(Vertex::position).toList();
        var indexedSurface = !geometry.closed() && manualMesh
            ? baseFaces.stream().map(t -> new Polyhedron.Triangle(indices.get(t.a()),indices.get(t.b()),indices.get(t.c()))).toList()
            : geometry.triangles();
        var styles = new HashMap<>(appearances);
        var texturePoints = appearances.isEmpty()?Map.<Integer,Vec3>of():worldPoints(Vec3.ZERO);
        var simplified = RegionVertexRemoval.simplify(points,indexedSurface,keep,
            (incident,replacement) -> styles.isEmpty()
                || simplifyAppearance(incident,replacement,styles,texturePoints));
        if (lineMesh || !manualMesh && !connections.isEmpty()) {
            // Both the restored reference and the current surface must tolerate a removal.
            for (int i = 0; i < points.size(); i++) if (!simplified.removed().contains(i)) keep.add(i);
            var rest = lineMesh ? vertices.stream().map(v -> referencePositions.get(v.id)).toList() : points;
            var indexed = baseFaces.stream().map(t -> new Polyhedron.Triangle(indices.get(t.a()),indices.get(t.b()),indices.get(t.c()))).toList();
            try {
                var reference = Polyhedron.orientedMesh(rest,indexed,bounds);
                simplified = RegionVertexRemoval.simplify(rest,reference.triangles(),keep);
            } catch (IllegalArgumentException invalidReference) {
                var reference = Polyhedron.surface(rest,indexed,bounds);
                simplified = RegionVertexRemoval.simplify(rest,indexed,keep);
                var candidate = Polyhedron.surface(rest,simplified.faces(),bounds);
                if (!RegionVertexRemoval.sameSurface(reference,candidate)) return this;
            }
        }
        if (simplified.removed().isEmpty()) return this;
        Set<Integer> retained = new HashSet<>();
        for (int i = 0; i < vertices.size(); i++) if (!simplified.removed().contains(i)) retained.add(i);
        var simplifiedFaces = simplified.faces().stream().map(this::vertexIds).toList();
        return simplifiedKeeping(retained,simplifiedFaces,geometry,styles);
    }

    private Polyhedron.Triangle vertexIds(Polyhedron.Triangle face) {
        return new Polyhedron.Triangle(vertices.get(face.a()).id,vertices.get(face.b()).id,vertices.get(face.c()).id);
    }

    private boolean simplifyAppearance(List<Polyhedron.Triangle> incident,List<Polyhedron.Triangle> replacement,
                                       Map<Polyhedron.Triangle,FaceAppearance> styles,Map<Integer,Vec3> points) {
        var keys=incident.stream().map(this::vertexIds).map(FaceAppearance::key).toList();
        var source=new ArrayList<FaceAppearance.Surface>();
        for (var face : keys) {
            var style=styles.get(face);
            if (style!=null) source.add(new FaceAppearance.Surface(points.get(face.a()),points.get(face.b()),
                points.get(face.c()),style));
        }
        if (source.isEmpty()) return true;
        var painted=new HashMap<Polyhedron.Triangle,FaceAppearance>();
        for (var triangle : replacement) {
            var face=FaceAppearance.key(vertexIds(triangle));
            var a=points.get(face.a());var b=points.get(face.b());var c=points.get(face.c());
            if (source.stream().noneMatch(s -> s.overlaps(a,b,c))) continue;
            var style=FaceAppearance.sampleContinuous(source,a,b,c);
            if (style==null) return false;
            painted.put(face,style);
        }
        keys.forEach(styles::remove);
        styles.putAll(painted);
        return true;
    }

    private PolyShape simplifiedKeeping(Set<Integer> retained,List<Polyhedron.Triangle> faces,Polyhedron geometry,
                                        Map<Polyhedron.Triangle,FaceAppearance> styles) {
        if (retained.size() == vertices.size()) return this;
        var kept = new ArrayList<Vertex>();
        var rest = new LinkedHashMap<Integer,Polyhedron.Point>();
        for (int i = 0; i < vertices.size(); i++) if (retained.contains(i)) {
            var vertex = vertices.get(i);
            kept.add(vertex);
            if (lineMesh) rest.put(vertex.id,referencePositions.get(vertex.id));
        }
        var keptStyles = new HashMap<>(styles);
        keptStyles.keySet().retainAll(faces.stream().map(FaceAppearance::key).toList());
        var simplified = new PolyShape(kept,connections,faces,fixedBase,nextId,true,manualMesh,lineMesh,rest,bounds,keptStyles);
        try {
            if (!geometry.closed()) {
                return RegionVertexRemoval.sameSurface(geometry,simplified.draftSurface())
                    && pendingConnections().equals(simplified.pendingConnections()) ? finishSimplification(simplified) : this;
            }
            var compiled = simplified.compile();
            var active = compile().activeCustomVertices();
            if (kept.stream().anyMatch(v -> active.contains(v.id) && !compiled.activeCustomVertices().contains(v.id))
                    || !pendingConnections().equals(simplified.pendingConnections())
                    || !RegionVertexRemoval.sameSurface(geometry,compiled.geometry())) return this;
            return finishSimplification(simplified);
        } catch (IllegalArgumentException invalidMesh) {
            return this;
        }
    }

    private PolyShape finishSimplification(PolyShape simplified) {
        var result=carryMaterialsTo(simplified);
        if (!result.materials.strokes().isEmpty())
            MaterialPartitions.requireEditable(result.surfaceTriangles(),result.materials.strokes(),result.worldPoints(Vec3.ZERO)::get);
        return result;
    }

    /** Freeze current visible topology before explicit face edits, keeping vertex IDs and types. */
    public PolyShape editableMesh() {
        if(manualMesh)return this;
        // Explicit editing bakes drawn cuts. Their undirected links are no longer needed.
        var cuts=lineMesh?lines().cutSegments().stream().map(e->new Connection((int)(e>>32),(int)(long)e)).toList():connections;
        return new PolyShape(vertices,cuts,surfaceTriangles(),true,nextId,true,true,false,Map.of(),bounds,
            appearances,materials);
    }

    /** Make overlapping guides and mesh edges share the same segments and vertex IDs. */
    public PolyShape normalizeDrawnEdges() {
        if (!manualMesh || connections.isEmpty() || baseFaces.isEmpty()) return this;
        var points = new LinkedHashMap<Integer, Polyhedron.Point>();
        vertices.forEach(vertex -> points.put(vertex.id, vertex.position));
        var surface = new LinkedHashSet<Connection>();
        for (var face : baseFaces) {
            surface.add(SurfaceNetwork.connection(face.a(), face.b()));
            surface.add(SurfaceNetwork.connection(face.b(), face.c()));
            surface.add(SurfaceNetwork.connection(face.c(), face.a()));
        }
        var overlaps = new LinkedHashMap<Connection, List<Connection>>();
        for (var guide : connections) {
            var segment = new EdgeSpan(points.get(guide.source), points.get(guide.target));
            var matching = new ArrayList<Connection>();
            for (var edge : surface) {
                if (!edge.equals(guide) && segment.overlaps(points.get(edge.source), points.get(edge.target))) {
                    matching.add(edge);
                }
            }
            if (!matching.isEmpty()) {
                if (surface.contains(guide)) matching.add(guide);
                overlaps.put(guide, matching);
            }
        }
        if (overlaps.isEmpty()) return this;

        Map<Polyhedron.Point, Integer> coincident = new HashMap<>();
        Map<Integer, Integer> remap = new HashMap<>();
        // Use a mesh vertex at an existing corner, including when the guide has its own ID there.
        overlaps.values().forEach(edges -> edges.forEach(edge -> {
            coincident.putIfAbsent(points.get(edge.source), edge.source);
            coincident.putIfAbsent(points.get(edge.target), edge.target);
        }));
        overlaps.keySet().forEach(guide -> {
            coincident.putIfAbsent(points.get(guide.source), guide.source);
            coincident.putIfAbsent(points.get(guide.target), guide.target);
        });
        points.forEach((id, point) -> remap.put(id, coincident.getOrDefault(point, id)));

        var splits = new LinkedHashMap<Connection, Set<Integer>>();
        var builder = toBuilder();
        builder.remapSurfaceCorners(remap);
        builder.links.clear();
        for (var guide : connections) {
            int from = remap.get(guide.source), to = remap.get(guide.target);
            if (from == to) continue;
            var matching = overlaps.get(guide);
            if (matching == null) {
                builder.guide(from, to);
                continue;
            }
            var span = new EdgeSpan(points.get(from), points.get(to));
            var run = new TreeMap<Long, Integer>();
            run.put(0L, from);
            run.put(span.lengthSquared(), to);
            coincident.values().forEach(id -> span.insertBetween(run, id, points));
            int previous = run.firstEntry().getValue();
            for (int id : run.tailMap(0L, false).values()) {
                builder.guide(previous, id);
                if (builder.links.size()>bounds.maxLinks()) return this;
                previous = id;
            }
            for (var edge : matching) {
                var mapped = SurfaceNetwork.connection(remap.get(edge.source), remap.get(edge.target));
                splits.computeIfAbsent(mapped, key -> new LinkedHashSet<>()).addAll(run.values());
            }
        }
        for (var entry : splits.entrySet()) {
            var edge = entry.getKey();
            var span = new EdgeSpan(points.get(edge.source), points.get(edge.target));
            var run = new TreeMap<Long, Integer>();
            entry.getValue().forEach(id -> span.insertBetween(run, id, points));
            int previous = edge.source;
            long last = 0;
            for (var point : run.entrySet()) {
                long at = point.getKey();
                builder.divideSurfaceEdge(previous, edge.target, (at - last) / (double)(span.lengthSquared() - last),
                    point.getValue(), Map.of());
                if (builder.faces.size()>bounds.maxTriangles() || builder.links.size()>bounds.maxLinks()) return this;
                previous = point.getValue();
                last = at;
            }
        }
        if (builder.links.size()>bounds.maxLinks()) return this;
        return builder.build();
    }

    private record EdgeSpan(Polyhedron.Point start, Polyhedron.Point end) {
        long lengthSquared() { return projection(end); }

        private long projection(Polyhedron.Point point) {
            long x = end.tx() - start.tx(), y = end.ty() - start.ty(), z = end.tz() - start.tz();
            long u = point.tx() - start.tx(), v = point.ty() - start.ty(), w = point.tz() - start.tz();
            return x * u + y * v + z * w;
        }

        private boolean collinear(Polyhedron.Point point) {
            long x = end.tx() - start.tx(), y = end.ty() - start.ty(), z = end.tz() - start.tz();
            long u = point.tx() - start.tx(), v = point.ty() - start.ty(), w = point.tz() - start.tz();
            return y * w == z * v && z * u == x * w && x * v == y * u;
        }

        boolean overlaps(Polyhedron.Point first, Polyhedron.Point second) {
            if (first.equals(second) || !collinear(first) || !collinear(second)) return false;
            long a = projection(first), b = projection(second);
            return Math.max(0, Math.min(a, b)) < Math.min(lengthSquared(), Math.max(a, b));
        }

        void insertBetween(Map<Long, Integer> run, int id, Map<Integer, Polyhedron.Point> points) {
            long at = projection(points.get(id));
            if (at > 0 && at < lengthSquared() && collinear(points.get(id))) run.putIfAbsent(at, id);
        }
    }

    /** Split one planar patch between existing boundary vertices. Triangle indices refer to surfaceTriangles(). */
    public PolyShape splitFace(Collection<Integer> selected, int first, int last) {
        var mesh=editableMesh();
        if (selected.isEmpty() || first==last) return this;
        var indices=List.copyOf(selected);
        var patch=indices.stream().map(mesh.baseFaces::get).toList();
        Map<Integer,Polyhedron.Point> points=new HashMap<>();
        for (var vertex : vertices) points.put(vertex.id,vertex.position);
        var firstStyle=mesh.appearance(patch.getFirst());
        Map<Integer,FaceAppearance.Uv> texture=new HashMap<>();
        for (var face : patch) {
            var style=mesh.appearance(face);
            if (firstStyle==null && style==null) continue;
            if (firstStyle==null || style==null || !Objects.equals(firstStyle.material(),style.material()))
                throw new IllegalArgumentException("line_crossing");
            var key=FaceAppearance.key(face);
            for (int id : key.indices()) {
                var uv=style.at(key,id);
                var existing=texture.putIfAbsent(id,uv);
                if (existing!=null && !existing.equals(uv)) throw new IllegalArgumentException("line_crossing");
            }
        }
        var partition=SurfaceNetwork.partition(patch,points,first,last,texture);
        var builder=mesh.toBuilder();
        for (int i=0;i<indices.size();i++) {
            var face=partition.triangles().get(i);
            builder.faces.set(indices.get(i),face);
            if (firstStyle!=null) builder.paint(face,new FaceAppearance(firstStyle.material(),
                texture.get(face.a()),texture.get(face.b()),texture.get(face.c())));
        }
        for (var cut : partition.cuts()) builder.guide(cut.source(),cut.target());
        return builder.build();
    }

    public record EdgePoint(Connection edge, double fraction) {
        int vertex() { return fraction<=1e-7 ? edge.source : fraction>=1-1e-7 ? edge.target : -1; }
    }

    public record FaceCut(Set<Integer> faces, List<EdgePoint> line) {}

    /** The requested chain follows the existing triangles of one face, including their internal diagonals. */
    public PolyShape splitFaceAlongEdges(Collection<Integer> selected, List<EdgePoint> line) {
        return splitFacesAlongEdges(List.of(new FaceCut(Set.copyOf(selected),line)));
    }

    /** Split all traversed faces together so both sides of a shared edge use the same point. */
    public PolyShape splitFacesAlongEdges(List<FaceCut> cuts) {
        var mesh=editableMesh();
        var builder=mesh.toBuilder();
        Map<Set<Integer>,Set<Polyhedron.Triangle>> patches=new LinkedHashMap<>();
        Map<Polyhedron.Triangle,Set<Polyhedron.Triangle>> trianglePatches=new HashMap<>();
        Map<Connection,List<EdgePoint>> splits=new LinkedHashMap<>();
        Map<EdgePoint,Integer> ids=new HashMap<>();
        for (var cut : cuts) {
            patches.computeIfAbsent(cut.faces,indices -> {
                Set<Polyhedron.Triangle> patch=new LinkedHashSet<>();
                for (int index : indices) {
                    var triangle=mesh.baseFaces.get(index);
                    if (trianglePatches.putIfAbsent(triangle,patch)!=null) throw invalid();
                    patch.add(triangle);
                }
                return patch;
            });
            for (var point : cut.line) {
                int vertex=point.vertex();
                if (vertex>=0) ids.put(point,vertex);
                else splits.computeIfAbsent(point.edge,edge -> new ArrayList<>()).add(point);
            }
        }
        for (var entry : splits.entrySet()) {
            var edge=entry.getKey();
            var start=mesh.vertex(edge.source).position;
            var end=mesh.vertex(edge.target).position;
            int previous=edge.source;
            var previousPoint=start;
            double last=0;
            for (var point : entry.getValue().stream().distinct().sorted(Comparator.comparingDouble(EdgePoint::fraction)).toList()) {
                double fraction=point.fraction;
                var position=bounds.pointTicks(interpolateTicks(start.tx(),end.tx(),fraction),
                    interpolateTicks(start.ty(),end.ty(),fraction),interpolateTicks(start.tz(),end.tz(),fraction));
                if (position.equals(end)) ids.put(point,edge.target);
                else {
                    if (!position.equals(previousPoint)) {
                        previous=builder.splitSurfaceEdge(previous,edge.target,(fraction-last)/(1-last),position,VertexType.CUT,trianglePatches);
                        previousPoint=position;
                        last=fraction;
                    }
                    ids.put(point,previous);
                }
            }
        }
        for (var cut : cuts) {
            var chain=cut.line.stream().map(ids::get).toList();
            for (var edge : SurfaceNetwork.partitionAlongEdges(List.copyOf(patches.get(cut.faces)),chain))
                builder.guide(edge.source,edge.target);
        }
        return builder.build();
    }

    private static int interpolateTicks(int start,int end,double fraction) {
        return (int)Math.round(Math.fma(end-start,fraction,start));
    }
    /** Display-only representation of an unfinished manual surface; compile() is still mandatory before application. */
    public Polyhedron draftSurface() {
        if(!manualMesh && !lineMesh){
            try{return compile().geometry();}
            catch(IllegalArgumentException incomplete){
                Map<Integer,Integer> ids=new HashMap<>();for(int i=0;i<vertices.size();i++)ids.put(vertices.get(i).id,i);
                return Polyhedron.surface(vertices.stream().map(Vertex::position).toList(),
                    baseFaces.stream().map(t->new Polyhedron.Triangle(ids.get(t.a()),ids.get(t.b()),ids.get(t.c()))).toList(),bounds);
            }
        }
        Map<Integer,Integer> index=new HashMap<>();for(int i=0;i<vertices.size();i++)index.put(vertices.get(i).id,i);
        return Polyhedron.surface(vertices.stream().map(Vertex::position).toList(),(lineMesh?lines().triangles():baseFaces).stream().map(t->new Polyhedron.Triangle(index.get(t.a()),index.get(t.b()),index.get(t.c()))).toList(),bounds);
    }
    private Polyhedron geometry(List<Polyhedron.Point> points,Map<Integer,Integer> index,List<Polyhedron.Triangle> faces) {
        return Polyhedron.mesh(points,faces.stream().map(t->new Polyhedron.Triangle(index.get(t.a()),index.get(t.b()),index.get(t.c()))).toList(),bounds);
    }
    private static long edge(int a,int b){return (long)Math.min(a,b)<<32|Math.max(a,b)&0xffffffffL;}
    private static List<Polyhedron.Triangle> split(List<Polyhedron.Triangle> base,int id,Set<Integer> targets) {
        List<Polyhedron.Triangle> result=new ArrayList<>();
        if(targets.size()==2) {
            var pair=targets.stream().toList();int count=0;
            for(var triangle:base) {
                if(!triangle.uses(pair.get(0)) || !triangle.uses(pair.get(1))){result.add(triangle);continue;}
                int[] p=triangle.indices();
                for(int i=0;i<3;i++)if(edge(p[i],p[(i+1)%3])==edge(pair.get(0),pair.get(1))) {
                    result.add(new Polyhedron.Triangle(p[i],id,p[(i+2)%3]));result.add(new Polyhedron.Triangle(id,p[(i+1)%3],p[(i+2)%3]));count++;break;
                }
            }
            return count==2?result:null;
        }
        List<Polyhedron.Triangle> patch=base.stream().filter(t->Arrays.stream(t.indices()).allMatch(targets::contains)).toList();
        if(patch.isEmpty())return null;
        Map<Long,Integer> count=new HashMap<>();Map<Long,int[]> directed=new LinkedHashMap<>();
        for(var t:patch){int[] p=t.indices();for(int i=0;i<3;i++){long e=edge(p[i],p[(i+1)%3]);count.merge(e,1,Integer::sum);directed.putIfAbsent(e,new int[]{p[i],p[(i+1)%3]});}}
        Map<Integer,Integer> next=new LinkedHashMap<>();
        for(var entry:directed.entrySet())if(count.get(entry.getKey())==1)if(next.put(entry.getValue()[0],entry.getValue()[1])!=null)return null;
        if(!next.keySet().equals(targets) || new HashSet<>(next.values()).size()!=targets.size())return null;
        int start=next.keySet().iterator().next(),current=start;Set<Integer> visited=new HashSet<>();
        do{if(!visited.add(current) || !next.containsKey(current))return null;current=next.get(current);}while(current!=start);
        if(visited.size()!=targets.size())return null;
        // A disk has F = 2V - B - 2; with boundary-only vertices this is B - 2.
        if(patch.size()!=targets.size()-2)return null;
        for(var t:base)if(!patch.contains(t))result.add(t);
        for(var entry:next.entrySet())result.add(new Polyhedron.Triangle(entry.getKey(),entry.getValue(),id));
        return result;
    }
    public int[] packed() {
        boolean internal = vertices.stream().anyMatch(v -> !v.type.editable());
        boolean precise = internal || !appearances.isEmpty() || !materials.empty() || bounds.multiBlock() || vertices.stream().anyMatch(v -> !v.position.legacyPackable())
            || referencePositions.values().stream().anyMatch(p -> !p.legacyPackable());
        List<Integer> data = new ArrayList<>();
        Collections.addAll(data, !materials.empty() ? 7 : internal ? 6 : !appearances.isEmpty() ? 5 : precise ? 4 : lineMesh || manualMesh ? 3 : 1,
            lineMesh ? 3 : manualMesh ? 2 : fixedBase ? 1 : 0, nextId, vertices.size());
        for (var vertex : vertices) {
            data.add(vertex.id);
            writePoint(data, vertex.position, precise);
            data.add(vertex.type.ordinal());
            if (lineMesh) writePoint(data, referencePositions.get(vertex.id), precise);
        }
        data.add(baseFaces.size());
        for (var t : baseFaces) for (int id : t.indices()) data.add(id);
        data.add(connections.size());
        for (var link : connections) Collections.addAll(data, link.source, link.target);
        if (internal || !appearances.isEmpty() || !materials.empty()) FaceAppearanceCodec.write(data,baseFaces,appearances);
        if (!materials.empty()) materials.write(data);
        return data.stream().mapToInt(Integer::intValue).toArray();
    }

    private static void writePoint(List<Integer> data, Polyhedron.Point point, boolean precise) {
        if (precise) Collections.addAll(data, point.tx(), point.ty(), point.tz());
        else data.add(point.packed());
    }

    public static PolyShape fromPacked(int[] data) {
        return fromPacked(data, ShapeBounds.BLOCK);
    }

    public static PolyShape fromPacked(int[] data, ShapeBounds bounds) {
        if (data.length > maxPacked(bounds)) throw invalid();
        class Reader {
            int i;
            int next() { if (i >= data.length) throw invalid(); return data[i++]; }
            int size(int max) { int n = next(); if (n < 0 || n > max) throw invalid(); return n; }
            Polyhedron.Point point(int version) {
                if (version < 4) return Polyhedron.Point.unpack(next());
                return bounds.pointTicks(next(),next(),next());
            }
        }
        var r = new Reader();
        int version = r.next();
        if (version < 1 || version > 7) throw invalid();
        int fixed = r.size(Math.min(version, 3)), next = r.next(), n = r.size(bounds.maxMeshPoints());
        List<Vertex> vertices = new ArrayList<>();
        Map<Integer,Polyhedron.Point> rest = new LinkedHashMap<>();
        for (int i = 0; i < n; i++) {
            int id = r.next();
            var point = r.point(version);
            vertices.add(new Vertex(id, point, VertexType.values()[r.size(version>=6 ? VertexType.CUT.ordinal() : 1)]));
            if (fixed == 3) rest.put(id, r.point(version));
        }
        int f = r.size(bounds.maxTriangles());
        List<Polyhedron.Triangle> faces = new ArrayList<>();
        for (int i = 0; i < f; i++) faces.add(new Polyhedron.Triangle(r.next(), r.next(), r.next()));
        int links = r.size(bounds.maxLinks());
        List<Connection> connections = new ArrayList<>();
        for (int i = 0; i < links; i++) connections.add(new Connection(r.next(), r.next()));
        var styles = version >=5 ? FaceAppearanceCodec.read(r::next, f) : Map.<Polyhedron.Triangle,FaceAppearance>of();
        var materials=version>=7 ? SurfaceMaterials.read(r::next,bounds) : SurfaceMaterials.EMPTY;
        if (r.i != data.length) throw invalid();
        return new PolyShape(vertices,connections,faces,fixed>0,next,true,fixed==2,fixed==3,rest,bounds,styles).withMaterials(materials);
    }
    public boolean sameMesh(PolyShape other) {
        return bounds.equals(other.bounds) && fixedBase==other.fixedBase && manualMesh==other.manualMesh && lineMesh==other.lineMesh
            && vertices.equals(other.vertices) && connections.equals(other.connections) && baseFaces.equals(other.baseFaces)
            && referencePositions.equals(other.referencePositions);
    }
    public boolean samePaint(PolyShape other) {
        return appearances.equals(other.appearances) && materials.paints().equals(other.materials.paints());
    }
    @Override public boolean equals(Object other){return other instanceof PolyShape s && sameMesh(s) && nextId==s.nextId && samePaint(s) && materials.strokes().equals(s.materials.strokes());}
    @Override public int hashCode(){return Objects.hash(vertices,connections,baseFaces,fixedBase,manualMesh,lineMesh,referencePositions,appearances,materials,nextId,bounds);}

    /** Mutable construction/edit helper. build() permits a draft; compile()/API apply validates its surface. */
    public static final class Builder {
        private final List<Vertex> vertices=new ArrayList<>();
        private final List<Connection> links=new ArrayList<>();
        private final List<Polyhedron.Triangle> faces=new ArrayList<>();
        private int nextId;private boolean fixed,manual,line;
        private final Map<Integer,Polyhedron.Point> reference=new LinkedHashMap<>();
        private final Set<Integer> lockedReference=new HashSet<>();
        private final ShapeBounds bounds;
        private PolyShape source;
        private Builder(ShapeBounds bounds){this.bounds=bounds;source=null;}
        private final Map<Polyhedron.Triangle,FaceAppearance> appearances = new HashMap<>();
        private Builder(PolyShape source){this.source=source;bounds=source.bounds;vertices.addAll(source.vertices);links.addAll(source.connections);faces.addAll(source.baseFaces);nextId=source.nextId;fixed=source.fixedBase;manual=source.manualMesh;line=source.lineMesh;reference.putAll(source.referencePositions);appearances.putAll(source.appearances);if(line)lockedReference.addAll(source.lines().active());}
        private Vertex get(int id){return vertices.stream().filter(v->v.id==id).findFirst().orElseThrow(PolyShape::invalid);}
        public int addVertex(VertexType type,Polyhedron.Point position) {
            if(nextId>1_000_000 || type.editable() && vertices.size()>=bounds.maxPoints()
                    && countEditable(vertices)>=bounds.maxPoints())throw new IllegalArgumentException("count");
            if(vertices.size()>=bounds.maxMeshPoints())throw new IllegalArgumentException("mesh_limit");
            int id=nextId++;vertices.add(new Vertex(id,position,type));if(line)reference.put(id,position);else if(fixed && !manual && type==VertexType.NORMAL)attachNormalVertices();return id;
        }
        public int addNormalVertex(double x,double y,double z){return addVertex(VertexType.NORMAL,bounds.point(x,y,z));}
        public int addCustomVertex(double x,double y,double z){return addVertex(VertexType.CUSTOM,bounds.point(x,y,z));}
        public Builder moveVertex(int id,Polyhedron.Point point){var old=get(id);vertices.set(vertices.indexOf(old),new Vertex(id,point,old.type));if(line && !lockedReference.contains(id))reference.put(id,point);if(fixed && !manual && !line && old.type==VertexType.NORMAL && faces.stream().noneMatch(t->t.uses(id)))attachNormalVertices();return this;}
        public Builder moveVertex(int id,double x,double y,double z){return moveVertex(id,bounds.point(x,y,z));}
        private void enableLines() {
            if(line)return;
            var original=new PolyShape(vertices,links,faces,fixed,nextId,true,manual,false,Map.of(),bounds);
            var baseline=manual?original:new PolyShape(vertices,List.of(),faces,fixed,nextId,true,false,false,Map.of(),bounds);
            List<Polyhedron.Triangle> base;
            try{base=baseline.surfaceTriangles();}catch(IllegalArgumentException draft){if(!"count".equals(draft.getMessage()) && !"flat".equals(draft.getMessage()))throw draft;base=List.of();}
            faces.clear();faces.addAll(base);
            Set<Connection> undirected=new LinkedHashSet<>();for(var c:links)undirected.add(SurfaceNetwork.connection(c.source,c.target));links.clear();links.addAll(undirected);
            for(var v:vertices)reference.put(v.id,v.position);for(var t:base)for(int id:t.indices())lockedReference.add(id);fixed=true;manual=false;line=true;
        }
        /** Undirected cut between either vertex type. The reference surface is retained for restoration. */
        public Builder connect(int first,int second){get(first);get(second);if(first==second)throw invalid();enableLines();var link=SurfaceNetwork.connection(first,second);if(!links.contains(link))links.add(link);lockedReference.addAll(build().lines().active());return this;}
        /** Add copied links without trying to compile an unfinished mesh. */
        public Builder pasteConnection(int first,int second) {
            if (manual) return guide(first,second);
            if (!line && !build().previewGeometry().closed()) {
                boolean directed = get(first).type == VertexType.CUSTOM;
                if (directed && !links.contains(new Connection(first,second))) {
                    links.add(new Connection(first,second));
                    return this;
                }
                var draft = build().draftSurface();
                var savedLinks = List.copyOf(links);
                meshFaces(draft.triangles().stream().map(t -> new Polyhedron.Triangle(
                    vertices.get(t.a()).id,vertices.get(t.b()).id,vertices.get(t.c()).id)).toList());
                for (var link : savedLinks) guide(link.source,link.target);
                return guide(first,second);
            }
            return connect(first,second);
        }
        public Builder disconnect(int first,int second){if(line || manual)links.removeIf(c->edge(c.source,c.target)==edge(first,second));else links.remove(new Connection(first,second));return this;}
        public Builder removeVertex(int id){
            var removed=get(id);
            if(line) {
                if(faces.stream().anyMatch(t->t.uses(id))) {
                    List<Polyhedron.Triangle> indexed=faces.stream().map(t->new Polyhedron.Triangle(vertices.indexOf(get(t.a())),vertices.indexOf(get(t.b())),vertices.indexOf(get(t.c())))).toList();
                    var repaired=Polyhedron.removeMeshVertex(vertices.stream().map(v->reference.get(v.id)).toList(),indexed,vertices.indexOf(removed),bounds);
                    var kept=vertices.stream().filter(v->v.id!=id).toList();faces.clear();faces.addAll(repaired.triangles().stream().map(t->new Polyhedron.Triangle(kept.get(t.a()).id,kept.get(t.b()).id,kept.get(t.c()).id)).toList());
                }
                reference.remove(id);
            }
            else if(manual)faces.removeIf(t->t.uses(id));
            else if(fixed && removed.type==VertexType.NORMAL && faces.stream().anyMatch(t->t.uses(id))) {
                var normal=vertices.stream().filter(v->v.type==VertexType.NORMAL).toList();
                List<Polyhedron.Triangle> indexed=faces.stream().map(t->new Polyhedron.Triangle(normal.indexOf(get(t.a())),normal.indexOf(get(t.b())),normal.indexOf(get(t.c())))).toList();
                var repaired=Polyhedron.removeMeshVertex(normal.stream().map(Vertex::position).toList(),indexed,normal.indexOf(removed),bounds);
                var kept=normal.stream().filter(v->v.id!=id).toList();
                faces.clear();faces.addAll(repaired.triangles().stream().map(t->new Polyhedron.Triangle(kept.get(t.a()).id,kept.get(t.b()).id,kept.get(t.c()).id)).toList());
            }
            vertices.removeIf(v->v.id==id);links.removeIf(l->l.source==id || l.target==id);
            if(manual)pruneUnusedCutPoints();
            return this;
        }

        /**
         * Dissolve selected controls of a combined solid. Preserve existing faces wherever a
         * plane-preserving contraction is possible, then reconnect the remaining vertex rings.
         */
        public Builder dissolveVertices(Collection<Integer> selected) {
            if (line) bakeLines();
            if (!manual) throw invalid();
            // A legacy full-face style can become a small part of a replacement triangle.
            // Keep it under any existing local paint, with its original UV orientation.
            if (!appearances.isEmpty() && !selected.isEmpty()) {
                source=build();
                var paints=new ArrayList<SurfaceMaterials.Paint>();
                appearances.forEach((face,style) -> {
                    if (Arrays.stream(face.indices()).anyMatch(selected::contains))
                        paints.add(new SurfaceMaterials.Paint(SurfaceMaterials.Tile.full(face),style));
                });
                if (!paints.isEmpty()) {
                    paints.forEach(p -> appearances.remove(p.tile().face()));
                    paints.addAll(source.materials.paints());
                    source=source.replaceMaterials(appearances,new SurfaceMaterials(source.materials.strokes(),paints));
                }
            }
            List<Vertex> kept = new ArrayList<>(vertices);
            List<Polyhedron.Triangle> indexed = faces.stream().map(t -> new Polyhedron.Triangle(
                vertices.indexOf(get(t.a())), vertices.indexOf(get(t.b())), vertices.indexOf(get(t.c())))).toList();
            var remaining = new LinkedHashSet<>(selected);
            while (!remaining.isEmpty()) {
                boolean progress = false;
                for (int id : List.copyOf(remaining)) {
                    int index = kept.indexOf(get(id));
                    var points = kept.stream().map(Vertex::position).toList();
                    var repaired = RegionVertexRemoval.dissolve(points, indexed, index, bounds);
                    if (repaired == null) continue;
                    indexed = repaired;
                    kept.remove(index);
                    remaining.remove(id);
                    progress = true;
                }
                if (!progress) {
                    int id = remaining.iterator().next();
                    int index = kept.indexOf(get(id));
                    var points = kept.stream().map(Vertex::position).toList();
                    indexed = Polyhedron.removeMeshVertex(points, indexed, index, bounds).triangles();
                    kept.remove(index);
                    remaining.remove(id);
                }
            }
            faces.clear();
            for (var t : indexed) faces.add(new Polyhedron.Triangle(kept.get(t.a()).id, kept.get(t.b()).id, kept.get(t.c()).id));
            vertices.clear();
            vertices.addAll(kept);
            links.removeIf(link -> selected.contains(link.source) || selected.contains(link.target));
            return this;
        }

        /** A line on a fixed mesh whose subdivision already exists. */
        public Builder guide(int first, int second) {
            if (!manual || first == second) throw invalid();
            get(first);
            get(second);
            var link = SurfaceNetwork.connection(first, second);
            if (!links.contains(link)) links.add(link);
            return this;
        }

        private void attachNormalVertices() {
            // Compatibility for old fixed meshes. New custom vertices never use this path.
            var normal=vertices.stream().filter(v->v.type==VertexType.NORMAL).toList();
            try {
                var indexed=faces.stream().map(t->new Polyhedron.Triangle(normal.indexOf(get(t.a())),normal.indexOf(get(t.b())),normal.indexOf(get(t.c())))).toList();
                var geometry=Polyhedron.editedMesh(normal.stream().map(Vertex::position).toList(),indexed);
                faces.clear();faces.addAll(geometry.triangles().stream().map(t->new Polyhedron.Triangle(normal.get(t.a()).id,normal.get(t.b()).id,normal.get(t.c()).id)).toList());
            }catch(IllegalArgumentException draft){/* An API builder may still be assembling its base faces. */}
        }
        /** Explicit base triangles use stable NORMAL vertex IDs, with consistent outward winding. */
        public Builder triangle(int a,int b,int c){if(line)bakeLines();fixed=true;faces.add(new Polyhedron.Triangle(a,b,c));return this;}
        public Builder baseFaces(List<Polyhedron.Triangle> triangles){if(line)bakeLines();fixed=true;faces.clear();faces.addAll(triangles);return this;}
        /** Full topology control. Faces may reference either vertex type; open drafts are allowed until compile(). */
        public Builder meshFaces(List<Polyhedron.Triangle> triangles){fixed=true;manual=true;line=false;reference.clear();links.clear();faces.clear();faces.addAll(triangles);return this;}
        public Builder clearMeshFaces(){
            meshFaces(List.of());
            pruneUnusedCutPoints();
            return this;
        }
        /** Add a simple planar polygon, in perimeter selection order. A triangle can have any orientation. */
        public Builder face(List<Integer> perimeter) {
            if(line)bakeLines();
            manual=true;fixed=true;List<Integer> indices=perimeter.stream().map(id->vertices.indexOf(get(id))).toList();
            var added=Polyhedron.triangulatePolygon(vertices.stream().map(Vertex::position).toList(),indices);
            for(var t:added) {
                var face=new Polyhedron.Triangle(vertices.get(t.a()).id,vertices.get(t.b()).id,vertices.get(t.c()).id);
                if(faces.stream().noneMatch(old->Arrays.equals(Arrays.stream(old.indices()).sorted().toArray(),Arrays.stream(face.indices()).sorted().toArray())))faces.add(face);
            }
            addPerimeter(perimeter);
            return this;
        }
        /** Build a face without selection order; hole boundaries take precedence, warped polygons are triangulated. */
        public Builder faceAutomatically(Collection<Integer> selected) {
            if(line)bakeLines();
            var indexed=faces.stream().map(t->new Polyhedron.Triangle(vertices.indexOf(get(t.a())),vertices.indexOf(get(t.b())),vertices.indexOf(get(t.c())))).toList();
            var points=vertices.stream().map(Vertex::position).toList();
            var added=MeshOpenings.triangulateFace(points,indexed,selected.stream().map(id->vertices.indexOf(get(id))).toList());
            if (added.isEmpty() || MeshOpenings.intersectsSurface(points,indexed,added))
                throw new IllegalArgumentException("face_overlap");
            manual=true;fixed=true;
            for(var t:added){var face=new Polyhedron.Triangle(vertices.get(t.a()).id,vertices.get(t.b()).id,vertices.get(t.c()).id);
                if(faces.stream().noneMatch(old->Arrays.equals(Arrays.stream(old.indices()).sorted().toArray(),Arrays.stream(face.indices()).sorted().toArray())))faces.add(face);}
            Map<Long,Integer> boundary=new LinkedHashMap<>();for(var t:added){int[] p=t.indices();for(int i=0;i<3;i++)boundary.merge(edge(vertices.get(p[i]).id,vertices.get(p[(i+1)%3]).id),1,Integer::sum);}
            boundary.forEach((e,n)->{if(n==1){var link=new Connection((int)(e>>32),(int)(long)e);if(!links.contains(link))links.add(link);}});
            return this;
        }
        private void addPerimeter(List<Integer> perimeter){for(int i=0;i<perimeter.size();i++){var link=SurfaceNetwork.connection(perimeter.get(i),perimeter.get((i+1)%perimeter.size()));if(!links.contains(link))links.add(link);}}
        private void bakeLines(){var compiled=build().lines();faces.clear();faces.addAll(compiled.triangles());links.clear();for(long e:compiled.cutSegments())links.add(new Connection((int)(e>>32),(int)e));reference.clear();lockedReference.clear();line=false;manual=true;fixed=true;}
        /** Remove triangle indices from surfaceTriangles(). Convert with editableMesh() first. */
        public Builder removeFaces(Collection<Integer> selected){
            if(!manual)throw invalid();
            for(int i=faces.size()-1;i>=0;i--)if(selected.contains(i))faces.remove(i);
            pruneUnusedCutPoints();
            return this;
        }
        private void pruneUnusedCutPoints(){
            Set<Integer> unused=new HashSet<>();
            for(var vertex:vertices)if(!vertex.type.editable())unused.add(vertex.id);
            if(unused.isEmpty())return;
            for(var face:faces)for(int id:face.indices())unused.remove(id);
            vertices.removeIf(vertex -> unused.contains(vertex.id));
            links.removeIf(link -> unused.contains(link.source)||unused.contains(link.target));
        }
        public Builder useConvexBase(){fixed=false;manual=false;line=false;reference.clear();links.removeIf(c->get(c.source).type!=VertexType.CUSTOM || !get(c.target).type.editable());vertices.removeIf(v->!v.type.editable());faces.clear();return this;}
        public Builder paint(Polyhedron.Triangle face, FaceAppearance style) {
            var key = FaceAppearance.key(face);
            Map<Integer, FaceAppearance.Uv> uv = Map.of(face.a(),style.first(),face.b(),style.second(),face.c(),style.third());
            appearances.put(key,new FaceAppearance(style.material(),uv.get(key.a()),uv.get(key.b()),uv.get(key.c())));
            return this;
        }

        public boolean hasSurfaceEdge(int first, int second) {
            return faces.stream().anyMatch(face -> face.uses(first) && face.uses(second));
        }

        public int splitSurfaceEdge(int first, int second, double fraction, Polyhedron.Point point) {
            return splitSurfaceEdge(first,second,fraction,point,VertexType.NORMAL,Map.of());
        }

        /** Move a guide off a structural corner by rebuilding only its planar fan. */
        public int slideCutCorner(int corner,int along,int farBoundary,int toward,double fraction,Polyhedron.Point point,
                                  List<Polyhedron.Triangle> fan) {
            var nearFace=fan.stream().filter(face -> face.uses(along)).findFirst().orElseThrow(PolyShape::invalid);
            var farFace=fan.stream().filter(face -> face.uses(farBoundary)).findFirst().orElseThrow(PolyShape::invalid);
            Map<Polyhedron.Triangle,FaceAppearance> originals=new HashMap<>();
            for (var face : fan) {
                var key=FaceAppearance.key(face);
                if (appearances.containsKey(key)) originals.put(key,appearances.get(key));
            }
            Set<Polyhedron.Triangle> sector=new LinkedHashSet<>(fan);
            Map<Polyhedron.Triangle,Set<Polyhedron.Triangle>> tracked=new HashMap<>();
            tracked.put(nearFace,sector);
            int inserted=splitSurfaceEdge(corner,along,fraction,point,VertexType.CUT,tracked);

            var bridge=replaceCorner(farFace,Arrays.stream(farFace.indices()).filter(id -> id!=corner && id!=farBoundary)
                .findFirst().orElseThrow(),inserted);
            for (var face : sector) {
                if (!face.uses(corner)) continue;
                var replacement=face.uses(inserted) ? bridge : replaceCorner(face,corner,inserted);
                int index=faces.indexOf(face);
                faces.set(index,replacement);
                appearances.remove(FaceAppearance.key(face));
                var original=face.uses(inserted) ? farFace : face;
                var style=originals.get(FaceAppearance.key(original));
                if (style!=null) {
                    var key=FaceAppearance.key(original);
                    var source=new FaceAppearance.Surface(blockPoint(key.a()),blockPoint(key.b()),blockPoint(key.c()),style);
                    paint(replacement,new FaceAppearance(style.material(),source.uv(blockPoint(replacement.a()),true),
                        source.uv(blockPoint(replacement.b()),true),source.uv(blockPoint(replacement.c()),true)));
                }
            }
            disconnect(corner,toward);
            guide(inserted,toward);
            return inserted;
        }

        private static Polyhedron.Triangle replaceCorner(Polyhedron.Triangle face,int from,int to) {
            return new Polyhedron.Triangle(face.a()==from?to:face.a(),face.b()==from?to:face.b(),face.c()==from?to:face.c());
        }

        private Vec3 blockPoint(int id) {
            var p=get(id).position;
            return new Vec3(p.x()/16,p.y()/16,p.z()/16);
        }

        private int splitSurfaceEdge(int first,int second,double fraction,Polyhedron.Point point,VertexType type,
                                     Map<Polyhedron.Triangle,Set<Polyhedron.Triangle>> trianglePatches) {
            if (!manual || fraction <= 0 || fraction >= 1 || first == second) throw invalid();
            int inserted = addVertex(type,point);
            divideSurfaceEdge(first, second, fraction, inserted, trianglePatches);
            return inserted;
        }

        private void divideSurfaceEdge(int first, int second, double fraction, int inserted,
                                       Map<Polyhedron.Triangle, Set<Polyhedron.Triangle>> trianglePatches) {
            for (int i=0; i<faces.size(); i++) {
                var face = faces.get(i);
                if (!face.uses(first) || !face.uses(second)) continue;
                int[] corners = face.indices();
                int start = 0;
                while (corners[start] != first && corners[start] != second ||
                        corners[(start+1)%3] != first && corners[(start+1)%3] != second) start++;
                int a = corners[start], b = corners[(start+1)%3], c = corners[(start+2)%3];
                var left = new Polyhedron.Triangle(a,inserted,c);
                var right = new Polyhedron.Triangle(inserted,b,c);
                var patch=trianglePatches.get(face);
                if (patch!=null) {
                    patch.remove(face);
                    patch.add(left);
                    patch.add(right);
                    trianglePatches.remove(face);
                    trianglePatches.put(left,patch);
                    trianglePatches.put(right,patch);
                }
                var key = FaceAppearance.key(face);
                var style = appearances.remove(key);
                if (style != null) {
                    var u = style.at(key,a);
                    var v = style.at(key,b);
                    var w = style.at(key,c);
                    double t = a == first ? fraction : 1-fraction;
                    var middle = new FaceAppearance.Uv(u.u()+(v.u()-u.u())*t,u.v()+(v.v()-u.v())*t);
                    paint(left,new FaceAppearance(style.material(),u,middle,w));
                    paint(right,new FaceAppearance(style.material(),middle,v,w));
                }
                faces.set(i,left);
                faces.add(++i,right);
            }
            if (links.removeIf(link -> edge(link.source,link.target) == edge(first,second))) {
                guide(first,inserted);
                guide(inserted,second);
            }
        }

        private void remapSurfaceCorners(Map<Integer, Integer> remap) {
            var styles = new HashMap<>(appearances);
            appearances.clear();
            for (int i = 0; i < faces.size(); i++) {
                var face = faces.get(i);
                var next = new Polyhedron.Triangle(remap.get(face.a()), remap.get(face.b()), remap.get(face.c()));
                faces.set(i, next);
                var key = FaceAppearance.key(face);
                var style = styles.get(key);
                if (style != null && next.a() != next.b() && next.b() != next.c() && next.a() != next.c()) {
                    paint(next, new FaceAppearance(style.material(), style.at(key, face.a()), style.at(key, face.b()),
                        style.at(key, face.c())));
                }
            }
        }

        private void splitTextureBoundary(Vec3 start,Vec3 end,Vec3 normal,Map<Integer,Vec3> points,Vec3 offset) {
                var line=end.subtract(start);
                double length=line.length();
                if (length<1e-8) return;
                var axis=line.scale(1/length);
                var across=normal.cross(axis);
                Map<Connection,Double> cuts=new LinkedHashMap<>();
                for (var face : faces) {
                    int[] ids=face.indices();
                    if (Arrays.stream(ids).anyMatch(id -> Math.abs(points.get(id).subtract(start).dot(normal))>FaceAppearance.PLANE_EPS)) continue;
                    var hits=new LinkedHashMap<Connection,Double>();
                    double lower=Double.POSITIVE_INFINITY,upper=Double.NEGATIVE_INFINITY;
                    for (int e=0;e<3;e++) {
                        var edge=SurfaceNetwork.connection(ids[e],ids[(e+1)%3]);
                        var a=points.get(edge.source).subtract(start);
                        var b=points.get(edge.target).subtract(start);
                        double da=a.dot(across),db=b.dot(across);
                        if (Math.abs(da)<1e-5) { double s=a.dot(axis);lower=Math.min(lower,s);upper=Math.max(upper,s); }
                        if (da*db>=0 || Math.min(Math.abs(da),Math.abs(db))<1e-5) continue;
                        double t=da/(da-db);
                        double at=a.lerp(b,t).dot(axis);
                        lower=Math.min(lower,at);upper=Math.max(upper,at);
                        hits.put(edge,t);
                    }
                    if (Math.max(0,lower)<Math.min(length,upper)-1e-7) cuts.putAll(hits);
                }
                for (var entry : cuts.entrySet()) {
                    var edge=entry.getKey();
                    var a=points.get(edge.source);var b=points.get(edge.target);
                    var local=a.lerp(b,entry.getValue()).subtract(offset).scale(16);
                    var point=bounds.point(pixel(local.x,bounds.x()),pixel(local.y,bounds.y()),pixel(local.z,bounds.z()));
                    if (point.equals(get(edge.source).position) || point.equals(get(edge.target).position)) continue;
                    int id=splitSurfaceEdge(edge.source,edge.target,entry.getValue(),point,VertexType.CUT,Map.of());
                    points.put(id,new Vec3(point.x()/16,point.y()/16,point.z()/16).add(offset));
                }
        }

        private static double pixel(double value,int extent) {
            return Math.round(Math.clamp(value,0,extent)*1000)/1000.0;
        }

        public PolyShape build(){
            var styles = new HashMap<>(appearances);
            if (!manual) styles.clear();
            else if (!styles.isEmpty()) styles.keySet().retainAll(faces.stream().map(FaceAppearance::key).collect(java.util.stream.Collectors.toSet()));
            var next=new PolyShape(vertices,links,faces,fixed,nextId,true,manual,line,reference,bounds,styles);
            if (source==null) return next;
            boolean moving=!manual && source.manualMesh==manual && source.lineMesh==line && source.fixedBase==fixed
                && source.nextId==nextId && source.vertices.size()==vertices.size()
                && source.connections.equals(links) && source.baseFaces.equals(faces);
            return source.carryMaterialsTo(next,moving);
        }
    }
}
