package com.hooya.stabilizedturret.copypoly.client;

import com.hooya.stabilizedturret.copypoly.api.FaceAppearance;
import com.hooya.stabilizedturret.copypoly.api.PolyShape;
import com.hooya.stabilizedturret.copypoly.api.SurfaceMaterials;
import com.hooya.stabilizedturret.copypoly.api.SurfaceMaterials.Point;
import com.hooya.stabilizedturret.copypoly.geometry.Polyhedron;
import com.hooya.stabilizedturret.copypoly.geometry.TextureSurface;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

final class EditorMaterialRegionsTest {
    private static final FaceAppearance.Uv A=new FaceAppearance.Uv(0,0), B=new FaceAppearance.Uv(16,0), C=new FaceAppearance.Uv(0,16);
    private static final FaceAppearance BASE=new FaceAppearance(null,A,B,C);
    private static final ResourceLocation RED=ResourceLocation.withDefaultNamespace("red_wool");
    private static final ResourceLocation BLUE=ResourceLocation.withDefaultNamespace("blue_wool");

    @Test
    void fragmentsOfTheSameSavedDividerCloseAGapWithoutJoiningDifferentStrokes() {
        var face=new Polyhedron.Triangle(0,1,2);
        var top=triangle(face);
        var first=new SurfaceMaterials.Section(face,Point.of(0,.4),Point.of(.275,.4));
        var second=new SurfaceMaterials.Section(face,Point.of(.27548,.4),Point.of(.6,.4));
        var stored=List.of(first,second);
        var joined=new EditorMaterialRegions(top,List.of(new SurfaceMaterials.Stroke(UUID.randomUUID(),stored)));
        var separate=new EditorMaterialRegions(top,List.of(new SurfaceMaterials.Stroke(UUID.randomUUID(),List.of(first)),
            new SurfaceMaterials.Stroke(UUID.randomUUID(),List.of(second))));
        var below=Point.of(.2,.25);
        var above=Point.of(.2,.55);
        assertNotSame(hit(joined,top,face,below),hit(joined,top,face,above));
        assertSame(hit(separate,top,face,below),hit(separate,top,face,above));
    }

    @Test
    void roundedCrossingsDoNotReconnectTheRegionsOnASharedTriangleEdge() {
        var top=new PolyEditorTopology(square());
        var first=new Polyhedron.Triangle(0,1,2);
        var second=new Polyhedron.Triangle(0,2,3);
        var stroke=new SurfaceMaterials.Stroke(UUID.randomUUID(),List.of(
            new SurfaceMaterials.Section(first,Point.of(.5,.5),Point.of(.000025,.499975)),
            new SurfaceMaterials.Section(second,Point.of(.500025,0),Point.of(0,.5))));
        var regions=new EditorMaterialRegions(top,List.of(stroke));
        var below=hit(regions,top,first,Point.of(.5,.25));
        var above=hit(regions,top,first,Point.of(.16,.75));
        assertNotSame(below,above);
        assertSame(below,hit(regions,top,second,Point.of(.15,.1)));
        assertSame(above,hit(regions,top,second,Point.of(.2,.55)));
    }

    @Test
    void snappedTJunctionSeparatesTheRegionAndAnOpenEndLeavesItConnected() {
        var face=new Polyhedron.Triangle(0,1,2);
        var top=triangle(face);
        var crossing=new SurfaceMaterials.Stroke(UUID.randomUUID(),List.of(
            new SurfaceMaterials.Section(face,Point.of(0,.4),Point.of(.6,.4))));
        var left=Point.of(.15,.15);
        var right=Point.of(.5,.15);
        var topSide=Point.of(.15,.65);
        var attached=new SurfaceMaterials.Stroke(UUID.randomUUID(),List.of(
            new SurfaceMaterials.Section(face,Point.of(.3,0),Point.of(.3,.39998))));
        var dangling=new SurfaceMaterials.Stroke(UUID.randomUUID(),List.of(
            new SurfaceMaterials.Section(face,Point.of(.3,0),Point.of(.3,.36))));
        var split=new EditorMaterialRegions(top,List.of(crossing,attached));
        assertNotSame(hit(split,top,face,left),hit(split,top,face,right));
        assertNotSame(hit(split,top,face,left),hit(split,top,face,topSide));
        var open=new EditorMaterialRegions(top,List.of(crossing,dangling));
        assertSame(hit(open,top,face,left),hit(open,top,face,right));
    }

