package com.hooya.stabilizedturret.copypoly.geometry;

import com.hooya.stabilizedturret.copypoly.api.PolyShape;
import com.hooya.stabilizedturret.copypoly.geometry.Polyhedron.Point;
import com.hooya.stabilizedturret.copypoly.geometry.Polyhedron.Triangle;
import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class FaceIssuesTest {
    private final Polyhedron cube=Polyhedron.freeformFromHull(Polyhedron.CUBE_POINTS);

    @Test void ordinaryClosedCubeHasNoHighlightedErrors(){
        var issues=MeshOpenings.inspect(cube.points(),cube.triangles());
        assertFalse(issues.abnormal());
        assertTrue(issues.faces().isEmpty());
        assertTrue(issues.edges().isEmpty());
    }

    @Test void missingTriangleProducesACapAndBoundaryEdges(){
        var faces=new ArrayList<>(cube.triangles());
        faces.removeLast();
        var issues=MeshOpenings.inspect(cube.points(),faces);
        assertTrue(issues.abnormal());
        assertEquals(3,issues.edges().size());
        assertFalse(issues.faces().isEmpty());
        var document=PolyShape.fromGeometry(cube).toBuilder().meshFaces(faces).build();
        assertThrows(IllegalArgumentException.class,document::compile);
        var forced=document.uncheckedGeometry();
        assertEquals(faces,forced.triangles());
        assertFalse(forced.collisionBoxes().isEmpty());
        assertEquals(document,PolyShape.fromPacked(document.packed()));
    }

    @Test void duplicateAndCrossingFacesAreHighlightedWithoutChangingTheStoredTopology(){
        var faces=new ArrayList<>(cube.triangles());
        faces.add(faces.getFirst());
        var issues=MeshOpenings.inspect(cube.points(),faces);
        assertTrue(issues.abnormal());
        assertTrue(issues.faces().contains(faces.getFirst()));
        assertEquals(faces,Polyhedron.uncheckedMesh(cube.points(),faces,ShapeBounds.BLOCK).triangles());
        var points=List.of(new Polyhedron.Point(0,8,0),new Polyhedron.Point(16,8,0),new Polyhedron.Point(8,8,16),
            new Polyhedron.Point(8,0,4),new Polyhedron.Point(8,16,4),new Polyhedron.Point(8,8,12));
        var crossing=List.of(new Polyhedron.Triangle(0,1,2),new Polyhedron.Triangle(3,4,5));
        var marked=MeshOpenings.inspect(points,crossing);
        assertTrue(marked.faces().containsAll(crossing));
    }

    @Test void threeClosedShellsCanMeetAtOnePointAndSurviveSaving(){
        for (boolean sharedVertex : List.of(true,false)) {
            var builder = PolyShape.builder();
            int tip = builder.addNormalVertex(8,8,8);
            var faces = new ArrayList<Triangle>();
            for (int[] sign : List.of(new int[]{1,1,1},new int[]{1,-1,-1},new int[]{-1,1,-1})) {
                int apex = sharedVertex ? tip : builder.addNormalVertex(8,8,8);
                int a = builder.addNormalVertex(8+4*sign[0],8+sign[1],8+sign[2]);
                int b = builder.addNormalVertex(8+4*sign[0],8+4*sign[1],8+sign[2]);
                int c = builder.addNormalVertex(8+4*sign[0],8+sign[1],8+4*sign[2]);
                faces.addAll(List.of(new Triangle(apex,a,b),new Triangle(apex,b,c),
                    new Triangle(apex,c,a),new Triangle(a,b,c)));
            }
            var document = builder.meshFaces(faces).build();
            var geometry = PolyShape.fromPacked(document.packed()).compile().geometry();
            assertTrue(geometry.contains(11,9,9));
            assertTrue(geometry.contains(11,7,7));
            assertTrue(geometry.contains(5,9,7));
            assertFalse(geometry.contains(11,7,9));
            assertFalse(MeshOpenings.inspect(geometry.points(),geometry.triangles()).abnormal());
        }
    }

    @Test void openFacesSharingOnlyOnePointReportBoundaryEdges(){
        var points = List.of(new Point(8,8,8),new Point(12,9,8),new Point(12,12,8),new Point(9,12,8),
            new Point(7,12,8),new Point(4,9,8),new Point(5,4,8),new Point(10,4,8));
        var faces = List.of(new Triangle(0,1,2),new Triangle(0,2,3),new Triangle(0,4,5),new Triangle(0,6,7));
        var issues = MeshOpenings.inspect(points,faces);
        assertEquals(10,issues.edges().size());
        assertTrue(issues.faces().isEmpty());
    }

    @Test void sharedVertexDoesNotHideCoplanarOverlap(){
        var points = List.of(new Point(0,0,0),new Point(8,0,0),new Point(0,8,0),
            new Point(4,1,0),new Point(1,4,0));
        var faces = List.of(new Triangle(0,1,2),new Triangle(0,3,4));
        assertTrue(MeshOpenings.inspect(points,faces).faces().containsAll(faces));
    }

    @Test void shallowTrianglesThatOnlyTouchAtACornerDoNotCross(){
        var points = List.of(new Point(7.6,2.1,16),new Point(16,14.5,0),new Point(16,14.5,3.033),
            new Point(16,14.5,3.083),new Point(8.935,4.071,16),new Point(16,14.5,2.983));
        var lower = new Triangle(0,1,2);
        assertFalse(MeshGeometry.crosses(points,lower,new Triangle(3,4,0)));
        assertTrue(MeshGeometry.crosses(points,lower,new Triangle(5,4,0)));
    }

    @Test void coincidentUnstitchedEdgeStillCountsAsAnIntersection(){
        var points = List.of(new Point(0,8,0),new Point(8,8,0),new Point(0,16,0),
            new Point(0,8,0),new Point(8,8,0),new Point(0,0,0));
        var upper = new Triangle(0,1,2);
        assertFalse(MeshGeometry.crosses(points,upper,new Triangle(1,0,5)));
        assertTrue(MeshGeometry.crosses(points,upper,new Triangle(4,3,5)));
    }

    @Test void wideTrianglesEvaluateTheRationalPlaneCrossingWithoutOverflow(){
        var bounds = new ShapeBounds(16384,16384,16384);
        var points = List.of(bounds.point(1,1,1),bounds.point(16000,1,16000),bounds.point(1,16000,1),
            bounds.point(14000,9000,11000),bounds.point(2000,3000,5000),bounds.point(14000,9001,11000),
            bounds.point(2000,8000,5000));
        var target = new Triangle(0,1,2);
        var crossing = new Triangle(3,4,5);
        var beyondEdge = new Triangle(3,6,5);
        assertTrue(MeshGeometry.crosses(points,target,crossing));
        assertTrue(MeshGeometry.crosses(points,crossing,target));
        assertFalse(MeshGeometry.crosses(points,target,beyondEdge));
    }

    @Test void middleBlockCollisionUsesTheWholeGroupEvenWhenNoSurfaceFallsInsideIt(){
        var bounds=new ShapeBounds(48,16,16);
        var points=cube.points().stream().map(p->bounds.point(p.x()*3,p.y(),p.z())).toList();
        var group=Polyhedron.uncheckedMesh(points,cube.triangles(),bounds);
        assertEquals(List.of(new Polyhedron.Box(0,0,0,16,16,16)),group.collisionBoxesAt(16,0,0));
    }
}
