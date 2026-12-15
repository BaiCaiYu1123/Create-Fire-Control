package com.hooya.stabilizedturret.content.armor;

import com.hooya.stabilizedturret.copypoly.api.FaceAppearance;
import com.hooya.stabilizedturret.copypoly.api.FaceAppearance.Uv;
import com.hooya.stabilizedturret.copypoly.api.PolyShape;
import com.hooya.stabilizedturret.copypoly.api.SurfaceMaterials;
import com.hooya.stabilizedturret.copypoly.api.SurfaceMaterials.*;
import com.hooya.stabilizedturret.copypoly.geometry.Polyhedron;
import io.netty.buffer.Unpooled;
import net.minecraft.core.RegistryAccess;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class MeshMaterialsRegressionTest {
    private static final PolyShape CUBE=PolyShape.fromGeometry(Polyhedron.CUBE);
    private static final FaceAppearance STYLE=new FaceAppearance(ResourceLocation.parse("minecraft:stone"),
        new Uv(2,2),new Uv(11,3),new Uv(4,12));

    private static PolyShape decorated() {
        var cube = CUBE.editableMesh();
        var f = FaceAppearance.key(cube.baseFaces().getFirst());
        var corner = new Tile(f, Point.A, Point.of(.5, 0), Point.of(0, .5));
        var divider = new Stroke(new UUID(3, 4), List.of(new Section(f, corner.b(), corner.c())));
        return cube.withMaterials(new SurfaceMaterials(List.of(divider), List.of(new Paint(corner, STYLE))));
    }

    @Test void partialPaintAndDividersRoundTripAndTravelWithMesh() {
        var shape=decorated();
        var mesh=EditableArmorMesh.fromDocument(shape);
        assertEquals(shape.materials(),mesh.materials());
        assertEquals(shape.materials(),ArmorGroupGeometry.singleDocument(mesh).materials());
        assertEquals(mesh,EditableArmorMesh.load(mesh.save()));
        assertEquals(1,mesh.appearanceSurfaces(Vec3.ZERO).size());
        var face=mesh.materials().paints().getFirst().tile().face();
        var moved=mesh.transform(p -> p.scale(.8),false).move(Set.of(face.a()),new Vec3(.01,.01,.01));
        assertEquals(shape.materials(),moved.materials());
        var split=moved.split(new EditableArmorMesh.Edge(face.a(),face.b())).simplifyVertices();
        assertFalse(split.materials().paints().isEmpty());
        assertEquals(1,split.materials().strokes().size());
        assertEquals(split,EditableArmorMesh.load(split.save()));
        assertTrue(mesh.withoutVertices(Set.of(face.a())).materials().empty());
        for (var value : List.of(mesh,split,EditableArmorMesh.fromDocument(CUBE))) {
            var buf=new RegistryFriendlyByteBuf(Unpooled.buffer(),RegistryAccess.EMPTY);
            try {
                value.encode(buf);
                buf.writeBoolean(true);
                assertEquals(value,EditableArmorMesh.decode(buf));
                assertTrue(buf.readBoolean());
                assertFalse(buf.isReadable());
            } finally { buf.release(); }
        }
    }

    @Test void inheritedPaintSurvivesEditingOnlyTheDividersOfAnOlderSave() {
        var original=decorated();
        var tag=new CompoundTag();
        tag.put(ArmorDamage.EDITED_TAG,EditableArmorMesh.fromDocument(CUBE.editableMesh()).save());
        var damage=new ArmorDamage();
        damage.read(tag);
        var inherited=damage.editorSnapshot(Polyhedron.CUBE,original);
        assertEquals(1,inherited.materials().paints().size());
        assertEquals(1,inherited.materials().strokes().size());
        var changed=damage.prepareEditedMaterials(original,List.of(),List.of(),Vec3.ZERO,false);
        assertNotNull(changed);
        damage.stageEditedMaterials(changed);
        assertEquals(1,damage.appearanceSurfaces(original,Vec3.ZERO).size());
        assertTrue(damage.materialStrokes(original,Vec3.ZERO).isEmpty());
    }

    @Test void reorderingIndicesPreservesLocalCoordinatesAndUvWinding() {
        var source=decorated().materials();
        var reversed=source.reindex(i -> 7-i);
        var mesh=EditableArmorMesh.fromDocument(CUBE.editableMesh());
        var forward=source.worldPaint(mesh.vertices()::get).getFirst();
        var back=reversed.worldPaint(i -> mesh.vertices().get(7-i)).getFirst();
        assertEquals(forward,back);
        assertEquals(source,reversed.reindex(i -> 7-i));
    }

    @Test void meshEditorRejectsBothDiagonalsButAllowsPatchingAnOpening() {
        var mesh=EditableArmorMesh.fromDocument(decorated());
        assertThrows(IllegalArgumentException.class,() -> mesh.addFace(List.of(0,1,3,2)));
        assertThrows(IllegalArgumentException.class,() -> mesh.addFace(List.of(1,3,2,0)));
        var removed=mesh.triangles().getLast();
        var open=mesh.withTriangles(mesh.triangles().subList(0,mesh.triangles().size()-1));
        var closed=open.addFace(List.of(removed.a(),removed.b(),removed.c()));
        closed.validate();
        assertEquals(mesh,closed);
    }

    @Test void layerIsStoredOnceAndImportingAnEmptyLayerClearsIt() {
        var base=decorated();
        var damage=new ArmorDamage();
        var mesh=damage.editorSnapshot(Polyhedron.CUBE,base);
        damage.install(mesh);
        var tag=new CompoundTag();
        damage.write(tag);
        var loaded=new ArmorDamage();
        loaded.read(tag);
        assertEquals(mesh,loaded.editorSnapshot(Polyhedron.CUBE,base));
        assertEquals(1,loaded.appearanceSurfaces(base,Vec3.ZERO).size());
        assertEquals(1,loaded.materialStrokes(base,Vec3.ZERO).size());
        loaded.install(EditableArmorMesh.fromDocument(CUBE));
        loaded.write(tag);
        damage.read(tag);
        assertTrue(damage.editorSnapshot(Polyhedron.CUBE,base).materials().empty());
        assertTrue(damage.appearanceSurfaces(base,Vec3.ZERO).isEmpty());
        assertTrue(damage.materialStrokes(base,Vec3.ZERO).isEmpty());
    }
}