    @Test
    void anOverpaintedTriangleHasThreeUvControlsAndStableMaterialCoverage() {
        var shape=square();
        var regions=new EditorMaterialRegions(new PolyEditorTopology(shape),List.of());
        var face=new Polyhedron.Triangle(0,1,2);
        var whole=SurfaceMaterials.Tile.full(face);
        var corner=new SurfaceMaterials.Tile(face,Point.A,Point.of(.4,0),Point.of(0,.4));
        var neighbor=new SurfaceMaterials.Paint(SurfaceMaterials.Tile.full(new Polyhedron.Triangle(0,2,3)),
            BASE.withMaterial(BLUE));
        var base=new SurfaceMaterials.Paint(whole,BASE.withMaterial(RED));
        var overlay=new SurfaceMaterials.Paint(corner,new FaceAppearance(BLUE,C,A,B));
        var layer=new SurfaceMaterials(List.of(),List.of(base,base,overlay,neighbor));
        var chart=regions.uvRegion(0,BASE,layer.paints());
        assertTrue(chart.visible().size()>chart.controls().size());
        var control=chart.controls().getFirst();
        assertEquals(1,chart.controls().size());
        assertEquals(whole,control.tile());
        assertEquals(3,EditorFaceUvPanel.outline(Map.of(face,control.appearance())).size());

        var moved=new SurfaceMaterials.Paint(whole,new FaceAppearance(RED,new FaceAppearance.Uv(2,2),
            new FaceAppearance.Uv(10,3),new FaceAppearance.Uv(3,11)));
        var repaired=layer.withPaint(chart.remap(List.of(moved)),Set.of(face));
        assertTrue(repaired.paints().contains(neighbor));
        var edited=repaired.paints().stream().filter(paint -> paint.tile().face().equals(face)).toList();
        assertEquals(List.of(whole,corner),edited.stream().map(SurfaceMaterials.Paint::tile).toList());
        assertEquals(List.of(RED,BLUE),edited.stream().map(paint -> paint.appearance().material()).toList());
        assertEquals(moved,edited.getFirst());
        var saved=PolyShape.fromPacked(shape.withMaterials(repaired).packed());
        var reopened=regions.uvRegion(0,BASE,saved.materials().paints());
        assertEquals(List.of(moved),reopened.controls());
        assertEquals(repaired,saved.materials().withPaint(reopened.remap(reopened.controls()),Set.of(face)));

        var recolored=new SurfaceMaterials.Paint(whole,control.appearance().withMaterial(BLUE));
        assertEquals(List.of(neighbor,recolored),layer.withPaint(List.of(recolored),Set.of(face)).paints());
    }

