// SPDX-License-Identifier: MIT
package com.hooya.stabilizedturret.copypoly.client;

import com.hooya.stabilizedturret.copypoly.api.FaceAppearance;
import com.hooya.stabilizedturret.copypoly.api.PolyShape;
import com.hooya.stabilizedturret.copypoly.api.VertexType;
import com.hooya.stabilizedturret.copypoly.geometry.Polyhedron;
import com.hooya.stabilizedturret.copypoly.geometry.ShapeBounds;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;
import java.util.*;
import java.util.function.Function;
import static org.junit.jupiter.api.Assertions.*;

class PolyEditorTopologyTest {
    private static final PolyShape CUBE=PolyShape.fromGeometry(Polyhedron.CUBE);
    private static final Function<Vec3,Vec3> PROJECT=p->new Vec3(100+160*p.x,200-160*p.y,p.z);
    @Test void cubeHasTwelveEdgesAndSixLogicalFaces(){var top=new PolyEditorTopology(CUBE);assertEquals(12,top.edges.size());Set<Set<Integer>> patches=Collections.newSetFromMap(new IdentityHashMap<>());for(int i=0;i<top.faces.size();i++)patches.add(top.patch(i));assertEquals(6,patches.size());}
    @Test void cutsAreSelectableBoundariesAndSeparateCoplanarPatches(){var top=new PolyEditorTopology(CUBE.toBuilder().connect(3,6).build());assertTrue(top.edges.contains(new PolyShape.Connection(3,6)));Set<Set<Integer>> groups=new HashSet<>();for(int i=0;i<top.faces.size();i++)groups.add(top.patch(i));assertEquals(7,groups.size());}
    @Test void paintingOneTriangleDoesNotAddGeometryEdges() {
        var before = new PolyEditorTopology(CUBE);
        var patch = before.patch(0);
        assertEquals(2, patch.size());
        var face = before.faces.getFirst();
        var style = new FaceAppearance(ResourceLocation.parse("minecraft:red_wool"),
            new FaceAppearance.Uv(0,0),new FaceAppearance.Uv(16,0),new FaceAppearance.Uv(0,16));
        var painted = CUBE.editableMesh().toBuilder().paint(face,style).build();
        var restored = PolyShape.fromPacked(painted.packed());
        var after = new PolyEditorTopology(restored);

        assertEquals(CUBE.vertices(), restored.vertices());
        assertEquals(before.faces, after.faces);
        assertEquals(before.edges, after.edges);
        assertEquals(Set.of(0), after.patch(0));
        assertEquals(style.material(), restored.appearance(face).material());
    }
    @Test void edgePickingFiltersOcclusionAndUsesFrontDepth(){var top=new PolyEditorTopology(CUBE);var hit=top.pickEdge(180,200,PROJECT,p->true,5);assertNotNull(hit);assertEquals(0,top.point(hit.edge().source()).z);assertEquals(0,top.point(hit.edge().target()).z);assertNull(top.pickEdge(180,200,PROJECT,p->false,5));}
    @Test void boxSelectionIncludesHiddenEdgesAndFaceInteriors(){var top=new PolyEditorTopology(CUBE);assertEquals(2,top.edgesIn(new PolyEditorTopology.Box(170,195,190,205),PROJECT).size());assertEquals(4,top.facesIn(new PolyEditorTopology.Box(150,110,160,120),PROJECT).size());}
    @Test void historyRestoresMultipleSelectedEdgesAndMode(){var shape=CUBE.toBuilder().connect(3,6).connect(0,5).build();var edges=shape.connections();var history=new ShapeHistory();history.remember(shape,List.of(0,3,5,6),List.of(),true,false,edges.getFirst(),1,edges);var state=history.undo();assertEquals(1,state.mode());assertEquals(edges,state.connections());assertEquals(shape,state.shape());}
    @Test void vertexVisibilityIsOnlyQueriedNearTheMouse(){var checked=new int[]{0};var points=CUBE.vertices().stream().map(PolyShape.Vertex::position).toList();int picked=PolyGizmo.pickVertex(100,200,points,PROJECT,-1,8,p->{checked[0]++;return p.z==0;});assertTrue(picked>=0);assertTrue(checked[0]<=2);}

    @Test void roundedGroupDiagonalIsHiddenWhileTheRealFoldStaysVisible() {
        var bounds=new ShapeBounds(32,16,16);
        var builder=PolyShape.builder(bounds);
        int a=builder.addNormalVertex(0,8,8);
        int b=builder.addNormalVertex(32,8,8);
        int c=builder.addNormalVertex(0,16,8);
        int d=builder.addVertex(VertexType.CUT,bounds.point(16,7.99,8.001));
        var joined=builder.meshFaces(List.of(new Polyhedron.Triangle(a,b,c),new Polyhedron.Triangle(b,a,d))).build();
        var diagonal=PolyEditorTopology.edge(a,b);

        var flat=new PolyEditorTopology(joined);
        assertFalse(flat.edges.contains(diagonal));
        assertEquals(4,flat.edges.size());
        assertSame(flat.patch(0),flat.patch(1));

        var folded=new PolyEditorTopology(joined.withPositions(Map.of(d,bounds.point(16,7.999,8.001))));
        assertTrue(folded.edges.contains(diagonal));
        assertNotSame(folded.patch(0),folded.patch(1));
    }

