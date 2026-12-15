package com.hooya.stabilizedturret.content.armor;

import com.hooya.stabilizedturret.copypoly.api.PolyShape;
import com.hooya.stabilizedturret.copypoly.api.FaceAppearance;
import com.hooya.stabilizedturret.copypoly.api.VertexType;
import com.hooya.stabilizedturret.copypoly.geometry.Polyhedron;
import com.hooya.stabilizedturret.copypoly.geometry.ShapeBounds;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntPredicate;

/** Joins the occupied cell solids and cuts an edited solid back along their original grid. */
public final class ArmorGroupGeometry {
    static final Comparator<BlockPos> CELL_ORDER = Comparator.<BlockPos>comparingInt(BlockPos::getY)
        .thenComparingInt(BlockPos::getX).thenComparingInt(BlockPos::getZ);

    private static final int MAX_CSG_FACES = 4096;
    private static final int MAX_SOLID_INPUT_FACES = 16384;
    private static final int MERGE_CUBES_FROM = 128;
    private static final double EPS = 1e-8;
    private static final double EMPTY_VOLUME_EPS = 1e-12;
    private static final double SNAPPED_GUIDE_EPS = 0.00005;
    private static final double SNAPPED_VOLUME_EPS = 1e-4;

    public record Cell(BlockPos offset, ArmorMesh mesh, EditableArmorMesh controls, boolean surfaceOnly) {
        public Cell(BlockPos offset, ArmorMesh mesh, EditableArmorMesh controls) {
            this(offset, mesh, controls, false);
        }
    }
    public record Slice(EditableArmorMesh mesh, PolyShape document) {}

    private record Position(long x, long y, long z) {
        Position(Vec3 p) { this(Math.round(p.x * 1e8), Math.round(p.y * 1e8), Math.round(p.z * 1e8)); }
    }

    private ArmorGroupGeometry() {}

    public static PolyShape join(ShapeBounds bounds, List<Cell> cells) {
        if (!bounds.multiBlock() || cells.isEmpty()) throw invalid("multi_single");
        // Pair nearby cells layer by layer so the clicked member never changes the Boolean tree.
        var ordered = cells.stream().sorted(Comparator.comparing(Cell::offset,CELL_ORDER)).toList();
        boolean surfaceOnly = ordered.stream().anyMatch(Cell::surfaceOnly);
        if (surfaceOnly && ordered.stream().mapToLong(cell -> cell.mesh.faces().size()).sum() > MAX_CSG_FACES)
            throw invalid("multi_complex");
        if (surfaceOnly) return joinSurfaces(bounds, ordered);

        var meshes = new ArrayList<ArmorMesh>();
        var cubes = new LinkedHashSet<BlockPos>();
        var points = new ArrayList<Vec3>();
        var kinds = new ArrayList<Integer>();
        var links = new ArrayList<EditableArmorMesh.Edge>();
        var loose = new HashSet<Integer>();
        double size = Math.max(bounds.x(), Math.max(bounds.y(), bounds.z())) / 16.0;
        for (var cell : ordered) {
            Vec3 offset = Vec3.atLowerCornerOf(cell.offset);
            if (cells.size() >= MERGE_CUBES_FROM && isOrdinaryCube(cell)) cubes.add(cell.offset);
            else meshes.add(cell.mesh.transform(p -> p.add(offset)));
            int first = points.size();
            var surfacePoints = new HashSet<Position>();
            for (var face : cell.mesh.faces()) for (var point : face.vertices()) surfacePoints.add(new Position(point));
            for (var point : cell.controls.vertices()) {
                if (!surfacePoints.contains(new Position(point))) loose.add(points.size());
                points.add(point.add(offset).scale(1 / size));
            }
            kinds.addAll(cell.controls.kinds());
            for (var link : cell.controls.guides()) links.add(new EditableArmorMesh.Edge(first + link.a(), first + link.b()));
        }

        mergeCubeRuns(cubes, meshes);
        if (meshes.stream().mapToLong(mesh -> mesh.faces().size()).sum() > MAX_SOLID_INPUT_FACES)
            throw invalid("multi_complex");

        // Pairwise union removes opposing coincident surfaces, including partly overlapping grid faces.
        while (meshes.size() > 1) {
            var joined = new ArrayList<ArmorMesh>();
            for (int i = 0; i < meshes.size(); i += 2) {
                var mesh = i + 1 == meshes.size() ? meshes.get(i) : meshes.get(i).union(meshes.get(i + 1));
                requireFaceBudget(mesh);
                joined.add(mesh);
            }
            meshes = joined;
        }
        var welded = EditableArmorMesh.triangulated(meshes.getFirst().transform(p -> p.scale(1 / size)));
        retainClippedGuides(welded,points,kinds,links);
        var reference = controlsOnSurface(welded, points, kinds, links, loose::contains);
        var compact = ArmorMeshSimplifier.compact(welded, reference);
        PolyShape result = shape(rounded(compact,size), bounds, size).repairForApply();
        try {
            result.compile();
            return result;
        } catch (IllegalArgumentException unfinished) {
            // Union/rounding can leave an open seam. Keep the original surfaces available for repair.
            return joinSurfaces(bounds, ordered);
        }
    }