    @Test
    void movingOneUvCornerOfADividedQuadKeepsPaintAndUvsAcrossReopens() {
        var shape=square();
        var top=new PolyEditorTopology(shape);
        var face=new Polyhedron.Triangle(0,1,2);
        var stroke=new SurfaceMaterials.Stroke(UUID.randomUUID(),List.of(
            new SurfaceMaterials.Section(face,Point.of(.27,0),Point.of(.61,.39))));
        var base=new SurfaceMaterials.Paint(SurfaceMaterials.Tile.full(face),BASE.withMaterial(RED));
        var crossing=new SurfaceMaterials.Paint(new SurfaceMaterials.Tile(face,Point.of(.13,.11),
            Point.of(.65,.12),Point.of(.1,.78)),new FaceAppearance(BLUE,C,A,B));
        var original=new SurfaceMaterials(List.of(stroke),List.of(base,crossing));
        var saved=shape.withMaterials(original);
        var regions=new EditorMaterialRegions(top,original.strokes());
        var inside=List.of(Point.of(.06,.12),Point.of(.22,.24));
        var outside=List.of(Point.of(.8,.06),Point.of(.42,.16));
        int selected=regions.hit(top.faceIndex(face),inside.getFirst().position(face,top::point));
        assertTrue(selected>=0);
        assertEquals(List.of(RED,BLUE),inside.stream().map(point -> paintAt(original.paints(),point).appearance().material()).toList());
        assertEquals(List.of(RED,BLUE),outside.stream().map(point -> paintAt(original.paints(),point).appearance().material()).toList());

        int firstEditSize=0;
        for (int step=0;step<5;step++) {
            var region=regions.uvRegion(selected,BASE,saved.materials().paints());
            assertEquals(2,region.controls().size());
            var corner=region.controls().getFirst().tile().a();
            assertEquals(corner,region.controls().getLast().tile().a());
            var moved=new FaceAppearance.Uv(2+step,4+step);
            var controls=region.controls().stream().map(paint -> new SurfaceMaterials.Paint(paint.tile(),
                new FaceAppearance(paint.appearance().material(),moved,paint.appearance().second(),paint.appearance().third()))).toList();
            var materials=saved.materials().withPaint(region.remap(controls),Set.of(),region.containedTiles());
            saved=PolyShape.fromPacked(saved.withMaterials(materials).packed());
            assertTrue(shape.sameMesh(saved));
            assertEquals(original.strokes(),saved.materials().strokes());
            if (step==0) firstEditSize=materials.paints().size();
            assertTrue(materials.paints().size()<=firstEditSize,"A UV edit accumulated more paint tiles");
            assertEquals(controls,regions.uvRegion(selected,BASE,saved.materials().paints()).controls());
            for (var point : inside) {
                var edited=paintAt(materials.paints(),point);
                assertEquals(paintAt(original.paints(),point).appearance().material(),edited.appearance().material());
                var uv=edited.projectedUv(point.coordinates());
                var expected=paintAt(controls,point).projectedUv(point.coordinates());
                assertEquals(expected.u(),uv.u(),.0011);
                assertEquals(expected.v(),uv.v(),.0011);
            }
            for (var point : outside) assertEquals(paintAt(original.paints(),point),paintAt(materials.paints(),point));
        }
    }

    @Test
    void lineIsOneObjectAcrossTwoTrianglesAndOnlyPaintChangesTheRender() {
        var shape=square();
        var top=new PolyEditorTopology(shape);
        var sections=route(top,edge(0,3,.25),edge(1,2,.75));
        assertEquals(2,sections.size());
        assertEquals(sections.getFirst().end().position(sections.getFirst().face(),top::point),
            sections.getLast().start().position(sections.getLast().face(),top::point));
        var stroke=new SurfaceMaterials.Stroke(UUID.randomUUID(),sections);
        var layer=new SurfaceMaterials(List.of(stroke),List.of());
        var drawn=shape.withMaterials(layer);
        assertTrue(shape.sameMesh(drawn));
        assertEquals(shape.uncheckedGeometry().triangles(),drawn.uncheckedGeometry().triangles());
        assertEquals(shape.uncheckedGeometry().collisionBoxes(),drawn.uncheckedGeometry().collisionBoxes());
        assertEquals(shape.appearanceSurfaces(Vec3.ZERO),drawn.appearanceSurfaces(Vec3.ZERO));
        assertEquals(drawn,PolyShape.fromPacked(drawn.packed()));

        var regions=new EditorMaterialRegions(top,layer.strokes());
        int lowerLeft=regions.hit(1,new Vec3(.125,.2,.2));
        int lowerRight=regions.hit(0,new Vec3(.875,.2,.2));
        int upper=regions.hit(1,new Vec3(.25,.875,.2));
        assertTrue(lowerLeft>=0 && lowerRight>=0 && upper>=0);
        assertSame(regions.patch(lowerLeft),regions.patch(lowerRight));
        assertNotEquals(regions.patch(lowerLeft),regions.patch(upper));

        var paints=new ArrayList<SurfaceMaterials.Paint>();
        for (var id : regions.patch(lowerLeft))
            for (var paint : regions.paintTiles(id,BASE,List.of()))
                paints.add(new SurfaceMaterials.Paint(paint.tile(),paint.appearance().withMaterial(RED)));
        for (var id : regions.patch(upper))
            for (var paint : regions.paintTiles(id,BASE,List.of()))
                paints.add(new SurfaceMaterials.Paint(paint.tile(),paint.appearance().withMaterial(BLUE)));
        var painted=drawn.withMaterials(layer.withPaint(paints));
        var deleted=painted.withMaterials(new SurfaceMaterials(List.of(),painted.materials().paints()));
        assertTrue(shape.sameMesh(deleted));
        assertEquals(painted.appearanceSurfaces(Vec3.ZERO),deleted.appearanceSurfaces(Vec3.ZERO));
        assertEquals(deleted,PolyShape.fromPacked(deleted.packed()));

        var surface=new TextureSurface.Face(Direction.SOUTH,new Vec3(0,0,1),List.of(top.point(0),top.point(1),top.point(2),top.point(3)));
        var render=TextureSurface.paintedFaces(surface,deleted.appearanceSurfaces(Vec3.ZERO),Vec3.ZERO);
        assertEquals(Set.of(RED,BLUE),render.stream().map(face -> face.texture().material()).collect(java.util.stream.Collectors.toSet()));
        assertEquals(1,render.stream().mapToDouble(face -> area(face.vertices())).sum(),1e-9);
        assertEquals(.5,render.stream().filter(face -> RED.equals(face.texture().material()))
            .mapToDouble(face -> area(face.vertices())).sum(),2e-6);
    }