    @Test void fixedFoldNextToAClippedCornerStaysVisibleInBothEditors() {
        for (int width : new int[]{16,32}) {
            var bounds=new ShapeBounds(width,16,16);
            var builder=PolyShape.builder(bounds);
            int a=builder.addNormalVertex(0,8,8);
            int b=builder.addNormalVertex(width,8,8);
            int clipped=builder.addVertex(VertexType.CUT,bounds.point(0,16,8));
            int corner=builder.addNormalVertex(8,7.99,8.001);
            var shape=builder.meshFaces(List.of(new Polyhedron.Triangle(a,b,clipped),
                new Polyhedron.Triangle(b,a,corner))).build();
            var top=new PolyEditorTopology(shape);
            var fold=PolyEditorTopology.edge(a,b);
            assertEquals(List.of(new PolyEditorTopology.WireSpan(fold,0,1)),top.wireSpans(fold));
            assertNotSame(top.cutPatch(0),top.cutPatch(1));
        }
    }

    @Test void overlappingGuideReplacesBlueAndRetainsBothFacesForCutting() {
        var shape=foldWithGuide(.001,31.999,.001);
        var top=new PolyEditorTopology(shape);
        var blue=PolyEditorTopology.edge(0,1);
        var guide=shape.connections().getFirst();
        assertTrue(top.wireSpans(blue).isEmpty());
        assertFalse(top.edges.contains(blue));
        assertEquals(Set.of(guide),top.edgesIn(new PolyEditorTopology.Box(210,118,230,122),PROJECT));
        var picked=top.pickEdge(220,120,PROJECT,p -> true,5);
        assertNotNull(picked);
        assertEquals(guide,picked.edge());
        var anchor=EditorLineCut.anchorWire(top,picked,
            new EditorWorldProjection.Ray(new Vec3(.75,.5,2),new Vec3(0,0,-1)),false);
        assertEquals(2,top.incidentFaces(top.coveredAnchors(anchor).getFirst()).size());
        assertEquals(0,top.coveredAnchors(new EditorLineCut.Anchor(guide,0)).getFirst().vertex());
        for (int other : new int[]{2,3}) {
            var sections=EditorLineCut.materialRoute(top,EditorLineCut.CutPoint.onEdge(anchor),
                EditorLineCut.CutPoint.onEdge(new EditorLineCut.Anchor(PolyEditorTopology.edge(0,other),.5)),
                new Vec3(0,0,-1),PROJECT);
            assertEquals(1,sections.size());
            var section=sections.getFirst();
            assertTrue(section.face().uses(other));
            assertEquals(.5,section.start().position(section.face(),top::point).z,1e-9);
        }
    }

    @Test void partialOverlapClipsBlueForBothHitTestingAndBoxSelection() {
        var shape=foldWithGuide(8,24,.001);
        var top=new PolyEditorTopology(shape);
        var blue=PolyEditorTopology.edge(0,1);
        var guide=shape.connections().getFirst();
        assertEquals(List.of(new PolyEditorTopology.WireSpan(blue,0,.25),new PolyEditorTopology.WireSpan(blue,.75,1)),
            top.wireSpans(blue));
        for (double x : new double[]{140,260,380}) {
            var expected=x==260 ? guide : blue;
            assertEquals(expected,top.pickEdge(x,120,PROJECT,p -> true,5).edge());
            assertEquals(Set.of(expected),top.edgesIn(new PolyEditorTopology.Box(x-1,119,x+1,121),PROJECT));
        }
        var separate=new PolyEditorTopology(foldWithGuide(8,24,.01));
        assertEquals(List.of(new PolyEditorTopology.WireSpan(blue,0,1)),separate.wireSpans(blue));
    }

    private static PolyShape foldWithGuide(double start,double end,double offset) {
        var bounds=new ShapeBounds(32,16,16);
        var builder=PolyShape.builder(bounds);
        int a=builder.addNormalVertex(0,8,8);
        int b=builder.addNormalVertex(32,8,8);
        int c=builder.addNormalVertex(0,16,8);
        int d=builder.addNormalVertex(0,0,12);
        int guideStart=builder.addVertex(VertexType.CUT,bounds.point(start,8,8+offset));
        int guideEnd=builder.addVertex(VertexType.CUT,bounds.point(end,8,8+offset));
        return builder.meshFaces(List.of(new Polyhedron.Triangle(a,b,c),new Polyhedron.Triangle(b,a,d)))
            .guide(guideStart,guideEnd).build();
    }
}
