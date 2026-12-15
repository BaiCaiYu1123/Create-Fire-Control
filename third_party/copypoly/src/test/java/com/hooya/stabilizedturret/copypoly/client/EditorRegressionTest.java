// SPDX-License-Identifier: MIT
package com.hooya.stabilizedturret.copypoly.client;

import com.hooya.stabilizedturret.copypoly.api.*;
import com.hooya.stabilizedturret.copypoly.api.SurfaceMaterials.*;
import com.hooya.stabilizedturret.copypoly.api.FaceAppearance.Uv;
import com.hooya.stabilizedturret.copypoly.geometry.*;
import com.hooya.stabilizedturret.copypoly.geometry.Polyhedron.Triangle;
import java.util.*;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class EditorRegressionTest {
    private static final FaceAppearance STYLE = new FaceAppearance(ResourceLocation.parse("minecraft:stone"),
        new Uv(2, 2), new Uv(11, 3), new Uv(4, 12));
    private static final FaceAppearance DEFAULT = new FaceAppearance(null, new Uv(0, 0), new Uv(16, 0), new Uv(0, 16));
    private static final PolyShape CUBE = PolyShape.fromGeometry(Polyhedron.CUBE);

    private static PolyShape paint(PolyShape shape, List<Triangle> faces) {
        var paints = faces.stream().map(face -> new Paint(Tile.full(face), STYLE)).toList();
        return shape.withMaterials(new SurfaceMaterials(List.of(), paints));
    }

    private static List<Triangle> onPlane(PolyShape shape, int axis, double value) {
        return shape.surfaceTriangles().stream().filter(face -> Arrays.stream(face.indices())
            .allMatch(id -> shape.vertex(id).position().axis(axis) == value)).toList();
    }

    @Test
    void movingThroughDiagonalFlipOrCollapsedHullRestoresOriginalPaint() {
        var original = paint(CUBE, onPlane(CUBE, 0, 0));
        var moved = original.withPositions(Map.of(0, new Polyhedron.Point(8, 0, 0)));
        var restored = moved.withPositions(Map.of(0, original.vertex(0).position()));
        assertTrue(moved.compile().geometry().closed());
        assertFalse(moved.materials().paints().isEmpty());
        assertEquals(moved,PolyShape.fromPacked(moved.packed()));
        assertEquals(original.materials(),restored.materials());

        var b = PolyShape.builder();
        b.addNormalVertex(0, 0, 0);
        b.addNormalVertex(16, 0, 0);
        b.addNormalVertex(0, 16, 0);
        b.addNormalVertex(0, 0, 16);
        var face = new Triangle(0, 1, 2);
        var line = new Stroke(new UUID(0, 1), List.of(new Section(face, Point.A, Point.of(.5, .5))));
        var before = b.build().withMaterials(new SurfaceMaterials(List.of(line), List.of(new Paint(Tile.full(face), STYLE))));
        var after = before.withPositions(Map.of(3, before.vertex(0).position())).withPositions(Map.of(3, before.vertex(3).position()));
        assertEquals(before.materials(),after.materials());
    }

    private static EditorMaterialRegions regions(PolyShape shape) {
        return new EditorMaterialRegions(new PolyEditorTopology(shape), shape.materials().strokes());
    }

    @Test
    void faceSelectionFollowsIdsWhenHullOrderChanges() {
        var b = PolyShape.builder();
        b.addNormalVertex(1, 1, 1);
        b.addNormalVertex(1, 1, 15);
        b.addNormalVertex(1, 15, 1);
        b.addNormalVertex(15, 1, 1);
        var shape = b.build();
        int index = 1;
        var selection = regions(shape).patch(index);
        var before = FaceAppearance.key(shape.surfaceTriangles().get(index));
        var positions = new HashMap<Integer, Polyhedron.Point>();
        for (int id : before.indices()) {
            var p = shape.vertex(id).position();
            positions.put(id, shape.bounds().withAxis(p, 0, p.x() + 1));
        }
        var moved = shape.withPositions(positions);
        var next=regions(moved);
        var remapped=regions(shape).remapSelection(selection,next);
        assertNotEquals(selection,remapped);
        var deleted = next.wholeFaces(remapped).stream()
            .map(i -> FaceAppearance.key(moved.surfaceTriangles().get(i))).toList();
        assertEquals(List.of(before),deleted);
        assertTrue(next.remapSelection(remapped,regions(moved.editableMesh().toBuilder().clearMeshFaces().build())).isEmpty());
    }

    private static PolyShape splitTriangle() {
        var b = PolyShape.builder();
        b.addNormalVertex(0, 0, 0);
        b.addNormalVertex(16, 0, 0);
        b.addNormalVertex(0, 16, 0);
        b.addNormalVertex(8, 8, 0);
        return b.meshFaces(List.of(new Triangle(0, 1, 3), new Triangle(0, 3, 2))).build();
    }

    @Test
    void simplificationKeepsDenseDividersEditable() {
        var lines = new ArrayList<WorldStroke>();
        var normal = new Vec3(0, 0, 1);
        for (int i = 1; i <= 22; i++) {
            double k = i * .02;
            lines.add(new WorldStroke(new UUID(0, i), List.of(
                new WorldSection(new Vec3(0, k, 0), new Vec3(1 - k, k, 0), normal))));
            lines.add(new WorldStroke(new UUID(1, i), List.of(
                new WorldSection(new Vec3(k, 0, 0), new Vec3(k, 1 - k, 0), normal))));
        }
        var before = splitTriangle().withProjectedMaterials(lines, List.of(), Vec3.ZERO);
        var after = PolyShape.fromPacked(before.simplifyVertices().packed());
        assertEquals(before,after);
        assertEquals(552,regions(after).size());
        var dense=splitTriangle().simplifyVertices().withProjectedMaterials(lines,List.of(),Vec3.ZERO);
        assertTrue(regions(dense).overLimit());
        assertEquals(-1,regions(dense).hit(0,Vec3.ZERO));
        assertFalse(regions(dense.withMaterials(SurfaceMaterials.EMPTY)).overLimit());
    }

    @Test
    void flippingUvKeepsBothIslandsAfterSimplification() {
        var split = splitTriangle();
        var shape = PolyShape.fromPacked(paint(split, split.baseFaces()).simplifyVertices().packed());
        var chart = regions(shape).uvRegion(0, DEFAULT, shape.materials().paints());
        var edited = chart.controls().stream().map(p ->
            new Paint(p.tile(), p.appearance().map(q -> new Uv(16 - q.u(), q.v())))).toList();
        var flipped = chart.remap(edited);
        assertEquals(flipped,chart.transformUv(q -> new Uv(16-q.u(),q.v())));
        assertEquals(1,shape.baseFaces().size());
        assertEquals(2,chart.controls().size());
        assertEquals(2,flipped.size());
        assertEquals(new Uv(14,2),flipped.getFirst().appearance().first());
        assertEquals(chart.visible(),flipped.stream().map(p ->
            new Paint(p.tile(),p.appearance().map(q -> new Uv(16-q.u(),q.v())))).toList());
    }

    @Test
    void rotatingOverpaintPreservesBothMappingsAndLayerCount() {
        var shape=splitTriangle();
        var face=FaceAppearance.key(shape.baseFaces().getFirst());
        var corner=new Tile(face,Point.A,Point.of(.25,0),Point.of(0,.25));
        var paint=List.of(new Paint(Tile.full(face),DEFAULT),new Paint(corner,STYLE));
        var chart=regions(shape).uvRegion(0,DEFAULT,paint);
        var rotated=chart.transformUv(p -> new Uv(16-p.v(),p.u()));
        assertEquals(2,rotated.size());
        assertEquals(corner,rotated.getLast().tile());
        assertEquals(new Uv(13,11),rotated.getLast().appearance().second());
        assertEquals(paint,regions(shape).uvRegion(0,DEFAULT,rotated).transformUv(p -> new Uv(p.v(),16-p.u())));
    }

    @Test
    void dissolvingAnEdgePointPreservesLegacyUv() {
        var b = CUBE.editableMesh().toBuilder();
        int midpoint = b.splitSurfaceEdge(0, 1, .5, new Polyhedron.Point(0, 0, 8));
        var split = b.build();
        var adjacent = split.baseFaces().stream().filter(t -> t.uses(midpoint)).findFirst().orElseThrow();
        var painted = split.toBuilder().paint(adjacent, STYLE).build();
        var result = painted.toBuilder().dissolveVertices(List.of(midpoint)).build();
        assertTrue(RegionVertexRemoval.sameSurface(painted.compile().geometry(),result.compile().geometry()));
        assertEquals(1,result.appearanceSurfaces(Vec3.ZERO).size());
        var surface=result.appearanceSurfaces(Vec3.ZERO).getFirst();
        var old=painted.appearanceSurfaces(Vec3.ZERO).getFirst();
        assertEquals(old.appearance().first(),surface.uv(old.a()));
        assertEquals(old.appearance().second(),surface.uv(old.b()));
        assertEquals(old.appearance().third(),surface.uv(old.c()));
    }

    @Test
    void oneTickSheetDoesNotBleedOntoOppositeFace() {
        for (double height : new double[]{.001, .002}) {
            var shape = CUBE.transformPositions(p -> new Polyhedron.Point(p.x(), p.y() == 0 ? 0 : height, p.z()));
            var roof = paint(shape, onPlane(shape, 1, height));
            var projected = shape.withProjectedMaterials(List.of(), roof.appearanceSurfaces(Vec3.ZERO), Vec3.ZERO);
            var bottom = List.of(Vec3.ZERO, new Vec3(1, 0, 0), new Vec3(1, 0, 1), new Vec3(0, 0, 1));
            var fragments = FaceAppearance.partition(bottom, new Vec3(0, -1, 0), roof.appearanceSurfaces(Vec3.ZERO));
            assertEquals(2,projected.materials().paints().size());
            assertTrue(fragments.stream().noneMatch(f -> f.paint()!=null));
            assertNull(roof.appearanceSurfaces(Vec3.ZERO).getFirst().uv(Vec3.ZERO));
        }
    }

    @Test
    void automaticFaceCreationRejectsBothDiagonalsOfExistingWalls() {
        var cube = CUBE.editableMesh();
        for (int axis=0;axis<3;axis++) for (double value : new double[]{0,16}) {
            var selected=onPlane(cube,axis,value).stream().flatMapToInt(t -> Arrays.stream(t.indices()))
                .distinct().sorted().boxed().toList();
            var builder=cube.toBuilder();
            assertEquals("face_overlap",assertThrows(IllegalArgumentException.class,
                () -> builder.faceAutomatically(selected)).getMessage());
            assertEquals(cube,builder.build());
        }
    }

}
