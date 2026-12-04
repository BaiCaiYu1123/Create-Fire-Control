package com.hooya.stabilizedturret.content.armor;

import com.hooya.stabilizedturret.copypoly.api.PolyShape;
import com.hooya.stabilizedturret.copypoly.TextureConnections;
import com.hooya.stabilizedturret.copypoly.geometry.Polyhedron;
import com.hooya.stabilizedturret.copypoly.geometry.ShapeBounds;
import com.hooya.stabilizedturret.copypoly.geometry.VertexEditing;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class ArmorGroupGeometryTest {
    private static ArmorGroupGeometry.Cell cube(BlockPos offset) {
        var cube = Polyhedron.CUBE;
        return new ArmorGroupGeometry.Cell(offset,ArmorMesh.of(cube),EditableArmorMesh.reference(PolyShape.fromGeometry(cube)));
    }

    @Test void confirmedOpenSurfaceRetainsItsMissingFacesAndControlsInGroupDraft() {
        var source = PolyShape.fromGeometry(Polyhedron.CUBE).editableMesh();
        var faces = new ArrayList<>(source.baseFaces());
        faces.removeLast();
        var open = source.toBuilder().meshFaces(faces).build();
        var cell = new ArmorGroupGeometry.Cell(BlockPos.ZERO, ArmorMesh.of(open.uncheckedGeometry()),
            EditableArmorMesh.reference(open), true);
        var bounds = new ShapeBounds(32,16,16);
        var joined = assertDoesNotThrow(() -> ArmorGroupGeometry.join(bounds, List.of(cell, cube(BlockPos.ZERO.east()))));
        assertEquals(faces.size() + Polyhedron.CUBE.triangles().size(), joined.baseFaces().size());
        for (var vertex : open.vertices()) assertTrue(joined.vertices().stream().anyMatch(v -> v.position().equals(vertex.position())));
        assertEquals(joined, PolyShape.fromPacked(joined.packed(), bounds));
        assertDoesNotThrow(joined::previewGeometry);
        assertThrows(IllegalArgumentException.class, joined::compile);
    }

    @Test void confirmedOverlappingFacesAreKeptForThePlayerToRepair() {
        var source = PolyShape.fromGeometry(Polyhedron.CUBE).editableMesh();
        var faces = new ArrayList<>(source.baseFaces());
        faces.add(faces.getFirst());
        var overlap = source.toBuilder().meshFaces(faces).build();
        var cell = new ArmorGroupGeometry.Cell(BlockPos.ZERO, ArmorMesh.of(overlap.uncheckedGeometry()),
            EditableArmorMesh.reference(overlap), true);
        var joined = assertDoesNotThrow(() -> ArmorGroupGeometry.join(new ShapeBounds(32,16,16),
            List.of(cell, cube(BlockPos.ZERO.east()))));
        assertEquals(faces.size() + Polyhedron.CUBE.triangles().size(), joined.baseFaces().size());
        assertDoesNotThrow(joined::previewGeometry);
    }

    @Test void oppositelyWoundFlatPanelsCanBeEditedAsOneGroup() {
        var builder = PolyShape.builder();
        for (var p : List.of(new Polyhedron.Point(0,0,8),new Polyhedron.Point(16,0,8),
                new Polyhedron.Point(16,16,8),new Polyhedron.Point(0,16,8)))
            builder.addVertex(com.hooya.stabilizedturret.copypoly.api.VertexType.NORMAL,p);
        builder.meshFaces(List.of(new Polyhedron.Triangle(0,1,2),new Polyhedron.Triangle(0,3,2)));
        var panel = builder.build();
        var cells = IntStream.range(0,3).mapToObj(x -> new ArmorGroupGeometry.Cell(new BlockPos(x,0,0),
            ArmorMesh.of(panel.uncheckedGeometry()),EditableArmorMesh.reference(panel),true)).toList();
        var joined = assertDoesNotThrow(() -> ArmorGroupGeometry.join(new ShapeBounds(48,16,16),cells));
        assertEquals(6,joined.baseFaces().size());
        assertTrue(joined.vertices().stream().allMatch(v -> v.position().z() == 8));
        assertTrue(joined.vertices().stream().anyMatch(v -> v.position().x() == 48));
        assertDoesNotThrow(joined::previewGeometry);
    }

    @Test void missingMiddleControlsAreReconstructedFromTheLongSlope() {
        var offsets = List.of(new BlockPos(1,0,0),new BlockPos(2,0,0),BlockPos.ZERO);
        var bounds = new ShapeBounds(48,16,16);
        var joined = ArmorGroupGeometry.join(bounds,offsets.stream().map(ArmorGroupGeometryTest::cube).toList());
        var middle = joined.vertices().stream().filter(v -> v.position().x() > 0 && v.position().x() < 48).map(PolyShape.Vertex::id).toList();
        assertFalse(middle.isEmpty());
        var dissolved = joined.toBuilder().dissolveVertices(middle).build();
        assertEquals(8,dissolved.vertices().size());
        var slope = dissolved.transformPositions(p -> p.x() == 0 && p.y() == 16 ? bounds.withAxis(p,1,4.124) : p);
        assertEquals(slope,PolyShape.fromPacked(slope.packed(),bounds));
        var cuts = ArmorGroupGeometry.cut(slope,offsets);
        for (var cut : cuts.values()) cut.document().compile();

        var first = cuts.get(offsets.get(2)).document().compile().geometry();
        var center = cuts.get(offsets.get(0)).document().compile().geometry();
        var last = cuts.get(offsets.get(1)).document().compile().geometry();
        assertTrue(first.points().contains(new Polyhedron.Point(16,8.083,0)));
        assertTrue(center.points().contains(new Polyhedron.Point(0,8.083,0)));
        assertTrue(center.points().contains(new Polyhedron.Point(16,12.041,16)));
        assertTrue(last.points().contains(new Polyhedron.Point(0,12.041,16)));
        assertSame(center,Polyhedron.fromPacked(center.packed(),center.packedTriangles()));

        var firstSurface = TextureConnections.surface(first,null);
        var centerSurface = TextureConnections.surface(center,null);
        var lastSurface = TextureConnections.surface(last,null);
        for (var patch : centerSurface.patches()) {
            if (patch.direction()!=Direction.UP) continue;
            if (patch.touches(Direction.WEST)) assertTrue(centerSurface.join(patch,Direction.WEST,Direction.UP,firstSurface).complete());
            if (patch.touches(Direction.EAST)) assertTrue(centerSurface.join(patch,Direction.EAST,Direction.UP,lastSurface).complete());
        }

        var reopened = new ArrayList<ArmorGroupGeometry.Cell>();
        for (var offset : offsets) {
            var doc = cuts.get(offset).document();
            reopened.add(new ArmorGroupGeometry.Cell(offset,ArmorMesh.of(doc.compile().geometry()),EditableArmorMesh.reference(doc)));
        }
        assertTrue(ArmorGroupGeometry.join(bounds,reopened).compile().geometry().contains(24,9,8));
    }

    @Test void rampCanTaperToGroundWithoutDroppingTheFirstBlock() {
        var offsets = List.of(BlockPos.ZERO, new BlockPos(1,0,0),new BlockPos(2,0,0));
        var bounds = new ShapeBounds(48,16,16);
        var joined = ArmorGroupGeometry.join(bounds,offsets.stream().map(ArmorGroupGeometryTest::cube).toList());
        var seams = joined.vertices().stream().filter(v -> v.position().x() > 0 && v.position().x() < 48).map(PolyShape.Vertex::id).toList();
        var hull = joined.toBuilder().dissolveVertices(seams).build();
        var wedge = hull.transformPositions(p -> p.x()==0 ? bounds.withAxis(p,1,0) : p);
        var slices = ArmorGroupGeometry.cut(wedge,offsets);
        assertEquals(3,slices.size());
        assertTrue(slices.get(BlockPos.ZERO).document().compile().geometry().contains(8,2,8));
        assertFalse(slices.get(BlockPos.ZERO).document().compile().geometry().contains(8,4,8));
    }

    @Test void automaticSimplificationClearsOnlyGridSeamControls() {
        var offsets = List.of(BlockPos.ZERO, new BlockPos(1,0,0),new BlockPos(2,0,0));
        var joined = ArmorGroupGeometry.join(new ShapeBounds(48,16,16),offsets.stream().map(ArmorGroupGeometryTest::cube).toList());
        assertTrue(joined.vertices().size()>8);
        var simplified = joined.simplifyVertices();
        assertEquals(8,simplified.vertices().size());
        var slices = ArmorGroupGeometry.cut(simplified,offsets);
        for (var slice : slices.values()) assertEquals(1,slice.mesh().mesh().volume(),1e-9);
    }

    @Test void maximumLengthGroupCanBeJoinedEditedAndCut() {
        int limit = ShapeBounds.MAX_BLOCK_SPAN;
        var offsets = IntStream.range(0, limit).mapToObj(BlockPos.ZERO::east).toList();
        var bounds = new ShapeBounds(limit * 16, 16, 16);
        var middleFirst = new ArrayList<>(offsets);
        java.util.Collections.rotate(middleFirst,limit/2);
        var joined = ArmorGroupGeometry.join(bounds, middleFirst.stream().map(ArmorGroupGeometryTest::cube).toList());
        assertEquals(joined, PolyShape.fromPacked(joined.packed(), bounds));
        var controls = joined.toBuilder();
        for (int i = joined.vertices().size(); i < ShapeBounds.MAX_GROUP_POINTS; i++) {
            controls.addNormalVertex(i, 8, 8);
        }
        var full = controls.build();
        assertEquals(full, PolyShape.fromPacked(full.packed(), bounds));
        var edit = joined.simplifyVertices().transformPositions(p -> p.y() == 16 ? bounds.withAxis(p, 1, 12) : p);
        var slices = ArmorGroupGeometry.cut(edit, offsets);
        assertEquals(Set.copyOf(offsets), slices.keySet());
        for (var slice : slices.values()) {
            assertEquals(.75, slice.mesh().mesh().volume(), 1e-9);
            slice.document().compile();
        }
    }

    @Test void emptyMiddleCellIsOmittedEvenWhenBothNeighborsTouchItsFaces() {
        var middle = BlockPos.ZERO.east();
        var right = middle.east();
        var offsets = List.of(middle, right, BlockPos.ZERO);
        var bounds = new ShapeBounds(48,16,16);
        var draft = ArmorGroupGeometry.join(bounds,List.of(cube(BlockPos.ZERO),cube(right)));
        var slices = ArmorGroupGeometry.cut(draft,offsets);
        assertEquals(Set.of(BlockPos.ZERO,right),slices.keySet());
        for (var slice : slices.values()) assertEquals(1,slice.mesh().mesh().volume(),1e-9);
    }

    @Test void aThinSliceIsKeptAndOutsideVolumeIsStillRejected() {
        var right = BlockPos.ZERO.east();
        var bounds = new ShapeBounds(48,16,16);
        var points = new ArrayList<Polyhedron.Point>();
        for (double x : new double[]{0,16.001}) for (int y : new int[]{0,16}) for (int z : new int[]{0,16})
            points.add(bounds.point(x,y,z));
        var draft = PolyShape.fromGeometry(Polyhedron.of(points,bounds));
        var kept = ArmorGroupGeometry.cut(draft,List.of(right.east(),right,BlockPos.ZERO));
        assertEquals(Set.of(BlockPos.ZERO,right),kept.keySet());
        assertEquals(.001/16,kept.get(right).mesh().mesh().volume(),1e-9);
        assertEquals("multi_outside",assertThrows(IllegalArgumentException.class,
                () -> ArmorGroupGeometry.cut(draft,List.of(BlockPos.ZERO,right.east()))).getMessage());
    }

    @Test void damagedMeshSimplifiesASplitCrease() {
        var original=EditableArmorMesh.from(ArmorMesh.of(Polyhedron.CUBE));
        var withExtra=original.split(original.edges().getFirst());
        var simplified=withExtra.simplifyVertices();
        assertEquals(original.vertices(),simplified.vertices());
        assertEquals(original.mesh().volume(),simplified.mesh().volume(),1e-9);
    }

    @Test void concaveLayoutsKeepEmptyCells() {
        var offsets = List.of(BlockPos.ZERO,new BlockPos(1,0,0),new BlockPos(0,0,1));
        var bounds = new ShapeBounds(32,16,32);
        var joined = ArmorGroupGeometry.join(bounds,offsets.stream().map(ArmorGroupGeometryTest::cube).toList());
        assertFalse(joined.compile().geometry().contains(24,8,24));
        assertEquals(3,ArmorGroupGeometry.cut(joined,offsets).size());

        var corners = new ArrayList<Polyhedron.Point>();
        for (int x : new int[]{0,32}) for (int y : new int[]{0,16}) for (int z : new int[]{0,32}) corners.add(bounds.point(x,y,z));
        var overflow = PolyShape.fromGeometry(Polyhedron.of(corners,bounds));
        assertEquals("multi_outside",assertThrows(IllegalArgumentException.class,() -> ArmorGroupGeometry.cut(overflow,offsets)).getMessage());
    }

    @Test void ringStaysOpenThroughTheMiddle() {
        var offsets = new ArrayList<BlockPos>();
        for (int x=0;x<3;x++) for (int z=0;z<3;z++) if (x!=1 || z!=1) offsets.add(new BlockPos(x,0,z));
        var joined = ArmorGroupGeometry.join(new ShapeBounds(48,16,48),offsets.stream().map(ArmorGroupGeometryTest::cube).toList());
        assertFalse(joined.compile().geometry().contains(24,8,24));
        assertEquals(8,ArmorGroupGeometry.cut(joined,offsets).size());
    }

    @Test void coordinateCodecsAndShiftRetainThreeDecimals() {
        var builder = PolyShape.fromGeometry(Polyhedron.CUBE).toBuilder();
        builder.moveVertex(0,.125,.002,.003);
        var shape = builder.build();
        assertEquals(shape,PolyShape.fromPacked(shape.packed()));
        var points = List.of(new Polyhedron.Point(.123,1,1),new Polyhedron.Point(4.789,1,1));
        assertEquals(.223,VertexEditing.translate(points,0,.125,true).getFirst().x(),0);
        assertEquals(5.789,VertexEditing.translate(points,0,.999,false).getLast().x(),0);
        assertEquals("4.789",VertexEditing.format(4.789));
    }
}
