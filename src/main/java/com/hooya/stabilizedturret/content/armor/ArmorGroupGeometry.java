package com.hooya.stabilizedturret.content.armor;

import com.hooya.stabilizedturret.copypoly.api.PolyShape;
import com.hooya.stabilizedturret.copypoly.api.VertexType;
import com.hooya.stabilizedturret.copypoly.geometry.Polyhedron;
import com.hooya.stabilizedturret.copypoly.geometry.ShapeBounds;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Joins the occupied cell solids and cuts an edited solid back along their original grid. */
public final class ArmorGroupGeometry {
    private static final int MAX_CSG_FACES = 4096;
    private static final int MAX_SOLID_INPUT_FACES = 16384;
    private static final int MERGE_CUBES_FROM = 128;
    private static final double EPS = 1e-8;
    private static final double EMPTY_VOLUME_EPS = 1e-12;

    public record Cell(BlockPos offset, ArmorMesh mesh, EditableArmorMesh controls, boolean surfaceOnly) {
        public Cell(BlockPos offset, ArmorMesh mesh, EditableArmorMesh controls) {
            this(offset, mesh, controls, false);
        }
    }
    public record Slice(EditableArmorMesh mesh) {
        public PolyShape document() {
            return shape(mesh, ShapeBounds.BLOCK, 1);
        }
    }

    private record Position(long x, long y, long z) {
        Position(Vec3 p) { this(Math.round(p.x * 1e8), Math.round(p.y * 1e8), Math.round(p.z * 1e8)); }
    }

    private ArmorGroupGeometry() {}

