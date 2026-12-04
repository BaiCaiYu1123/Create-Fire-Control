package com.hooya.stabilizedturret.content.armor;

import com.hooya.stabilizedturret.copypoly.api.PolyShape;
import com.hooya.stabilizedturret.copypoly.api.VertexType;
import com.hooya.stabilizedturret.copypoly.geometry.Polyhedron;
import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class MeshRepairTest {
    @Test void unfinishedPanelSimplifiesStraightEdgesWithoutClosingTheHole() {
        var draft = PolyShape.builder();
        int a = draft.addNormalVertex(0,8,0);
        int b = draft.addNormalVertex(8,8,0);
        int c = draft.addNormalVertex(16,8,0);
        int d = draft.addNormalVertex(8,8,16);
        draft.addNormalVertex(1,1,1);
        var shape = draft.meshFaces(List.of(new Polyhedron.Triangle(a,b,d),new Polyhedron.Triangle(b,c,d))).build();
        assertThrows(IllegalArgumentException.class,shape::compile);
        var reduced = shape.simplifyVertices();
        assertEquals(3,reduced.vertices().size());
        assertEquals(1,reduced.baseFaces().size());
        assertTrue(com.hooya.stabilizedturret.copypoly.geometry.RegionVertexRemoval.sameSurface(shape.draftSurface(),reduced.draftSurface()));
        assertThrows(IllegalArgumentException.class,reduced::compile);

        var edited = EditableArmorMesh.fromDocument(shape).simplifyVertices();
        assertEquals(3,edited.vertices().size());
        assertEquals(1,edited.triangles().size());
        assertThrows(IllegalArgumentException.class,edited::validate);
    }

    @Test void incompleteClipboardGraphsKeepTheirVerticesAndLinks() {
        var builder = PolyShape.builder();
        int a = builder.addNormalVertex(0,0,0);
        int b = builder.addCustomVertex(8,0,8);
        var draft = builder.build();
        var codec = com.hooya.stabilizedturret.copypoly.api.PolyShapeCodec.toText(draft);
        assertEquals(draft,com.hooya.stabilizedturret.copypoly.api.PolyShapeCodec.fromText(codec));
        builder.pasteConnection(b,a);
        var linked = builder.build();
        var vertices = com.hooya.stabilizedturret.copypoly.api.PolyShapeCodec.readVertices(
            com.hooya.stabilizedturret.copypoly.api.PolyShapeCodec.copyVertices(linked,List.of(a,b)));
        assertEquals(2,vertices.vertices().size());
        assertEquals(1,vertices.connections().size());
    }

    private static PolyShape base() { return PolyShape.fromGeometry(Polyhedron.CUBE).editableMesh(); }

    @Test void tJunctionIsSplitWithoutMovingAnyCoordinate() {
        var source = base();
        var builder = source.toBuilder();
        var edge = source.baseFaces().getFirst();
        int[] ids = edge.indices();
        var a = source.vertex(ids[0]).position();
        var b = source.vertex(ids[1]).position();
        int middle = builder.addVertex(VertexType.NORMAL,
            new Polyhedron.Point((a.x()+b.x())/2,(a.y()+b.y())/2,(a.z()+b.z())/2));
        var faces = new ArrayList<>(source.baseFaces());
        faces.removeFirst();
        faces.add(new Polyhedron.Triangle(ids[0],middle,ids[2]));
        faces.add(new Polyhedron.Triangle(middle,ids[1],ids[2]));
        var broken = builder.meshFaces(faces).build();
        assertThrows(IllegalArgumentException.class, broken::compile);
        var repaired = broken.repairForApply();
        assertDoesNotThrow(repaired::compile);
        assertEquals(broken.vertices(), repaired.vertices());
        assertTrue(repaired.compile().geometry().contains(8,8,8));
    }

    @Test void duplicateFaceIsRemovedAndTheOuterSurfaceStaysTheSame() {
        var source = base();
        var faces = new ArrayList<>(source.baseFaces());
        faces.add(faces.getFirst());
        var broken = source.toBuilder().meshFaces(faces).build();
        assertThrows(IllegalArgumentException.class, broken::compile);
        var repaired = broken.repairForApply();
        assertDoesNotThrow(repaired::compile);
        assertEquals(source.vertices(), repaired.vertices());
        assertEquals(source.compile().geometry().contains(1,8,8), repaired.compile().geometry().contains(1,8,8));
        assertEquals(source.compile().geometry().contains(15,8,8), repaired.compile().geometry().contains(15,8,8));
    }

    @Test void inconsistentWindingIsNormalizedWithoutChangingTheSurface() {
        var source = base();
        var faces = source.baseFaces().stream().map(Polyhedron.Triangle::reversed).toList();
        var broken = source.toBuilder().meshFaces(faces).build();
        var repaired = broken.repairForApply();
        assertDoesNotThrow(repaired::compile);
        assertEquals(source.vertices(), repaired.vertices());
        assertTrue(repaired.compile().geometry().contains(8,8,8));
    }

    @Test void overlappingDifferentTriangulationsOfOnePanelKeepTheSameCoverage() {
        var source=base();
        var panel=source.vertices().stream().filter(v->v.position().x()==0).map(PolyShape.Vertex::id).toList();
        var plane=source.baseFaces().stream().filter(t->panel.contains(t.a())&&panel.contains(t.b())&&panel.contains(t.c())).toList();
        var diagonal=panel.stream().filter(id->plane.stream().allMatch(t->t.uses(id))).toList();
        var other=panel.stream().filter(id->!diagonal.contains(id)).toList();
        var faces=new ArrayList<>(source.baseFaces());
        for(int id:diagonal)faces.add(new Polyhedron.Triangle(other.getFirst(),other.getLast(),id));
        var broken=source.toBuilder().meshFaces(faces).build();
        assertThrows(IllegalArgumentException.class,broken::compile);
        var repaired=broken.repairForApply();
        assertDoesNotThrow(repaired::compile);
        assertEquals(source.vertices(),repaired.vertices());
        assertEquals(source.compile().geometry().collisionBoxes(),repaired.compile().geometry().collisionBoxes());
    }

    @Test void anActualMissingFaceIsLeftForTheExistingConfirmationPrompt() {
        var source = base();
        var faces = new ArrayList<>(source.baseFaces());
        faces.removeLast();
        var broken = source.toBuilder().meshFaces(faces).build();
        assertThrows(IllegalArgumentException.class, broken::compile);
        assertSame(broken, broken.repairForApply());
    }
}
