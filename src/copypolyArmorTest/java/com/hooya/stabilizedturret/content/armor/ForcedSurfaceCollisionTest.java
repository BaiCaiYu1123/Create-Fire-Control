package com.hooya.stabilizedturret.content.armor;

import com.hooya.stabilizedturret.copypoly.api.PolyShape;
import com.hooya.stabilizedturret.copypoly.geometry.Polyhedron;
import com.hooya.stabilizedturret.copypoly.geometry.ShapeBounds;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;
import java.util.ArrayList;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class ForcedSurfaceCollisionTest {
    private static Vec3 point(int axis,double plane,double u,double v){
        return axis==0?new Vec3(plane,u,v):axis==1?new Vec3(u,plane,v):new Vec3(u,v,plane);
    }
    private static Polyhedron panel(int axis,double plane){
        var points=List.of(point(axis,plane,0,0),point(axis,plane,16,0),
            point(axis,plane,16,16),point(axis,plane,0,16)).stream()
            .map(p->new Polyhedron.Point(p.x,p.y,p.z)).toList();
        return Polyhedron.uncheckedMesh(points,List.of(new Polyhedron.Triangle(0,1,2),
            new Polyhedron.Triangle(0,3,2)),ShapeBounds.BLOCK);
    }
    private static boolean covered(List<Polyhedron.Box> boxes,Vec3 p){
        return boxes.stream().anyMatch(b->p.x>=b.x0()-1e-8&&p.x<=b.x1()+1e-8
            &&p.y>=b.y0()-1e-8&&p.y<=b.y1()+1e-8&&p.z>=b.z0()-1e-8&&p.z<=b.z1()+1e-8);
    }
    @Test void flatAndReversedPanelsReceiveContinuousContactOnEveryAxisAndGridBoundary(){
        for(int axis=0;axis<3;axis++)for(double plane:new double[]{0,8,8.125,16}){
            var boxes=panel(axis,plane).collisionBoxes();
            assertFalse(boxes.isEmpty(),"No contact for axis "+axis+" at "+plane);
            for(int u=1;u<16;u++)for(int v=1;v<16;v++)
                assertTrue(covered(boxes,point(axis,plane,u,v)),"Surface has a collision gap");
            assertTrue(boxes.stream().allMatch(b->b.x0()>=0&&b.y0()>=0&&b.z0()>=0&&b.x1()<=16&&b.y1()<=16&&b.z1()<=16));
        }
    }
    @Test void duplicateOppositeAndRandomlyFlippedFacesDoNotCancelSolidContact(){
        var cube=Polyhedron.freeformFromHull(Polyhedron.CUBE_POINTS);
        for(int pattern=0;pattern<12;pattern++){
            var faces=new ArrayList<>(cube.triangles());
            for(int i=0;i<faces.size();i++)if((i+pattern)%3==0)faces.set(i,faces.get(i).reversed());
            faces.add(faces.getFirst());faces.add(faces.getFirst().reversed());
            var forced=Polyhedron.uncheckedMesh(cube.points(),faces,ShapeBounds.BLOCK);
            assertEquals(List.of(new Polyhedron.Box(0,0,0,16,16,16)),forced.collisionBoxes());
            assertEquals(faces,forced.triangles(),"Collision repair changed the visual topology");
            assertSame(forced.collisionBoxes(),forced.collisionBoxes());
        }
    }
    @Test void anOpenReversedCubeStillBlocksAtEveryRemainingVisibleTriangle(){
        var cube=Polyhedron.freeformFromHull(Polyhedron.CUBE_POINTS);
        var faces=new ArrayList<>(cube.triangles());faces.removeLast();
        for(int i=0;i<faces.size();i+=2)faces.set(i,faces.get(i).reversed());
        var forced=Polyhedron.uncheckedMesh(cube.points(),faces,ShapeBounds.BLOCK);
        for(var t:faces){
            var p=cube.points().get(t.a());var q=cube.points().get(t.b());var r=cube.points().get(t.c());
            assertTrue(covered(forced.collisionBoxes(),new Vec3((p.x()+q.x()+r.x())/3,
                (p.y()+q.y()+r.y())/3,(p.z()+q.z()+r.z())/3)));
        }
    }
    @Test void aSlopeDoesNotLoseCollisionAlongItsDiagonalOrReverseSide(){
        var points=new ArrayList<Polyhedron.Point>();
        for(int x:new int[]{0,16})for(int z:new int[]{0,16})points.add(new Polyhedron.Point(x,x,z));
        var forced=Polyhedron.uncheckedMesh(points,List.of(new Polyhedron.Triangle(0,2,3),
            new Polyhedron.Triangle(0,1,3)),ShapeBounds.BLOCK);
        for(double x=.25;x<16;x+=.25)for(double z=.25;z<16;z+=.25)
            assertTrue(covered(forced.collisionBoxes(),new Vec3(x,x,z)),"Diagonal panel lost contact");
    }
    @Test void groupPanelsOnMemberBoundariesHaveContactFromBothMembers(){
        var bounds=new ShapeBounds(48,32,16);
        var points=List.of(bounds.point(0,16,0),bounds.point(48,16,0),bounds.point(48,16,16),bounds.point(0,16,16));
        var surface=PolyShape.fromGeometry(Polyhedron.uncheckedMesh(points,List.of(new Polyhedron.Triangle(0,1,2),
            new Polyhedron.Triangle(0,3,2)),bounds)).editableMesh();
        var offsets=new ArrayList<BlockPos>();
        for(int x=0;x<3;x++)for(int y=0;y<2;y++)offsets.add(new BlockPos(x,y,0));
        var cells=ArmorGroupSurface.cut(surface,offsets);
        for (var offset : offsets) {
            int plane = offset.getY()==0 ? 16 : 0;
            var cell = cells.get(offset);
            assertFalse(cell.document().baseFaces().isEmpty(),"Both editors should have the shared panel");
            assertTrue(cell.document().vertices().stream().allMatch(v -> v.position().y()==plane));
            for (int x=1;x<16;x++) for (int z=1;z<16;z++)
                assertTrue(covered(cell.collision(),new Vec3(x,plane,z)));
        }
    }
    @Test void openTubeGetsOppositeSharedCapsAndKeepsItsExteriorOpening() {
        assertTubeBoundary(false);
        assertTubeBoundary(true);
    }

    private static void assertTubeBoundary(boolean partialDivider) {
        var bounds = new ShapeBounds(32,16,16);
        var cube = Polyhedron.CUBE;
        var points = new ArrayList<>(cube.points().stream().map(p -> bounds.point(p.x()*2,p.y(),p.z())).toList());
        var faces = new ArrayList<>(cube.triangles().stream().filter(t -> points.get(t.a()).x()!=32
            || points.get(t.b()).x()!=32 || points.get(t.c()).x()!=32).toList());
        if (partialDivider) {
            int a = points.size();
            points.addAll(List.of(bounds.point(16,4,3),bounds.point(16,11,4),bounds.point(16,12,12)));
            faces.add(new Polyhedron.Triangle(a,a+1,a+2));
        }
        var draft = PolyShape.fromGeometry(Polyhedron.uncheckedMesh(points,faces,bounds)).editableMesh();
        assertThrows(IllegalArgumentException.class,draft::compile);
        var cells = ArmorGroupSurface.cut(draft,List.of(BlockPos.ZERO,BlockPos.ZERO.east()));
        var left = PolyShape.fromPacked(cells.get(BlockPos.ZERO).document().packed());
        var right = PolyShape.fromPacked(cells.get(BlockPos.ZERO.east()).document().packed());
        if (!partialDivider) assertDoesNotThrow(left::compile);
        assertThrows(IllegalArgumentException.class,right::compile);
        for (var side : List.of(left,right)) {
            var geometry = side.uncheckedGeometry();
            int plane = side == left ? 16 : 0;
            double signedArea = 0;
            for (var t : geometry.triangles()) {
                var a = geometry.points().get(t.a());
                var b = geometry.points().get(t.b());
                var c = geometry.points().get(t.c());
                if (a.x()==plane && b.x()==plane && c.x()==plane)
                    signedArea += ((b.y()-a.y())*(c.z()-a.z())-(b.z()-a.z())*(c.y()-a.y()))/2;
                if (side == right) assertFalse(a.x()==16 && b.x()==16 && c.x()==16);
            }
            assertEquals(side==left ? 256 : -256,signedArea,0.01);
        }
    }
    @Test void forcedSurfaceCannotBridgeAnUnselectedCellEvenIfItsCornersAreInside(){
        var bounds = new ShapeBounds(32,16,32);
        var builder = PolyShape.builder(bounds);
        int a = builder.addNormalVertex(8,8,8);
        int b = builder.addNormalVertex(32,8,16);
        int c = builder.addNormalVertex(16,8,32);
        var draft = builder.meshFaces(List.of(new Polyhedron.Triangle(a,b,c))).build();
        var cells = List.of(BlockPos.ZERO,BlockPos.ZERO.east(),BlockPos.ZERO.south());
        assertEquals("multi_outside",assertThrows(IllegalArgumentException.class,
            () -> ArmorGroupSurface.cut(draft,cells)).getMessage());
        assertEquals(4,ArmorGroupSurface.cut(draft,List.of(BlockPos.ZERO,BlockPos.ZERO.east(),
            BlockPos.ZERO.south(),BlockPos.ZERO.east().south())).size());
    }
    @Test void aRingKeepsItsCentralPassageWithReversedAndOverlappingFaces(){
        var bounds=new ShapeBounds(48,16,48);var cells=new ArrayList<ArmorGroupGeometry.Cell>();
        for(int x=0;x<3;x++)for(int z=0;z<3;z++)if(x!=1||z!=1)
            cells.add(new ArmorGroupGeometry.Cell(new BlockPos(x,0,z),ArmorMesh.of(Polyhedron.CUBE),
                EditableArmorMesh.reference(PolyShape.fromGeometry(Polyhedron.CUBE))));
        var ring=ArmorGroupGeometry.join(bounds,cells).compile().geometry();
        var faces=new ArrayList<>(ring.triangles());
        for(int i=0;i<faces.size();i+=2)faces.set(i,faces.get(i).reversed());faces.add(faces.getFirst());
        var forced=Polyhedron.uncheckedMesh(ring.points(),faces,bounds);
        assertFalse(covered(forced.collisionBoxesAt(16,0,16),new Vec3(8,8,8)),"Contact filled the ring's passage");
        assertTrue(covered(forced.collisionBoxesAt(0,0,0),new Vec3(8,8,8)));
    }
    @Test void confirmedDamagedPanelsRetainContactAfterSaveReloadAndCacheInvalidation(){
        var surface=panel(1,8);
        var mesh=new EditableArmorMesh(surface.points().stream().map(p->new Vec3(p.x()/16,p.y()/16,p.z()/16)).toList(),
            surface.triangles().stream().map(t->new EditableArmorMesh.Triangle(t.a(),t.b(),t.c())).toList());
        var damage=new ArmorDamage();damage.install(mesh,true);
        assertTrue(damage.boxes(Polyhedron.CUBE).stream().anyMatch(b->b.contains(.5,.5,.5)));
        var tag=new CompoundTag();damage.write(tag);var restored=new ArmorDamage();restored.read(tag);
        assertEquals(damage.boxes(Polyhedron.CUBE),restored.boxes(Polyhedron.CUBE));
        assertSame(restored.boxes(Polyhedron.CUBE),restored.boxes(Polyhedron.CUBE));
        restored.invalidate();assertEquals(damage.boxes(Polyhedron.CUBE),restored.boxes(Polyhedron.CUBE));
    }
    @Test void aValidForcedDamageMeshKeepsItsSubGridTunnel(){
        var bored=ArmorMesh.of(Polyhedron.CUBE).subtract(ArmorHole.along(new Vec3(.5,.5,.5),new Vec3(0,1,0)));
        var mesh=EditableArmorMesh.from(bored).transform(p->{double x=p.x,z=p.z;
            if(x>0&&x<1)x=.503+(x-.5)*.01;if(z>0&&z<1)z=.503+(z-.5)*.01;return new Vec3(x,p.y,z);},false);
        var damage=new ArmorDamage();damage.install(mesh,true);
        assertFalse(damage.boxes(Polyhedron.CUBE).stream().anyMatch(b->b.minX<.503&&b.maxX>.503&&b.minZ<.503&&b.maxZ>.503));
    }
    @Test void damagedContactMeshesCanExceedTheBlockEditorVertexBudget(){
        var points=new ArrayList<Vec3>();var triangles=new ArrayList<EditableArmorMesh.Triangle>();
        int side=20;
        for(int z=0;z<=side;z++)for(int x=0;x<=side;x++)points.add(new Vec3(x/(double)side,.5,z/(double)side));
        for(int z=0;z<side;z++)for(int x=0;x<side;x++){
            int a=z*(side+1)+x,b=a+1,c=a+side+2,d=a+side+1;
            triangles.add(new EditableArmorMesh.Triangle(a,b,c));triangles.add(new EditableArmorMesh.Triangle(a,d,c));
        }
        var damage=new ArmorDamage();damage.install(new EditableArmorMesh(points,triangles),true);
        assertTrue(damage.boxes(Polyhedron.CUBE).stream().anyMatch(b->b.contains(.5,.5,.5)));
    }
}