    public static PolyShape join(ShapeBounds bounds, List<Cell> cells) {
        if (!bounds.multiBlock() || cells.isEmpty()) throw invalid("multi_single");
        boolean surfaceOnly = cells.stream().anyMatch(Cell::surfaceOnly);
        if (surfaceOnly && cells.stream().mapToLong(cell -> cell.mesh.faces().size()).sum() > MAX_CSG_FACES)
            throw invalid("multi_complex");
        if (surfaceOnly) return joinSurfaces(bounds, cells);

        var meshes = new ArrayList<ArmorMesh>();
        var cubes = new LinkedHashSet<BlockPos>();
        var points = new ArrayList<Vec3>();
        var kinds = new ArrayList<Integer>();
        var links = new ArrayList<EditableArmorMesh.Edge>();
        double size = Math.max(bounds.x(), Math.max(bounds.y(), bounds.z())) / 16.0;
        for (var cell : cells) {
            Vec3 offset = Vec3.atLowerCornerOf(cell.offset);
            if (cells.size() >= MERGE_CUBES_FROM && isOrdinaryCube(cell)) cubes.add(cell.offset);
            else meshes.add(cell.mesh.transform(p -> p.add(offset)));
            int first = points.size();
            for (var p : cell.controls.vertices()) points.add(p.add(offset).scale(1 / size));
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
        var reference = controlsOnSurface(welded, points, kinds, links);
        var compact = ArmorMeshSimplifier.compact(welded, reference);
        PolyShape result = shape(compact, bounds, size);
        try {
            result.compile();
            return result;
        } catch (IllegalArgumentException unfinished) {
            // Union/rounding can leave an open seam. Keep the original surfaces available for repair.
            return joinSurfaces(bounds, cells);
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
        var welded = EditableArmorMesh.triangulated(new ArmorMesh(List.copyOf(faces)));
        var reference = controlsOnSurface(welded, points, kinds, links);
        return shape(ArmorMeshSimplifier.compact(welded, reference), bounds, size);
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
        var compiled = edit.compile().geometry();
        ArmorMesh solid = ArmorMesh.of(compiled);
        var cutter = new ArmorMesh.CellCutter(solid);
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
            var welded = EditableArmorMesh.triangulated(local);
            var reference = sliceControls(edit, welded, min);
            var compact = ArmorMeshSimplifier.compact(welded, reference);
            var slice = rounded(compact);
            slice.validate();
            result.put(offset.immutable(), new Slice(slice));
        }
        double volume = solid.signedVolume();
        if (result.isEmpty() || Math.abs(covered - volume) > EPS * Math.max(8, offsets.size()))
            throw invalid("multi_outside");
        return Map.copyOf(result);
    }

    /** Keep the saved layout available for aligning and editing an unfinished blueprint. */
    public static List<BlockPos> blueprintCells(PolyShape draft, List<BlockPos> layout) {
        try {
            var slices = cut(draft, layout);
            return layout.stream().filter(slices::containsKey).toList();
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
        return ArmorGroupSurface.surfaceCell(draft, draft.previewGeometry(), offset);
    }

    public static PolyShape singleDocument(EditableArmorMesh mesh) {
        return shape(rounded(mesh), ShapeBounds.BLOCK, 1);
    }

    private static EditableArmorMesh sliceControls(PolyShape edit, EditableArmorMesh welded, Vec3 min) {
        List<Vec3> points = new ArrayList<>();
        List<Integer> kinds = new ArrayList<>();
        Map<Integer, Integer> ids = new LinkedHashMap<>();
        for (var v : edit.vertices()) {
            Vec3 p = new Vec3(v.position().x()/16,v.position().y()/16,v.position().z()/16).subtract(min);
            ids.put(v.id(),points.size());
            points.add(p);
            kinds.add(v.type() == VertexType.CUSTOM ? 1 : 0);
        }
        var guides = edit.connections().stream().filter(e -> edit.isDrawnEdge(e.source(),e.target()))
            .map(e -> new EditableArmorMesh.Edge(ids.get(e.source()),ids.get(e.target()))).toList();
        return controlsOnSurface(welded, points, kinds, guides);
    }

    private static EditableArmorMesh controlsOnSurface(EditableArmorMesh welded, List<Vec3> points,
                                                       List<Integer> kinds, List<EditableArmorMesh.Edge> links) {
        var actual = new LinkedHashMap<Position,Vec3>();
        for (var p : welded.vertices()) actual.put(new Position(p),p);
        var ids = new LinkedHashMap<Position,Integer>();
        var keptPoints = new ArrayList<Vec3>();
        var keptKinds = new ArrayList<Integer>();
        var remap = new LinkedHashMap<Integer,Integer>();
        for (int i = 0; i < points.size(); i++) {
            var key = new Position(points.get(i));
            Vec3 p = actual.get(key);
            if (p == null) continue;
            Integer id = ids.get(key);
            int kind = Math.max(0,kinds.get(i));
            if (id == null) {
                id = keptPoints.size();
                ids.put(key,id);
                keptPoints.add(p);
                keptKinds.add(kind);
            } else if (kind == 1) {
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

    private static double pixel(double blockCoordinate) {
        // Both sides of a grid cut must round a half-tick the same way.
        return Math.floor(blockCoordinate * 16000 + .5 + 1e-8) / 1000.0;
    }

    private static EditableArmorMesh rounded(EditableArmorMesh mesh) {
        var points = mesh.vertices().stream().map(p -> new Vec3(pixel(p.x)/16, pixel(p.y)/16, pixel(p.z)/16)).toList();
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
            } else if (mesh.kinds().get(i) == 1) {
                kinds.set(id,1);
            }
            remap[i] = id;
        }
        var triangles = new ArrayList<EditableArmorMesh.Triangle>();
        for (var t : mesh.triangles()) {
            int a = remap[t.a()], b = remap[t.b()], c = remap[t.c()];
            if (a != b && b != c && a != c) triangles.add(new EditableArmorMesh.Triangle(a,b,c));
        }
        var guides = mesh.guides().stream().map(e -> new EditableArmorMesh.Edge(remap[e.a()],remap[e.b()]))
            .filter(e -> e.a() != e.b()).distinct().toList();
        return new EditableArmorMesh(List.copyOf(index.keySet()),triangles,kinds,guides);
    }

    private static PolyShape shape(EditableArmorMesh mesh, ShapeBounds bounds, double size) {
        if (mesh.vertices().size() > bounds.maxPoints() || mesh.triangles().size() > bounds.maxTriangles()
                || mesh.guides().size() > bounds.maxLinks())
            throw invalid(bounds.multiBlock() ? "multi_complex" : "multi_cell_limit");
        var builder = PolyShape.builder(bounds);
        for (int i = 0; i < mesh.vertices().size(); i++) {
            Vec3 p = mesh.vertices().get(i).scale(size);
            builder.addVertex(mesh.kinds().get(i) == 1 ? VertexType.CUSTOM : VertexType.NORMAL,
                bounds.point(pixel(p.x),pixel(p.y),pixel(p.z)));
        }
        builder.meshFaces(mesh.triangles().stream().map(t -> new Polyhedron.Triangle(t.a(),t.b(),t.c())).toList());
        var existing = new HashSet<EditableArmorMesh.Edge>();
        for (var t : mesh.triangles()) {
            existing.add(new EditableArmorMesh.Edge(t.a(),t.b()));
            existing.add(new EditableArmorMesh.Edge(t.b(),t.c()));
            existing.add(new EditableArmorMesh.Edge(t.c(),t.a()));
        }
        for (var guide : mesh.guides()) if (existing.contains(guide)) builder.guide(guide.a(),guide.b());
        return builder.build();
    }

    private static void requireFaceBudget(ArmorMesh mesh) {
        if (mesh.faces().size() > MAX_CSG_FACES) throw invalid("multi_complex");
    }

    private static IllegalArgumentException invalid(String reason) { return new IllegalArgumentException(reason); }
}