    @Test
    void aSecondStrokeCanEndOnTheFirstWithNoExtraEditableLines() {
        var shape=square();
        var top=new PolyEditorTopology(shape);
        var first=route(top,edge(0,3,.25),edge(1,2,.75));
        var section=first.getFirst();
        var originalStroke=new SurfaceMaterials.Stroke(UUID.randomUUID(),first.reversed());
        var start=section.start().position(section.face(),top::point);
        var joint=section.end().position(section.face(),top::point);
        double fraction=8.91/(16*start.distanceTo(joint));
        var coarse=EditorLineCut.snapStroke(top,originalStroke,section,fraction,false);
        var fine=EditorLineCut.snapStroke(top,originalStroke,section,fraction,true);
        assertEquals(16*Math.sqrt(1.25),coarse.lengthPixels(),1e-6);
        assertEquals(9,coarse.distancePixels(),1e-9);
        assertEquals(8.9,fine.distancePixels(),1e-9);
        assertEquals(top.faceIndex(first.getLast().face()),coarse.point().triangle());
        assertEquals(top.faceIndex(section.face()),fine.point().triangle());
        assertEquals(9,16*start.distanceTo(coarse.point().position(top)),1e-6);
        assertEquals(8.9,16*start.distanceTo(fine.point().position(top)),1e-6);
        var second=route(top,coarse.point(),edge(2,3,.75));
        assertFalse(second.isEmpty());
        var layer=new SurfaceMaterials(List.of(originalStroke,
            new SurfaceMaterials.Stroke(UUID.randomUUID(),second)),List.of());
        var drawn=shape.withMaterials(layer);
        var regions=new EditorMaterialRegions(top,layer.strokes());
        assertEquals(3,java.util.stream.IntStream.range(0,regions.size()).mapToObj(regions::patch).distinct().count());
        assertEquals(2,drawn.materials().strokes().size());
        assertEquals(shape.connections(),drawn.connections());
        assertEquals(shape.vertices(),drawn.vertices());
        var moved=drawn.toBuilder().moveVertex(2,16,16,8).build();
        assertEquals(layer,moved.materials());
        for (var stroke : moved.materialStrokes(Vec3.ZERO)) for (var part : stroke.sections()) {
            assertEquals(0,part.end().subtract(part.start()).dot(part.normal()),1e-12);
        }
    }

    @Test
    void paintedAndUnpaintedPolygonsShareAnEdgeWithNoLostArea() {
        var a=new Vec3(0,.3,0);
        var b=new Vec3(1,.6,0);
        var c=new Vec3(.1,.45,1);
        var mid=b.lerp(c,.333333);
        var normal=b.subtract(a).cross(c.subtract(a)).normalize();
        var face=new TextureSurface.Face(Direction.DOWN,normal,List.of(a,b,c));
        var paint=new FaceAppearance.Surface(a,b,mid,BASE.withMaterial(RED));
        var pieces=TextureSurface.paintedFaces(face,List.of(paint),Vec3.ZERO);
        assertEquals(2,pieces.size());
        assertEquals(area(face.vertices()),pieces.stream().mapToDouble(piece -> area(piece.vertices())).sum(),1e-12);
        var painted=pieces.stream().filter(piece -> piece.texture()!=null).findFirst().orElseThrow();
        var defaultTexture=pieces.stream().filter(piece -> piece.texture()==null).findFirst().orElseThrow();
        assertEquals(2,painted.vertices().stream().filter(defaultTexture.vertices()::contains).count());
    }

