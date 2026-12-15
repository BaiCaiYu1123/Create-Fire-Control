package com.hooya.stabilizedturret.content.armor;

import com.hooya.stabilizedturret.copypoly.api.PolyShape;
import com.hooya.stabilizedturret.copypoly.api.PolyShapeCodec;
import com.hooya.stabilizedturret.copypoly.api.VertexType;
import com.hooya.stabilizedturret.copypoly.api.FaceAppearance;
import com.hooya.stabilizedturret.copypoly.TextureConnections;
import com.hooya.stabilizedturret.copypoly.geometry.Polyhedron;
import com.hooya.stabilizedturret.copypoly.geometry.ShapeBounds;
import com.hooya.stabilizedturret.copypoly.geometry.VertexEditing;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class ArmorGroupGeometryTest {
    private static ArmorGroupGeometry.Cell cube(BlockPos offset) {
        var cube = Polyhedron.CUBE;
        return new ArmorGroupGeometry.Cell(offset,ArmorMesh.of(cube),EditableArmorMesh.reference(PolyShape.fromGeometry(cube)));
    }

    @Test void separatelyClosedSlopesStayClosedAfterJoiningAndCutting() {
        var east = BlockPos.ZERO.east();
        var offsets = List.of(BlockPos.ZERO,east);
        var bounds = new ShapeBounds(32,16,16);
        var westCell = slope(BlockPos.ZERO,10.503,9.252,8.001,10.504);
        var eastCell = slope(east,10.502,11.751,9.251,10.504);
        var canonical = ArmorGroupGeometry.join(bounds,List.of(westCell,eastCell));
        for (var input : List.of(List.of(westCell,eastCell),List.of(eastCell,westCell))) {
            var joined = ArmorGroupGeometry.join(bounds,input);
            assertEquals(canonical,joined);
            assertTrue(joined.compile().geometry().closed());
            var slices = ArmorGroupGeometry.cut(joined,offsets);
            assertEquals(Set.copyOf(offsets),slices.keySet());
            for (var original : input) {
                var saved = slices.get(original.offset()).document();
                var restored = PolyShape.fromPacked(saved.packed());
                var geometry = restored.compile().geometry();
                assertTrue(geometry.closed());
                assertEquals(original.mesh().volume(),ArmorMesh.of(geometry).volume(),.0001);
                assertEquals(restored.vertices().size(),restored.vertices().stream().map(PolyShape.Vertex::position).distinct().count());
            }
        }
    }

    private static ArmorGroupGeometry.Cell slope(BlockPos offset,double... heights) {
        var points = new ArrayList<Polyhedron.Point>();
        int i = 0;
        for (int x : new int[]{0,16}) for (int z : new int[]{0,16}) {
            points.add(new Polyhedron.Point(x,0,z));
            points.add(new Polyhedron.Point(x,heights[i++],z));
        }
        var shape = PolyShape.fromGeometry(Polyhedron.of(points));
        return new ArmorGroupGeometry.Cell(offset,ArmorMesh.of(shape.compile().geometry()),EditableArmorMesh.reference(shape));
    }

    @Test void ordinaryEndpointsRetainTheirDrawnEdgeAcrossThreeSolidCells() {
        var offsets = List.of(BlockPos.ZERO,BlockPos.ZERO.east(),BlockPos.ZERO.east(2));
        var bounds = new ShapeBounds(48,16,16);
        var shape = ArmorGroupGeometry.join(bounds,offsets.stream().map(ArmorGroupGeometryTest::cube).toList()).simplifyVertices();
        var start = shape.vertices().stream().filter(v -> v.position().equals(bounds.point(0,0,0))).findFirst().orElseThrow();
        var end = shape.vertices().stream().filter(v -> v.position().equals(bounds.point(48,0,0))).findFirst().orElseThrow();
        var draft = shape.editableMesh().toBuilder().guide(start.id(),end.id()).build();
        var slices = ArmorGroupGeometry.cut(draft,offsets);
        var cells = offsets.stream().map(offset -> {
            var doc = slices.get(offset).document();
            assertFalse(doc.connections().isEmpty());
            assertTrue(doc.vertices().stream().filter(v -> v.position().y()==0 && v.position().z()==0)
                .anyMatch(v -> v.type()==VertexType.CUT));
            return new ArmorGroupGeometry.Cell(offset,ArmorMesh.of(doc.compile().geometry()),EditableArmorMesh.reference(doc));
        }).toList();
        var reopened = ArmorGroupGeometry.join(bounds,cells);
        double length = 0;
        for (var edge : reopened.connections()) {
            var a = reopened.vertex(edge.source()).position();
            var b = reopened.vertex(edge.target()).position();
            assertEquals(0,a.y());
            assertEquals(0,b.y());
            assertEquals(0,a.z());
            assertEquals(0,b.z());
            length += Math.abs(a.x()-b.x());
        }
        assertEquals(48,length,1e-9);
        assertEquals(reopened.vertices().size(),reopened.vertices().stream().map(PolyShape.Vertex::position).distinct().count());
    }

    @Test void aCoincidentCustomControlWinsAndAnUnusedControlSurvivesAnOpenGroup() {
        var first = PolyShape.builder();
        first.addNormalVertex(16,8,8);
        first.addVertex(VertexType.CUSTOM,new Polyhedron.Point(4,8,8));
        var second = PolyShape.builder();
        second.addVertex(VertexType.CUSTOM,new Polyhedron.Point(0,8,8));
        var third = PolyShape.builder();
        third.addVertex(VertexType.CUT,new Polyhedron.Point(0,8,8));
        third.meshFaces(List.of());
        var emptyMesh = new ArmorMesh(List.of());
        var a = new ArmorGroupGeometry.Cell(BlockPos.ZERO,emptyMesh,EditableArmorMesh.reference(first.build()),true);
        var b = new ArmorGroupGeometry.Cell(BlockPos.ZERO.east(),emptyMesh,EditableArmorMesh.reference(second.build()),true);
        var c = new ArmorGroupGeometry.Cell(BlockPos.ZERO.east(),emptyMesh,EditableArmorMesh.reference(third.build()),true);
        for (var cells : List.of(List.of(a,b,c),List.of(c,b,a))) {
            var joined = ArmorGroupGeometry.join(new ShapeBounds(32,16,16),cells);
            assertEquals(2,joined.vertices().size());
            assertTrue(joined.vertices().stream().allMatch(v -> v.type()==VertexType.CUSTOM));
        }
    }

    @Test void reconstructingCellCapsKeepsTheHoleThroughAClosedSolid() {
        var bored = ArmorMesh.of(Polyhedron.CUBE).subtract(ArmorHole.along(new Vec3(.5,.5,.5),new Vec3(0,1,0)));
        var unit = EditableArmorMesh.from(bored);
        var builder = PolyShape.builder(new ShapeBounds(16,32,16));
        for (var point : unit.vertices()) builder.addNormalVertex(point.x*16,point.y*32,point.z*16);
        var draft = builder.meshFaces(unit.triangles().stream().map(EditableArmorMesh.Triangle::face).toList()).build();
        var cutter = new ArmorGroupCellClip(draft,draft.compile().geometry());
        for (var offset : List.of(BlockPos.ZERO,BlockPos.ZERO.above())) {
            var cap = cutter.clip(offset);
            assertDoesNotThrow(cap::validate);
            assertEquals(unit.mesh().volume(),cap.mesh().volume(),1e-9);
            assertNull(cap.mesh().clip(new Vec3(.5,-1,.5),new Vec3(.5,2,.5)));
            assertNotNull(cap.mesh().clip(new Vec3(.25,-1,.25),new Vec3(.25,2,.25)));
        }
    }

    @Test void twoGridPlanesShareTheSameRoundedCornerInEveryCell() {
        var bounds = new ShapeBounds(32,16,32);
        var points = new ArrayList<Polyhedron.Point>();
        for (int x : new int[]{0,32}) for (int z : new int[]{0,20}) {
            points.add(bounds.point(x,0,z));
            points.add(bounds.point(x,8+(x/32.0+z/20.0)*.001,z));
        }
        var geometry = Polyhedron.of(points,bounds);
        var shape = PolyShape.fromGeometry(geometry);
        var offsets = List.of(BlockPos.ZERO,BlockPos.ZERO.east(),BlockPos.ZERO.south(),new BlockPos(1,0,1));
        var solid = ArmorGroupGeometry.cut(shape,offsets);
        var surface = ArmorGroupSurface.cut(shape,offsets);
        var cutter = new ArmorGroupCellClip(shape,geometry);
        for (var offset : offsets) {
            int x = 16*(1-offset.getX()), z = 16*(1-offset.getZ());
            var corner = new Polyhedron.Point(x,8.001,z);
            var mesh = cutter.clip(offset);
            assertDoesNotThrow(mesh::validate);
            assertEquals(8.001/16,mesh.vertices().stream().filter(p -> p.x==x/16.0 && p.z==z/16.0)
                .mapToDouble(p -> p.y).max().orElseThrow());
            for (var cell : List.of(solid.get(offset).document(),surface.get(offset).document())) {
                assertEquals(corner,cell.vertices().stream().map(PolyShape.Vertex::position)
                    .filter(p -> p.x()==x && p.z()==z).max(Comparator.comparingInt(Polyhedron.Point::ty)).orElseThrow());
            }
        }
    }

    @Test void cellCutKeepsThePaintedEdgeUvBeforeRoundingItsPosition() {
        var bounds = new ShapeBounds(32,16,16);
        var points = new ArrayList<Polyhedron.Point>();
        for (int x : new int[]{0,32}) for (int y : new int[]{0,8}) for (double width : new double[]{0,.005}) {
            points.add(bounds.point(x,y,width+x/32000.0));
        }
        var shape = PolyShape.fromGeometry(Polyhedron.of(points,bounds)).editableMesh();
        var face = shape.baseFaces().stream().filter(t -> {
            var corners = IntStream.of(t.indices()).mapToObj(id -> shape.vertex(id).position()).toList();
            return corners.stream().allMatch(p -> p.y()==8) && corners.contains(bounds.point(0,8,0))
                && corners.contains(bounds.point(32,8,.001));
        }).findFirst().orElseThrow();
        var uv = IntStream.of(face.indices()).mapToObj(id -> shape.vertex(id).position())
            .map(p -> new FaceAppearance.Uv(p.z()<.005?0:16,p.x()/2)).toList();
        var red = ResourceLocation.parse("minecraft:red_wool");
        var painted = shape.toBuilder().paint(face,new FaceAppearance(red,uv.get(0),uv.get(1),uv.get(2))).build();
        var offsets = List.of(BlockPos.ZERO,BlockPos.ZERO.east());
        var slices = ArmorGroupGeometry.cut(painted,offsets);
        for (var offset : offsets) {
            var document = PolyShape.fromPacked(slices.get(offset).document().packed());
            var corner = new Polyhedron.Point(16*(1-offset.getX()),8,.001);
            int id = document.vertices().stream().filter(v -> v.position().equals(corner)).findFirst().orElseThrow().id();
            var styles = document.baseFaces().stream().map(FaceAppearance::key).filter(f -> f.uses(id))
                .filter(f -> document.appearance(f)!=null).toList();
            assertFalse(styles.isEmpty());
            for (var key : styles) {
                var paint = document.appearance(key);
                assertEquals(red,paint.material());
                assertEquals(new FaceAppearance.Uv(0,8),paint.at(key,id));
            }
        }
    }

    @Test void edgeInteriorCutSurvivesClippingAndReopeningAGroup() {
        var bounds=new ShapeBounds(32,16,16);
        var builder=PolyShape.builder(bounds);
        int a=builder.addNormalVertex(0,16,0);
        int b=builder.addNormalVertex(32,16,0);
        int c=builder.addNormalVertex(32,16,16);
        int d=builder.addNormalVertex(0,16,16);
        builder.meshFaces(List.of(new Polyhedron.Triangle(a,b,c),new Polyhedron.Triangle(a,c,d)));
        var split=builder.build().splitFaceAlongEdges(List.of(0,1),List.of(
            new PolyShape.EdgePoint(new PolyShape.Connection(a,d),.375),
            new PolyShape.EdgePoint(new PolyShape.Connection(a,c),.375),
            new PolyShape.EdgePoint(new PolyShape.Connection(b,c),.375)));
        var offsets=List.of(BlockPos.ZERO,BlockPos.ZERO.east());
        var cells=ArmorGroupSurface.cut(split,offsets);
        var reopened=offsets.stream().map(offset -> {
            var doc=PolyShape.fromPacked(cells.get(offset).document().packed());
            assertTrue(doc.vertices().stream().filter(v -> v.position().z()==6).noneMatch(v -> v.type().editable()));
            assertFalse(doc.connections().isEmpty());
            return new ArmorGroupGeometry.Cell(offset,ArmorMesh.of(doc.uncheckedGeometry()),EditableArmorMesh.reference(doc),true);
        }).toList();
        var joined=ArmorGroupGeometry.join(bounds,reopened);
        assertTrue(joined.vertices().stream().filter(v -> v.position().z()==6).noneMatch(v -> v.type().editable()));
        assertFalse(joined.connections().isEmpty());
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

    @Test void confirmedDuplicateFacesAreRemovedOnReopening() {
        var source = PolyShape.fromGeometry(Polyhedron.CUBE).editableMesh();
        var faces = new ArrayList<>(source.baseFaces());
        faces.add(faces.getFirst());
        var overlap = source.toBuilder().meshFaces(faces).build();
        var cell = new ArmorGroupGeometry.Cell(BlockPos.ZERO, ArmorMesh.of(overlap.uncheckedGeometry()),
            EditableArmorMesh.reference(overlap), true);
        var joined = assertDoesNotThrow(() -> ArmorGroupGeometry.join(new ShapeBounds(32,16,16),
            List.of(cell, cube(BlockPos.ZERO.east()))));
        assertTrue(joined.baseFaces().size() < faces.size() + Polyhedron.CUBE.triangles().size());
        assertEquals(joined.baseFaces().size(),joined.baseFaces().stream().map(FaceAppearance::key).distinct().count());
        assertDoesNotThrow(joined::previewGeometry);
    }

    @Test void clippingOpenPaintedSurfacesKeepsOneDividerPerCellOnRepeatedSaves() {
        var bounds = new ShapeBounds(32,16,16);
        var builder = PolyShape.builder(bounds);
        int a=builder.addNormalVertex(0,0,0);
        int b=builder.addNormalVertex(16,0,16);
        int c=builder.addNormalVertex(32,0,0);
        int d=builder.addNormalVertex(16,16,16);
        int e=builder.addNormalVertex(16,16,0);
        var crossing=new Polyhedron.Triangle(a,b,c);
        var divider=new Polyhedron.Triangle(b,d,e);
        builder.meshFaces(List.of(crossing,divider));
        var material=ResourceLocation.parse("minecraft:red_wool");
        builder.paint(crossing,new FaceAppearance(material,new FaceAppearance.Uv(0,0),
            new FaceAppearance.Uv(8,16),new FaceAppearance.Uv(16,0)));
        var document=builder.build();
        var offsets=List.of(BlockPos.ZERO,BlockPos.ZERO.east());
        for (int iteration=0;iteration<3;iteration++) {
            var cut=ArmorGroupSurface.cut(document,offsets);
            int faces=0;
            var cells=new ArrayList<ArmorGroupGeometry.Cell>();
            var styles=new ArrayList<FaceAppearance.Surface>();
            for (var offset : offsets) {
                var cell=cut.get(offset).document();
                faces+=cell.baseFaces().size();
                assertEquals(cell.baseFaces().size(),cell.uncheckedGeometry().triangles().size());
                assertTrue(cell.vertices().stream().anyMatch(v -> v.position().y()==0 && v.position().z()==0
                    && v.position().x()==(offset.equals(BlockPos.ZERO)?16:0) && v.type()==VertexType.CUT));
                styles.addAll(cell.appearanceSurfaces(Vec3.atLowerCornerOf(offset)));
                cells.add(new ArmorGroupGeometry.Cell(offset,ArmorMesh.of(cell.uncheckedGeometry()),EditableArmorMesh.reference(cell),true));
            }
            assertEquals(4,faces); // Two clipped exterior triangles and a copy of the divider in each cell.
            assertEquals(2,styles.size());
            document=ArmorGroupGeometry.join(bounds,cells).withFaceAppearances(styles,Vec3.ZERO);
            assertEquals(5,document.editableVertexCount());
        }
    }

    @Test void continuousPaintTransfersAcrossAnotherTriangulationAndAllowsSimplification() {
        var builder=PolyShape.builder();
        builder.addNormalVertex(0,0,0);
        builder.addNormalVertex(16,0,0);
        builder.addNormalVertex(16,0,16);
        builder.addNormalVertex(0,0,16);
        int center=builder.addNormalVertex(8,0,8);
        var material=ResourceLocation.parse("minecraft:red_wool");
        builder.meshFaces(List.of(new Polyhedron.Triangle(0,1,2),new Polyhedron.Triangle(0,2,3)));
        var first=new FaceAppearance(material,new FaceAppearance.Uv(0,0),new FaceAppearance.Uv(16,0),new FaceAppearance.Uv(16,16));
        var second=new FaceAppearance(material,new FaceAppearance.Uv(0,0),new FaceAppearance.Uv(16,16),new FaceAppearance.Uv(0,16));
        builder.paint(new Polyhedron.Triangle(0,1,2),first);
        builder.paint(new Polyhedron.Triangle(0,2,3),second);
        var source=builder.build();
        var alternate=source.toBuilder().meshFaces(List.of(new Polyhedron.Triangle(0,1,3),new Polyhedron.Triangle(1,2,3))).build();
        var transferred=alternate.withFaceAppearances(source.appearanceSurfaces(Vec3.ZERO),Vec3.ZERO);
        assertEquals(2,transferred.baseFaces().size());
        assertEquals(2,transferred.appearanceSurfaces(Vec3.ZERO).size());
        var fan=source.toBuilder().meshFaces(List.of(new Polyhedron.Triangle(0,1,center),new Polyhedron.Triangle(1,2,center),
            new Polyhedron.Triangle(2,3,center),new Polyhedron.Triangle(3,0,center))).build();
        var paintedFan=fan.withFaceAppearances(source.appearanceSurfaces(Vec3.ZERO),Vec3.ZERO);
        var simplified=paintedFan.simplifyVertices();
        assertEquals(4,simplified.vertices().size());
        assertEquals(2,simplified.appearanceSurfaces(Vec3.ZERO).size());

        var seamed=source.toBuilder().paint(new Polyhedron.Triangle(0,2,3),
            new FaceAppearance(material,new FaceAppearance.Uv(0,0),new FaceAppearance.Uv(12,16),new FaceAppearance.Uv(0,16))).build();
        var seamedFan=fan.withFaceAppearances(seamed.appearanceSurfaces(Vec3.ZERO),Vec3.ZERO);
        assertEquals(5,seamedFan.simplifyVertices().vertices().size());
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
            controls.addNormalVertex(i, 12.345, 12.345);
        }
        var full = controls.build();
        assertEquals(full, PolyShape.fromPacked(full.packed(), bounds));
        var clipboard = PolyShapeCodec.toText(full);
        assertTrue(clipboard.length() > PolyShapeCodec.MAX_TEXT);
        assertEquals(full, PolyShapeCodec.fromText(clipboard, bounds));
        var edit = joined.simplifyVertices().transformPositions(p -> p.y() == 16 ? bounds.withAxis(p, 1, 12) : p);
        var slices = ArmorGroupGeometry.cut(edit, offsets);
        assertEquals(Set.copyOf(offsets), slices.keySet());
        for (var slice : slices.values()) {
            assertEquals(.75, slice.mesh().mesh().volume(), 1e-9);
            slice.document().compile();
        }
    }

    @Test void cellLimitCountsSharedBoundariesButAllowsMoreThan256VerticesAcrossTheGroup() {
        var bounds = new ShapeBounds(32, 32, 32);
        var controls = PolyShape.builder(bounds);
        for (int i = 0; i < ShapeBounds.BLOCK.maxPoints(); i++) {
            controls.addNormalVertex(1, 1, 1 + i / 100.0);
            controls.addNormalVertex(17, 17, 17 + i / 100.0);
        }
        assertTrue(ArmorGroupVertexLimits.fitsCells(controls.build()));
        int firstBoundary = controls.addNormalVertex(16, 16, 16);
        assertFalse(ArmorGroupVertexLimits.fitsCells(controls.build()));
        controls.moveVertex(firstBoundary, bounds.point(16, 16, 15.999));
        assertFalse(ArmorGroupVertexLimits.fitsCells(controls.build()));
        controls.moveVertex(firstBoundary, bounds.point(16, 16, 16.001));
        assertFalse(ArmorGroupVertexLimits.fitsCells(controls.build()));
        controls.moveVertex(firstBoundary, bounds.point(32, 0, 32));
        assertTrue(ArmorGroupVertexLimits.fitsCells(controls.build()));
    }

    @Test void hiddenCutPointsDoNotConsumeTheEditableCellAllowance() {
        var bounds = new ShapeBounds(32,16,16);
        var builder = PolyShape.builder(bounds);
        for (int i=0;i<ShapeBounds.BLOCK.maxPoints();i++) builder.addNormalVertex(1,1,1+i/100.0);
        builder.addVertex(VertexType.CUT,bounds.point(16,8,8));
        var draft = builder.meshFaces(List.of()).build();

        assertTrue(ArmorGroupVertexLimits.fitsCells(draft));
        var cell = ArmorGroupSurface.cut(draft,List.of(BlockPos.ZERO,BlockPos.ZERO.east())).get(BlockPos.ZERO).document();
        assertEquals(256,cell.editableVertexCount());
        assertEquals(257,cell.vertices().size());
        assertEquals(cell,PolyShape.fromPacked(cell.packed()));
        assertEquals("count",assertThrows(IllegalArgumentException.class,() -> cell.toBuilder().addNormalVertex(2,2,2)).getMessage());

        builder.addNormalVertex(16,9,9);
        assertFalse(ArmorGroupVertexLimits.fitsCells(builder.build()));
    }

    @Test void cellLimitCountsCoincidentEditableControlsOnce() {
        var builder = PolyShape.builder(new ShapeBounds(32,16,16));
        for (int i=0;i<ShapeBounds.BLOCK.maxPoints();i++) builder.addNormalVertex(1,1,1+i/100.0);
        builder.addVertex(VertexType.CUSTOM,new Polyhedron.Point(1,1,1));
        assertTrue(ArmorGroupVertexLimits.fitsCells(builder.meshFaces(List.of()).build()));
        builder.addNormalVertex(1,1,4);
        assertFalse(ArmorGroupVertexLimits.fitsCells(builder.build()));
    }

    @Test void materialSeamSurvivesClippingIntoClosedCells() {
        var east = BlockPos.ZERO.east();
        var bounds = new ShapeBounds(32,16,16);
        var joined = ArmorGroupGeometry.join(bounds,List.of(cube(BlockPos.ZERO),cube(east))).editableMesh();
        var first = joined.baseFaces().stream().filter(face -> IntStream.of(face.indices()).allMatch(id -> joined.vertex(id).position().y()==16))
            .filter(face -> IntStream.of(face.indices()).anyMatch(id -> joined.vertex(id).position().x()==0)
                && IntStream.of(face.indices()).anyMatch(id -> joined.vertex(id).position().x()==32)).findFirst();
        var face = first.orElseGet(() -> joined.baseFaces().stream().filter(t -> IntStream.of(t.indices()).allMatch(id -> joined.vertex(id).position().y()==16)).findFirst().orElseThrow());
        var red = ResourceLocation.parse("minecraft:red_wool");
        var style = new FaceAppearance(red,new FaceAppearance.Uv(0,0),new FaceAppearance.Uv(16,0),new FaceAppearance.Uv(0,16));
        var painted = joined.toBuilder().paint(face,style).build();
        var slices = ArmorGroupGeometry.cut(painted,List.of(BlockPos.ZERO,east));
        int paintedCells=0;
        for (var entry : slices.entrySet()) {
            var cell=entry.getValue().document();
            assertTrue(cell.compile().geometry().closed());
            assertTrue(cell.compile().geometry().contains(8,8,8));
            if (cell.hasFaceAppearances()) paintedCells++;
        }
        assertEquals(first.isPresent() ? 2 : 1,paintedCells);
    }

    @Test void joiningIndividuallyPaintedCellsRetainsBothMaterialsOnOnePlane() {
        var east=BlockPos.ZERO.east();
        var joined=ArmorGroupGeometry.join(new ShapeBounds(32,16,16),List.of(cube(BlockPos.ZERO),cube(east)));
        var unit=PolyShape.fromGeometry(Polyhedron.CUBE).editableMesh();
        var top=unit.baseFaces().stream().filter(face -> IntStream.of(face.indices())
            .allMatch(id -> unit.vertex(id).position().y()==16)).toList();
        var styles=new ArrayList<FaceAppearance.Surface>();
        for (var cell : List.of(BlockPos.ZERO,east)) {
            var material=ResourceLocation.parse(cell.equals(BlockPos.ZERO) ? "minecraft:red_wool" : "minecraft:blue_wool");
            var builder=unit.toBuilder();
            for (var face : top) {
                var uv=IntStream.of(face.indices()).mapToObj(id -> unit.vertex(id).position())
                    .map(point -> new FaceAppearance.Uv(point.x(),point.z())).toList();
                builder.paint(face,new FaceAppearance(material,uv.get(0),uv.get(1),uv.get(2)));
            }
            styles.addAll(builder.build().appearanceSurfaces(Vec3.atLowerCornerOf(cell)));
        }
        var painted=joined.withFaceAppearances(styles,Vec3.ZERO);
        assertTrue(painted.compile().geometry().closed());
        var materials=painted.appearanceSurfaces(Vec3.ZERO).stream().map(face -> face.appearance().material().getPath()).collect(java.util.stream.Collectors.toSet());
        assertEquals(Set.of("red_wool","blue_wool"),materials);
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
