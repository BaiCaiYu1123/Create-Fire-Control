package com.hooya.stabilizedturret.copypoly.client;

import com.hooya.stabilizedturret.copypoly.api.FaceAppearance;
import com.hooya.stabilizedturret.copypoly.api.PolyShape;
import com.hooya.stabilizedturret.copypoly.api.PolyShapeCodec;
import com.hooya.stabilizedturret.copypoly.api.VertexType;
import com.hooya.stabilizedturret.copypoly.geometry.Polyhedron;
import com.hooya.stabilizedturret.copypoly.geometry.ShapeBounds;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;
import java.util.Arrays;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class EditorLineCutTest {
    @Test void eitherCornerCutEndpointCanSlideWithoutMovingTheCorner() {
        var cube=PolyShape.fromGeometry(Polyhedron.CUBE).editableMesh();
        var top=new PolyEditorTopology(cube);
        var diagonal=missingTopDiagonal(top);
        var cut=EditorLineCut.cut(cube,top,at(top,diagonal.source()),at(top,diagonal.target()));
        var cutTop=new PolyEditorTopology(cut);
        assertEquals(2,cutTop.lineEndpoints().size());
        for (var endpoint : cutTop.lineEndpoints()) {
            var origin=cutTop.point(endpoint.vertex());
            double z=origin.z+Math.copySign(.25,.5-origin.z);
            var moved=endpoint.moveCorner(cut,new EditorWorldProjection.Ray(new Vec3(origin.x,2,z),new Vec3(0,-1,0)),false);
            assertNotNull(moved);
            assertNotEquals(endpoint.vertex(),moved.vertex());
            assertEquals(cube.vertices(),moved.shape().vertices().stream().filter(v -> v.type().editable()).toList());
            assertEquals(cut.bounds().point(origin.x*16,16,z*16),moved.shape().vertex(moved.vertex()).position());
            assertTrue(moved.shape().compile().geometry().closed());
            assertEquals(1,moved.shape().connections().size());
            assertTrue(moved.shape().connections().stream().anyMatch(edge -> edge.source()==moved.vertex() || edge.target()==moved.vertex()));
        }
    }

    @Test void movingACutEndpointKeepsItsFaceAndTheCutStraight() {
        var cube=PolyShape.fromGeometry(Polyhedron.CUBE).editableMesh();
        var shape=EditorLineCut.cut(cube,new PolyEditorTopology(cube),
            new EditorLineCut.Anchor(PolyEditorTopology.edge(2,3),.375),
            new EditorLineCut.Anchor(PolyEditorTopology.edge(6,7),.375));
        var topology=new PolyEditorTopology(shape);
        assertEquals(2,topology.lineEndpoints().size());
        var endpoint=topology.lineEndpoints().stream().filter(handle -> topology.point(handle.vertex()).x==0).findFirst().orElseThrow();
        var position=endpoint.position(new EditorWorldProjection.Ray(new Vec3(.2,2,.5625),new Vec3(0,-1,0)),false);
        assertEquals(new Vec3(0,1,.5625),position);
        assertTrue(endpoint.move(shape,new Vec3(.1,1,.5625)).isEmpty());
        assertTrue(endpoint.move(shape,new Vec3(0,1,1)).isEmpty());
        var moved=shape.withPositions(endpoint.move(shape,position));
        assertEquals(shape.bounds().point(0,16,9),moved.vertex(endpoint.vertex()).position());
        assertEquals(shape.editableVertexCount(),moved.editableVertexCount());
        assertTrue(moved.compile().geometry().closed());
        var joined=moved.connections().stream().filter(edge -> edge.source()==endpoint.vertex() || edge.target()==endpoint.vertex())
            .mapToInt(edge -> edge.source()==endpoint.vertex()?edge.target():edge.source()).findFirst().orElseThrow();
        var points=new PolyEditorTopology(moved);
        var offset=points.point(joined).subtract(position);
        assertTrue(offset.cross(new Vec3(1,0,-.1875)).length()<.00015);
        assertEquals(moved,PolyShape.fromPacked(moved.packed()));
    }

    @Test void snappingUsesDistanceAlongADiagonal() {
        var line=PolyShape.builder();
        int start=line.addNormalVertex(0,0,0);
        int end=line.addNormalVertex(16,16,0);
        var shape=line.build();
        var top=new PolyEditorTopology(shape);
        var edge=PolyEditorTopology.edge(start,end);
        var cursor=new EditorWorldProjection.Ray(new Vec3(0.24,0.24,2),new Vec3(0,0,-1));
        var normal=EditorLineCut.anchor(top,edge,cursor,false);
        var fineSnap=EditorLineCut.anchor(top,edge,cursor,true);
        var fine=fineSnap.position(top).scale(16);
        assertEquals(5,normal.distancePixels(top),1e-9);
        assertEquals(5.4,fineSnap.distancePixels(top),1e-9);
        assertEquals(16*Math.sqrt(2),fineSnap.lengthPixels(top),1e-9);
        assertEquals(fine.x,fine.y,1e-9);
        assertNotEquals(Math.rint(fine.x*10)/10,fine.x,1e-5);
    }

    @Test void cutAcrossTriangulatedFaceKeepsTheSolidAndPaintedUvs() {
        var cube=PolyShape.fromGeometry(Polyhedron.CUBE).editableMesh();
        var builder=cube.toBuilder();
        var material=ResourceLocation.parse("minecraft:red_wool");
        var top=new PolyEditorTopology(cube);
        for (var face : top.faces) {
            if (!java.util.Arrays.stream(face.indices()).allMatch(id -> top.point(id).y==1)) continue;
            var a=uv(top.point(face.a()));var b=uv(top.point(face.b()));var c=uv(top.point(face.c()));
            builder.paint(face,new FaceAppearance(material,a,b,c));
        }
        var painted=builder.build();
        var paintedTopology=new PolyEditorTopology(painted);
        var diagonal=missingTopDiagonal(paintedTopology);
        var result=EditorLineCut.cut(painted,paintedTopology,at(paintedTopology,diagonal.source()),at(paintedTopology,diagonal.target()));
        assertTrue(result.compile().geometry().closed());
        assertEquals(painted.vertices(),result.vertices());
        assertEquals(java.util.List.of(diagonal),result.connections());
        var cutTopology=new PolyEditorTopology(result);
        assertEquals(2,java.util.stream.IntStream.range(0,cutTopology.faces.size())
            .filter(index -> result.appearance(cutTopology.faces.get(index))!=null)
            .mapToObj(cutTopology::patch).distinct().count());
        for (var face : result.surfaceTriangles()) {
            var style=result.appearance(face);
            if (style==null) continue;
            var key=FaceAppearance.key(face);
            assertEquals(material,style.material());
            for (int id : key.indices()) {
                var p=result.vertex(id).position();
                assertEquals(new FaceAppearance.Uv(p.x(),p.z()),style.at(key,id));
            }
        }
        assertEquals(result,PolyShape.fromPacked(result.packed()));
        assertEquals(result,PolyShapeCodec.fromText(PolyShapeCodec.toText(result)));
        var crossing=missingTopDiagonal(cutTopology);
        assertEquals("line_crossing",assertThrows(IllegalArgumentException.class,() -> EditorLineCut.cut(result,cutTopology,
            at(cutTopology,crossing.source()),at(cutTopology,crossing.target()))).getMessage());
    }

    @Test void cutsBetweenEdgeInteriorsWithoutAddingControls() {
        var cube=PolyShape.fromGeometry(Polyhedron.CUBE).editableMesh();
        var painted=cube.toBuilder();
        var material=ResourceLocation.parse("minecraft:red_wool");
        for(var face:cube.surfaceTriangles()){
            if(Arrays.stream(face.indices()).allMatch(id -> cube.vertex(id).position().y()==16)){
                var a=cube.vertex(face.a()).position();
                var b=cube.vertex(face.b()).position();
                var c=cube.vertex(face.c()).position();
                painted.paint(face,new FaceAppearance(material,
                    new FaceAppearance.Uv(a.x(),a.z()),new FaceAppearance.Uv(b.x(),b.z()),new FaceAppearance.Uv(c.x(),c.z())));
            }
        }
        var shape=painted.build();
        var top=new PolyEditorTopology(shape);
        var first=new EditorLineCut.Anchor(PolyEditorTopology.edge(2,3),.375);
        var opposite=new EditorLineCut.Anchor(PolyEditorTopology.edge(6,7),.375);
        var result=EditorLineCut.cut(shape,top,first,opposite);
        assertEquals(cube.vertices(),result.vertices().stream().filter(v -> v.type().editable()).toList());
        assertEquals(2,result.connections().size());
        assertTrue(result.compile().geometry().closed());
        var cutTopology=new PolyEditorTopology(result);
        var run=cutTopology.edgeRun(result.connections().getFirst());
        assertEquals(result.connections().size(),run.edges().size());
        var snapped=EditorLineCut.anchorRun(cutTopology,run.edges().getLast(),
            new EditorWorldProjection.Ray(cutTopology.point(run.start()).lerp(cutTopology.point(run.end()),.7).add(0,1,0),
                new Vec3(0,-1,0)),false);
        assertEquals(16,snapped.lengthPixels(cutTopology),1e-9);
        assertEquals(11,snapped.distancePixels(cutTopology),1e-9);
        var middle=snapped.position(cutTopology);
        var selection=cutTopology.edgesIn(new PolyEditorTopology.Box(middle.x-.005,middle.z-.005,middle.x+.005,middle.z+.005),
            p -> new Vec3(p.x,p.z,p.y));
        assertTrue(selection.containsAll(run.edges()));
        assertEquals(2,java.util.stream.IntStream.range(0,cutTopology.faces.size())
            .filter(i -> Arrays.stream(cutTopology.faces.get(i).indices()).allMatch(id -> cutTopology.point(id).y==1))
            .mapToObj(cutTopology::patch).distinct().count());
        for(var face:result.surfaceTriangles()){
            if(!Arrays.stream(face.indices()).allMatch(id -> result.vertex(id).position().y()==16))continue;
            var style=result.appearance(face);
            assertEquals(material,style.material());
            var key=FaceAppearance.key(face);
            for(int id:key.indices())assertEquals(uv(cutTopology.point(id)),style.at(key,id));
        }
        assertEquals(result,PolyShape.fromPacked(result.packed()));
        assertEquals(result,PolyShapeCodec.fromText(PolyShapeCodec.toText(result)));
        assertEquals(cube.vertices(),result.toBuilder().clearMeshFaces().build().vertices());
    }

    @Test void rejectsACutBetweenOppositeUnconnectedFaces() {
        var cube=PolyShape.fromGeometry(Polyhedron.CUBE).editableMesh();
        var top=new PolyEditorTopology(cube);
        int upper=cube.vertices().stream().filter(v -> v.position().equals(new Polyhedron.Point(0,16,0))).findFirst().orElseThrow().id();
        int lower=cube.vertices().stream().filter(v -> v.position().equals(new Polyhedron.Point(16,0,16))).findFirst().orElseThrow().id();
        assertEquals("line_crossing",assertThrows(IllegalArgumentException.class,() -> EditorLineCut.cut(cube,top,at(top,upper),at(top,lower))).getMessage());
        assertTrue(cube.connections().isEmpty());
    }

    @Test void reusesAnExistingBoundaryForADrawnEdge() {
        var cube=PolyShape.fromGeometry(Polyhedron.CUBE).editableMesh();
        var top=new PolyEditorTopology(cube);
        var edge=PolyEditorTopology.edge(2,3);
        var marked=EditorLineCut.cut(cube,top,new EditorLineCut.Anchor(edge,0),new EditorLineCut.Anchor(edge,1));
        assertEquals(List.of(edge),marked.connections());
        assertEquals(cube.baseFaces(),marked.baseFaces());
    }

    @Test void repairsPartialGuideOverlapAndCutsFromItsInterior() {
        var cube=PolyShape.fromGeometry(Polyhedron.CUBE).editableMesh();
        var top=new PolyEditorTopology(cube);
        var edge=PolyEditorTopology.edge(2,3);
        var builder=cube.toBuilder();
        int a=builder.addVertex(VertexType.CUT,point(cube,new EditorLineCut.Anchor(edge,.25).position(top)));
        int b=builder.addVertex(VertexType.CUT,point(cube,new EditorLineCut.Anchor(edge,.75).position(top)));
        var guide=PolyEditorTopology.edge(a,b);
        var legacy=builder.guide(a,b).build();
        var normalized=legacy.normalizeDrawnEdges();
        assertEquals(List.of(guide),normalized.connections());
        assertTrue(normalized.baseFaces().stream().anyMatch(f -> f.uses(a) && f.uses(b)));
        var changedTop=new PolyEditorTopology(normalized);
        assertFalse(changedTop.edges.contains(edge));
        assertEquals(List.of(guide),changedTop.edgeRun(guide).edges());
        assertTrue(normalized.compile().geometry().closed());
        var changed=EditorLineCut.cut(normalized,changedTop,new EditorLineCut.Anchor(guide,.5),
            new EditorLineCut.Anchor(PolyEditorTopology.edge(6,7),.5));
        assertTrue(changed.compile().geometry().closed());
        var branched=new PolyEditorTopology(changed);
        var branchId=changed.vertices().stream().filter(v -> v.position().equals(point(cube,changedTop.point(a).lerp(changedTop.point(b),.5))))
            .findFirst().orElseThrow().id();
        assertEquals(3,branched.edgeRuns.stream().filter(run -> run.start()==branchId || run.end()==branchId).count());
        assertEquals(changed,PolyShape.fromPacked(changed.packed()));
    }

    @Test void oneGuideReplacesSeveralCoincidentBlueEdges() {
        var cube=PolyShape.fromGeometry(Polyhedron.CUBE).editableMesh();
        var top=new PolyEditorTopology(cube);
        var edge=PolyEditorTopology.edge(2,3);
        var split=EditorLineCut.cut(cube,top,new EditorLineCut.Anchor(edge,.25),new EditorLineCut.Anchor(edge,.75));
        var builder=split.toBuilder();
        int a=builder.addVertex(VertexType.CUT,cube.vertex(edge.source()).position());
        int b=builder.addVertex(VertexType.CUT,cube.vertex(edge.target()).position());
        var normalized=builder.guide(a,b).build().normalizeDrawnEdges();
        assertEquals(3,normalized.connections().size());
        assertTrue(normalized.compile().geometry().closed());
        var repaired=new PolyEditorTopology(normalized);
        assertEquals(3,repaired.edgeRun(normalized.connections().getFirst()).edges().size());
        assertSame(normalized,normalized.normalizeDrawnEdges());
        assertEquals(normalized,PolyShape.fromPacked(normalized.packed()));
    }

    private static Polyhedron.Point point(PolyShape shape,Vec3 blockPoint) {
        return shape.bounds().point(blockPoint.x*16,blockPoint.y*16,blockPoint.z*16);
    }

    @Test void roundedSnapDoesNotExposeTheTriangulationOfASlopedFace() {
        var builder=PolyShape.builder();
        int a=builder.addNormalVertex(0,2,0);
        int b=builder.addNormalVertex(16,9,0);
        int c=builder.addNormalVertex(16,9,16);
        int d=builder.addNormalVertex(0,2,16);
        builder.meshFaces(java.util.List.of(new Polyhedron.Triangle(a,b,c),new Polyhedron.Triangle(a,c,d)));
        var shape=builder.build();
        var top=new PolyEditorTopology(shape);
        double length=Math.hypot(16,7);
        var result=EditorLineCut.cut(shape,top,new EditorLineCut.Anchor(PolyEditorTopology.edge(a,b),5/length),
            new EditorLineCut.Anchor(PolyEditorTopology.edge(c,d),1-8/length));
        var cut=new PolyEditorTopology(PolyShape.fromPacked(result.packed()));
        assertEquals(2,java.util.stream.IntStream.range(0,cut.faces.size()).mapToObj(cut::patch).distinct().count());
        for (var edge : result.previewGeometry().edges()) {
            var first=edge.a();
            var last=edge.b();
            assertTrue(first.x()==last.x() && (first.x()==0 || first.x()==16)
                || first.z()==last.z() && (first.z()==0 || first.z()==16),"Unexpected interior outline: "+edge);
        }
    }

    @Test void crossesSuccessiveShallowFoldsAndPreservesPaintAndSharedVertices() {
        var strip=foldedStrip(4,5.5,8.5);
        var top=new PolyEditorTopology(strip);
        var first=new EditorLineCut.Anchor(PolyEditorTopology.edge(0,1),.25);
        var last=new EditorLineCut.Anchor(PolyEditorTopology.edge(6,7),.7);
        var camera=new Vec3(.4,2,1.3);
        var route=EditorLineCut.route(top,first,last,first.position(top).subtract(camera).normalize(),point -> {
            double depth=camera.y-point.y;
            return new Vec3((point.x-camera.x)/depth,(point.z-camera.z)/depth,depth);
        });
        assertEquals(3,route.size());
        var result=EditorLineCut.cut(strip,top,first,last,route);
        assertEquals(strip.vertices(),result.vertices().stream().filter(v -> v.type().editable()).toList());
        var split=new PolyEditorTopology(PolyShape.fromPacked(result.packed()));
        assertEquals(6,java.util.stream.IntStream.range(0,split.faces.size()).mapToObj(split::patch).distinct().count());
        for (var face : result.surfaceTriangles()) {
            var style=result.appearance(face);
            var key=FaceAppearance.key(face);
            var center=split.point(face.a()).add(split.point(face.b())).add(split.point(face.c())).scale(16.0/3);
            assertEquals(stripMaterial((int)(center.x/5)),style.material());
            for (int id : key.indices()) {
                var expected=uv(split.point(id));
                var saved=style.at(key,id);
                assertEquals(expected.u(),saved.u(),.002);
                assertEquals(expected.v(),saved.v(),.002);
            }
        }
        for (int seam : new int[]{5,10}) {
            var intersection=result.vertices().stream().filter(v -> !v.type().editable() && v.position().x()==seam).toList();
            assertEquals(1,intersection.size());
            int id=intersection.getFirst().id();
            assertEquals(2,result.connections().stream().filter(e -> e.source()==id || e.target()==id).count());
        }
    }

    @Test void rejectsAFoldAboveThirtyDegreesWithoutChangingAnyOfTheFaces() {
        var allowed=foldedStrip(4,6.77);
        var steep=foldedStrip(4,7.01);
        var first=new EditorLineCut.Anchor(PolyEditorTopology.edge(0,1),.25);
        var last=new EditorLineCut.Anchor(PolyEditorTopology.edge(4,5),.75);
        assertEquals(2,routeFromAbove(new PolyEditorTopology(allowed),first,last).size());
        var top=new PolyEditorTopology(steep);
        var route=routeFromAbove(top,first,last);
        assertTrue(route.isEmpty());
        assertEquals("line_crossing",assertThrows(IllegalArgumentException.class,
            () -> EditorLineCut.cut(steep,top,first,last,route)).getMessage());
        assertTrue(steep.connections().isEmpty());
    }

    @Test void crossesGroupPartitionsWithoutCuttingTheWalls() {
        var shape=groupWithPartitions(16,14);
        var top=new PolyEditorTopology(shape);
        var first=new EditorLineCut.Anchor(PolyEditorTopology.edge(0,1),.375);
        var last=new EditorLineCut.Anchor(PolyEditorTopology.edge(6,7),.625);
        var route=routeFromAbove(top,first,last);
        assertEquals(3,route.size());
        assertTrue(route.stream().flatMap(cut -> cut.faces().stream()).allMatch(i -> i<6));
        var result=EditorLineCut.cut(shape,top,first,last,route);
        assertEquals(shape.editableVertexCount(),result.editableVertexCount());
        assertEquals(6,result.connections().size());
        assertTrue(result.connections().stream().allMatch(e -> result.vertex(e.source()).position().y()>=8
            && result.vertex(e.target()).position().y()>=8));
        var mesh=new PolyEditorTopology(result);
        for (int seam : new int[]{16,32}) {
            double wallArea=result.surfaceTriangles().stream().filter(t -> Arrays.stream(t.indices())
                    .allMatch(id -> result.vertex(id).position().x()==seam))
                .mapToDouble(t -> {
                    var a=mesh.point(t.a());
                    return mesh.point(t.b()).subtract(a).cross(mesh.point(t.c()).subtract(a)).length()/2;
                }).sum();
            assertEquals(.5,wallArea,1e-9);
        }
        assertEquals(result,PolyShape.fromPacked(result.packed(),shape.bounds()));
        assertTrue(routeFromAbove(new PolyEditorTopology(groupWithPartitions(15,14)),first,last).isEmpty());
        assertTrue(routeFromAbove(new PolyEditorTopology(groupWithPartitions(16,18)),first,last).isEmpty());
    }

    @Test void theSameCornerCanStartCutsOnEitherIncidentFace() {
        var cube=PolyShape.fromGeometry(Polyhedron.CUBE).editableMesh();
        var top=new PolyEditorTopology(cube);
        var corner=new EditorLineCut.Anchor(PolyEditorTopology.edge(0,2),1);
        var roof=EditorLineCut.cut(cube,top,corner,new EditorLineCut.Anchor(PolyEditorTopology.edge(6,7),.375));
        var side=EditorLineCut.cut(cube,top,corner,new EditorLineCut.Anchor(PolyEditorTopology.edge(1,3),.375));
        assertFalse(roof.connections().isEmpty());
        assertFalse(side.connections().isEmpty());
        assertTrue(roof.connections().stream().allMatch(e -> roof.vertex(e.source()).position().y()==16
            && roof.vertex(e.target()).position().y()==16));
        assertTrue(side.connections().stream().allMatch(e -> side.vertex(e.source()).position().x()==0
            && side.vertex(e.target()).position().x()==0));
    }

    @Test void aCutCanStartOnEitherSideOfAPaintedSharedEdge() {
        var cube=PolyShape.fromGeometry(Polyhedron.CUBE).editableMesh();
        var edge=PolyEditorTopology.edge(2,3);
        var painted=cube.toBuilder();
        for (var face : cube.baseFaces()) {
            if (!face.uses(edge.source()) || !face.uses(edge.target())) continue;
            int third=Arrays.stream(face.indices()).filter(id -> id!=edge.source() && id!=edge.target()).findFirst().orElseThrow();
            boolean roof=cube.vertex(third).position().y()==16;
            var uvs=Arrays.stream(face.indices()).mapToObj(id -> {
                var point=cube.vertex(id).position();
                return new FaceAppearance.Uv(roof ? point.x() : point.y(),point.z());
            }).toList();
            painted.paint(face,new FaceAppearance(stripMaterial(roof ? 0 : 2),uvs.get(0),uvs.get(1),uvs.get(2)));
        }
        var shape=painted.guide(edge.source(),edge.target()).build();
        var top=new PolyEditorTopology(shape);
        var shared=new EditorLineCut.Anchor(edge,.375);
        for (var target : List.of(PolyEditorTopology.edge(6,7),PolyEditorTopology.edge(0,1))) {
            var result=EditorLineCut.cut(shape,top,shared,new EditorLineCut.Anchor(target,.5));
            assertTrue(result.compile().geometry().closed());
            var inserted=result.vertices().stream().filter(v -> v.position().equals(point(cube,shared.position(top)))).toList();
            assertEquals(1,inserted.size());
            int vertex=inserted.getFirst().id();
            assertTrue(result.connections().contains(PolyEditorTopology.edge(edge.source(),vertex)));
            assertTrue(result.connections().contains(PolyEditorTopology.edge(vertex,edge.target())));
            assertEquals(2,result.baseFaces().stream().filter(t -> t.uses(vertex) && result.appearance(t)!=null)
                .map(t -> result.appearance(t).material()).distinct().count());
        }
    }

    @Test void routesThroughACornerSharedByFourPaintedFacesAndFourExistingLines() {
        var builder=PolyShape.builder();
        int a=builder.addNormalVertex(0,8,0);
        int b=builder.addNormalVertex(16,8,0);
        int c=builder.addNormalVertex(16,8,16);
        int d=builder.addNormalVertex(0,8,16);
        int center=builder.addNormalVertex(8,8,8);
        var faces=List.of(new Polyhedron.Triangle(a,d,center),new Polyhedron.Triangle(d,c,center),
            new Polyhedron.Triangle(c,b,center),new Polyhedron.Triangle(b,a,center));
        builder.meshFaces(faces);
        for (int i=0;i<4;i++) {
            var face=faces.get(i);
            var style=new FaceAppearance(stripMaterial(i%3),new FaceAppearance.Uv(0,0),
                new FaceAppearance.Uv(16,0),new FaceAppearance.Uv(8,8));
            builder.guide(i,center).paint(face,style);
        }
        var shape=builder.build();
        var top=new PolyEditorTopology(shape);
        var first=new EditorLineCut.Anchor(PolyEditorTopology.edge(a,d),.5);
        var last=new EditorLineCut.Anchor(PolyEditorTopology.edge(b,c),.5);
        var route=routeFromAbove(top,first,last);
        assertEquals(2,route.size());
        var result=EditorLineCut.cut(shape,top,first,last,route);
        assertEquals(6,result.connections().size());
        assertTrue(result.connections().containsAll(shape.connections()));
        assertEquals(6,result.connections().stream().filter(link -> link.target()==center || link.source()==center).count());
        assertEquals(3,result.baseFaces().stream().map(t -> result.appearance(t).material()).distinct().count());
        for (var edge : List.of(PolyEditorTopology.edge(a,b),PolyEditorTopology.edge(b,c),
                PolyEditorTopology.edge(c,d),PolyEditorTopology.edge(d,a))) {
            var pinned=new EditorLineCut.Anchor(PolyEditorTopology.edge(a,center),1);
            var cut=EditorLineCut.cut(shape,top,pinned,new EditorLineCut.Anchor(edge,.5));
            assertTrue(cut.connections().containsAll(shape.connections()));
            assertEquals(5,cut.connections().size());
        }
    }

    @Test void aSharedPointAloneDoesNotConnectTwoSurfaces() {
        var builder=PolyShape.builder();
        int a=builder.addNormalVertex(0,8,0);
        int b=builder.addNormalVertex(0,8,16);
        int center=builder.addNormalVertex(8,8,8);
        int c=builder.addNormalVertex(16,8,0);
        int d=builder.addNormalVertex(16,8,16);
        var shape=builder.meshFaces(List.of(new Polyhedron.Triangle(a,b,center),new Polyhedron.Triangle(center,d,c))).build();
        var top=new PolyEditorTopology(shape);
        var first=new EditorLineCut.Anchor(PolyEditorTopology.edge(a,b),.5);
        var last=new EditorLineCut.Anchor(PolyEditorTopology.edge(c,d),.5);
        assertTrue(routeFromAbove(top,first,last).isEmpty());
        assertEquals("line_crossing",assertThrows(IllegalArgumentException.class,
            () -> EditorLineCut.cut(shape,top,first,last)).getMessage());
    }

    private static PolyShape groupWithPartitions(int firstSeam,int endHeight) {
        var builder=PolyShape.builder(new ShapeBounds(48,32,16));
        int[] xs={0,firstSeam,32,48};
        for (int x : xs) {
            builder.addNormalVertex(x,x==48?endHeight:8,0);
            builder.addNormalVertex(x,x==48?endHeight:8,16);
        }
        var faces=new ArrayList<Polyhedron.Triangle>();
        for (int i=0;i<6;i+=2) {
            faces.add(new Polyhedron.Triangle(i,i+1,i+2));
            faces.add(new Polyhedron.Triangle(i+1,i+3,i+2));
        }
        for (int i : new int[]{1,2}) {
            int a=builder.addNormalVertex(xs[i],0,0);
            int b=builder.addNormalVertex(xs[i],0,16);
            faces.add(new Polyhedron.Triangle(2*i,a,b));
            faces.add(new Polyhedron.Triangle(2*i,b,2*i+1));
        }
        return builder.meshFaces(faces).build();
    }

    private static List<PolyShape.FaceCut> routeFromAbove(PolyEditorTopology top,EditorLineCut.Anchor first,EditorLineCut.Anchor last) {
        return EditorLineCut.route(top,first,last,new Vec3(0,-1,0),point -> new Vec3(point.x,point.z,-point.y));
    }

    private static PolyShape foldedStrip(double... heights) {
        var builder=PolyShape.builder();
        var points=new ArrayList<Vec3>();
        var triangles=new ArrayList<Polyhedron.Triangle>();
        for (int i=0;i<=heights.length;i++) {
            double height=heights[Math.max(0,i-1)];
            for (int z : new int[]{0,16}) {
                builder.addNormalVertex(5*i,height,z);
                points.add(new Vec3(5*i/16.0,height/16,z/16.0));
            }
            if (i==0) continue;
            int a=2*i-2,b=2*i-1,c=2*i,d=2*i+1;
            triangles.add(new Polyhedron.Triangle(a,b,c));
            triangles.add(new Polyhedron.Triangle(b,d,c));
        }
        builder.meshFaces(triangles);
        for (int i=0;i<triangles.size();i++) {
            var face=triangles.get(i);
            builder.paint(face,new FaceAppearance(stripMaterial(i/2),uv(points.get(face.a())),uv(points.get(face.b())),uv(points.get(face.c()))));
        }
        return builder.build();
    }

    private static ResourceLocation stripMaterial(int face) {
        return ResourceLocation.withDefaultNamespace(List.of("red_wool","white_wool","blue_wool").get(face));
    }

    private static PolyShape.Connection missingTopDiagonal(PolyEditorTopology top) {
        var ids=top.faces.stream().flatMapToInt(face -> Arrays.stream(face.indices())).distinct()
            .filter(id -> top.point(id).y==1).toArray();
        for (int a : ids) for (int b : ids) {
            var p=top.point(a);var q=top.point(b);
            if (p.x!=q.x && p.z!=q.z && top.faces.stream().noneMatch(face -> face.uses(a) && face.uses(b)))
                return PolyEditorTopology.edge(a,b);
        }
        throw new AssertionError("Cube top is missing its editable diagonal");
    }

    private static EditorLineCut.Anchor at(PolyEditorTopology top,int vertex) {
        var edge=top.edges.stream().filter(e -> e.source()==vertex || e.target()==vertex).findFirst().orElseThrow();
        return new EditorLineCut.Anchor(edge,edge.source()==vertex ? 0 : 1);
    }

    private static FaceAppearance.Uv uv(Vec3 p) { return new FaceAppearance.Uv(p.x*16,p.z*16); }
}
