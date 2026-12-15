// SPDX-License-Identifier: MIT
package com.hooya.stabilizedturret.copypoly.geometry;

import com.hooya.stabilizedturret.copypoly.TextureConnections;
import com.hooya.stabilizedturret.content.armor.ArmorMesh;
import com.hooya.stabilizedturret.copypoly.geometry.TextureSurface.Range;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class TextureSurfaceTest {
    @Test void oppositeClipsShareExactIntersectionsEvenNextToAClipPlane() {
        var axis=Direction.Axis.X;
        var almostOnPlane=new Vec3(.5-5e-8,.25,.75);
        var polygon=List.of(almostOnPlane,new Vec3(.23,.68,.17),new Vec3(.765,.81,.69));
        var low=TextureSurface.clip(polygon,axis,.5,false);
        var high=TextureSurface.clip(polygon.reversed(),axis,.5,true);
        assertTrue(low.stream().allMatch(p -> p.x<=.5));
        assertTrue(high.stream().allMatch(p -> p.x>=.5));
        var lowRim=low.stream().filter(p -> p.x==.5).toList();
        assertEquals(2,lowRim.size());
        assertEquals(Set.copyOf(lowRim),Set.copyOf(high.stream().filter(p -> p.x==.5).toList()));
        assertFalse(high.contains(almostOnPlane));
    }

    @Test void alignedSlabsJoinButHeightAndHorizontalGapsDoNot() {
        var slab = box(0,0,0,1,.25,1);
        var raised = box(0,.75,0,1,1,1);
        var inset = box(.25,0,0,1,.25,1);
        assertTrue(join(slab,Direction.EAST,slab).complete());
        assertTrue(join(slab,Direction.EAST,raised).coverage().isEmpty());
        assertTrue(join(slab,Direction.EAST,inset).coverage().isEmpty());
        assertTrue(join(inset,Direction.WEST,slab).coverage().isEmpty());
    }

    @Test void aPartialSeamOnlyConnectsWhereTheTwoSurfacesMeet() {
        var whole = box(0,0,0,1,.25,1);
        var shortEdge = box(0,0,0,1,.25,.5);
        assertEquals(List.of(new Range(0,.5)),join(whole,Direction.EAST,shortEdge).coverage());
        assertTrue(join(shortEdge,Direction.WEST,whole).complete());
        var east = BlockPos.ZERO.east();
        var vicinity = vicinity(whole,true,Map.of(east,cell(shortEdge,true)));
        var regions = vicinity.regions(top(whole));
        assertEquals(2,regions.size());
        assertEquals(new Range(0,.5),regions.getFirst().v());
        assertTrue(regions.getFirst().context().connects(east));
        assertEquals(new Range(.5,1),regions.getLast().v());
        assertFalse(regions.getLast().context().connects(east));
        assertFalse(vicinity.context(top(whole)).connects(east));
    }

    @Test void slopedPatchesCanJoinWhenBothDepthsMatchAlongTheirBoundary() {
        var face = new TextureSurface.Face(Direction.UP,new Vec3(0,1,-.5).normalize(),
            List.of(new Vec3(0,.25,0),new Vec3(0,.75,1),new Vec3(1,.75,1),new Vec3(1,.25,0)));
        var slope = new TextureSurface(List.of(face));
        assertTrue(join(slope,Direction.EAST,slope).complete());
        var flat = box(0,0,0,1,.25,1);
        assertTrue(join(slope,Direction.EAST,flat).coverage().isEmpty());
    }

    @Test void foldedSurfacesConnectAlongTheirSharedExteriorEdge() {
        var face = new TextureSurface.Face(Direction.UP,new Vec3(-.5,1,0).normalize(),
            List.of(new Vec3(0,.25,0),new Vec3(0,.25,1),new Vec3(1,.75,1),new Vec3(1,.75,0)));
        var ramp = new TextureSurface(List.of(face));
        var raised = box(0,0,0,1,.75,1);
        assertTrue(join(ramp,Direction.EAST,raised).complete());
        assertTrue(join(raised,Direction.WEST,ramp).complete());
        var steep = new TextureSurface(List.of(new TextureSurface.Face(Direction.WEST,new Vec3(-1.5,1,0).normalize(),
            List.of(new Vec3(0,.25,0),new Vec3(0,.25,1),new Vec3(.5,1,1),new Vec3(.5,1,0)))));
        var low = box(0,0,0,1,.25,1);
        assertTrue(join(low,Direction.EAST,steep).complete());
        var endCap = new TextureSurface(List.of(new TextureSurface.Face(Direction.WEST,new Vec3(-1,0,0),
            List.of(new Vec3(0,.25,0),new Vec3(0,.25,1),new Vec3(0,0,1),new Vec3(0,0,0)))));
        assertTrue(join(low,Direction.EAST,endCap).coverage().isEmpty());
    }

    @Test void oneEdgeCanConnectToSeveralPatchesWithDifferentSlopes() {
        var slab = box(0,0,0,1,.25,1);
        var flat = topFace(0,0,0,.5,1,.5,1,0);
        var ramp = new TextureSurface.Face(Direction.UP,new Vec3(-.25,1,0).normalize(),
            List.of(new Vec3(0,.25,.5),new Vec3(0,.25,1),new Vec3(1,.5,1),new Vec3(1,.5,.5)));
        var split = new TextureSurface(List.of(flat,ramp));
        assertEquals(2,split.patches().size());
        assertTrue(join(slab,Direction.EAST,split).complete());
        for (var patch : split.patches()) assertTrue(split.join(patch,Direction.WEST,Direction.UP,slab).complete());
    }

    @Test void overlappingDraftFacesLeaveTheAmbiguousPartOfTheEdgeOpen() {
        var flat = topFace(0,0,0,1,1,1,1,0);
        var duplicatePart = topFace(0,.5,0,1,.5,1,.5,.5);
        var ambiguous = new TextureSurface(List.of(flat,duplicatePart));
        var slab = box(0,0,0,1,.25,1);
        var unambiguous = List.of(new Range(0,.5));
        assertEquals(unambiguous,join(slab,Direction.EAST,ambiguous).coverage());
        assertEquals(unambiguous,join(ambiguous,Direction.WEST,slab).coverage());
    }

    @Test void aTwoSidedSheetCanContinueAcrossOppositeWinding() {
        var forward = new TextureSurface(List.of(topFace(0,0,0,1,1,1,1,0)),true);
        var reversed = new TextureSurface(List.of(new TextureSurface.Face(Direction.DOWN,new Vec3(0,-1,0),
            List.of(new Vec3(0,.25,0),new Vec3(1,.25,0),new Vec3(1,.25,1),new Vec3(0,.25,1)))),true);
        assertTrue(join(forward,Direction.EAST,reversed).complete());
        assertTrue(reversed.join(reversed.patches().getFirst(),Direction.WEST,Direction.DOWN,forward).complete());
    }

    @Test void denseTriangulationUsesOnePatchAndMatchesAnUndividedEdge() {
        var faces = new ArrayList<TextureSurface.Face>();
        int divisions = 32;
        for (int x=0;x<divisions;x++) for (int z=0;z<divisions;z++) {
            double a = x/(double)divisions, b = (x+1)/(double)divisions;
            double c = z/(double)divisions, d = (z+1)/(double)divisions;
            faces.add(topFace(a,c,a,d,b,d));
            faces.add(topFace(a,c,b,d,b,c));
        }
        var dense = new TextureSurface(faces);
        var slab = box(0,0,0,1,.25,1);
        assertEquals(1,dense.patches().size());
        assertTrue(join(dense,Direction.EAST,slab).complete());
        assertTrue(join(slab,Direction.WEST,dense).complete());
    }

    @Test void threeFacesSharingOnlyAVertexKeepIndependentSeams() {
        var touching = topFace(.5,.5,1,.5,1,.25);
        var firstIsland = topFace(.5,.5,.5,.25,.25,.25);
        var secondIsland = topFace(.5,.5,.25,.75,.5,.75);
        var fragmented = new TextureSurface(List.of(touching,firstIsland,secondIsland));
        var neighbor = box(0,0,.25,1,.25,.5);
        assertEquals(3,fragmented.patches().size());
        var patches = fragmented.patches();
        assertTrue(fragmented.join(patches.getFirst(),Direction.EAST,Direction.UP,neighbor).complete());
        assertTrue(fragmented.join(patches.get(1),Direction.EAST,Direction.UP,neighbor).coverage().isEmpty());
        assertTrue(fragmented.join(patches.getLast(),Direction.EAST,Direction.UP,neighbor).coverage().isEmpty());
    }

    @Test void diagonalNeedsAllFourPatchesAndARealCorner() {
        var slab = box(0,0,0,1,.25,1);
        var east = BlockPos.ZERO.east();
        var south = BlockPos.ZERO.south();
        var diagonal = east.south();
        var complete = Map.of(east,cell(slab,true),south,cell(slab,true),diagonal,cell(slab,true));
        assertTrue(context(slab,true,complete).connects(diagonal));
        var broken = Map.of(east,cell(slab,false),south,cell(slab,true),diagonal,cell(slab,true));
        assertFalse(context(slab,true,broken).connects(diagonal));
        assertFalse(context(slab,true,broken).connects(east));
        assertFalse(context(slab,false,complete).connects(east));

        var clipped = new TextureSurface(List.of(topFace(0,0,0,1,.5,1,1,.5,1,0)));
        var neighbors = Map.of(east,cell(box(0,0,0,1,.25,.5),true),
            south,cell(box(0,0,0,.5,.25,1),true),diagonal,cell(slab,true));
        var selection = context(clipped,true,neighbors);
        assertTrue(selection.connects(east) && selection.connects(south));
        assertFalse(selection.connects(diagonal));
    }

    @Test void actualDamageMeshSuppliesItsOwnSeams() {
        var cut = new ArmorMesh(List.of(
            new ArmorMesh.Face(
                List.of(new Vec3(0,1,0),new Vec3(0,1,1),new Vec3(.75,1,1),new Vec3(.75,1,0)))));
        var hull = TextureConnections.surface(Polyhedron.CUBE,null);
        var damage = TextureConnections.surface(Polyhedron.CUBE,cut);
        assertTrue(join(hull,Direction.EAST,hull).complete());
        var ordinary = box(0,0,0,1,1,1);
        assertTrue(join(hull,Direction.EAST,ordinary).complete());
        assertTrue(join(damage,Direction.EAST,hull).coverage().isEmpty());
        assertTrue(join(hull,Direction.WEST,damage).coverage().isEmpty());
    }

    private static TextureSurface.Join join(TextureSurface a, Direction direction, TextureSurface b) {
        return a.join(top(a),direction,Direction.UP,b);
    }

    private static TextureConnections.Context context(TextureSurface surface, boolean enabled,
            Map<BlockPos,TextureConnections.Cell> neighbors) {
        return vicinity(surface,enabled,neighbors).context(top(surface));
    }

    private static TextureConnections.Neighborhood vicinity(TextureSurface surface, boolean enabled,
            Map<BlockPos,TextureConnections.Cell> neighbors) {
        var overrides = new HashMap<BlockPos,TextureConnections.Cell>();
        for (var offset : BlockPos.betweenClosed(-1,-1,-1,1,1,1))
            overrides.put(offset.immutable(),cell(TextureSurface.EMPTY,false));
        overrides.putAll(neighbors);
        return new TextureConnections.Neighborhood(null,BlockPos.ZERO,cell(surface,enabled),overrides);
    }

    private static TextureConnections.Cell cell(TextureSurface surface, boolean enabled) {
        return new TextureConnections.Cell(surface,null,enabled);
    }

    private static TextureSurface box(double x, double y, double z, double maxX, double maxY, double maxZ) {
        return TextureSurface.box(new AABB(x,y,z,maxX,maxY,maxZ));
    }

    private static TextureSurface.Patch top(TextureSurface surface) {
        return surface.patches().stream().filter(patch -> patch.direction()==Direction.UP).findFirst().orElseThrow();
    }

    private static TextureSurface.Face topFace(double... xz) {
        var points = new ArrayList<Vec3>();
        for (int i=0;i<xz.length;i+=2) points.add(new Vec3(xz[i],.25,xz[i+1]));
        return new TextureSurface.Face(Direction.UP,new Vec3(0,1,0),List.copyOf(points));
    }
}
