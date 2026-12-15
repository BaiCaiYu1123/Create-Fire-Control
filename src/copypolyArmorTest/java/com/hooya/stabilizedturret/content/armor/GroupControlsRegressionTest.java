package com.hooya.stabilizedturret.content.armor;

import com.hooya.stabilizedturret.copypoly.api.PolyShape;
import com.hooya.stabilizedturret.copypoly.geometry.Polyhedron;
import com.hooya.stabilizedturret.copypoly.geometry.ShapeBounds;
import net.minecraft.core.BlockPos;

import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class GroupControlsRegressionTest {
    @Test void generatedIntersectionsDoNotDisplaceEditableControls() {
        var cells = List.of(BlockPos.ZERO, BlockPos.ZERO.east());
        var bounds = new ShapeBounds(32, 16, 16);
        var cube = PolyShape.fromGeometry(Polyhedron.CUBE);
        var joined = ArmorGroupGeometry.join(bounds, cells.stream().map(p ->
            new ArmorGroupGeometry.Cell(p, ArmorMesh.of(Polyhedron.CUBE), EditableArmorMesh.reference(cube))).toList());
        var simplified = joined.simplifyVertices();
        var sliced = ArmorGroupGeometry.cut(simplified, cells).get(BlockPos.ZERO).document();
        var boundary = sliced.vertices().stream().filter(v -> v.position().x() == 16).map(PolyShape.Vertex::type).toList();
        var builder = simplified.toBuilder();
        for (int i = 0; i < 252; i++) builder.addCustomVertex(4, 6, 1 + i * .001);
        var full = builder.build();
        assertEquals(4,boundary.size());
        assertTrue(boundary.stream().allMatch(type -> type.editable()));
        assertTrue(ArmorGroupVertexLimits.fitsCells(full));
        var left=ArmorGroupGeometry.cut(full,cells).get(BlockPos.ZERO).document();
        assertEquals(256,left.editableVertexCount());
        assertEquals(4,left.vertices().stream().filter(v -> !v.type().editable()).count());
        assertEquals(252,ArmorGroupGeometry.looseControls(left).size());
        assertEquals(left,PolyShape.fromPacked(left.packed()));
        builder.addCustomVertex(4,6,2);
        assertFalse(ArmorGroupVertexLimits.fitsCells(builder.build()));
        assertThrows(IllegalArgumentException.class,() -> ArmorGroupGeometry.cut(builder.build(),cells));
    }

    @Test void blueprintRetainsCellsContainingOnlyLoosePointsAndDropsEmptyCells() {
        var bounds = new ShapeBounds(48,16,16);
        var cells = List.of(BlockPos.ZERO,BlockPos.ZERO.east(),BlockPos.ZERO.east(2));
        var cube=PolyShape.fromGeometry(Polyhedron.CUBE);
        var draft = PolyShape.builder(bounds);
        for (var vertex : cube.vertices()) draft.addVertex(vertex.type(), vertex.position());
        draft.addCustomVertex(24, 8, 8);
        var original = draft.meshFaces(cube.surfaceTriangles()).build();
        var saved = PolyShape.fromPacked(original.packed(), bounds);
        var layout = ArmorGroupGeometry.blueprintCells(saved, cells);
        assertEquals(cells.subList(0,2),layout);
        assertEquals(1,ArmorGroupGeometry.cut(saved,layout).size());
        var controls=ArmorGroupGeometry.cellControls(ArmorGroupGeometry.looseControls(saved),layout.getLast());
        assertEquals(new Polyhedron.Point(8,8,8),controls.vertex(0).position());
    }
}