    @Test
    void aDividerCanFollowARightAngleFold() {
        var builder=PolyShape.builder();
        builder.addNormalVertex(0,0,0);
        builder.addNormalVertex(0,0,16);
        builder.addNormalVertex(16,0,0);
        builder.addNormalVertex(16,0,16);
        builder.addNormalVertex(16,16,0);
        builder.addNormalVertex(16,16,16);
        var shape=builder.meshFaces(List.of(new Polyhedron.Triangle(0,1,2),new Polyhedron.Triangle(1,3,2),
            new Polyhedron.Triangle(2,3,4),new Polyhedron.Triangle(3,5,4))).build();
        var top=new PolyEditorTopology(shape);
        var start=edge(0,1,.25);
        var end=edge(4,5,.75);
        var sections=EditorLineCut.materialRoute(top,start,end,new Vec3(1,-1,0).normalize(),p -> new Vec3(p.x+p.y,p.z,0));
        assertEquals(4,sections.size());
        for (int i=1; i<sections.size(); i++) {
            var previous=sections.get(i-1);
            var next=sections.get(i);
            assertEquals(previous.end().position(previous.face(),top::point),next.start().position(next.face(),top::point));
        }
        var stroke=new SurfaceMaterials.Stroke(UUID.randomUUID(),sections);
        var snap=EditorLineCut.snapStroke(top,stroke,sections.getFirst(),.5,false);
        var first=sections.getFirst().start().position(sections.getFirst().face(),top::point);
        var crease=sections.get(1).end().position(sections.get(1).face(),top::point);
        assertEquals(first.distanceTo(crease)*16,snap.lengthPixels(),1e-6);
        assertEquals(0,snap.point().position(top).y,1e-9);
    }

    private static PolyShape square() {
        var builder=PolyShape.builder();
        builder.addNormalVertex(0,0,3.2);
        builder.addNormalVertex(16,0,3.2);
        builder.addNormalVertex(16,16,3.2);
        builder.addNormalVertex(0,16,3.2);
        return builder.meshFaces(List.of(new Polyhedron.Triangle(0,1,2),new Polyhedron.Triangle(0,2,3))).build();
    }

    private static PolyEditorTopology triangle(Polyhedron.Triangle face) {
        return new PolyEditorTopology(square().toBuilder().meshFaces(List.of(face)).build());
    }

    private static Set<Integer> hit(EditorMaterialRegions regions,PolyEditorTopology top,Polyhedron.Triangle face,Point point) {
        int piece=regions.hit(top.faceIndex(face),point.position(face,top::point));
        return regions.patch(piece);
    }

    private static EditorLineCut.CutPoint edge(int a,int b,double along) {
        return EditorLineCut.CutPoint.onEdge(new EditorLineCut.Anchor(new PolyShape.Connection(a,b),along));
    }

    private static List<SurfaceMaterials.Section> route(PolyEditorTopology top,EditorLineCut.CutPoint start,EditorLineCut.CutPoint end) {
        return EditorLineCut.materialRoute(top,start,end,new Vec3(0,0,-1),p -> p);
    }

    private static FaceAppearance.Surface paintAt(List<SurfaceMaterials.Paint> paints,Point point) {
        return paints.reversed().stream().map(paint -> paint.surface(Point::coordinates))
            .filter(surface -> surface.uv(point.coordinates())!=null).findFirst().orElseThrow();
    }

    private static double area(List<Vec3> points) {
        double area=0;
        for (int i=1; i+1<points.size(); i++)
            area+=points.get(i).subtract(points.getFirst()).cross(points.get(i+1).subtract(points.getFirst())).length()/2;
        return area;
    }
}