    private static boolean isOrdinaryCube(Cell cell) {
        return cell.controls.vertices().size() == 8 && cell.controls.guides().isEmpty()
                && cell.controls.kinds().stream().allMatch(kind -> kind == 0)
                && Math.abs(cell.mesh.signedVolume() - 1) < EPS
                && cell.mesh.faces().stream().flatMap(face -> face.vertices().stream())
                        .allMatch(p -> unitCorner(p.x) && unitCorner(p.y) && unitCorner(p.z));
    }

    private static boolean unitCorner(double coordinate) { return coordinate == 0 || coordinate == 1; }

    /** Replace filled rectangles of untouched blocks with a box before running the solid union. */
    private static void mergeCubeRuns(Set<BlockPos> cubes, List<ArmorMesh> meshes) {
        var remaining = new LinkedHashSet<>(cubes.stream().sorted().toList());
        while (!remaining.isEmpty()) {
            var start = remaining.getFirst();
            int width = 1, height = 1, depth = 1;
            while (remaining.contains(start.east(width))) width++;
            while (hasCubeLayer(remaining, start.above(height), width, 1)) height++;
            while (hasCubeLayer(remaining, start.south(depth), width, height)) depth++;
            for (int z = 0; z < depth; z++) {
                for (int y = 0; y < height; y++) {
                    for (int x = 0; x < width; x++) remaining.remove(start.offset(x,y,z));
                }
            }
            final int w = width, h = height, d = depth;
            var faces = Polyhedron.CUBE.faces().stream().map(face -> new ArmorMesh.Face(face.vertices().stream()
                    .map(p -> new Vec3(start.getX() + p.x()*w/16, start.getY() + p.y()*h/16, start.getZ() + p.z()*d/16))
                    .toList())).toList();
            meshes.add(new ArmorMesh(faces));
        }
    }

