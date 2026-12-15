package com.hooya.stabilizedturret.content.armor;

import com.hooya.stabilizedturret.copypoly.geometry.Polyhedron;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class ArmorMeshOutlineTest {
    @Test void cubeAndSquareBoreShowOnlyTheirRealCreases() {
        var cube = ArmorMesh.of(Polyhedron.CUBE);
        assertEquals(12, ArmorMeshOutline.build(cube).size());
        var bored = cube.subtract(ArmorHole.along(new Vec3(.5,.5,0), new Vec3(0,0,1)));
        assertEquals(24, ArmorMeshOutline.build(bored).size());
        sameOutline(bored);
    }

    @Test void obliqueIntersectingAndEdgeBoresMatchTheEditableSurface() {
        var mesh = ArmorMesh.of(Polyhedron.CUBE);
        for (var hole : List.of(
                ArmorHole.along(new Vec3(.5,.5,.5), new Vec3(.6,.23,1)),
                ArmorHole.along(new Vec3(.5,.5,.5), new Vec3(1,.1,.2)),
                ArmorHole.along(new Vec3(.99,.5,0), new Vec3(0,0,1)),
                ArmorHole.along(new Vec3(.35,.35,.5), new Vec3(.2,-.1,1)))) {
            mesh = mesh.subtract(hole);
            sameOutline(mesh);
        }
    }

    @Test void editedSlopingHoleAndSplitControlsKeepTheSameVisibleSurface() {
        var bored = ArmorMesh.of(Polyhedron.CUBE).subtract(ArmorHole.along(new Vec3(.5,.5,.5), new Vec3(.6,.2,1)));
        var edit = EditableArmorMesh.from(bored);
        edit = edit.split(edit.edges().getFirst()).transform(p -> new Vec3(p.x,p.y*.6,p.z), false);
        sameOutline(edit.mesh());
    }

    @Test void coplanarTJunctionsCancelWithoutHidingOpenBoundaryOrBridgingGaps() {
        Vec3 a = new Vec3(0,0,0), b = new Vec3(1,0,0), c = new Vec3(1,1,0), d = new Vec3(0,1,0), m = new Vec3(.5,.5,0);
        var mesh = new ArmorMesh(List.of(new ArmorMesh.Face(List.of(a,b,c)),
                new ArmorMesh.Face(List.of(a,m,d)), new ArmorMesh.Face(List.of(m,c,d))));
        assertEquals(4, ArmorMeshOutline.build(mesh).size());
        var disjoint = new ArmorMesh(List.of(new ArmorMesh.Face(List.of(a,new Vec3(.3,0,0),new Vec3(0,.3,0))),
                new ArmorMesh.Face(List.of(new Vec3(.7,0,0),b,new Vec3(1,.3,0)))));
        assertEquals(6, ArmorMeshOutline.build(disjoint).size());
    }

    @Test void roundedSlopeHidesItsTriangulationButKeepsAnActualFold() {
        var a = new Polyhedron.Point(0,2,0);
        var b = new Polyhedron.Point(16,9,0);
        var c = new Polyhedron.Point(16,9,16);
        var d = new Polyhedron.Point(15.9,8.957,16);
        var triangles = List.of(new Polyhedron.Triangle(0,1,2),new Polyhedron.Triangle(0,2,3));
        var rounded = Polyhedron.surface(List.of(a,b,c,d),triangles);
        assertEquals(4,rounded.edges().size());
        assertFalse(rounded.edges().contains(new Polyhedron.Edge(a,c)));
        assertEquals(4,selectionLineCount(rounded));

        d = new Polyhedron.Point(15.9,8.94,16);
        var folded = Polyhedron.surface(List.of(a,b,c,d),triangles);
        assertTrue(folded.edges().contains(new Polyhedron.Edge(a,c)));
        assertEquals(5,selectionLineCount(folded));
    }

    private static int selectionLineCount(Polyhedron poly) {
        var outline = ArmorSelectionShape.create(ArmorMesh.of(poly));
        int[] count = {0};
        outline.forAllEdges((x0,y0,z0,x1,y1,z1) -> count[0]++);
        return count[0];
    }

    @Test void complexRuntimeSelectionDoesNotDependOnEditorMeshLimits() {
        var faces = new ArrayList<ArmorMesh.Face>();
        int n = 40;
        for (var face : ArmorMesh.of(Polyhedron.CUBE).faces()) {
            var a = face.vertices().getFirst();
            var u = face.vertices().get(1).subtract(a).scale(1.0/n);
            var v = face.vertices().get(2).subtract(a).scale(1.0/n);
            for (int i = 0; i < n; i++) for (int j = 0; j < n-i; j++) {
                var p = a.add(u.scale(i)).add(v.scale(j));
                faces.add(new ArmorMesh.Face(List.of(p,p.add(u),p.add(v))));
                if (i+j < n-1) faces.add(new ArmorMesh.Face(List.of(p.add(u),p.add(u).add(v),p.add(v))));
            }
        }
        var shape = ArmorSelectionShape.create(new ArmorMesh(faces));
        for (int frame = 0; frame < 3; frame++) {
            int[] count = {0};
            shape.forAllEdges((x0,y0,z0,x1,y1,z1) -> count[0]++);
            assertEquals(12, count[0]);
        }
    }

    @Test void indexedPickingMatchesSurfaceIntersectionsAndKeepsHoleOpenWithOutlineFallback() {
        var mesh = ArmorMesh.of(Polyhedron.CUBE)
                .subtract(ArmorHole.along(new Vec3(.5,.5,.5), new Vec3(0,0,1)));
        var faces = new ArrayList<>(mesh.faces());
        // Reproduce a surface larger than the editable and outline budgets.
        while (faces.size() < EditableArmorMesh.MAX_TRIANGLES) faces.addAll(mesh.faces());
        var complex = new ArmorMesh(List.copyOf(faces));
        var selection = ArmorSelectionShape.create(complex);
        var pos = new BlockPos(-10, 90, 16);
        var offset = Vec3.atLowerCornerOf(pos);
        assertNull(selection.clip(offset.add(.5,.5,-1), offset.add(.5,.5,2), pos));
        assertNotNull(selection.clip(offset.add(.5,.7,-1), offset.add(.5,.7,2), pos));
        int[] lines = {0};
        selection.forAllEdges((x0,y0,z0,x1,y1,z1) -> lines[0]++);
        assertEquals(12, lines[0]);

        var random = new Random(417);
        var cut = ArmorMesh.of(Polyhedron.CUBE);
        for (int i = 0; i < 24; i++) {
            cut = cut.subtract(ArmorHole.along(new Vec3(random.nextDouble(), random.nextDouble(), .5),
                    new Vec3(random.nextDouble() - .5, random.nextDouble() - .5, 1)));
        }
        var index = new ArmorMeshRayIndex(cut);
        for (int i = 0; i < 400; i++) {
            var from = new Vec3(random.nextDouble(), random.nextDouble(), -1);
            var to = new Vec3(random.nextDouble(), random.nextDouble(), 2);
            assertEquals(cut.clip(from, to), index.clip(from, to));
            assertEquals(cut.clip(to, from), index.clip(to, from));
        }
    }

    private static void sameOutline(ArmorMesh mesh) {
        var editable = EditableArmorMesh.from(mesh);
        var expected = editable.edges().stream().map(e -> new ArmorMeshOutline.Line(editable.vertices().get(e.a()), editable.vertices().get(e.b()))).toList();
        var actual = ArmorMeshOutline.build(mesh);
        for (var line : expected) assertCovered(line, actual);
        for (var line : actual) assertCovered(line, expected);
    }

    private static void assertCovered(ArmorMeshOutline.Line line, List<ArmorMeshOutline.Line> candidates) {
        var direction = line.b().subtract(line.a());
        double length = direction.lengthSqr();
        var ranges = new ArrayList<double[]>();
        for (var candidate : candidates) {
            var a = candidate.a().subtract(line.a());
            var b = candidate.b().subtract(line.a());
            if (a.cross(direction).lengthSqr() > length*1e-14 || b.cross(direction).lengthSqr() > length*1e-14) continue;
            double first = a.dot(direction)/length, last = b.dot(direction)/length;
            ranges.add(new double[]{Math.min(first,last), Math.max(first,last)});
        }
        ranges.sort(Comparator.comparingDouble(r -> r[0]));
        double covered = 0;
        for (var range : ranges) if (range[0] <= covered+1e-7) covered = Math.max(covered,range[1]);
        assertTrue(covered >= 1-1e-7, () -> "Missing crease " + line + " covered=" + ranges.stream().map(Arrays::toString).toList());
    }
}