    private static boolean hasCubeLayer(Set<BlockPos> cubes, BlockPos start, int width, int height) {
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                if (!cubes.contains(start.offset(x,y,0))) return false;
            }
        }
        return true;
    }

    private static PolyShape joinSurfaces(ShapeBounds bounds, List<Cell> cells) {
        double size = Math.max(bounds.x(), Math.max(bounds.y(), bounds.z())) / 16.0;
        var faces = new ArrayList<ArmorMesh.Face>();
        var points = new ArrayList<Vec3>();
        var kinds = new ArrayList<Integer>();
        var links = new ArrayList<EditableArmorMesh.Edge>();
        for (var cell : cells) {
            Vec3 offset = Vec3.atLowerCornerOf(cell.offset);
            faces.addAll(cell.mesh.transform(p -> p.add(offset).scale(1 / size)).faces());
            int first = points.size();
            for (var p : cell.controls.vertices()) points.add(p.add(offset).scale(1 / size));
            kinds.addAll(cell.controls.kinds());
            for (var link : cell.controls.guides()) links.add(new EditableArmorMesh.Edge(first + link.a(), first + link.b()));
        }
        var distinct = new LinkedHashMap<Set<Position>,ArmorMesh.Face>();
        for (var face : faces) {
            var positions = new HashSet<Position>();
            for (var point : face.vertices()) positions.add(new Position(point));
            if (positions.size() >= 3) distinct.putIfAbsent(positions,face);
        }
        var welded = EditableArmorMesh.triangulated(new ArmorMesh(List.copyOf(distinct.values())));
        retainClippedGuides(welded,points,kinds,links);
        var reference = controlsOnSurface(welded, points, kinds, links, id -> true);
        return shape(rounded(ArmorMeshSimplifier.compact(welded, reference),size), bounds, size);
    }

    public static void requireBlueprintLayout(ShapeBounds bounds, List<BlockPos> cells) {
        if (cells.isEmpty() || cells.size() > ArmorGroupMenu.MAX_BLOCKS || new HashSet<>(cells).size() != cells.size())
            throw invalid("layout");
        for (var cell : cells) {
            if (cell.getX() < 0 || cell.getX() >= bounds.x() / 16
                    || cell.getY() < 0 || cell.getY() >= bounds.y() / 16
                    || cell.getZ() < 0 || cell.getZ() >= bounds.z() / 16)
                throw invalid("layout");
        }
    }

    /** Returns the slices for the original cells with a solid intersection. */
    public static Map<BlockPos,Slice> cut(PolyShape edit, List<BlockPos> offsets) {
        if (!edit.bounds().multiBlock()) throw invalid("range");
        ArmorGroupSurface.requireControlsInLayout(edit,Set.copyOf(offsets));
        var compiled = edit.compile().geometry();
        var loose = new HashSet<>(looseControls(edit));
        var styles = edit.appearanceSurfaces(Vec3.ZERO);
        var strokes=edit.materialStrokes(Vec3.ZERO);
        ArmorMesh solid = ArmorMesh.of(compiled);
        var cutter = new ArmorMesh.CellCutter(solid);
        var gridCutter = new ArmorGroupCellClip(edit,compiled);
        Map<BlockPos,Slice> result = new LinkedHashMap<>();
        double covered = 0;
        for (var offset : offsets) {
            Vec3 min = Vec3.atLowerCornerOf(offset);
            ArmorMesh clipped = cutter.intersect(min);
            requireFaceBudget(clipped);
            var local = clipped.transform(p -> p.subtract(min));
            double volume = local.signedVolume();
            // Coplanar contact with the next cell can leave a zero-volume intersection.
            if (Math.abs(volume) <= EMPTY_VOLUME_EPS) continue;
            if (volume < EPS) throw invalid("flat");
            covered += volume;
            Slice prepared;
            try {
                var capped = gridCutter.clip(offset);
                var cappedReference = sliceControls(edit,capped,min,SNAPPED_GUIDE_EPS,loose);
                var slice = ArmorMeshSimplifier.compact(capped,cappedReference);
                if (Math.abs(slice.mesh().signedVolume()-volume) > SNAPPED_VOLUME_EPS) throw invalid("mesh");
                prepared = solidSlice(slice,List.of(),min);
            } catch (IllegalArgumentException gridCutFailed) {
                // The BSP can reconstruct a cap when a contour collapses onto the saved lattice.
                try {
                    var welded = EditableArmorMesh.triangulated(local);
                    var reference = sliceControls(edit,welded,min,EPS,loose);
                    var compact = ArmorMeshSimplifier.compact(welded, reference);
                    prepared = solidSlice(rounded(compact,1).repairForApply(),edit.materials().empty() ? styles : List.of(),min);
                } catch (IllegalArgumentException bspCutFailed) {
                    bspCutFailed.addSuppressed(gridCutFailed);
                    throw bspCutFailed;
                }
            }
            if (!edit.materials().empty()) {
                var decorated=prepared.document().withProjectedMaterials(strokes,styles,min);
                prepared=new Slice(EditableArmorMesh.fromDocument(decorated),decorated);
            }
            result.put(offset.immutable(), prepared);
        }
        double volume = solid.signedVolume();
        if (result.isEmpty() || Math.abs(covered - volume) > EPS * Math.max(8, offsets.size()))
            throw invalid("multi_outside");
        return Map.copyOf(result);
    }

    private static Slice solidSlice(EditableArmorMesh mesh, List<FaceAppearance.Surface> styles, Vec3 offset) {
        // compact appends unreferenced grid intersections as kind 2. Keep the usual
        // editable corners unless they would displace real controls in a full cell.
        if (mesh.editableVertexCount()>ShapeBounds.BLOCK.maxPoints()) {
            var kinds=mesh.kinds().stream().map(k -> k==2 ? EditableArmorMesh.CUT_KIND : k).toList();
            mesh=new EditableArmorMesh(mesh.vertices(),mesh.triangles(),kinds,mesh.guides(),mesh.appearances(),mesh.materials());
        }
        if (exceedsVertexCapacity(mesh, ShapeBounds.BLOCK)) throw invalid("multi_cell_limit");
        var document = shape(mesh, ShapeBounds.BLOCK, 1)
            .withFaceAppearances(styles, offset).normalizeDrawnEdges().repairForApply();
        document.compile();
        return new Slice(EditableArmorMesh.fromDocument(document),document);
    }

    /** Keep the saved layout available for aligning and editing an unfinished blueprint. */
    public static List<BlockPos> blueprintCells(PolyShape draft, List<BlockPos> layout) {
        try {
            var slices = cut(draft, layout);
            var loose=looseControls(draft);
            return layout.stream().filter(cell -> {
                if (slices.containsKey(cell)) return true;
                var min=Vec3.atLowerCornerOf(cell);
                return loose.stream().anyMatch(v -> insideCell(localPoint(v.position(),min)));
            }).toList();
        } catch (IllegalArgumentException unfinished) {
            return List.copyOf(layout);
        }
    }

    public static PolyShape blueprintCell(PolyShape draft, List<BlockPos> layout, BlockPos offset) {
        try {
            var slice = cut(draft, layout).get(offset);
            if (slice != null) return slice.document();
        } catch (IllegalArgumentException unfinished) {
            // The cell can still be exported as a surface draft, without solid slicing.
        }
        return ArmorGroupSurface.surfaceCell(draft, draft.previewGeometry(), offset, Set.copyOf(layout));
    }

    public static PolyShape singleDocument(EditableArmorMesh mesh) {
        var rounded=rounded(mesh,1);
        return shape(rounded, ShapeBounds.BLOCK, 1).withMaterials(rounded.materials())
            .withFaceAppearances(mesh.legacySurfaces(Vec3.ZERO),Vec3.ZERO);
    }

    static List<PolyShape.Vertex> looseControls(PolyShape edit) {
        var used = new HashSet<Integer>();
        for (var face : edit.surfaceTriangles()) for (int id : face.indices()) used.add(id);
        return edit.vertices().stream().filter(v -> v.type().editable() && !used.contains(v.id())).toList();
    }

    static PolyShape cellControls(List<PolyShape.Vertex> controls, BlockPos offset) {
        var builder = PolyShape.builder().meshFaces(List.of());
        var min = Vec3.atLowerCornerOf(offset);
        var local = new LinkedHashMap<Polyhedron.Point,VertexType>();
        for (var control : controls) {
            var point = localPoint(control.position(),min);
            if (insideCell(point)) local.merge(ShapeBounds.BLOCK.point(point.x*16,point.y*16,point.z*16),control.type(),
                (first,second) -> second==VertexType.CUSTOM ? second : first);
        }
        local.forEach((point,type) -> builder.addVertex(type,point));
        return builder.build();
    }

    private static Vec3 localPoint(Polyhedron.Point point, Vec3 min) {
        return new Vec3(point.x()/16,point.y()/16,point.z()/16).subtract(min);
    }

    private static boolean insideCell(Vec3 point) {
        return point.x>=0 && point.x<=1 && point.y>=0 && point.y<=1 && point.z>=0 && point.z<=1;
    }

    private static EditableArmorMesh sliceControls(PolyShape edit, EditableArmorMesh welded, Vec3 min, double guideTolerance,
                                                    Set<PolyShape.Vertex> loose) {
        List<Vec3> points = new ArrayList<>();
        List<Integer> kinds = new ArrayList<>();
        Map<Integer, Integer> ids = new LinkedHashMap<>();
        var kept = new HashSet<Integer>();
        for (var v : edit.vertices()) {
            var p = localPoint(v.position(),min);
            ids.put(v.id(),points.size());
            if (loose.contains(v) && insideCell(p)) kept.add(points.size());
            points.add(p);
            kinds.add(EditableArmorMesh.controlKind(v.type()));
        }
        var guides = new ArrayList<>(edit.connections().stream().filter(e -> edit.isDrawnEdge(e.source(),e.target()))
            .map(e -> new EditableArmorMesh.Edge(ids.get(e.source()),ids.get(e.target()))).toList());
        retainClippedGuides(welded,points,kinds,guides,guideTolerance);
        return controlsOnSurface(welded, points, kinds, guides, kept::contains);
    }

    private static void retainClippedGuides(EditableArmorMesh mesh, List<Vec3> points, List<Integer> kinds,
                                          List<EditableArmorMesh.Edge> guides) {
        retainClippedGuides(mesh,points,kinds,guides,EPS);
    }

    private static void retainClippedGuides(EditableArmorMesh mesh, List<Vec3> points, List<Integer> kinds,
                                          List<EditableArmorMesh.Edge> guides,double tolerance) {
        if (guides.isEmpty()) return;
        var cuts=List.copyOf(guides);
        var pointIds=new LinkedHashMap<Position,Integer>();
        for (int i=0;i<points.size();i++) pointIds.putIfAbsent(new Position(points.get(i)),i);
        var edges=new LinkedHashSet<EditableArmorMesh.Edge>();
        for (var triangle : mesh.triangles()) {
            int[] ids=triangle.indices();
            for (int i=0;i<3;i++) edges.add(new EditableArmorMesh.Edge(ids[i],ids[(i+1)%3]));
        }
        for (var edge : edges) {
            var a=mesh.vertices().get(edge.a());var b=mesh.vertices().get(edge.b());
            for (var cut : cuts) {
                var start=points.get(cut.a());var end=points.get(cut.b());
                if (!onCut(a,start,end,tolerance) || !onCut(b,start,end,tolerance)) continue;
                int first=clippedCutPoint(a,pointIds,points,kinds);
                int last=clippedCutPoint(b,pointIds,points,kinds);
                if (first!=last) guides.add(new EditableArmorMesh.Edge(first,last));
            }
        }
    }

    static boolean onCut(Vec3 point,Vec3 start,Vec3 end) {
        return onCut(point,start,end,EPS);
    }

    private static boolean onCut(Vec3 point,Vec3 start,Vec3 end,double tolerance) {
        var axis=end.subtract(start);
        double length=axis.lengthSqr();
        if (length<1e-18) return false;
        var delta=point.subtract(start);
        double along=delta.dot(axis)/length;
        return delta.distanceToSqr(axis.scale(Math.clamp(along,0,1)))<=tolerance*tolerance;
    }

    private static int clippedCutPoint(Vec3 point,Map<Position,Integer> ids,List<Vec3> points,List<Integer> kinds) {
        return ids.computeIfAbsent(new Position(point),key -> {
            int index=points.size();
            points.add(point);
            kinds.add(EditableArmorMesh.CUT_KIND);
            return index;
        });
    }

    private static EditableArmorMesh controlsOnSurface(EditableArmorMesh welded, List<Vec3> points,
                                                       List<Integer> kinds, List<EditableArmorMesh.Edge> links,
                                                       IntPredicate keepUnusedControl) {
        var actual = new LinkedHashMap<Position,Vec3>();
        for (var p : welded.vertices()) actual.put(new Position(p),p);
        var ids = new LinkedHashMap<Position,Integer>();
        var keptPoints = new ArrayList<Vec3>();
        var keptKinds = new ArrayList<Integer>();
        var remap = new LinkedHashMap<Integer,Integer>();
        for (int i = 0; i < points.size(); i++) {
            var key = new Position(points.get(i));
            Vec3 p = actual.get(key);
            int kind = Math.max(0,kinds.get(i));
            if (p==null) {
                if (kind==EditableArmorMesh.CUT_KIND || !keepUnusedControl.test(i)) continue;
                p=points.get(i);
            }
            Integer id = ids.get(key);
            if (id == null) {
                id = keptPoints.size();
                ids.put(key,id);
                keptPoints.add(p);
                keptKinds.add(kind);
            } else if (kind == 1 || keptKinds.get(id)==EditableArmorMesh.CUT_KIND) {
                keptKinds.set(id,kind);
            }
            remap.put(i,id);
        }
        var keptLinks = new LinkedHashSet<EditableArmorMesh.Edge>();
        for (var link : links) {
            Integer a = remap.get(link.a()), b = remap.get(link.b());
            if (a != null && b != null && !a.equals(b)) keptLinks.add(new EditableArmorMesh.Edge(a,b));
        }
        return new EditableArmorMesh(keptPoints,List.of(),keptKinds,List.copyOf(keptLinks));
    }

    static double pixel(double blockCoordinate) {
        // Both sides of a grid cut must round a half-tick the same way.
        return Math.floor(blockCoordinate * ArmorGroupGridClip.BLOCK_TICKS + .5 + 1e-8) / Polyhedron.PIXEL_SCALE;
    }

    private static EditableArmorMesh rounded(EditableArmorMesh mesh,double size) {
        // Weld in the final pixel lattice as well as in the floating-point mesh.
        var points = mesh.vertices().stream()
            .map(p -> new Vec3(pixel(p.x*size),pixel(p.y*size),pixel(p.z*size)).scale(1/(16*size))).toList();
        var index = new LinkedHashMap<Vec3,Integer>();
        var kinds = new ArrayList<Integer>();
        int[] remap = new int[points.size()];
        for (int i = 0; i < remap.length; i++) {
            var p = points.get(i);
            Integer id = index.get(p);
            if (id == null) {
                id = index.size();
                index.put(p,id);
                kinds.add(mesh.kinds().get(i));
            } else if (mesh.kinds().get(i)==1 || kinds.get(id)==EditableArmorMesh.CUT_KIND) {
                kinds.set(id,mesh.kinds().get(i));
            }
            remap[i] = id;
        }
        var triangles = new ArrayList<EditableArmorMesh.Triangle>();
        var unique = new HashSet<Polyhedron.Triangle>();
        for (var t : mesh.triangles()) {
            int a = remap[t.a()], b = remap[t.b()], c = remap[t.c()];
            if (a != b && b != c && a != c && unique.add(FaceAppearance.key(new Polyhedron.Triangle(a,b,c))))
                triangles.add(new EditableArmorMesh.Triangle(a,b,c));
        }
        var guides = mesh.guides().stream().map(e -> new EditableArmorMesh.Edge(remap[e.a()],remap[e.b()]))
            .filter(e -> e.a() != e.b()).distinct().toList();
        return new EditableArmorMesh(List.copyOf(index.keySet()),triangles,kinds,guides,Map.of(),
            mesh.materials().reindex(i -> remap[i]));
    }

    private static PolyShape shape(EditableArmorMesh mesh, ShapeBounds bounds, double size) {
        if (exceedsVertexCapacity(mesh, bounds) || mesh.triangles().size() > bounds.maxTriangles()
                || mesh.guides().size() > bounds.maxLinks())
            throw invalid(bounds.multiBlock() ? "multi_complex" : "multi_cell_limit");
        var builder = PolyShape.builder(bounds);
        for (int i = 0; i < mesh.vertices().size(); i++) {
            Vec3 p = mesh.vertices().get(i).scale(size);
            builder.addVertex(EditableArmorMesh.controlType(mesh.kinds().get(i)),
                bounds.point(pixel(p.x),pixel(p.y),pixel(p.z)));
        }
        builder.meshFaces(mesh.triangles().stream().map(t -> new Polyhedron.Triangle(t.a(),t.b(),t.c())).toList());
        mesh.appearances().forEach(builder::paint);
        var existing = new HashSet<EditableArmorMesh.Edge>();
        for (var t : mesh.triangles()) {
            existing.add(new EditableArmorMesh.Edge(t.a(),t.b()));
            existing.add(new EditableArmorMesh.Edge(t.b(),t.c()));
            existing.add(new EditableArmorMesh.Edge(t.c(),t.a()));
        }
        for (var guide : mesh.guides()) if (existing.contains(guide)) builder.guide(guide.a(),guide.b());
        return builder.build();
    }

    private static boolean exceedsVertexCapacity(EditableArmorMesh mesh, ShapeBounds bounds) {
        return mesh.vertices().size() > bounds.maxMeshPoints()
            || mesh.vertices().size() > bounds.maxPoints() && mesh.editableVertexCount() > bounds.maxPoints();
    }

    private static void requireFaceBudget(ArmorMesh mesh) {
        if (mesh.faces().size() > MAX_CSG_FACES) throw invalid("multi_complex");
    }

    private static IllegalArgumentException invalid(String reason) { return new IllegalArgumentException(reason); }
}
